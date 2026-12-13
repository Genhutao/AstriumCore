#!/usr/bin/env python3
"""Run the external Bukkit/official-client echo fixture on isolated loopback endpoints."""
from contextlib import ExitStack
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import sys
import zlib

from build import ROOT, OUTPUT, digest

sys.path.insert(0, str(ROOT / 'build/tmp/traffic'))
import run_three_endpoints as harness
from traffic_capture import read_varint

PLAYER = 'AstriumEcho'
CHANNEL = 'astrium:echo_fixture'
REGISTER = 'minecraft:register'
CHALLENGE = bytes.fromhex('004153545249554dff0001027f80feff000a0d00ff')
REGISTRATION = CHANNEL.encode('ascii') + b'\0'
STEPS = (('C2S', REGISTER, REGISTRATION), ('C2S', CHANNEL, CHALLENGE), ('S2C', CHANNEL, CHALLENGE))


def require(condition, message):
    if not condition:
        raise ValueError(message)


def marker(text, name):
    results = [(number, line) for number, line in enumerate(text.splitlines(), 1) if name in line]
    require(len(results) == 1, f'expected exactly one {name} marker, got {len(results)}')
    return results[0]


def describe(data):
    return f'len={len(data)} hex={data.hex()} sha256={hashlib.sha256(data).hexdigest()}'


def verify_logs(root):
    server = (root / 'server.log').read_text(encoding='utf-8', errors='replace')
    client = (root / 'client.log').read_text(encoding='utf-8', errors='replace')
    require('[astrium-echo-server] FAIL' not in server and '[astrium-echo-client] FAIL' not in client,
            'fixture reported a callback failure')
    require(not any(error in client for error in ('Failed to handle packet', 'Network Protocol Error', 'DecoderException')),
            'official client reported a protocol error')
    addon = {}
    for name in ('READY', 'RECEIVE', 'ECHO'):
        number, line = marker(server, f'[astrium-echo-server] {name} ')
        addon[name] = number
        details = f'player={PLAYER} channel={CHANNEL} listening=true primary=true {describe(CHALLENGE)}'
        require(line.endswith(f'channel={CHANNEL}' if name == 'READY' else details), f'server {name} mismatch')
    require(list(addon.values()) == sorted(addon.values()), 'Bukkit callback markers out of order')
    mod = {}
    details = {}
    for name in ('JOIN', 'REGISTER', 'SEND', 'RECEIVE', 'PASS'):
        mod[name], line = marker(client, f'[astrium-echo-client] {name} ')
        details[name] = line.split(f'[astrium-echo-client] {name} ', 1)[1]
    require(list(mod.values()) == sorted(mod.values()), 'official client markers out of order')
    thread = details['JOIN'].removeprefix('thread=')
    register = re.fullmatch(r'tick=(\d+) ' + re.escape(describe(REGISTRATION)), details['REGISTER'])
    sent = re.fullmatch(r'tick=(\d+) ' + re.escape(describe(CHALLENGE)), details['SEND'])
    received = re.fullmatch(r'tick=(\d+) thread=' + re.escape(thread + ' ' + describe(CHALLENGE)), details['RECEIVE'])
    passed = re.fullmatch(r'tick=(\d+) afterReceiveTick=(\d+) thread=' + re.escape(thread), details['PASS'])
    require(all((thread, register, sent, received, passed)), 'client callback thread or exact bytes mismatch')
    require(int(register[1]) == int(sent[1]) <= int(received[1]) == int(passed[2]) < int(passed[1]),
            'client tick sequence mismatch')
    return {'server_log_lines': addon, 'client_log_lines': mod, 'callback_thread': thread,
            'send_tick': int(sent[1]), 'receive_tick': int(received[1]), 'pass_tick': int(passed[1])}


def extract_frame(row, raw):
    raw.seek(row['raw_frame_off'])
    frame = raw.read(row['raw_frame_len'])
    packet_length, _, offset = read_varint(frame, 0)
    require(blob_digest(frame) == row['raw_frame_sha256'] and packet_length == len(frame) - offset,
            f'raw frame offset/hash mismatch at seq={row["seq"]}')
    payload_offset = offset
    if row['compression_active']:
        uncompressed, _, payload_offset = read_varint(frame, offset)
        require(uncompressed == row['data_len'], 'raw Data Length mismatch')
        if uncompressed:
            packet = zlib.decompress(frame[payload_offset:])
            require(len(packet) == uncompressed, 'raw zlib length mismatch')
            return packet, None
    return frame[payload_offset:], payload_offset


def blob_digest(data):
    return hashlib.sha256(data).hexdigest()


