"""Measure real 774 joins, chunk streaming, movement and host work on a loopback copy."""
import csv
import hashlib
import gzip
import json
import math
import os
import re
import statistics
import struct
import subprocess
import threading
import time

import functional_probe as fp
from host_readiness import wait_for_host
from paper_probe_host import arguments, stage
from process_metrics import metrics_for

now = time.perf_counter


def distribution(samples):
    values = sorted(samples)
    if not values:
        raise ValueError('missing samples')
    return dict(n=len(values), avg=round(statistics.mean(values), 3),
                p50=round(statistics.median(values), 3),
                p95=round(values[math.ceil(.95 * len(values)) - 1], 3),
                p99=round(values[math.ceil(.99 * len(values)) - 1], 3),
                maximum=round(values[-1], 3))


def ticks(file, start, end):
    with file.open(encoding='utf8') as stream:
        rows = [{k: int(v) for k, v in row.items()} for row in csv.DictReader(stream)]
    # Readiness is polled in the log. Trim the edges of the movement window
    # rather than pretending its origin coincides exactly with the host clock.
    selected = [row for row in rows if start + .25 <= row['start_ns'] / 1e9 <= end - .25]
    if len(selected) < 2:
        raise AssertionError(('missing movement ticks', len(rows), len(selected)))
    intervals = [(b['start_ns'] - a['start_ns']) / 1e6 for a, b in zip(selected, selected[1:])]
    result = {'samples': len(selected), 'interval_ms': distribution(intervals),
              'effective_tps': round(1000 / statistics.mean(intervals), 3),
              'start_lag_ms': distribution(max(0, row['start_ns'] - row['deadline_ns'] + 50000000) / 1e6
                                           for row in selected),
              'work_over_50_ms': sum(row['work_ns'] > 50000000 for row in selected),
              'deadline_misses': sum(row['start_ns'] + row['work_ns'] > row['deadline_ns']
                                     for row in selected)}
    for key in ('work', 'store', 'blocks', 'flush', 'plugins', 'java', 'net', 'tail'):
        result[key + '_ms'] = distribution(row[key + '_ns'] / 1e6 for row in selected)
    return result


def footprint(cx, cz, radius):
    # The send margin extends beyond the simulation square.
    offsets = range(-radius - 1, radius + 2)
    return {(cx + x, cz + z) for x in offsets for z in offsets
            if max(0, abs(x) - 2)**2 + max(0, abs(z) - 2)**2 < radius**2}


def signed(n):
    return n if n < 2**31 else n - 2**32


class Player(fp.Bot):
    """Use the protocol probes' login, teleport, chunk ACK and heartbeat code.

    Only retain counters and coordinate sets. Keeping every decoded chunk packet
    in Python skews memory pressure and invalidates longer runs.
    """
    def __init__(self, port, index, reference):
        super().__init__(port, index, f'Load{index:03d}', [])
        self.started_at = 0
        self.initial_ms = self.join_ms = None
        self.down_bytes = self.play_packets = self.keepalives = self.batches = 0
        self.has_tree = False
        self.received = set()
        self.loaded = set()
        self.forgotten = self.pending_chunks = 0
        self.reference = reference
        self.digests = {} if reference is not None else None
        self.differences = {}
        self.centers = []
        self.complete = threading.Event()

    def run(self):
        self.started_at = now()
        super().run()

    def handle_frame(self, raw):
        self.down_bytes += len(raw) + len(fp.vi(len(raw)))
        super().handle_frame(raw)
        self.trace.clear()
        if not self.packets:
            return
        pid, body, _ = self.packets.pop()
        self.play_packets += 1
        if pid == 0x2C:
            coord = struct.unpack_from('>ii', body)
            if coord in self.loaded:
                raise AssertionError(('duplicate chunk on straight path', self.name, coord))
            self.loaded.add(coord)
            self.received.add(coord)
            self.pending_chunks += 1
            if self.digests is not None and not self.batches:
                self.digests[coord] = hashlib.sha256(body).digest()
                # Only the first copy of each chunk and a small mismatch sample
                # are needed to diagnose a failing static-world comparison.
                previous = self.reference.setdefault(coord, body)
                if body != previous and len(self.differences) < 4:
                    self.differences[coord] = body
        elif pid == 0x25:
            cz, cx = struct.unpack('>ii', body)
            self.loaded.remove((cx, cz))
            self.forgotten += 1
        elif pid == 0x2B:
            self.keepalives += 1
        elif pid == 0x5C:
            cx, offset = fp.read_vi(body)
            cz, _ = fp.read_vi(body, offset)
            self.centers.append((signed(cx), signed(cz)))
        elif pid == 0x0B:
            count, end = fp.read_vi(body)
            if end != len(body) or count != self.pending_chunks:
                raise AssertionError(('incorrect batch length', self.name, count, self.pending_chunks))
            self.pending_chunks = 0
            self.batches += 1
        elif pid == 0x10:
            self.has_tree = True
        elif pid == 0x46 and self.initial_ms is None:
            self.initial_ms = (now() - self.started_at) * 1000
        if not self.complete.is_set() and self.ready.is_set() and self.has_tree and self.batches:
            self.join_ms = (now() - self.started_at) * 1000
            self.complete.set()

    def check(self):
        if self.error or self.kicked or not self.is_alive():
            raise RuntimeError((self.name, self.state, self.error, self.kicked, self.chunks))


