"""Measure real 774 joins, chunk streaming, movement and host work on a loopback copy."""
import csv
import hashlib
import gzip
import json
import math
import multiprocessing
import os
import re
import select
import queue
import statistics
import struct
import subprocess
import threading
import time
import traceback
from multiprocessing.connection import wait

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


def network_delays(text, selected):
    """Break down slow network ticks inside the same trimmed movement interval."""
    phases = ('chunks', 'blocks', 'health', 'objects', 'mobs', 'combat', 'survival',
              'views', 'effects', 'movement')
    # CSV records the tick at entry. The host advances world time before the
    # network phase, so a trace at world tick N belongs to CSV tick N-1.
    ticks_in_window = {row['tick'] + 1 for row in selected}
    records = []
    for line in re.findall(r'slow net tick=\d+ [^\r\n]+', text):
        row = {k: int(v) for k, v in re.findall(r'(\w+)=(\d+)', line)}
        if row['tick'] not in ticks_in_window:
            continue
        if any(key not in row for key in (*phases, 'us', 'clients')):
            raise ValueError(('incomplete network phase trace', line))
        if sum(row[key] for key in phases) != row['us']:
            raise ValueError(('invalid network phase total', line))
        records.append(row)
    records.sort(key=lambda row: -row['us'])
    return dict(minimum_ms=20, count=len(records), worst_us=records[:8],
                phase_ms={phase: distribution(row[phase] / 1000 for row in records)
                          for phase in phases} if records else {})


def ticks(file, start, end, text=None):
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
    if text is not None:
        result['slow_network'] = network_delays(text, selected)
    return result


def footprint(cx, cz, radius):
    # The send margin extends beyond the simulation square.
    offsets = range(-radius - 1, radius + 2)
    return {(cx + x, cz + z) for x in offsets for z in offsets
            if max(0, abs(x) - 2)**2 + max(0, abs(z) - 2)**2 < radius**2}


def signed(n):
    return n if n < 2**31 else n - 2**32


# Compiled repeats count contiguous relative movement frames without Python
# callbacks for every tracked pair. Each iteration matches exactly one complete
# wire frame, never a partial suffix, control message or compressed payload.
_MOVE_RUNS = {(size, compressed): re.compile(
    b'(?:' + re.escape(bytes([size]) + (b'\0' if compressed else b'')) +
    rb'[\x33\x34\x36\x51].{%d})+' % (size - 1 - compressed), re.DOTALL)
    for size in range(3, 17) for compressed in (0, 1)}


class Player(fp.Bot):
    """Use the protocol probes' login, teleport, chunk ACK and heartbeat code.

    Only retain counters and coordinate sets. Keeping every decoded chunk packet
    in Python skews memory pressure and invalidates longer runs.
    """
    def __init__(self, port, index, reference):
        super().__init__(port, index, f'Load{index:03d}', [])
        self.reader = None
        self.started_at = 0
        self.initial_ms = self.join_ms = None
        self.down_bytes = self.play_packets = self.keepalives = self.batches = 0
        self.relative_packets = 0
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

    def frame_batch(self, buf, start):
        size = buf[start]
        if self.state != 'play' or not 3 <= size <= 16:
            return start
        match = _MOVE_RUNS[size, self.threshold is not None].match(buf, start)
        if not match:
            return start
        length = match.end() - start
        packets = length // (size + 1)
        self.down_bytes += length
        self.relative_packets += packets
        self.play_packets += packets
        return match.end()

    def handle_frame(self, raw):
        size = len(raw)
        self.down_bytes += size + (1 if size < 128 else len(fp.vi(size)))
        # A normal movement burst dominates client CPU at high fanout.
        # Count plain movement frames without building general probe traces.
        # Compressed frames and all control messages use the shared decoder.
        if self.state == 'play' and size < 32:
            offset = int(self.threshold is not None)
            if size > offset and (not offset or raw[0] == 0) and raw[offset] in (0x33, 0x34, 0x36, 0x51):
                self.relative_packets += 1
                self.play_packets += 1
                return
        super().handle_frame(raw)
        self.trace.clear()
        if not self.packets:
            return
        pid, body, _ = self.packets.pop()
        self.play_packets += 1
        if pid in (0x33, 0x34, 0x36, 0x51):
            self.relative_packets += 1
        elif pid == 0x2C:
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
        if self.reader is not None and self.reader.error:
            raise RuntimeError(self.reader.error)
        if self.error or self.kicked or not (self.reader or self).is_alive():
            raise RuntimeError((self.name, self.state, self.error, self.kicked, self.chunks))

    def close(self):
        if self.reader is None:
            super().close()
        else:
            self.stop_evt.set()
            if self.sock:
                self.sock.close()


