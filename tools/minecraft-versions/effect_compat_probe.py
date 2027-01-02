#!/usr/bin/env python3
"""Exercise old effect indicators on a writable 774 loopback server.

A native operator applies and then clears each effect on a second, non-op
client. An acknowledged clear proves server state even if this release has
no matching effect. The client's last command checks it stayed connected.
"""
import gzip
import json
import math
from pathlib import Path
import socket
import struct
import sys
import time

from release_chunks import read_chunk, require
from release_wire import (RecordedWire, ReplayWire, configure, list_command, login, read_join,
                          read_position, settings, system_text, teleport_ack)
from run_native773 import TABLES, TARGET, profile_for
from run_play393_dual import sha256_file, write_json
from verify_native773 import official
from viaproxy import LOOPBACK, check_java

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'server-bench'))
import functional_probe as fp
from paper_probe_host import arguments, command, server, stage

ADMIN = 'EffectAdmin'
RELEASES = {**TARGET, 774: '1.21.11'}
# From the original registry reports: 774 effect id, first direct protocol,
# amplifier and lifetime in seconds. Speed is the final universal marker.
EFFECTS = {
    'darkness': (32, 759, 0, 90),
    'trial_omen': (33, 766, 0, 90),
    'raid_omen': (34, 766, 1, 90),
    'wind_charged': (35, 766, 1, 90),
    'weaving': (36, 766, 0, 90),
    'oozing': (37, 766, 0, 90),
    'infested': (38, 766, 1, 90),
    'breath_of_the_nautilus': (39, 774, 2, 90),
    'haste': (2, 755, 255, 4000),
    'night_vision': (15, 755, 127, -1),
    'speed': (0, 755, 0, 90),
}


def check_update(data, p, name):
    _, _, level, seconds = EFFECTS[name]
    actual = data.read(1)[0] if p < 766 else data.varint()
    require(actual == level, f'{p} {name} changed amplifier {actual} != {level}')
    duration = data.varint()
    if seconds < 0:
        expected = 32767 if p < 759 else 2147483647 if p < 762 else 0xffffffff
        require(duration == expected, f'{p} wrong indefinite duration {duration}')
    elif seconds * 20 > 32767 and p < 759:
        require(duration == 32767, f'{p} old duration cap {duration}')
    else:
        require(seconds * 20 - 100 <= duration <= seconds * 20, f'{p} {name} duration {duration}')
    flags = data.read(1)[0]
    require(flags == (6 if p <= 765 else 14), f'{p} {name} wrong display flags {flags}')
    if 759 <= p <= 765:
        require(data.read(1)[0] == 0, f'{p} unexpected factor data')
    data.finish()
    return dict(level=actual, duration=duration, flags=flags)


def session(profile, port, wire, stamp, admin=None):
    p, cb, sb = profile.protocol, profile.cb, profile.sb
    name = f'Effect{p}'
    login(wire, port, profile, name)
    if p >= 764:
        configure(wire, profile)
    else:
        wire.send(sb['CLIENT_INFORMATION'], settings(p))
    entity = pose = None
    loaded = replied = False
    chunks, seen, removed = set(), {}, []
    keys = {key + int(p <= 763): label for label, (key, first, _, _) in EFFECTS.items() if p >= first}
    omitted = sorted(set(EFFECTS) - set(keys.values()))

    def step():
        nonlocal entity, pose, loaded, replied
        pid, data = wire.receive()
        if pid == cb['DISCONNECT']:
            raise ValueError(f'{p} disconnected')
        if pid == cb['LOGIN']:
            entity = read_join(data, p)['entity_id']
        elif pid == cb['PLAYER_POSITION']:
            pose, token = read_position(data, p, pose)
            wire.send(sb['ACCEPT_TELEPORTATION'], teleport_ack(p, token, pose))
        elif pid == cb['LEVEL_CHUNK' if p <= 756 else 'LEVEL_CHUNK_WITH_LIGHT']:
            chunk = read_chunk(data, p)
            if chunk['full']:
                chunks.add((chunk['x'], chunk['z']))
            if p < 764 and pose and len(chunks) >= 9:
                loaded = (math.floor(pose[0]) >> 4, math.floor(pose[2]) >> 4) in chunks
        elif pid == cb.get('CHUNK_BATCH_FINISHED'):
            require(data.varint() >= 0, 'bad chunk count')
            data.finish()
            wire.send(sb['CHUNK_BATCH_RECEIVED'], struct.pack('>f', 20.))
            if not loaded and 'PLAYER_LOADED' in sb:
                wire.send(sb['PLAYER_LOADED'])
            loaded = True
        elif pid in (cb['KEEP_ALIVE'], cb['PING']):
            heartbeat = pid == cb['KEEP_ALIVE']
            wire.send(sb['KEEP_ALIVE' if heartbeat else 'PONG'], bytes(data.read(8 if heartbeat else 4)))
            data.finish()
        elif pid in (cb['UPDATE_MOB_EFFECT'], cb['REMOVE_MOB_EFFECT']):
            require(data.varint() == entity, f'{p} unintended effect recipient')
            key = data.read(1)[0] if p <= 757 else data.varint()
            require(key in keys, f'{p} unknown or substituted effect {key}')
            label = keys[key]
            if pid == cb['UPDATE_MOB_EFFECT']:
                require(label not in seen and not removed, f'{p} duplicate or late {label}')
                seen[label] = check_update(data, p, label)
            else:
                data.finish()
                require(label in seen and label not in removed, f'{p} unsolicited removal {label}')
                removed.append(label)
        elif pid == cb.get('SYSTEM_CHAT', cb.get('CHAT')):
            text = system_text(data, p)
            if name in text and ADMIN in text and 'players online' in text:
                replied = True

    def wait(condition, action):
        wire.deadline = time.monotonic() + 15
        for _ in range(8192):
            if condition():
                return
            step()
        raise TimeoutError((p, action, seen, removed))

    wait(lambda: entity and pose and loaded, 'initial sync')
    if admin:
        for label, (_, _, level, seconds) in EFFECTS.items():
            duration = 'infinite' if seconds < 0 else seconds
            command(admin, f'/effect give {name} {label} {duration} {level} false', 'Applied effect')
    wait(lambda: len(seen) == len(keys), 'updates')
    if admin:
        for label in EFFECTS:
            command(admin, f'/effect clear {name} {label}', 'Removed effect')
    wait(lambda: len(removed) == len(keys), 'removals')
    wire.send(*list_command(profile, stamp))
    wait(lambda: replied, 'after clear')
    require(set(removed) == set(seen) == set(keys.values()), 'incomplete indicators')
    return dict(protocol=p, release=profile.release, port=port, timestamp=stamp, indicators=seen,
                removed=removed, omitted=omitted, connected=replied)


