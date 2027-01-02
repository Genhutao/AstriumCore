#!/usr/bin/env python3
"""Audit saved survival legs and summarize actual wire, host CPU and native tick evidence.

No server is started. Pass --tables and either an existing --readbacks directory
or --java plus --references to run the matching stock decoder for any missing
captures. The status of the original invocation is preserved (0, 3 or 4).
"""

from __future__ import annotations

import argparse
from collections import Counter
import csv
import hashlib
import json
import math
from pathlib import Path
import struct
from types import SimpleNamespace

from functional_probe import pack_block_pos, read_vi
from mob_probe import parse_remove
from survival_route_compat import Adapter, Payload, check_trace, replay
from survival_route_entities import BLAZE, DRAGON, ENDERMAN, EntityPackets
from survival_route_matrix import checked_stock, read_json
from survival_route_metrics import PHASES, TICKS
from survival_route_probe import check, item
from survival_stronghold import runtime_key, verify_attempt


def summarize_cpu(runs):
    """Use the pooled distribution of all ticks, never the average of stage p95s."""
    wall = user = kernel = 0.
    work = []
    samples = 0
    slow = Counter()
    worst = None
    for run, stage in runs:
        if 'performance' not in stage:
            continue
        cpu = stage['performance']['cpu']
        samples += 1
        wall += cpu['wall_s']
        user += cpu['user_s']
        kernel += cpu['kernel_s']
        with (run / TICKS).open(encoding='ascii', newline='') as stream:
            for row in csv.DictReader(stream):
                nanos = int(row['work_ns'])
                work.append(nanos)
                if nanos > 50_000_000:
                    slow[max(PHASES, key=lambda k: int(row[k + '_ns']))] += 1
                if worst is None or nanos > worst['work_ns']:
                    worst = dict(directory=run.name, tick=int(row['tick']), work_ns=nanos,
                                 phases_ns={phase: int(row[phase + '_ns']) for phase in PHASES})
    if not work:
        return None
    work.sort()
    return dict(sampled_stages=samples, wall_s=wall, user_s=user, kernel_s=kernel,
                average_cores=(user + kernel)/wall, ticks=len(work),
                p95_ms=work[math.ceil(len(work)*.95)-1]/1e6,
                p99_ms=work[math.ceil(len(work)*.99)-1]/1e6,
                over_50ms=sum(slow.values()), slowest_phase_of_slow_ticks=dict(slow), worst=worst)


