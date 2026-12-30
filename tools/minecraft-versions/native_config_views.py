"""Exercise native 774 configuration-only Client Information and subsequent deltas."""
import gzip
import math
import re
import socket
import struct
import time

from release_chunks import read_chunk, require
from release_wire import (RecordedWire, ReplayWire, configure, is_list_response, list_command,
                          login, read_join, read_position, settings, system_text, teleport_ack)
from run_play393_dual import sha256_file
from viaproxy import LOOPBACK


def footprint(center, radius):
    """774 ChunkTrackingView includes a send margin of two, strict radius."""
    x, z = center
    return {(x + dx, z + dz)
            for dx in range(-radius - 1, radius + 2)
            for dz in range(-radius - 1, radius + 2)
            if max(abs(dx) - 2, 0) ** 2 + max(abs(dz) - 2, 0) ** 2 < radius ** 2}


def receive_view(wire, profile, radius, *, center=None, previous=None):
    """Require an exact first window or exact diff, including batch size."""
    cb, sb = profile.cb, profile.sb
    first = previous is None
    join = position = announced = None
    batch = False
    added, removed = set(), set()
    for _ in range(2048):
        kind, data = wire.receive()
        if kind == cb['DISCONNECT']:
            raise ValueError('native disconnect while reading view')
        if kind == cb['LOGIN']:
            require(first and join is None, 'unexpected Join Game')
            join = read_join(data, profile.protocol)
            require(join['view_distance'] == radius,
                    f"Join Game radius {join['view_distance']}, expected {radius}")
        elif kind == cb['PLAYER_POSITION']:
            position, tid = read_position(data, profile.protocol, position)
            wire.send(sb['ACCEPT_TELEPORTATION'], teleport_ack(profile.protocol, tid, position))
            center = math.floor(position[0] / 16), math.floor(position[2] / 16)
        elif kind == cb['SET_CHUNK_CACHE_RADIUS']:
            announced = data.varint()
            data.finish()
            require(announced == radius, f'cache radius {announced}, expected {radius}')
        elif kind == cb['CHUNK_BATCH_START']:
            data.finish()
            require(not batch and announced == radius, 'unexpected batch start')
            batch = True
        elif kind == cb['LEVEL_CHUNK_WITH_LIGHT']:
            require(batch, 'unbatched chunk')
            chunk = read_chunk(data, profile.protocol)
            point = chunk['x'], chunk['z']
            require(chunk['full'] and point not in added, 'duplicate or partial chunk')
            added.add(point)
        elif kind == cb['FORGET_LEVEL_CHUNK']:
            z, x = data.unpack('>ii')
            data.finish()
            require(not first and (x, z) not in removed, 'unexpected or duplicate unload')
            removed.add((x, z))
        elif kind == cb['CHUNK_BATCH_FINISHED']:
            require(batch and data.varint() == len(added), 'view batch size mismatch')
            data.finish()
            wire.send(sb['CHUNK_BATCH_RECEIVED'], struct.pack('>f', 20.0))
            batch = False
            if first:
                require(join and position, 'missing Join Game or spawn position')
                wire.send(sb['PLAYER_LOADED'])
            break
        elif kind == cb['KEEP_ALIVE']:
            wire.send(sb['KEEP_ALIVE'], bytes(data.read(8)))
            data.finish()
        if not first and announced == radius and not batch:
            expected_removals = previous - footprint(center, radius)
            if expected_removals and removed == expected_removals:
                break
    else:
        raise ValueError('view packet budget exhausted')
    current = footprint(center, radius)
    old = previous or set()
    require(added == current - old and removed == old - current,
            f'wrong radius-{radius} delta: +{len(added)} -{len(removed)}')
    return center, current, {'radius': radius, 'added': len(added), 'removed': len(removed)}


