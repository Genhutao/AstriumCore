#!/usr/bin/env python3
"""Ensure an incompatible direct LOGIN cannot change the player's existing .dat."""
import argparse
import gzip
import json
from pathlib import Path
import secrets
import shutil
import socket
import struct
import time

from release_chunks import require
from release_gameplay import TARGETS, read_menu, saved_hotbar
from release_wire import RecordedWire, ReplayWire, list_command, login_start, offline_id, probe, replay
from run_native773 import TABLES, profile_for
from run_native_mixed import connection, creative
from run_play393_dual import bounded_int, sha256_file, stop_process, tree_snapshot, write_json
from run_release_play import ROOT, check_status, free_ports, query, stage, start_backend, stop_host, wait_log
from viaproxy import LOOPBACK, encode_string, encode_varint

SPEAR = b'minecraft:wooden_spear'
SPEAR_ID = 1296


class Owner:
    """Use a 774 creative slot edit, then inspect the same account on re-entry."""
    target = TARGETS[0]

    def __init__(self, profile, first):
        self.profile, self.first = profile, first
        self.awaiting_list = False

    def observe(self, kind, data, row):
        if kind == self.profile.cb['CONTAINER_SET_CONTENT'] and 'before' not in row:
            _, slots = read_menu(data, 774, 0, 46)
            require(slots[36] == ((1, 64) if self.first else (SPEAR_ID, 1)), 'wrong initial inventory')
            row['before'] = list(slots[36])

    def step(self, wire, chunk, row, stamp):
        if self.awaiting_list or 'before' not in row:
            return
        if self.first:
            wire.send(self.profile.sb['SET_CREATIVE_MODE_SLOT'], creative(SPEAR_ID, 1))
        wire.send(*list_command(self.profile, stamp))
        self.awaiting_list = True


def denied(wire, port, name, broken):
    wire.send(0, encode_varint(773) + encode_string(LOOPBACK) + struct.pack('>HB', port, 2))
    wire.send(0, login_start(773, name))
    kind, payload = wire.receive()
    require(kind == 0 and wire.threshold is None, 'LOGIN should fail before compression or PLAY')
    reason = payload.string()
    payload.finish()
    require(('Cannot read saved player data' if broken else 'saved inventory') in reason,
            f'wrong denial: {reason!r}')
    return reason


def trials(nonce):
    return [('Spear', 'Owner' + nonce), ('Unknown', 'Unknown' + nonce), ('Broken', 'Broken' + nonce)]


def path_of(server, name):
    return server / 'world/playerdata' / (str(offline_id(name)) + '.dat')


def replay_guard(out, report, profile):
    require(report['source_unchanged'] and report['shutdown']['exit_code'] == 0 and
            report['log'] == sha256_file(out / 'host.log') and report['table'] == TABLES[773][1],
            'incomplete report or changed log')
    log = (out / 'host.log').read_text('utf-8', errors='replace')
    trials_now = trials(report['nonce'])
    require(set(report['rejections']) == {label for label, _ in trials_now}, 'missing rejection case')
    for role, first in [('Initial', True), ('Recheck', False)]:
        row = report[role]
        path = out / (role + '.bin.gz')
        require(row['username'] == trials_now[0][1] and row['uuid'] == str(offline_id(row['username'])) and
                sha256_file(path) == row['trace_sha256'], 'identity or trace mismatch')
        result = replay(path, profile, row, game=Owner(profile, first))
        require(all(row.get(k) == v for k, v in json.loads(json.dumps(result)).items()), 'different live reply')
        dat = out / (role + '.dat')
        require(saved_hotbar(dat, expected_item=SPEAR) == 1 and sha256_file(dat) == row['saved'],
                'missing native spear')
        conn = connection(log, row)
        require(f'[net] playerdata conn={conn} save uuid={row["uuid"]}' in log,
                'missing ordinary account save')
    for role, name in trials_now:
        item = report['rejections'][role]
        before, after = [out / f'{role}-{s}.dat' for s in ('before', 'after')]
        require(before.read_bytes() == after.read_bytes() and sha256_file(before) == item['saved'],
                'rejected LOGIN changed the saved file')
        if role == 'Spear':
            require(item['saved'] == report['Initial']['saved'], 'wrong account used for rejection')
        path = out / (role + '.bin.gz')
        require(sha256_file(path) == item['trace_sha256'], 'denial trace changed')
        with gzip.open(path, 'rb') as f:
            reason = denied(ReplayWire(f), report['port'], name, role == 'Broken')
            require(item['reason'] == reason and not f.read(1), 'wrong LOGIN rejection')
        require(f'login rejected: protocol=773 name="{name}" saved inventory incompatible={int(role != "Broken")}' in log,
                'no specific host denial logged')
        if role != 'Spear':
            require(f'name="{name}" onJoin=registered' not in log, 'unsafe player reached PLAY')