class PickEvidence:
    """Match the deliberate STOP and immediate switch to the two hotbar stacks."""

    def __init__(self, adapter, record):
        self.adapter, self.record = adapter, record
        self.names = {pid: name for name, pid in adapter.profile.sb.items()}
        self.pos = struct.pack('>q', pack_block_pos(*record['block']))
        self.before, self.after = record['original'], record['selected']
        check((record['before'], record['after']) == (118, 119)
              and 0 <= self.before < 9 and 0 <= self.after < 9 and self.before != self.after,
              'invalid rapid pick switch')
        self.hot = None
        self.stacks = [None] * 9
        self.phase = 'before'
        self.held_updates = []

    def sent(self, pid, raw):
        name = self.names.get(pid)
        if self.phase == 'restored' or name in ('KEEP_ALIVE', 'CHUNK_BATCH_RECEIVED'):
            return
        if self.phase == 'paid':
            check(name == 'SET_CARRIED_ITEM' and raw == struct.pack('>h', self.before),
                  'pick was not reselected after payment')
            self.phase = 'restored'
            return
        if self.phase == 'stop':
            check(name == 'SET_CARRIED_ITEM' and raw == struct.pack('>h', self.after),
                  'STOP not immediately followed by hotbar change')
            self.phase = 'switched'
        if name == 'SET_CARRIED_ITEM':
            check(self.phase != 'switched' or self.hot == self.before, 'reselected before wear')
            self.hot, = struct.unpack('>h', raw)
        elif name == 'PLAYER_ACTION' and raw[:9] == b'\2' + self.pos:
            check(self.phase == 'before' and self.hot == self.before, 'wrong pick at STOP')
            check(self.stacks[self.hot] == (1, item('STONE_PICKAXE'), {3: 118}),
                  'missing pick with damage 118')
            self.other = self.stacks[self.after]
            check(self.other and self.other[1] in (item('STONE_SWORD'), item('SHIELD')),
                  'second slot does not hold the sword or shield')
            self.phase = 'stop'

    def received(self, name, raw):
        if self.phase == 'restored':
            return
        if self.phase in ('switched', 'paid') and name in ('SET_HELD_SLOT', 'SET_CARRIED_ITEM'):
            self.held_updates.append(raw[0])
        if self.phase == 'paid':
            return
        if self.phase == 'stop':
            check(name not in ('CONTAINER_SET_CONTENT', 'CONTAINER_SET_SLOT', 'SET_PLAYER_INVENTORY')
                  and not (name in ('BLOCK_UPDATE', 'BLOCK_BREAK_ACK') and raw[:8] == self.pos),
                  'already received block or inventory result before switching')
        if name not in ('CONTAINER_SET_CONTENT', 'CONTAINER_SET_SLOT', 'SET_PLAYER_INVENTORY'):
            return
        # Use the normal stack decoder, including 1.17's named Damage tag.
        from grindstone_probe import content
        data = Payload(raw)
        def stack():
            return content(b'\0\0\1' + self.adapter.stack(data) + b'\0')[2][0]
        if name == 'SET_PLAYER_INVENTORY':
            index = data.varint()
            if 0 <= index < 9:
                self.stacks[index] = stack()
        else:
            window = data.unpack('>b')[0] if self.adapter.protocol < 768 else data.varint()
            if self.adapter.protocol != 755:
                data.varint()
            if name == 'CONTAINER_SET_CONTENT':
                count = data.unpack('>H')[0] if self.adapter.protocol == 755 else data.varint()
                check((not window and count == 46) or (window and count in (39, 46, 63)),
                      'unexpected stock inventory layout')
                start = count - 9 if window else 36
                self.stacks = [stack() for _ in range(start + 9)][start:]
            else:
                index, = data.unpack('>h')
                if window == 0 and 36 <= index < 45:
                    self.stacks[index - 36] = stack()
                elif window == -2 and 0 <= index < 9:
                    self.stacks[index] = stack()
        if self.phase == 'switched' and self.stacks[self.before] == (1, item('STONE_PICKAXE'), {3: 119}):
            check(self.stacks[self.after] == self.other, 'wear transferred to another item')
            self.phase = 'paid'

    def finish(self):
        check(self.phase == 'restored', 'missing rapid pick switch or paid pick wear', self.phase)
        if 'server_held_updates' in self.record:
            check(self.held_updates == self.record['server_held_updates']
                  and all(value == self.after for value in self.held_updates), 'stale held slot', self.held_updates)
        return dict(self.record, observed_held_updates=self.held_updates)