def freeze_random_ticks(folder):
    # Only the staged copy is edited. On the fixture, crops grow and grass
    # decays during slower joins, even when the world starts byte-identical.
    from worldgen_probe import leveldat_raw, nbt_decode
    world = folder / 'world'
    raw = leveldat_raw(world)
    key = 'minecraft:random_tick_speed'
    data = nbt_decode(raw)
    rules = data['Data']['game_rules']
    old = rules[key]
    prefix = b'\x03' + struct.pack('>H', len(key)) + key.encode()
    before = prefix + struct.pack('>i', old)
    if raw.count(before) != 1:
        raise ValueError('expected exactly one current-format random tick rule in the fixture')
    patched = raw.replace(before, prefix + bytes(4), 1)
    rules[key] = 0
    if nbt_decode(patched) != data:
        raise ValueError('random tick fixture patch failed verification')
    (world / 'level.dat').write_bytes(gzip.compress(patched))
    return old


def launch(args, folder, port):
    props = folder / 'server.properties'
    props.write_text(f'view-distance={args.view}\nsimulation-distance={args.view}\n'
                     f'network-compression-threshold={args.compression}\n'
                     'online-mode=false\nserver-ip=127.0.0.1\n', encoding='ascii')
    env = {k: v for k, v in os.environ.items() if not k.startswith(('MCCHAJIAN_', 'ASTRIUM_'))}
    env.update(MCCHAJIAN_OPS_JSON=str(folder / 'ops.json'),
               MCCHAJIAN_HOLD_TICK_CSV=str(folder / 'ticks.csv'), MCCHAJIAN_HOLD_PHASES='1',
               MCCHAJIAN_NET_PROFILE='1', ASTRIUM_LITE=str(int(args.lite)))
    if args.light_cache_mib is not None:
        env['MCCHAJIAN_PACKET_LIGHT_CACHE_MIB'] = str(args.light_cache_mib)
    if args.chunk_cache_mib is not None:
        env['MCCHAJIAN_CHUNK_CACHE_MIB'] = str(args.chunk_cache_mib)
    cmd = [str(args.host.resolve()), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(folder / 'world/region'),
           '--store-area', '4', '--hold-seconds', str(180 + args.seconds),
           '--classes', os.pathsep.join(map(str, (args.classes.resolve(), args.demo.resolve()))),
           '--server-properties', str(props), '--max-players', str(args.players + 1),
           '--world-time', '6000']
    log = folder / 'host.log'
    with log.open('wb') as stream:
        proc = subprocess.Popen(cmd, cwd=folder, env=env, stdout=stream, stderr=subprocess.STDOUT)
    return proc, log


def sample_metrics(first, last, duration):
    cpu = sum(last[k] - first[k] for k in ('user_cpu_s', 'kernel_cpu_s'))
    return dict(elapsed_s=round(duration, 3), process_cpu_s=round(cpu, 3),
                logical_cores=round(cpu / duration, 3),
                rss_mib=round(last['rss_bytes'] / 1048576, 2),
                peak_rss_mib=round(last['rss_peak_bytes'] / 1048576, 2), threads=last['threads'])


def wait_online(port, expected):
    deadline = now() + 10
    while True:
        status = fp.status_query(port)
        if status['version']['protocol'] != fp.PROTOCOL:
            raise AssertionError(('protocol mismatch', status['version']))
        if status['players']['online'] == expected:
            return expected
        if now() >= deadline:
            raise AssertionError(('server player count', expected, status['players']))
        time.sleep(.1)


