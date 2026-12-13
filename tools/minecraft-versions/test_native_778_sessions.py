"""Bounded 26.4 protocol-778 session acceptance on 127.0.0.1 only."""

import argparse
from contextlib import contextmanager
import io
import json
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import sys
import time

sys.dont_write_bytecode = True
from test_native_778_roam import (  # noqa: E402
    BUNDLE_FILES, BUNDLE_SHA256, CORE_PACK, ROOT, ROAM_RADIUS, TERRAIN_FILE, TERRAIN_SHA256,
    VERSIONS, Probe, Wire, control_rows, digest, file_hash, frame, read_varint, require, snapshot,
    stock_compare, string, varint,
)

OLD_REFUSAL = 'The 26.4 preview already has a connection.'
FULL_REFUSAL = 'The 26.4 preview is full.'
WRONG_PROTOCOL = 'This AstriumCore listener requires Minecraft 26.4 (protocol 778).'
MATCHING = b'\x01' + CORE_PACK
FALLBACK = b'\x01' + string('minecraft') + string('core') + string('26.3')
WORLD = VERSIONS / 'official-26-4-natural-04/server/world'
REGISTRY = VERSIONS / 'native-778-natural-wire-01/registry'
ORACLE = VERSIONS / 'native-778-roam-wire-A02'