class SharedReader(threading.Thread):
    """One reader per driver. Every socket retains its own decoder, ACKs and heartbeat."""
    def __init__(self):
        super().__init__(daemon=True)
        self.pending = queue.SimpleQueue()
        self.done = threading.Event()
        self.error = None

    def add(self, bot):
        bot.reader = self
        bot.started_at = now()
        bot.open_session()
        self.pending.put(bot)

    def run(self):
        clients = {}
        tails = {}
        try:
            while not self.done.is_set():
                while not self.pending.empty():
                    bot = self.pending.get_nowait()
                    clients[bot.sock] = bot
                    tails[bot.sock] = b''
                if not clients:
                    self.done.wait(.001)
                    continue
                # Windows select supports up to 512 sockets. Load001 keeps a
                # dedicated thread to complete the final stop handshake.
                active, _, _ = select.select(list(clients), [], [], .005)
                for sock in active:
                    bot = clients[sock]
                    chunk = sock.recv(65536)
                    if not chunk:
                        raise ConnectionError((bot.name, 'early EOF', bot.state))
                    tails[sock] = bot.consume_buffer(tails[sock] + chunk)
                    if bot.error or bot.kicked or bot.stop_evt.is_set():
                        raise RuntimeError((bot.name, bot.error, bot.kicked))
        except Exception:
            self.error = traceback.format_exc()

    def finish(self):
        self.done.set()
        if self.ident is not None:
            self.join(timeout=3)
            if self.is_alive():
                raise TimeoutError('reader did not terminate')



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


def drive(conn, shard, port, folder, args):
    """One independent interpreter per group. Only timing and counters cross the pipe."""
    reference = {} if args.verify_payloads else None
    lo = shard * args.players // args.drivers
    hi = (shard + 1) * args.players // args.drivers
    bots = [Player(port, i + 1, reference) for i in range(lo, hi)]
    reader = SharedReader() if args.poll_readers else None
    try:
        conn.send(('ready', None))
        joining = conn.recv()
        if reader:
            reader.start()
        for bot in bots:
            due = joining + (bot.index - 1) * args.join_gap_ms / 1000
            if due > now():
                time.sleep(max(0, due - now()))
            if reader and bot.index != 1:
                reader.add(bot)
            else:
                bot.start()
        for bot in bots:
            while not bot.complete.wait(.05):
                bot.check()
                if now() - bot.started_at > 90 and bot.started_at:
                    raise TimeoutError((bot.name, bot.state, bot.pos, bot.chunks, bot.batches, bot.has_tree))
        initial = [b.chunks for b in bots]
        payload = None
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
                        prefix = f'driver-{shard}-chunk-{coord[0]}-{coord[1]}'
                        (folder / (prefix + '-first.bin')).write_bytes(original)
                        (folder / (prefix + '-' + bot.name + '.bin')).write_bytes(body)
                        indices = [i for i, pair in enumerate(zip(original, body)) if pair[0] != pair[1]]
                        report.append((bot.name, coord, len(original), len(body), len(indices), indices[:6]))
                raise AssertionError(('initial chunk content differs across clients', report[:8]))
            payload = hashlib.sha256(b''.join(
                value for _, value in sorted(bots[0].digests.items()))).hexdigest()
        conn.send(('joined', dict(sync=[b.initial_ms for b in bots], ready=[b.join_ms for b in bots],
                                  initial=initial, ids=[b.entity_id for b in bots], payload=payload)))
        start = conn.recv()
        paths = []
        for bot in bots:
            direction = (bot.index - 1) % 4 if args.route == 'spread' else 0
            dx, dz = ((1, 0), (0, 1), (-1, 0), (0, -1))[direction]
            paths.append((*bot.pos, dx, dz))
        origin = [len(b.centers) for b in bots]
        drift, dispatch = [], []
        cpu_start = time.process_time()
        for tick in range(1, args.seconds * 20 + 1):
            due = start + tick / 20
            time.sleep(max(0, due - now()))
            drift.append((now() - due) * 1000)
            for bot, (x, y, z, dx, dz) in zip(bots, paths):
                bot.check()
                bot.move(x + dx * tick * .24, y, z + dz * tick * .24)
            dispatch.append((now() - due) * 1000)
        cpu_seconds = time.process_time() - cpu_start
        conn.send(('moved', now()))
        distance = args.seconds * 20 * .24
        targets = [(math.floor((x + dx * distance) / 16), math.floor((z + dz * distance) / 16))
                   for x, _, z, dx, dz in paths]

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
                        relative_packets=b.relative_packets, unique_chunks=len(b.received),
                        batches=b.batches, keepalives=b.keepalives,
                        forgotten=b.forgotten, loaded=len(b.loaded),
                        centers=b.centers, play_packets=b.play_packets, down_bytes=b.down_bytes)
                   for b in bots]
        for i, row in enumerate(players):
            if not caught_up(i, bots[i]):
                raise AssertionError(('no streaming after movement', row))
            if row['compression'] != (None if args.compression < 0 else args.compression):
                raise AssertionError(('compression negotiation', row['compression']))
        conn.send(('verified', dict(players=players, drift=drift, dispatch=dispatch,
                                    cpu_seconds=cpu_seconds)))
        if conn.recv() != 'drain':
            return
        if reader:
            reader.finish()
            if reader.error:
                raise RuntimeError(reader.error)
        # Load001 remains online until the parent has verified the global count.
        for b in bots[int(shard == 0):]:
            b.close()
        conn.send(('drained', None))
        if shard == 0 and conn.recv() == 'stop':
            bots[0].command('/stop')
            conn.send(('stopping', None))
            conn.recv()  # keep the OP connected until the server exits
    except (EOFError, BrokenPipeError):
        return
    except Exception:
        conn.send(('failed', traceback.format_exc()))
    finally:
        if reader:
            reader.finish()
        for bot in bots:
            if bot.ident is not None or bot.reader is not None:
                bot.close()
        conn.close()