def run_view(wire, port, profile, name, case):
    login(wire, port, profile, name)
    early, late, expected, updates = case
    configure(wire, profile, initial_info=(settings(774, early, 'de_de') if early else b''),
              late_info=(settings(774, late, 'fr_fr') if late else None))
    center, current, initial = receive_view(wire, profile, expected)
    changes = []
    for view in updates:
        wire.send(profile.sb['CLIENT_INFORMATION'], settings(774, view, 'en_gb'))
        center, current, diff = receive_view(wire, profile, view, center=center, previous=current)
        changes.append(diff)
    # An echoed response after the full sequence ensures the server has consumed
    # final acknowledgements before the client closes its socket.
    wire.send(*list_command(profile, 0))
    for _ in range(256):
        kind, data = wire.receive()
        if kind == profile.cb['KEEP_ALIVE']:
            wire.send(profile.sb['KEEP_ALIVE'], bytes(data.read(8)))
        elif kind == profile.cb['SYSTEM_CHAT']:
            text = system_text(data, 774)
            if is_list_response(text, name):
                return {'initial': initial, 'updates': changes}
        elif kind in (profile.cb['FORGET_LEVEL_CHUNK'], profile.cb['LEVEL_CHUNK_WITH_LIGHT']):
            raise ValueError('spurious trailing chunk change')
    raise ValueError('no /list response after view test')


# (initial config, config after known packs, effective first radius, PLAY changes)
CASES = {
    'early_and_deltas': (2, None, 2, [4, 2]),
    'after_known_packs': (None, 3, 3, []),
    'last_setting_wins': (2, 4, 4, []),
    'server_cap': (16, None, 4, []),
    'client_floor': (1, None, 2, []),
    'no_settings_after_reconnect': (None, None, 4, []),
}


def view_evidence(log, name, case, row, trace_file):
    ids = re.findall(r'\[net\] play conn=(\d+) player registry: entity_id=\d+ name="' +
                     re.escape(name) + r'" onJoin=registered', log)
    require(len(ids) == 1, f'expected one native session for {name}')
    conn = ids[0]
    early, late, _, updates = case
    actual = re.findall(r'\[net\] config conn=' + conn +
                        r' Client Information\(0x0\) locale="([^"]+)" view_distance=(\d+)', log)
    expected = [(locale, str(value)) for locale, value in [('de_de', early), ('fr_fr', late)]
                if value is not None]
    require(actual == expected, f'configuration settings differ for {name}')
    locale, view = (expected or [('en_us', '0')])[-1]
    if updates:
        locale, view = 'en_gb', str(updates[-1])
    summary = next((line for line in log.splitlines()
                    if line.startswith(f'[net] conn={conn} play stats:')), '')
    flag = 'yes' if expected or updates else 'no'
    require(f'client_info={flag} locale="{locale}" view_distance={view} player_loaded=yes'
            in summary, f'unexpected effective client information for {name}')
    sent = sum(change['added'] for change in row['updates'])
    forgotten = sum(change['removed'] for change in row['updates'])
    require(f'chunk sends={sent} forgets={forgotten} view_updates={len(updates)} '
            in summary, f'backend chunk delta differs for {name}')
    return {'username': name, 'connection': int(conn), 'trace_sha256': sha256_file(trace_file),
            'final_locale': locale, 'last_client_distance': int(view), **row}


def probe_views(port, profile, nonce, traces, wait_unregistered):
    require(profile.protocol == 774, 'expected direct 774 profile')
    evidence = {}
    for i, (key, case) in enumerate(CASES.items()):
        name = f'View{i}{nonce}'
        trace_file = traces / f'view-{key}.bin.gz'
        with gzip.open(trace_file, 'xb', compresslevel=1) as trace, \
                socket.create_connection((LOOPBACK, port), timeout=8) as sock:
            row = run_view(RecordedWire(sock, time.monotonic() + 20, trace),
                           port, profile, name, case)
        evidence[key] = view_evidence(wait_unregistered(name), name, case, row, trace_file)
    return evidence


def replay_views(port, profile, rows, traces, log):
    require(profile.protocol == 774 and rows.keys() == CASES.keys(), 'incomplete native cases')
    evidence = {}
    for key, case in CASES.items():
        name = rows[key]['username']
        trace_file = traces / f'view-{key}.bin.gz'
        with gzip.open(trace_file, 'rb') as trace:
            row = run_view(ReplayWire(trace), port, profile, name, case)
            require(not trace.read(1), f'trailing native transcript data for {key}')
        evidence[key] = view_evidence(log, name, case, row, trace_file)
        require(rows[key] == evidence[key], f'changed native evidence for {key}')
    return evidence