def run(args, folder, result):
    port = fp.free_port()
    reference = {} if args.verify_payloads else None
    bots = [Player(port, i + 1, reference) for i in range(args.players)]
    proc, log = launch(args, folder, port)
    metrics = None
    try:
        wait_for_host(proc, log, args.startup_timeout)
        ready = now()
        metrics = metrics_for(proc.pid)
        result['online'] = [wait_online(port, 0)]
        before = metrics.sample()
        joining = now()
        for i, bot in enumerate(bots):
            if i and args.join_gap_ms:
                time.sleep(args.join_gap_ms / 1000)
            bot.start()
        for bot in bots:
            while not bot.complete.wait(.05):
                bot.check()
                if now() - bot.started_at > 90 and bot.started_at:
                    raise TimeoutError((bot.name, bot.state, bot.pos, bot.chunks, bot.batches, bot.has_tree))
        joined = now()
        after_join = metrics.sample()
        result['online'].append(wait_online(port, args.players))
        initial = [b.chunks for b in bots]
        result['joins'] = dict(sync_ms=distribution(b.initial_ms for b in bots),
                               ready_ms=distribution(b.join_ms for b in bots), initial_chunks=initial,
                               host=sample_metrics(before, after_join, joined - joining))
        print('joins', result['joins'], flush=True)
        for b in bots:
            expected = footprint(*b.centers[-1], args.view)
            if b.received != expected or b.chunks != len(expected):
                raise AssertionError(('initial view', b.name, len(expected), b.chunks,
                                      list(b.received ^ expected)[:4]))
        if args.verify_payloads:
            if not all(b.digests == bots[0].digests for b in bots):
                report = []
                for bot in bots:
                    for coord, body in bot.differences.items():
                        original = reference[coord]
                        prefix = f'chunk-{coord[0]}-{coord[1]}'
                        (folder / (prefix + '-first.bin')).write_bytes(original)
                        (folder / (prefix + '-' + bot.name + '.bin')).write_bytes(body)
                        indices = [i for i, pair in enumerate(zip(original, body)) if pair[0] != pair[1]]
                        report.append((bot.name, coord, len(original), len(body), len(indices), indices[:6]))
                raise AssertionError(('initial chunk content differs across clients', report[:8]))
            result['joins']['payload_sha256'] = hashlib.sha256(b''.join(
                value for _, value in sorted(bots[0].digests.items()))).hexdigest()
        if len({b.entity_id for b in bots}) != len(bots) or any(b.entity_id is None for b in bots):
            raise AssertionError('duplicate or missing player entity IDs')
        time.sleep(1)
        spawn = [b.pos for b in bots]
        origin = [len(b.centers) for b in bots]
        targets = [None] * len(bots)
        pre_move = metrics.sample()
        start = now()
        drift = []
        for tick in range(1, args.seconds * 20 + 1):
            due = start + tick / 20
            time.sleep(max(0, due - now()))
            drift.append((now() - due) * 1000)
            for i, bot in enumerate(bots):
                bot.check()
                x, y, z = spawn[i]
                axis = i % 4 if args.route == 'spread' else 0
                dx, dz = ((1, 0), (0, 1), (-1, 0), (0, -1))[axis]
                tx, tz = x + dx * tick * .24, z + dz * tick * .24
                bot.move(tx, y, tz)
                if tick == args.seconds * 20:
                    targets[i] = (math.floor(tx / 16), math.floor(tz / 16))
        end = now()
        post_move = metrics.sample()
        result['movement'] = dict(host=sample_metrics(pre_move, post_move, end - start),
                                  driver_lag_ms=distribution(drift), moves_per_client=len(drift))
        def caught_up(i, bot):
            if len(bot.centers) <= origin[i] or bot.chunks <= initial[i]:
                return False
            return (bot.centers[-1] == targets[i] and not bot.pending_chunks
                    and bot.loaded == footprint(*targets[i], args.view)
                    and bot.forgotten == bot.chunks - initial[i])

        deadline = now() + 10
        while now() < deadline and not all(caught_up(i, b) for i, b in enumerate(bots)):
            time.sleep(.05)
        for bot in bots:
            bot.check()
        players = [dict(name=b.name, id=b.entity_id, compression=b.threshold, chunks=b.chunks,
                        unique_chunks=len(b.received), batches=b.batches, keepalives=b.keepalives,
                        forgotten=b.forgotten, loaded=len(b.loaded),
                        centers=b.centers, play_packets=b.play_packets, down_bytes=b.down_bytes)
                   for b in bots]
        result['players'] = players
        for i, row in enumerate(players):
            if not caught_up(i, bots[i]):
                raise AssertionError(('no streaming after movement', row))
            if row['compression'] != (None if args.compression < 0 else args.compression):
                raise AssertionError(('compression negotiation', row['compression']))
        result['movement']['new_chunks'] = sum(b.chunks - initial[i] for i, b in enumerate(bots))
        result['wire_bytes'] = sum(b.down_bytes for b in bots)
        print('movement', result['movement'], flush=True)
        for bot in bots[1:]:
            bot.close()
        result['online'].append(wait_online(port, 1))
        bots[0].command('/stop')
        result['exit'] = proc.wait(timeout=60)
        if result['exit'] != 0:
            raise RuntimeError(('host exit', result['exit']))
        result['ticks'] = ticks(folder / 'ticks.csv', start - ready, end - ready)
        print('ticks', result['ticks'], flush=True)
        text = log.read_text(encoding='utf8', errors='replace')
        result['tick_wait'] = 'high-resolution' if 'tick wait=high-resolution' in text else 'standard'
        for key, pattern in [('join_work', 'chunk batch work:'),
                             ('join_compression', 'chunk batch compression:'),
                             ('total_compression', r'codec conn=\d+ compression:')]:
            lines = re.findall(pattern + r'([^\n]+)', text)
            if not lines:
                continue
            values = dict(clients=len(lines))
            for field in ('raw', 'wire', 'zlib_ns', 'chunk_hits', 'chunk_misses',
                          'load_ns', 'light_ns', 'payload_ns', 'computed', 'reused_light'):
                found = re.findall(r'\b' + field + r'=(\d+)', '\n'.join(lines))
                if found:
                    values[field] = sum(map(int, found))
            result[key] = values
            print(key, values, flush=True)
    finally:
        if metrics:
            metrics.close()
        for bot in bots:
            if bot.ident is not None:
                bot.close()
        if proc.poll() is None:
            proc.terminate()
            proc.wait(timeout=15)


