"""Replay 774 joins across live light edits and interrupted transports on a staged world."""
import json
import re
import socket
import struct
import threading
import time
import uuid

import functional_probe as fp
from bench_play_load import footprint, freeze_random_ticks, launch, wait_online
from host_readiness import wait_for_host
from paper_probe_host import arguments, stage
from worldgen_probe import packet_light_at, packet_state, parse_chunk_payload


def require(condition, detail):
    if not condition:
        raise AssertionError(detail)


class Client(fp.Bot):
    def __init__(self, port, index, name):
        super().__init__(port, index, name, [])
        self.pause = threading.Event()
        self.paused = threading.Event()
        self.resume = threading.Event()
        self.initial = {}

    def handle_frame(self, raw):
        if self.pause.is_set() and not self.resume.is_set():
            self.paused.set()
            self.resume.wait(20)
        super().handle_frame(raw)
        if self.packets and self.packets[-1][0] == 0x2C:
            body = self.packets[-1][1]
            key = struct.unpack_from('>ii', body)
            self.initial.setdefault(key, body if key in ((0, 0), (1, 0), (0, 1)) else None)
            # Keep control frames, not all 54 KiB payloads.
            self.packets.pop()

    def close(self):
        self.resume.set()
        if self.ident is not None:
            super().close()

    def join_play(self, radius):
        self.start()
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            require(self.is_alive() and not self.kicked and not self.error,
                    ('login', self.name, self.state, self.error))
            if self.ready.is_set() and self.wait_packet(lambda p: p[0] == 0x0B, .1):
                break
            time.sleep(.02)
        else:
            raise TimeoutError(('initial batch', self.name, self.pos, self.chunks))
        require(set(self.initial) == footprint(0, 0, radius), ('initial view', self.name, self.chunks))

    def expect(self, command, text, timeout=12):
        start = len(self.packets)
        self.command(command)
        if not self.wait_text(text, timeout, start):
            details = [body[:120] for pid, body, _ in self.packets[start:] if pid in (0x77, 0x3F)]
            raise AssertionError((self.name, command, text, self.error, details[-4:]))


def light_at(parsed, kind, pos):
    return packet_light_at(parsed[kind + '_arrays'], parsed[kind + '_mask'],
                           parsed[kind + '_empty'], *pos)