class CombatEvidence:
    """Read the actual attack packets and associate outcomes within one spawn lifetime."""

    def __init__(self, adapter, pick=None):
        self.pick = PickEvidence(adapter, pick) if pick is not None else None
        self.codec = EntityPackets(adapter)
        self.names = adapter.clientbound
        self.actions = {n: k for k, n in adapter.profile.sb.items() if k in ('ATTACK', 'INTERACT')}
        self.pending = {}
        self.dead = {}
        self.attempts = Counter()
        self.kills = Counter()
        self.explosions = self.crystals = 0
        self.dragon = None
        self.boss = []

    def sent(self, pid, raw):
        if self.pick:
            self.pick.sent(pid, raw)
        action = self.actions.get(pid)
        if not action:
            return
        data = Payload(raw)
        uid = data.varint()
        if action == 'INTERACT':
            check(data.varint() == 1 and data.read(1) == b'\0', 'unexpected interaction mode')
        data.finish()
        root = uid if 764 <= self.codec.protocol < 769 else uid - 1
        if self.codec.types.get(root) == DRAGON:
            self.attempts['dragon_head'] += 1
            return
        kind = self.codec.types.get(uid)
        # A moving entity may leave the view before an in-flight attack.
        # Such a packet cannot establish a confirmed kill.
        label = {BLAZE: 'blaze', ENDERMAN: 'enderman', 45: 'crystal', 52: 'fireball'}.get(kind, 'other')
        self.attempts[label] += 1
        if label in ('blaze', 'enderman', 'crystal'):
            self.pending[uid] = label

    def received(self, pid, raw):
        name = self.names.get(pid)
        if self.pick:
            self.pick.received(name, raw)
        packet = self.codec.translate(name, raw)
        if name == 'ENTITY_EVENT':
            uid, status = struct.unpack('>iB', raw)
            if status in (2, 3) and uid in self.pending:
                target = self.pending.pop(uid)
                if status == 3 and target != 'crystal':
                    self.dead[uid] = target
        elif name == 'RESPAWN':
            self.pending.clear()
            self.dead.clear()
        elif name == 'EXPLODE':
            self.explosions += 1
        elif packet:
            if packet[0] == 1:
                uid = read_vi(packet, 1)[0]
                self.pending.pop(uid, None)
                self.dead.pop(uid, None)
                if self.codec.types[uid] == DRAGON:
                    self.dragon = uid
            elif packet[0] == 0x4b:
                for uid in parse_remove(packet[1:]):
                    if self.pending.pop(uid, None) == 'crystal':
                        self.crystals += 1
                    label = self.dead.pop(uid, None)
                    if label:
                        self.kills[label] += 1
            elif packet[0] == 9 or packet[0] == 0x61 and read_vi(packet, 1)[0] == self.dragon:
                self.boss.append((packet[0], packet[1:], 0))

    def finish(self, data, previous):
        check(self.codec.pending is None, 'capture ends before the matching velocity packet')
        for label in ('blaze', 'enderman'):
            delta = data[label + '_kills'] - previous.get(label + '_kills', 0)
            check(delta == self.kills[label], 'kill counter lacks matching attack, death and removal',
                  label, delta, self.kills[label])
        row = dict(attacks=dict(self.attempts), kills=dict(self.kills))
        if self.pick:
            row['switched_pick'] = self.pick.finish()
        if data['stage'] == 'crystal':
            check(self.crystals == 1 and self.explosions, 'missing crystal attack, explosion or removal')
            row.update(crystals_removed=self.crystals, explosions=self.explosions)
        if data['stage'] == 'dragon':
            from dragon_battle_probe import bars, metadata
            bot = SimpleNamespace(name='TrailWalker', packets=self.boss)
            health, phases = metadata(bot, self.dragon)
            bar, progress, removed = bars(bot)
            check(bar and removed and health and (health[0], health[-1]) == (200., 0.)
                  and len(progress) in (len(health), len(health) - 1)
                  and all(math.isclose(hp / 200, value, abs_tol=1e-6) for hp, value in zip(health, progress)),
                  'boss bar and dragon health disagree', health, progress)
            damage = sum(max(0., a - b) for a, b in zip(health, health[1:]))
            battle = data['battle']
            check(self.attempts['dragon_head'] >= battle['hits'] > 0 and
                  damage == battle['damage'] == battle['healed'] + 200., 'missing dragon hits or damage')
            row.update(boss_uuid=bar, health=health, phases=phases)
        return row