def verify_frames(connection):
    summary = harness.capture_summary(connection)
    require(summary['metadata']['state_final'] == 'play', 'capture did not finalize in Play')
    require(summary['login_profiles'] == [{'username': PLAYER, 'playerUUID': harness.offline_uuid(PLAYER)}],
            'capture belongs to a different account or connection')
    frames = []
    with ((connection / 'capture.jsonl').open(encoding='utf-8') as rows,
          (connection / 'raw-frames.bin').open('rb') as raw,
          (connection / 'wire.bin').open('rb') as wire):
        for line in rows:
            row = json.loads(line)
            if row['state'] != 'play' or row['name'] != 'custom_payload':
                continue
            packet, raw_payload_offset = extract_frame(row, raw)
            packet_id, _, pos = read_varint(packet, 0)
            require(packet_id == {'C2S': 0x15, 'S2C': 0x18}[row['dir']], 'unexpected Play payload ID')
            size, _, pos = read_varint(packet, pos)
            start = pos + size
            require(0 < size <= len(packet) - pos, 'raw Identifier span is invalid')
            channel = packet[pos:start].decode('ascii')
            body = packet[start:]
            if channel not in (CHANNEL, REGISTER):
                continue
            if channel == REGISTER and row['dir'] == 'S2C':
                # The server can advertise its listeners independently of the client registration.
                continue
            if channel == REGISTER and CHANNEL.encode('ascii') not in body.split(b'\0'):
                continue
            wire.seek(row['wire_off'])
            require(packet == wire.read(row['wire_len']), 'raw payload differs from deframed wire.bin span')
            frames.append({'sequence': row['seq'], 'direction': row['dir'], 'channel': channel,
                           'packet_id': hex(packet_id), 'raw_frame_offset': row['raw_frame_off'],
                           'raw_frame_length': row['raw_frame_len'], 'raw_frame_sha256': row['raw_frame_sha256'],
                           'wire_packet_offset': row['wire_off'], 'wire_packet_length': row['wire_len'],
                           'wire_body_offset': row['wire_off'] + start,
                           'raw_body_offset': (None if raw_payload_offset is None else
                                               row['raw_frame_off'] + raw_payload_offset + start),
                           'body_length': len(body), 'body_hex': body.hex(), 'body_sha256': blob_digest(body)})
    actual = [(frame['direction'], frame['channel'], bytes.fromhex(frame['body_hex'])) for frame in frames]
    require(actual == list(STEPS), f'expected ordered register, request, echo with exact bytes, got {actual!r}')
    return {'capture': str(connection), 'validated_frames': summary['frames'], 'packets': frames}


def verify(root):
    expected = {'C2S', 'S2C'}
    connections = [connection for connection in (root / 'capture').glob('conn*')
                   if (connection / 'meta.json').exists()
                   and json.loads((connection / 'meta.json').read_text(encoding='utf-8'))['state_final'] == 'play']
    require(len(connections) == 1, 'expected one finalized Play connection')
    frames = verify_frames(connections[0])
    require({frame['direction'] for frame in frames['packets']} == expected, 'missing traffic direction')
    report = {**verify_logs(root), **frames, 'result': 'PASS'}
    harness.dump(root / 'echo-verification.json', report)
    return report