def main():
    parser = arguments(__doc__)
    parser.add_argument('--tables', type=Path, required=True)
    parser.add_argument('--protocols', type=int, nargs='+', choices=sorted(RELEASES), default=sorted(RELEASES))
    parser.add_argument('--replay', type=Path)
    parser.add_argument('--stock-out', type=Path)
    parser.add_argument('--java', type=Path)
    parser.add_argument('--java25', type=Path)
    parser.add_argument('--references', type=Path)
    args = parser.parse_args()
    if args.stock_out and not (args.java and args.java25 and args.references):
        parser.error('--stock-out requires --java, --java25 and --references')
    out = args.replay or stage(args, 'effects', ADMIN)
    if args.replay:
        report = json.loads((out / 'report.json').read_text('utf8'))
        args.protocols = [row['protocol'] for row in report['sessions']]
        require(report['pass'] and report['applied_and_cleared'] == list(EFFECTS)
                and args.protocols and all(p in RELEASES for p in args.protocols),
                'invalid replay')
    require(len(set(args.protocols)) == len(args.protocols), 'duplicate profile')
    tables = {p: args.tables / f'native{p}-tables' for p in args.protocols if p != 774}
    for p, path in tables.items():
        require(sha256_file(path / TABLES[p][0]) == TABLES[p][1], f'unverified table {p}')
    native = next(iter(tables.values()), args.tables / 'native773-tables')
    profiles = [profile_for(tables.get(p, native), RELEASES[p]) for p in args.protocols]
    if not args.replay:
        report = dict(sessions=[], applied_and_cleared=list(EFFECTS))
        (out / 'plugins').mkdir(exist_ok=True)
        with server(out, args, 'effects', ADMIN, compatibility=tables, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
            fp.wait_initial_sync(admin)
            for profile in profiles:
                p = profile.protocol
                trace = out / f'Effect{p}.bin.gz'
                with gzip.open(trace, 'xb') as stream, socket.create_connection((LOOPBACK, admin.port), timeout=10) as sock:
                    wire = RecordedWire(sock, time.monotonic() + 36, stream)
                    row = session(profile, admin.port, wire, time.time_ns() // 1000000, admin)
                row['sha256'] = sha256_file(trace)
                report['sessions'].append(row)
                print('PASS', p, 'applied/cleared', len(EFFECTS), 'absent indicators', row['omitted'], flush=True)
        report['pass'] = True
        write_json(out / 'report.json', report)
    for profile, row in zip(profiles, report['sessions'], strict=True):
        trace = out / f'Effect{profile.protocol}.bin.gz'
        require(sha256_file(trace) == row['sha256'], 'changed capture')
        with gzip.open(trace, 'rb') as stream:
            result = session(profile, row['port'], ReplayWire(stream), row['timestamp'])
            require(result | {'sha256': row['sha256']} == row and not stream.read(1), 'effect replay mismatched')
    print('PASS replay', len(profiles), 'profiles', flush=True)
    if args.stock_out:
        target = args.stock_out.resolve()
        for root in (args.tables, args.references, out):
            require(not target.is_relative_to(root.resolve(strict=True)), 'output inside input')
        target.mkdir(parents=True)
        java = [check_java(path)[0] for path in (args.java, args.java25)]
        rows = {}
        for profile in profiles:
            trace = out / f'Effect{profile.protocol}.bin.gz'
            rows[profile.release] = official(java[profile.protocol >= 775], args.references, profile.release,
                                             [trace], target, expected=(1, 0, 0))
            print('PASS stock', profile.release, rows[profile.release]['frames'], flush=True)
        write_json(target / 'report.json', rows)


if __name__ == '__main__':
    main()