class Sessions:
    def __init__(self, args, evidence):
        self.args, self.evidence = args, evidence
        self.cap = 1 if args.scenario == 'single' else 2
        self.full = OLD_REFUSAL if self.cap == 1 else FULL_REFUSAL

    def record(self, check, **values):
        self.evidence['events'].append(dict(check=check, **values))

    @contextmanager
    def wire(self):
        with socket.create_connection(('127.0.0.1', self.args.port), timeout=5) as sock:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            yield Wire(sock)

    def handshake(self, protocol, intent):
        return b'\x00' + varint(protocol) + string('127.0.0.1') + struct.pack('>HB', self.args.port, intent)

    @staticmethod
    def eof(wire):
        wire.sock.settimeout(5)
        require(not wire.buf and not wire.sock.recv(1), 'expected clean EOF, got more bytes')

    def status(self, online, label, *, settle_from=None):
        # Retry only a known preceding count across a completed spawn send/EOF.
        deadline = time.monotonic() + 3
        observations = []
        while True:
            with self.wire() as wire:
                wire.send(self.handshake(774, 1), b'\x00')  # STATUS remains version-independent.
                payload, raw = wire.expect(0)
                stream = io.BytesIO(payload)
                length = read_varint(stream)
                text = stream.read(length)
                require(len(text) == length and payload == varint(length) + text, 'invalid status JSON framing')
                result = json.loads(text)
                require(result['version'] == {'name': '26.4', 'protocol': 778}, f'bad STATUS version: {result}')
                players = result['players']
                nonce = struct.pack('>q', -9134)
                wire.send(b'\x01' + nonce)
                _, pong = wire.expect(1)
                require(pong == frame(b'\x01' + nonce), 'incorrect STATUS pong bytes')
                self.eof(wire)
            require(players['max'] == self.cap, f'{label}: bad STATUS max: {result}')
            actual = players['online']
            observations.append(actual)
            if actual == online:
                self.record('status', label=label, online_observations=observations, max=self.cap,
                            online=online, status_frame=raw.hex(), pong_frame=pong.hex())
                return
            require(actual == settle_from and time.monotonic() < deadline,
                    f'{label}: expected STATUS online={online}, observed {observations}')
            time.sleep(.025)

    def exact_login_disconnect(self, wire, raw, reason):
        expected = frame(b'\x00' + string(json.dumps({'text': reason}, separators=(',', ':'))))
        require(raw == expected, f'expected Login Disconnect {reason!r}, got {raw[:128].hex()}')
        self.eof(wire)

    def refuse(self, label, *, protocol=778, reason=None):
        reason = self.full if reason is None else reason
        with self.wire() as wire:
            wire.send(self.handshake(protocol, 2), b'\x00' + string('Rejected778') + bytes(16))
            _, raw = wire.expect(0)
            self.exact_login_disconnect(wire, raw, reason)
        self.record('login_refused', label=label, protocol=protocol, reason=reason, frame=raw.hex(), eof=True)

    @contextmanager
    def open(self, name, *, after_release=False):
        # LOGIN refusal and EOF can be sent just before the server releases its slot.
        deadline = time.monotonic() + 3
        refusals = []
        while True:
            with self.wire() as wire:
                probe = Probe(wire, self.args.port, self.evidence['events'], self.evidence['chunks'],
                              self.args.output / 'frames', name, self.args.silence)
                probe.send_login_start()
                pid, payload, raw = wire.raw(time.monotonic() + 5)
                if pid == 2:
                    ident = probe.check_login_success(payload, raw)
                    probe.record('login_reserved', profile=str(probe.profile), session_id=str(ident),
                                 login_frame=raw.hex(), early_refusal_frames=refusals)
                    yield probe
                    return
                require(after_release and pid == 0, f'{name}: expected Login Success, got 0x{pid:02x}: {raw[:128].hex()}')
                self.exact_login_disconnect(wire, raw, self.full)
                refusals.append(raw.hex())
            require(time.monotonic() < deadline, f'{name}: slot not released after prior connection closed')
            time.sleep(.025)

    def configure(self, probe):
        flags, offer = probe.begin_config()
        probe.record('config_reserved', feature_flags_frame=flags.hex(), known_packs_offer_frame=offer.hex())

    def finish_offer(self, probe, pack, bundle):
        finish = probe.finish_config_offer(pack, bundle)
        probe.record('config_waiting_ack', registry_bytes=len(bundle), registry_sha256=digest(bundle),
                     finish_frame=finish.hex())

    def play(self, probe, bundle, online, label):
        probe.enter_play(bundle)
        raw = probe.play_login_frame
        body = io.BytesIO(raw)
        read_varint(body)  # Wire already checked canonical frame length and packet ID.
        require(read_varint(body) == 0x33, 'bad PLAY Login packet ID')
        prefix = struct.pack('>iB', 1, 0) + b'\x01' + string('minecraft:overworld')
        require(body.read(len(prefix)) == prefix, 'bad PLAY Login entity, hardcore flag or dimensions')
        max_offset = body.tell()
        max_players = read_varint(body)
        require(max_players == self.cap and raw[max_offset:body.tell()] == varint(self.cap),
                f'{probe.name}: expected canonical PLAY Login max_players={self.cap}, got {max_players}')
        require(raw[-2:] == b'\x00\x00', 'PLAY Login must be offline with no secure-chat enforcement')
        probe.record('play_login', max_players=max_players, max_players_frame_offset=max_offset, frame=raw.hex())
        self.status(online, label, settle_from=online - 1)

    @staticmethod
    def close(probe):
        probe.wire.close_gracefully()
        probe.record('closed', eof=True, batch_in_flight=probe.batch_open, keepalives=probe.wire.keepalives)

    def single(self, matching, fallback):
        with self.open('PreviewA') as a:
            self.status(0, 'A waiting for Login Acknowledged')
            self.refuse('A reserved in LOGIN, not online')
            self.configure(a)
            self.status(0, 'A waiting for Select Known Packs')
            self.refuse('A reserved in CONFIG, not online')
            self.finish_offer(a, MATCHING, matching)
            self.status(0, 'A waiting for Finish Configuration acknowledgement')
            self.play(a, matching, 1, 'A in PLAY')
            self.refuse('A in PLAY')
            a.ack('A spawn')
            target = a.aim(0, -1)
            a.move(target, 'first north crossing')
            a.update(target, 'A closes with an outstanding crossing batch')
            self.close(a)
        self.status(0, 'A left', settle_from=1)

        with self.open('PreviewA', after_release=True) as fresh:
            require(fresh.session_id != a.session_id and fresh.profile == a.profile, 'bad rejoin UUID')
            self.configure(fresh)
            self.finish_offer(fresh, FALLBACK, fallback)
            self.play(fresh, fallback, 1, 'A rejoined in PLAY')
            require(fresh.spawn == a.spawn, 'rejoin did not start at the same spawn')
            fresh.ack('fresh spawn batch')
            fresh.quiet('no stale movement delivered on rejoin')
            fresh.step(target, 'replay same north crossing from fresh spawn')
            self.close(fresh)
        self.status(0, 'rejoin left', settle_from=1)

    def reject_config_finish_before_reply(self, b):
        with self.open('AbortConfig', after_release=True) as bad:
            self.configure(bad)
            self.status(1, 'B online, second slot held in CONFIG')
            self.refuse('B in PLAY and AbortConfig in CONFIG')
            # Deliberately end this local client's CONFIG out of order, without entering PLAY.
            reason = b'Expected 26.4 Select Known Packs'
            bad.wire.send(b'\x03')
            _, raw = bad.wire.expect(0x02)
            require(raw == frame(b'\x02\x08' + struct.pack('>H', len(reason)) + reason),
                    f'bad CONFIG disconnect: {raw[:128].hex()}')
            self.eof(bad.wire)
            bad.record('config_failed', reason=reason.decode('ascii'), frame=raw.hex(), eof=True)
        self.status(1, 'CONFIG failure did not change B online count')
        b.quiet('B unaffected by the other slot failing CONFIG')

    def cap2(self, matching, fallback):
        with self.open('PreviewA') as a, self.open('PreviewB') as b:
            self.configure(b)
            self.finish_offer(b, FALLBACK, fallback)
            self.status(0, 'A in LOGIN and B in CONFIG')
            self.refuse('third refused with two reservations and no PLAY')
            self.configure(a)
            self.finish_offer(a, MATCHING, matching)
            self.status(0, 'both waiting for CONFIG acknowledgement')
            self.refuse('third refused with both slots in CONFIG')
            self.play(a, matching, 1, 'A in PLAY and B in CONFIG')
            self.refuse('third refused with A in PLAY and B in CONFIG')
            self.play(b, fallback, 2, 'A and B both in PLAY')
            self.refuse('third refused with two PLAY sessions')
            require(a.session_id != b.session_id and a.spawn == b.spawn, 'concurrent login or spawn mismatch')

            b_target = b.aim(1, 1)
            b.move(b_target, 'B queues an independent diagonal before B spawn ACK')
            b.quiet('B spawn batch blocks B movement')
            a.ack('A spawn while B spawn is still unacknowledged')
            a_target = a.aim(0, -1)
            a.step(a_target, 'A crosses north and ACKs while B is blocked')
            b.quiet('neither A ACK released B movement')
            b.ack('B spawn')
            b.update(b_target, 'B ACK releases only B queued diagonal')
            a.quiet('B update did not affect A')
            b_next = b.aim(2, 2)
            b.move(b_next, 'B queues another diagonal while its first dynamic batch is outstanding')
            b.quiet('B dynamic batch blocks B second diagonal')

            a_next = a.aim(-1, -2)
            a.move(a_next, 'A starts a second crossing')
            a.update(a_next, 'A leaves its second crossing batch unacknowledged')
            a.move(a.aim(-2, -3), 'A queues another crossing before leaving')
            a.quiet('A pending movement is not sent without its ACK')
            self.close(a)
            self.status(1, 'A left while B remained in PLAY', settle_from=2)

            self.reject_config_finish_before_reply(b)
            with self.open('PreviewC', after_release=True) as c:
                require(c.session_id not in (a.session_id, b.session_id), 'replacement reused a live or departed UUID')
                self.configure(c)
                self.status(1, 'C reserved in CONFIG, B remains in PLAY')
                self.finish_offer(c, MATCHING, matching)
                self.play(c, matching, 2, 'C filled A slot while B stayed in PLAY')
                require(c.spawn == a.spawn, 'replacement did not start at spawn')
                c.ack('fresh C spawn')
                c.quiet('replacement got no stale A movement')
                c.step(a_target, 'C independently replays A north crossing')
                b.quiet('C movement and ACKs did not release B queued diagonal')
                b.ack('B first diagonal after C joined')
                b.update(b_next, 'B ACK independently releases B second diagonal')
                b.ack('B second diagonal')
                c.quiet('B movement did not affect C')
                self.close(c)
            self.status(1, 'C left while B remained in PLAY', settle_from=2)
            self.close(b)
        self.status(0, 'B left', settle_from=1)