def main():
    parser = arguments(__doc__)
    parser.add_argument('--players', type=int, default=8)
    parser.add_argument('--seconds', type=int, default=15)
    parser.add_argument('--compression', type=int, default=256)
    parser.add_argument('--view', type=int, default=3)
    parser.add_argument('--route', choices=('spread', 'convoy'), default='spread',
                        help='four cardinal groups, or keep all players together while crossing chunks')
    parser.add_argument('--lite', action='store_true')
    parser.add_argument('--light-cache-mib', type=int, choices=range(65), metavar='0..64')
    parser.add_argument('--chunk-cache-mib', type=int, choices=range(65), metavar='0..64')
    parser.add_argument('--join-gap-ms', type=int, default=0, help='delay between clients')
    parser.add_argument('--verify-payloads', action='store_true',
                        help='disable random ticks in the staged copy and require identical initial chunks')
    args = parser.parse_args()
    if not (1 <= args.players <= 128 and 5 <= args.seconds <= 600 and 2 <= args.view <= 12
            and -1 <= args.compression <= 65535):
        parser.error('players 1..128, seconds 5..600, view 2..12, compression -1..65535')
    if args.join_gap_ms < 0 or (args.players - 1) * args.join_gap_ms > 60000:
        parser.error('join delays must be nonnegative and total at most 60 seconds')
    folder = stage(args, 'play-load', 'Load001')
    binary = args.host.resolve()
    result = dict(protocol=fp.PROTOCOL, players_requested=args.players, seconds=args.seconds, route=args.route,
                  compression=args.compression, view=args.view, lite=args.lite, join_gap_ms=args.join_gap_ms,
                  chunk_cache_mib=args.chunk_cache_mib, light_cache_mib=args.light_cache_mib,
                  verify_payloads=args.verify_payloads,
                  host=hashlib.sha256(binary.read_bytes()).hexdigest())
    for library in ('mcchajian_bridge.dll', 'libmcchajian_bridge.so', 'libmcchajian_bridge.dylib'):
        candidate = binary.with_name(library)
        if candidate.is_file():
            result['bridge'] = hashlib.sha256(candidate.read_bytes()).hexdigest()
            break
    try:
        if args.verify_payloads:
            result['fixture_random_tick_speed'] = freeze_random_ticks(folder)
        run(args, folder, result)
    except Exception as error:
        result['error'] = repr(error)
        raise
    finally:
        (folder / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', folder / 'result.json')


if __name__ == '__main__':
    main()