class Drivers:
    """Use one monotonic wall clock and bounded rendezvous even on Windows spawn."""
    def __init__(self):
        self.channels = []
        self.processes = []

    def start(self, args, folder, port):
        context = multiprocessing.get_context('spawn')
        for i in range(args.drivers):
            parent, child = context.Pipe()
            process = context.Process(target=drive, args=(child, i, port, folder, args))
            process.start()
            child.close()
            self.channels.append(parent)
            self.processes.append(process)
        self.collect('ready', 45)

    def broadcast(self, message):
        for channel in self.channels:
            channel.send(message)

    def collect(self, phase, timeout, *, first_only=False):
        channels = self.channels[:1] if first_only else self.channels
        deadline = now() + timeout
        pending = set(channels)
        received = {}
        while pending:
            readable = wait(pending, timeout=max(0, deadline - now()))
            if not readable:
                raise TimeoutError((phase, [channels.index(c) for c in pending]))
            for channel in readable:
                try:
                    kind, data = channel.recv()
                except EOFError as exc:
                    raise RuntimeError(('driver exited', channels.index(channel), phase)) from exc
                if kind != phase:
                    raise RuntimeError(('driver', channels.index(channel), phase, kind, data))
                received[channel] = data
                pending.remove(channel)
        return [received[channel] for channel in channels]

    def close(self):
        for channel in self.channels:
            channel.close()
        deadline = now() + 3
        for process in self.processes:
            process.join(max(0, deadline - now()))
            if process.is_alive():
                process.terminate()
                process.join(5)
            process.close()


def flatten(groups, key):
    return [value for group in groups for value in group[key]]


def worst_tick(groups, key, count):
    # Every tick is counted once, at the slowest driver. An aggregate across
    # clients would conceal missed ticks on a single overloaded interpreter.
    if not groups or any(len(group[key]) != count for group in groups):
        raise AssertionError(('incomplete driver sample', key, count))
    return [max(samples) for samples in zip(*(group[key] for group in groups))]


def movement_receipts(log, players, moves):
    rows = [tuple(map(int, values)) for values in re.findall(
        r'move packets=(\d+) accepted=(\d+) rejected=(\d+) cancelled=(\d+)', log)]
    wrong = [row for row in rows if row != (moves, moves, 0, 0)]
    if len(rows) != players or wrong:
        raise AssertionError(('host movement totals', players, len(rows), moves, wrong[:6]))
    return dict(clients=len(rows), accepted=sum(row[1] for row in rows))