def run(args):
    profile = profile_for(args.tables, '1.21.11')
    out = args.out.resolve()
    if args.replay:
        report = json.loads((out / 'report.json').read_text('utf8'))
        require(report['pass'], 'failed original run')
        replay_guard(out, report, profile)
        print('PASS offline inventory guard')
        return 0
    require(all((args.host, args.world, args.classes, args.demo)), 'missing host, world, classes or demo')
    for src in (args.tables, args.host.parent, args.world, args.classes, args.demo):
        require(not out.is_relative_to(src.resolve(strict=True)), 'output inside inputs')
    before = tree_snapshot(args.world)
    out.mkdir(parents=True)
    nonce, port = secrets.token_hex(3), free_ports()[0]
    op, motd = 'Ctrl' + nonce, 'SavedGuard' + nonce
    server = stage(args, out, op, port, motd)
    require(tree_snapshot(server / 'world')['sha256_manifest'] == before['sha256_manifest'], 'wrong world copy')
    cases = trials(nonce)
    owner = cases[0][1]
    require(not any(path_of(server, name).exists() for _, name in cases), 'unexpected pre-existing test UUID')
    log = out / 'host.log'
    report = {'schema': 'astrium.direct-inventory-guard.v1', 'nonce': nonce, 'port': port,
              'source': before, 'table': TABLES[773][1], 'host': sha256_file(args.host),
              'bridge': sha256_file(args.host.with_name('mcchajian_bridge.dll')), 'rejections': {}, 'pass': False}
    host = None
    try:
        host = start_backend(args, server, port, log, 6, compatibility={773: args.tables})
        wait_log(log, '[host] holding for ', host, args.startup_timeout)

        def native(role, first):
            check_status(port, 774, motd)
            path = out / (role + '.bin.gz')
            row = probe(port, profile, owner, args.timeout, path, game=Owner(profile, first))
            require(row['wire_pass'], f'{role}: {row.get("error")}')
            conn = connection(log.read_text('utf8', errors='replace'), row)
            wait_log(log, f'[net] close conn={conn}\n', host, 12)
            dat = out / (role + '.dat')
            shutil.copy2(path_of(server, owner), dat)
            require(saved_hotbar(dat, expected_item=SPEAR) == 1, 'missing saved spear')
            report[role] = dict(row, saved=sha256_file(dat), trace_sha256=sha256_file(path))

        native('Initial', True)
        with gzip.open(out / 'Initial.dat', 'rb') as f:
            fixture = f.read(2 * 1024 * 1024 + 1)
        require(fixture.count(SPEAR) == 1 and len(fixture) <= 2 * 1024 * 1024, 'bad fixture')
        # Only write new fixture UUIDs inside this disposable world.
        for role, name in cases:
            saved = path_of(server, name)
            if role == 'Unknown':
                with gzip.open(saved, 'xb') as f:
                    f.write(fixture.replace(SPEAR, b'samplemod:wooden_spear'))
            elif role == 'Broken':
                with saved.open('xb') as f:
                    f.write(b'\x1f\x8b\x08\x00')
            before_file = out / (role + '-before.dat')
            shutil.copy2(saved, before_file)
            path = out / (role + '.bin.gz')
            check_status(port, 773, motd)
            with socket.create_connection((LOOPBACK, port), timeout=6) as sock, gzip.open(path, 'xb') as capture:
                reason = denied(RecordedWire(sock, time.monotonic() + 10, capture), port, name, role == 'Broken')
                require(sock.recv(1) == b'', 'server kept rejected connection open')
            deadline = time.monotonic() + 8
            while True:
                status = query(port, 774, 4)
                require(status['status_and_ping'], 'status after denial failed')
                if status['status']['players']['online'] == 0:
                    break
                require(time.monotonic() < deadline, 'failed to release reserved login name')
                time.sleep(.05)
            after = out / (role + '-after.dat')
            shutil.copy2(saved, after)
            require(before_file.read_bytes() == after.read_bytes(), 'unsafe write during rejection')
            report['rejections'][role] = {'reason': reason, 'saved': sha256_file(after),
                                          'trace_sha256': sha256_file(path)}
            print('PASS byte-identical denied save', role, flush=True)
        native('Recheck', False)
        stop_host(host, port, motd, op, profile)
        report['shutdown'] = stop_process(host, 'Astrium')
        host = None
        report['source_unchanged'] = tree_snapshot(args.world) == before
        report['log'] = sha256_file(log)
        replay_guard(out, report, profile)
        report['pass'] = True
        print('PASS 774 spear retained across refused 773 LOGIN and 774 re-entry')
        return 0
    finally:
        if host:
            report['cleanup'] = stop_process(host, 'Astrium')
        report['source_unchanged'] = tree_snapshot(args.world) == before
        report['pass'] &= report['source_unchanged']
        write_json(out / 'report.json', report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for field in ('host', 'classes', 'demo', 'world'):
        parser.add_argument('--' + field, type=Path)
    parser.add_argument('--tables', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--deps-cp', type=Path, default=ROOT / 'tools/codegen/deps-cp.txt')
    parser.add_argument('--timeout', type=bounded_int(10, 180), default=30)
    parser.add_argument('--startup-timeout', type=bounded_int(30, 300), default=120)
    parser.add_argument('--replay', action='store_true')
    raise SystemExit(run(parser.parse_args()))