def stock_rows(runs, readbacks, tables, references, java, *, siblings=False):
    check(tables and readbacks, 'wire data present, supply --tables and --readbacks')
    recorded = set()
    captures = set()
    rows = []
    for run, data in runs:
        wire = data['wire']
        release, protocol = wire['release'], wire['protocol']
        recorded.add((release, protocol))
        check(len(recorded) == 1 and wire['trace_sha256'] not in captures, 'changed release or repeated capture')
        captures.add(wire['trace_sha256'])
        base = run.parent / readbacks.name if siblings else readbacks
        out = base / run.name
        retry = 0
        while (out / f'{release}.log').is_file() and not (out / 'readback.json').exists():
            # Preserve failed stock decoder logs. Never overwrite or skip a
            # completed report, including when its integrity check fails.
            retry += 1
            out = base / f'{run.name}-retry-{retry}'
        if not (out / 'readback.json').is_file():
            check(java and references, 'missing stock decoder log', out)
            replay(run, references, java, out, tables=tables)
        values = checked_stock(out, release, wire, require_movement=False)
        adapter = Adapter(tables, protocol, release=release)
        combat = CombatEvidence(adapter, data.get('switched_pick'))
        check_trace(run, wire, profile=adapter.profile, expected_frames=values['frames'], observer=combat)
        history = sorted((run / 'history').glob('*.json'))
        previous = read_json(history[-1]) if history else {}
        rows.append(dict(directory=run.name, readback=out.name, trace=wire['trace_sha256'],
                         combat=combat.finish(data, previous), **values))
    return dict(release=release, protocol=protocol, rows=rows,
                totals={key: sum(row[key] for row in rows)
                        for key in ('sessions', 'frames', 'chunks', 'sections', 'movements')})


def read_attempt(journal):
    raw = journal.read_bytes()
    events = [json.loads(line) for line in raw.splitlines()]
    status = verify_attempt(journal)
    check(journal.read_bytes() == raw, 'attempt changed during audit')
    first = events[0]
    entries = [event for event in events if event['event'] == 'saved']
    runs = [(journal.parent / event['directory'],
             read_json(journal.parent / event['directory'] / 'results.json')) for event in entries]
    report = dict(attempt=first['id'], origin=first['origin'], source=first['source'],
                  status={0: 'complete', 3: 'failed', 4: 'open'}[status], runtime=runtime_key(first),
                  journal_sha256=hashlib.sha256(raw).hexdigest(),
                  stages=[e['stage'] for e in entries], elapsed_s=events[-1].get('seconds', 0))
    if status == 4:
        report['unfinished'] = {k: events[-1].get(k) for k in ('event', 'leg', 'stage', 'directory')}
    if status == 3:
        report['failure'] = {k: events[-1].get(k) for k in ('stage', 'reason', 'detail')}
    return events, report, status, runs


def check_link(previous, following, origin):
    """A fresh chain accepts a retry only from the latest verified save."""
    start = following[0]
    check(start['origin'] == 'resume' and start['source'] == previous['directory']
          and len(following) > 1 and following[1]['event'] == 'begin'
          and following[1]['previous'] == previous['digest'], 'resume does not use last verified save')
    for key in ('pos', 'health', 'food', 'eyes'):
        check(previous[key] == following[1][key], 'starting state changed on resume', key)
    check(runtime_key(start) == runtime_key(origin) and runtime_key(origin) is not None,
          'runtime changed on resume')
    check(all(start.get(key) == origin.get(key) for key in ('journey', 'via_crystal', 'take_egg', 'armor')),
          'journey requirements changed on resume')