def run(args, folder, result):
    port = fp.free_port()
    drivers = Drivers()
    proc, log = launch(args, folder, port)
    metrics = None
    try:
        wait_for_host(proc, log, args.startup_timeout)
        ready = now()
        metrics = metrics_for(proc.pid)
        result['online'] = [wait_online(port, 0)]
        drivers.start(args, folder, port)
        joining = now() + .1
        drivers.broadcast(joining)
        time.sleep(max(0, joining - now()))
        before = metrics.sample()
        groups = drivers.collect('joined', 110 + args.players * args.join_gap_ms / 1000)
        joined = now()
        after_join = metrics.sample()
        result['online'].append(wait_online(port, args.players))
        initial = flatten(groups, 'initial')
        result['joins'] = dict(sync_ms=distribution(flatten(groups, 'sync')),
                               ready_ms=distribution(flatten(groups, 'ready')), initial_chunks=initial,
                               host=sample_metrics(before, after_join, joined - joining))
        ids = flatten(groups, 'ids')
        if len(ids) != args.players or len(set(ids)) != len(ids) or None in ids:
            raise AssertionError('duplicate or missing player entity IDs')
        if args.verify_payloads:
            hashes = [group['payload'] for group in groups]
            if None in hashes or len(set(hashes)) != 1:
                raise AssertionError(('initial chunk content differs across drivers', hashes))
            result['joins']['payload_sha256'] = hashes[0]
        print('joins', result['joins'], flush=True)
        time.sleep(.75)
        start = now() + .25
        drivers.broadcast(start)
        time.sleep(max(0, start - now()))
        pre_move = metrics.sample()
        end = max(drivers.collect('moved', args.seconds + 60))
        post_move = metrics.sample()
        groups = drivers.collect('verified', 20)
        players = flatten(groups, 'players')
        if [row['id'] for row in players] != ids:
            raise AssertionError('clients changed during movement')
        result['players'] = players
        drift = worst_tick(groups, 'drift', args.seconds * 20)
        dispatch = worst_tick(groups, 'dispatch', args.seconds * 20)
        misses = sum(x > 50 for x in dispatch)
        result['movement'] = dict(host=sample_metrics(pre_move, post_move, end - start),
                                  driver_cpu_s=round(sum(g['cpu_seconds'] for g in groups), 3),
                                  driver_lag_ms=distribution(drift), dispatch_ms=distribution(dispatch),
                                  driver_deadline_misses=misses, moves_per_client=len(drift),
                                  new_chunks=sum(row['chunks'] for row in players) - sum(initial))
        result['wire_bytes'] = sum(row['down_bytes'] for row in players)
        print('movement', result['movement'], flush=True)
        drivers.broadcast('drain')
        drivers.collect('drained', 15)
        result['online'].append(wait_online(port, 1))
        drivers.channels[0].send('stop')
        drivers.collect('stopping', 15, first_only=True)
        result['exit'] = proc.wait(timeout=60)
        drivers.channels[0].send('done')
        if result['exit'] != 0:
            raise RuntimeError(('host exit', result['exit']))
        text = log.read_text(encoding='utf8', errors='replace')
        result['ticks'] = ticks(folder / 'ticks.csv', start - ready, end - ready, text)
        print('ticks', {k: v for k, v in result['ticks'].items() if k != 'slow_network'}, flush=True)
        delays = result['ticks']['slow_network']
        print('slow network ticks', delays['count'], 'worst (us)', delays['worst_us'][:1], flush=True)
        result['movement']['receipts'] = movement_receipts(text, args.players, len(drift))
        result['movement']['relative_packets'] = sum(row['relative_packets'] for row in players)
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
        if misses:
            print('WARNING: late driver dispatches', misses, 'of', len(dispatch), flush=True)
            if args.strict_drivers:
                raise AssertionError(('clients missed the 50 ms movement budget', misses))
    finally:
        if metrics:
            metrics.close()
        drivers.close()
        if proc.poll() is None:
            proc.terminate()
            proc.wait(timeout=15)


def main():
    parser = arguments(__doc__)
    parser.add_argument('--players', type=int, default=8)
    parser.add_argument('--drivers', type=int, default=1,
                        help='independent client processes, sharing a monotonic movement schedule')
    parser.add_argument('--poll-readers', action='store_true',
                        help='multiplex client reception per driver instead of one thread per socket')
    parser.add_argument('--strict-drivers', action='store_true',
                        help='fail if the final move of any tick is dispatched over 50 ms late')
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
    if not (1 <= args.players <= 512 and 5 <= args.seconds <= 600 and 2 <= args.view <= 12
            and -1 <= args.compression <= 65535):
        parser.error('players 1..512, seconds 5..600, view 2..12, compression -1..65535')
    if not 1 <= args.drivers <= min(32, args.players):
        parser.error('drivers 1..32 and no more than the player count')
    if args.join_gap_ms < 0 or (args.players - 1) * args.join_gap_ms > 60000:
        parser.error('join delays must be nonnegative and total at most 60 seconds')
    folder = stage(args, 'play-load', 'Load001')
    binary = args.host.resolve()
    result = dict(protocol=fp.PROTOCOL, players_requested=args.players, seconds=args.seconds, route=args.route,
                  compression=args.compression, view=args.view, lite=args.lite, join_gap_ms=args.join_gap_ms,
                  chunk_cache_mib=args.chunk_cache_mib, light_cache_mib=args.light_cache_mib,
                  drivers=args.drivers, strict_drivers=args.strict_drivers, poll_readers=args.poll_readers,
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