def run_target(target, root, asset_index, build_proof, host):
    fixture = root.parent / 'fixture'
    for directory in ('server', 'client', 'capture'):
        (root / directory).mkdir(parents=True, exist_ok=False)
    server_dir, client_dir, cap = (root / name for name in ('server', 'client', 'capture'))
    plugins = server_dir / 'plugins'
    plugins.mkdir()
    shutil.copy2(fixture / 'AstriumEchoFixture.jar', plugins)
    port, proxy_port = harness.free_port(), harness.free_port()
    while port == proxy_port:
        proxy_port = harness.free_port()
    command, console = harness.server_command(target, server_dir, port, host, None)
    properties = dict(line.split('=', 1) for line in (server_dir / 'server.properties').read_text(
        encoding='utf-8').splitlines() if '=' in line and not line.startswith('#'))
    require(all(properties.get(key) == value for key, value in {
        'online-mode': 'false', 'enforce-secure-profile': 'false', 'server-ip': '127.0.0.1',
        'server-port': str(port),
    }.items()), 'fixture server must use an offline loopback listener')
    if target == 'ours':
        command.extend(['--plugins', str(plugins), '--no-probe'])
    server_log, client_log, ready = (root / name for name in ('server.log', 'client.log', 'proxy.ready'))
    trigger = client_dir / 'astrium-echo.trigger'
    client_command = harness.client_command(client_dir, proxy_port, asset_index, PLAYER)
    # Mojang Authlib requires all three overrides. Closed loopback port 1 is not a fixture service.
    auth_loopback = [f'-Dminecraft.api.{service}.host=http://127.0.0.1:1'
                     for service in ('session', 'services', 'profiles')]
    client_command[1:1] = [f'-javaagent:{fixture / "agent.jar"}', f'-Dastrium.mods.dir={fixture / "mods"}',
                           f'-Dastrium.echo.trigger={trigger}', '-Dastrium.hud=off', *auth_loopback]
    if console:
        command[1:1] = auth_loopback
    proxy_command = [sys.executable, '-B', str(harness.HARNESS / 'mcproxy.py'), '--listen', '127.0.0.1',
                     '--listen-port', str(proxy_port), '--upstream-host', '127.0.0.1', '--upstream-port', str(port),
                     '--out', str(cap), '--ready-file', str(ready)]
    server_binary = {'ours': host, 'paper': harness.PAPER, 'bukkit': harness.CRAFT}[target]
    evidence = {'target': target, 'server_sha256': digest(server_binary), 'begin_utc': harness.timestamp(),
                'server_port': port, 'proxy_port': proxy_port, 'server_command': command,
                'client_command': client_command, 'proxy_command': proxy_command, **build_proof}
    try:
        with ExitStack() as stack:
            server = harness.launch(stack, command, server_dir, server_log, console)
            listening = b'Done (' if console else f'[net] listening on 127.0.0.1:{port}'.encode()

            def server_ready():
                text = server_log.read_bytes()
                require(f'[net] listening on 0.0.0.0:{port}'.encode() not in text, 'server ignored loopback bind')
                return listening in text and b'[astrium-echo-server] READY ' in text

            harness.wait_for('loopback server and Bukkit addon readiness', 110, server_ready, server)
            proxy = harness.launch(stack, proxy_command, root, root / 'proxy.log')
            harness.wait_for('loopback capture proxy readiness', 15, ready.is_file, server, proxy)
            client = harness.launch(stack, client_command, client_dir, client_log)
            harness.wait_for('official client reached Play', 100, harness.observe_play(cap, 'conn01'), server, proxy, client)
            trigger.touch(exist_ok=False)

            def done():
                client_text, server_text = client_log.read_bytes(), server_log.read_bytes()
                require(b'[astrium-echo-server] FAIL' not in server_text, 'Bukkit fixture rejected the message')
                require(b'[astrium-echo-client] FAIL' not in client_text, 'client fixture rejected the echo')
                return b'[astrium-echo-client] PASS ' in client_text and b'[astrium-echo-server] ECHO ' in server_text

            harness.wait_for('Bukkit echo and official callback on next tick', 20, done, server, proxy, client)
            harness.close_game_window(client)
            harness.wait_for('raw capture finalization', 20, (cap / 'conn01/meta.json').is_file, server, proxy)
            report = verify(root)
            evidence['result'] = report['result']
            if console:
                harness.stop(server, console=True)
    finally:
        evidence['end_utc'] = harness.timestamp()
        harness.dump(root / 'window.json', evidence)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument('--run', help='new run directory name inside the isolated build output')
    modes.add_argument('--verify', type=Path, help='verify an existing endpoint capture and logs')
    parser.add_argument('--targets', nargs='+', choices=harness.TARGETS, default=['ours'])
    parser.add_argument('--host', type=Path, default=harness.HOST, help='AstriumCore fixture executable with its sibling bridge DLL')
    args = parser.parse_args()
    if args.verify:
        report = verify(args.verify.resolve())
        print(json.dumps(report, indent=2))
        return 0
    require(len(set(args.targets)) == len(args.targets), 'each target may only be run once')
    output = (OUTPUT / args.run).resolve()
    require(output.parent == OUTPUT, 'run name must resolve directly under the isolated build output')
    build_proof = json.loads((OUTPUT / 'build-proof.json').read_text(encoding='utf-8'))
    for relative, value in build_proof['source_sha256'].items():
        require(digest(ROOT / relative) == value, f'agent source changed since offline probe: {relative}. Rebuild the fixture.')
    require(digest(harness.CLIENT, 'sha1') == build_proof['client_sha1'], 'official JAR differs from offline probe')
    version = json.loads(harness.CLIENT.with_suffix('.json').read_text(encoding='utf-8'))
    output.mkdir()
    for relative, value in build_proof['artifact_sha256'].items():
        staged = output / 'fixture' / relative
        staged.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(OUTPUT / relative, staged)
        require(digest(staged) == value, f'fixture artifact changed since offline probe: {relative}')
    host = args.host.resolve()
    if 'ours' in args.targets:
        native = output / 'native'
        native.mkdir()
        for source in (host, host.with_name('mcchajian_bridge.dll')):
            original = digest(source)
            copied = Path(shutil.copy2(source, native))
            require(digest(copied) == original, f'native artifact mutated while staging: {source.name}')
        host = native / host.name
        build_proof['bridge_sha256'] = digest(host.with_name('mcchajian_bridge.dll'))
    results = {}
    for target in args.targets:
        try:
            run_target(target, output / target, version['assetIndex']['id'], build_proof, host)
            results[target] = {'result': 'PASS'}
        except Exception as exc:
            results[target] = {'result': 'FAIL', 'error': str(exc)}
        print(f'{target} {results[target]}', flush=True)
    harness.dump(output / 'results.json', results)
    return int(any(result['result'] != 'PASS' for result in results.values()))


if __name__ == '__main__':
    sys.exit(main())