def audit(journal, *, previous=(), allow_interrupted=False, readbacks=None, tables=None,
          references=None, java=None):
    check(not allow_interrupted or previous, '--allow-interrupted needs at least one --previous journal')
    runs, attempts, seen = [], [], set()
    last_save = origin = None
    if previous and readbacks:
        check(readbacks.parent == journal.parent, 'use a sibling readback folder for every journal')
    for path in (*previous, journal):
        events, summary, status, new_runs = read_attempt(path)
        first = events[0]
        check(first['id'] not in seen, 'reused invocation')
        seen.add(first['id'])
        if not origin:
            origin = first
            check(not previous or first['origin'] == 'fresh' and first['journey'],
                  'start a combined report at the fresh journey')
        else:
            prior = attempts[-1]
            interrupted = (allow_interrupted and prior['status'] == 'open'
                           and prior['unfinished']['event'] == 'begin')
            check(last_save and (prior['status'] == 'failed' or interrupted),
                  'expected a failed attempt with a checkpoint, or an explicitly permitted interrupted leg')
            check_link(last_save, events, origin)
        runs.extend(new_runs)
        attempts.append(summary)
        for entry in events:
            if entry['event'] == 'saved':
                last_save = entry
    report = dict(summary, performance=summarize_cpu(runs))
    if previous:
        # Keep failed and interrupted attempts distinct. Neither is an
        # uninterrupted fresh journey, even after a successful final resume.
        report.update(attempts=attempts, elapsed_s=sum(a['elapsed_s'] for a in attempts),
                      stages=[stage for a in attempts for stage in a['stages']])
    if runs:
        last = runs[-1][1]
        report['last_save'] = dict(digest=last_save['digest'], eyes=last['items'].get('ENDER_EYE', 0),
                                   eggs=last['items'].get('DRAGON_EGG', 0),
                                   blaze_kills=last['blaze_kills'], enderman_kills=last['enderman_kills'],
                                   xp=last.get('xp_total'), health=last['health'])
        if any('wire' in data for _, data in runs):
            check(all('wire' in data for _, data in runs), 'partial raw capture coverage')
            report['stock'] = stock_rows(runs, readbacks, tables, references, java, siblings=bool(previous))
        else:
            check(not any((readbacks, tables, references, java)), 'this attempt has no archived wire data')
    # Even with opt-in, earlier journals must be stable throughout the
    # potentially lengthy stock readback. Do not close or rewrite any log.
    for path, prior in zip(previous, attempts):
        check(hashlib.sha256(path.read_bytes()).hexdigest() == prior['journal_sha256'],
              'earlier journal changed during the combined audit', path)
    return report, status


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('journal', type=Path)
    parser.add_argument('--previous', action='append', default=[], type=Path, metavar='JOURNAL',
                        help='Earlier failed attempts in order from the fresh world. '
                             'Use the same sibling readback directory name in every run.')
    parser.add_argument('--allow-interrupted', action='store_true',
                        help='Permit a prior journal that ends mid-leg. Keep it marked open and '
                             'accept only the most recent verified save as the next source.')
    parser.add_argument('--out', required=True, type=Path, help='New report JSON file')
    for key in ('readbacks', 'tables', 'references', 'java'):
        parser.add_argument('--' + key, type=Path)
    args = parser.parse_args()
    if bool(args.java) != bool(args.references):
        parser.error('--java and --references must be specified together')
    check(not args.out.exists(), 'report already exists', args.out)
    if args.allow_interrupted and not args.previous:
        parser.error('--allow-interrupted requires --previous')
    paths = {k: p.resolve() if p else None for k, p in vars(args).items()
             if k not in ('out', 'previous', 'allow_interrupted')}
    report, status = audit(previous=[p.resolve() for p in args.previous],
                           allow_interrupted=args.allow_interrupted, **paths)
    args.out.parent.mkdir(exist_ok=True, parents=True)
    with args.out.open('x', encoding='utf8') as output:
        json.dump(report, output, indent=2)
        output.write('\n')
    print('Verified', len(report['stages']), 'saves, attempt', report['status'], 'report', args.out)
    if 'attempts' in report:
        statuses = Counter(a['status'] for a in report['attempts'][:-1])
        print('Resumed journey, earlier failed attempts:', statuses['failed'],
              'earlier open attempts:', statuses['open'])
    if 'stock' in report:
        print('Stock readback', report['stock']['release'], report['stock']['totals'])
    if report['performance']:
        print('Measured', report['performance'])
    return status


if __name__ == '__main__':
    raise SystemExit(main())