@contextmanager
def host(args, evidence):
    argv = [str(args.host), '--modern-world', str(args.world), '--modern-registry', str(args.registry),
            '--bind-ip', '127.0.0.1', '--net-port', str(args.port), '--hold-seconds', str(args.hold_seconds),
            '--modern-roam-radius', str(ROAM_RADIUS)]
    if args.scenario == 'cap2':
        argv += ['--modern-preview-sessions', '2']
    evidence['host_argv'] = argv
    log = args.output / 'host.log'
    with log.open('xb') as out:
        server = subprocess.Popen(argv, cwd=ROOT, stdout=out, stderr=subprocess.STDOUT)
        try:
            marker = f'[778] ready 127.0.0.1:{args.port} '.encode()
            deadline = time.monotonic() + 45
            while marker not in log.read_bytes():
                require(server.poll() is None and time.monotonic() < deadline, f'host startup failed: {log}')
                time.sleep(.05)
            yield
            require(server.wait(timeout=args.hold_seconds + 10) == 0, f'unclean host shutdown: {log}')
        finally:
            if server.poll() is None:
                server.terminate()
                try:
                    server.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait(timeout=5)
            evidence['host_exit_code'] = server.returncode


def run(args):
    source_before = snapshot(WORLD)
    previous = json.loads((ORACLE / 'result.json').read_text(encoding='utf-8'))
    require(previous['passed'] and previous['world_unchanged'] and source_before == previous['world_files_before'],
            'natural saved world does not match the passing roaming evidence')
    bundles = [(args.registry / name).read_bytes() for name in BUNDLE_FILES]
    require(tuple(map(digest, bundles)) == BUNDLE_SHA256, 'wrong pinned CONFIG bundle hashes')
    require(file_hash(args.registry / TERRAIN_FILE) == TERRAIN_SHA256, 'wrong pinned terrain table hash')
    evidence = dict(passed=False, scenario=args.scenario, host_sha256=file_hash(args.host),
                    source_world=str(WORLD), oracle=str(ORACLE), registry=str(args.registry),
                    registry_sha256=dict(zip(BUNDLE_FILES, BUNDLE_SHA256, strict=True)),
                    terrain_sha256=TERRAIN_SHA256, chunks={}, events=[])
    require(not args.expect_host_sha256 or evidence['host_sha256'] == args.expect_host_sha256.lower(),
            f'unexpected host SHA-256 {evidence["host_sha256"]}')
    bridge = args.host.with_name('mcchajian_bridge.dll')
    if bridge.is_file():
        evidence['bridge_sha256'] = file_hash(bridge)
    args.output.mkdir()  # Never overwrite an earlier or failed attempt.
    (args.output / 'frames').mkdir()
    args.world = args.output / 'world'
    shutil.copytree(WORLD, args.world)
    before = snapshot(args.world)
    evidence.update(staged_world=str(args.world), world_files_before=before)
    try:
        require(before == source_before, 'staged world differs from pinned source')
        test = Sessions(args, evidence)
        with host(args, evidence):
            test.status(0, 'idle')
            test.refuse('version gate on our local listener', protocol=774, reason=WRONG_PROTOCOL)
            (test.single if args.scenario == 'single' else test.cap2)(*bundles)
        captures = evidence['chunks']
        expected = (30, 60) if args.scenario == 'single' else (57, 112)
        receipts = sum(item['receipts'] for item in captures.values())
        require((len(captures), receipts) == expected, f'wrong chunk frame totals: {len(captures)}, {receipts}')
        for name, item in captures.items():
            reference = ORACLE / 'frames' / name
            raw = (args.output / 'frames' / name).read_bytes()
            require(previous['chunks'][name]['sha256'] == item['sha256'] == digest(raw)
                    and reference.read_bytes() == raw, f'prior roaming capture differs: {name}')
        evidence['motion'] = dict(unique_chunk_frames=len(captures), chunk_receipts=receipts,
                                  repeated_byte_matches=receipts - len(captures), oracle_byte_matches=len(captures))
        controls = list(control_rows(evidence['events']))
        evidence['stock_control_frames'] = len(controls)
        evidence['stock_comparison'] = stock_compare(args, len(captures), controls)
        evidence['passed'] = True
    except Exception as error:
        evidence['error'] = str(error)
        raise
    finally:
        after = snapshot(args.world)
        evidence['world_files_after'] = after
        evidence['world_unchanged'] = before == after
        evidence['source_world_unchanged'] = source_before == snapshot(WORLD)
        evidence['changed_world_files'] = sorted(name for name in before.keys() | after.keys()
                                                 if before.get(name) != after.get(name))
        evidence['passed'] &= evidence['world_unchanged'] and evidence['source_world_unchanged']
        (args.output / 'result.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
        require(evidence['world_unchanged'] and evidence['source_world_unchanged'], 'saved world changed')
    print(evidence['stock_comparison'])
    print(f'PASS {args.scenario}: {len(captures)} exact oracle chunk frames, {receipts} receipts, '
          f'{len(controls)} stock control frames, {len(before)} unchanged world files; {args.output}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--scenario', choices=('single', 'cap2'), required=True)
    parser.add_argument('--host', type=Path, required=True, help='explicit native host binary')
    parser.add_argument('--expect-host-sha256', help='verify binary identity before executing it')
    parser.add_argument('--port', type=int, required=True, help='unused 127.0.0.1 port')
    parser.add_argument('--output', type=Path, required=True, help='fresh native-778-sessions-test-* evidence directory')
    parser.add_argument('--hold-seconds', type=int, default=20)
    parser.add_argument('--silence', type=float, default=.25)
    args = parser.parse_args()
    args.host = args.host.resolve(strict=True)
    args.output = args.output.resolve()
    require(1 <= args.port <= 65535 and 0 < args.silence <= 1 and 10 <= args.hold_seconds <= 45,
            'invalid port, silence or host lifetime')
    require(args.output.parent == VERSIONS.resolve() and args.output.name.startswith('native-778-sessions-test-'),
            'output must be within the assigned fresh-evidence scope')
    args.registry, args.server_jar, args.jdk = REGISTRY, VERSIONS / 'references/26.4/server.jar', VERSIONS / 'runtime-25'
    run(args)


if __name__ == '__main__':
    main()