def check_scene(client, expected):
    chunks = {key: parse_chunk_payload(body) for key, body in client.initial.items() if body}
    def at(pos, kind):
        x, _, z = pos
        chunk = chunks[(x // 16, z // 16)]
        return packet_state(chunk, *pos) if kind == 'state' else light_at(chunk, kind, pos)
    source = (15, 120, 15)
    observation = {'state': at(source, 'state'), 'sky_under': at((15, 119, 15), 'sky'),
                   'block': [at(p, 'block') for p in (source, (16, 120, 15), (15, 120, 16),
                                                     (29, 120, 15), (30, 120, 15))]}
    require(observation['block'] == ([15, 14, 14, 1, 0] if expected == 'glowstone' else [0] * 5),
            ('source and neighboring light', expected, observation))
    require((observation['state'] == 0) == (expected == 'air'), ('block', expected, observation))
    require(observation['sky_under'] == (15 if expected == 'air' else 14),
            ('skylight', expected, observation))
    return observation


def live_edits(args, port, admin, result):
    result['scenes'] = []
    for i, expected in enumerate(('air', 'glowstone', 'stone', 'air')):
        if i:
            admin.expect('/setblock 15 120 15 minecraft:' + expected, 'Changed the block')
        client = Client(port, i + 2, 'ReturnReader')
        try:
            client.join_play(args.view)
            wait_online(port, 2)
            row = check_scene(client, expected)
            result['scenes'].append(dict(expected=expected, **row))
            print('[stream]', expected, row, flush=True)
        finally:
            client.close()
        wait_online(port, 1)
    scenes = result['scenes']
    require(scenes[1]['state'] != scenes[2]['state'], 'stale block image')
    require(scenes[-1] == scenes[0], 'failed to restore original light')


def aborted_login(port, folder, log, name, existing):
    class Incomplete(Client):
        def send(self, pid, body=b''):
            if self.state == 'login' and pid == 3:
                # Login Success has been read. Leave before acknowledging it.
                self.stop_evt.set()
                return
            super().send(pid, body)

    path = folder / 'world' / 'playerdata' / (str(uuid.UUID(bytes=fp.offline_uuid(name))) + '.dat')
    require(path.exists() == existing, ('unexpected baseline', path))
    baseline = path.read_bytes() if existing else None
    offset = log.stat().st_size
    client = Incomplete(port, 32, name)
    try:
        client.start()
        client.join(15)
        require(not client.is_alive() and not client.error and client.state == 'config',
                ('did not reach login success', name, client.state, client.error))
    finally:
        client.close()
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        audit = log.read_bytes()[offset:].decode('utf8', errors='replace')
        if f'unregister player "{name}"' in audit:
            require(f'abort before PLAY name="{name}"' in audit, ('missing abort', name))
            break
        time.sleep(.025)
    else:
        raise TimeoutError(('unfinished LOGIN cleanup', name))
    require((path.read_bytes() if path.exists() else None) == baseline, ('changed profile', name))
    wait_online(port, 1)
    print('[stream] incomplete login preserved', name, 'existing' if existing else 'absent', flush=True)


def duplicate_name(port, admin, result):
    # A denied LOGIN must neither retire the active name nor count as PLAY.
    duplicate = Client(port, 31, admin.name)
    try:
        duplicate.start()
        duplicate.join(12)
        require(not duplicate.is_alive() and '用户名已在线' in str(duplicate.error),
                ('duplicate name', duplicate.error, duplicate.state))
        wait_online(port, 1)
        admin.expect('/list', 'StreamAdmin')
        result['duplicate_denied'] = True
    finally:
        duplicate.close()


def interrupted(args, port, admin, result):
    # Disable reads on a PLAY connection after login. A long teleport on the
    # uncompressed run queues several MiB, large enough for TCP backpressure.
    slow = Client(port, 10, 'SlowReader')
    try:
        slow.join_play(args.view)
        wait_online(port, 2)
        slow.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
        slow.pause.set()
        start = len(admin.packets)
        admin.command('/tp SlowReader 192 120 8')
        require(slow.paused.wait(10), 'reader did not reach paused state')
        require(admin.wait_text('Teleported', 10, start), 'teleport was not accepted')
        admin.expect('/list', 'StreamAdmin')
        require(not admin.error and admin.is_alive(), 'healthy client lost')
    finally:
        slow.close()
    wait_online(port, 1)
    result['reconnects'] = 0
    for i in range(args.reconnects):
        client = Client(port, 11 + i, 'RapidReturn')
        try:
            client.join_play(args.view)
            wait_online(port, 2)
            require(client.entity_id != admin.entity_id, 'entity id collision')
            client.expect('/list', 'StreamAdmin')
            result['reconnects'] += 1
        finally:
            client.close()
        wait_online(port, 1)
    admin.expect('/list', 'StreamAdmin')
    print('[stream] interrupted transport and reconnects', result['reconnects'], flush=True)


def run(args):
    folder = stage(args, 'play-stream', 'StreamAdmin')
    result = {'compression': args.compression, 'view': args.view}
    port = fp.free_port()
    freeze_random_ticks(folder)
    proc, log = launch(args, folder, port)
    admin = Client(port, 1, 'StreamAdmin')
    try:
        wait_for_host(proc, log, args.startup_timeout)
        admin.join_play(args.view)
        wait_online(port, 1)
        duplicate_name(port, admin, result)
        live_edits(args, port, admin, result)
        aborted_login(port, folder, log, 'FreshLogin', False)
        aborted_login(port, folder, log, 'ReturnReader', True)
        result['aborts_preserved'] = 2
        interrupted(args, port, admin, result)
        admin.command('/stop')
        result['exit'] = proc.wait(timeout=75)
        require(result['exit'] == 0, ('shutdown', result['exit']))
        text = log.read_text(encoding='utf8', errors='replace')
        for field in ('reused_light', 'chunk_hits'):
            result[field] = sum(map(int, re.findall(r'\b' + field + r'=(\d+)', '\n'.join(
                line for line in text.splitlines() if 'chunk batch ' in line))))
        require(result['reused_light'] > 0, 'light cache was not exercised')
        if args.compression >= 0:
            require(result['chunk_hits'] > 0, 'chunk cache was not exercised')
        require('playerdata conn=' in text and 'save FAILED' not in text, 'player save')
        print('PASS', folder / 'result.json', flush=True)
    except Exception as error:
        result['error'] = repr(error)
        raise
    finally:
        admin.close()
        if proc.poll() is None:
            proc.terminate()
            proc.wait(timeout=15)
        (folder / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')


def main():
    parser = arguments(__doc__)
    parser.add_argument('--all', action='store_true', help='add a second host with compression disabled')
    parser.add_argument('--reconnects', type=int, default=4)
    args = parser.parse_args()
    if not 1 <= args.reconnects <= 50:
        parser.error('reconnects must be in 1..50')
    args.view, args.seconds, args.players = 3, 120, 4
    args.chunk_cache_mib = args.light_cache_mib = None
    args.lite = False
    for args.compression in ((256, -1) if args.all else (256,)):
        run(args)


if __name__ == '__main__':
    main()
