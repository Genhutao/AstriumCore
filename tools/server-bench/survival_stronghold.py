"""Continue the no-command 774 survival route in a copy of a successful Normal save."""

from __future__ import annotations

from collections import Counter
from copy import copy
import hashlib
import json
import math
from pathlib import Path
import shutil
import struct
import tempfile
import time
import uuid
import zipfile

import functional_probe as fp
from survival_hunt import path_to
from survival_route_probe import (AIR, EMPTY, PLAYER, SEED, SPAWN, SURVIVAL_PACKETS, Route, check, item,
                                  profile, result, world)

FARM = (10, 89, -13)
SHAFT = (22, 90, -43)
TABLE = (23, 90, -43)
FRAME = (23, -35, -42)
IN_END = ('end', 'island', 'crystal', 'perch', 'dragon', 'egg')
PRE_PORTAL = ('reserve', 'iron', 'armor')
ARMOR_SLOTS = {102: 'IRON_CHESTPLATE', 101: 'IRON_LEGGINGS'}
NATURAL_EYES = {(24, -35, -42), (26, -35, -40)}


def required_frames():
    """Approach each empty portal frame from the path outside the ring."""
    frames = {(x, -43): (x, -35, -42) for x in (23, 24, 25)}
    frames.update({(27, z): (26, -35, z) for z in (-41, -40, -39)})
    frames.update({(x, -37): (x, -35, -38) for x in (25, 24, 23)})
    frames.update({(21, z): (22, -35, z) for z in (-39, -40, -41)})
    return frames


def gear(inventory):
    return [row for row in inventory if row['id'].endswith(
        ('_sword', '_pickaxe', ':shield', ':flint_and_steel', ':iron_chestplate', ':iron_leggings'))]


def inventory_index(slot, key, count):
    """Translate a survival NBT slot and reject misplaced or stacked armor."""
    if slot in ARMOR_SLOTS:
        check(key == ARMOR_SLOTS[slot] and count == 1, 'wrong armor slot', key, slot, count)
        return 108 - slot
    check(0 <= slot < 36 and count > 0 and key not in ARMOR_SLOTS.values(),
          'unexpected item or unequipped armor', slot, key, count)
    return slot + 36 if slot < 9 else slot


def hashes(root):
    """Cover all world files, not only the player data or current dimension."""
    def digest(path):
        with path.open('rb') as stream:
            return hashlib.file_digest(stream, 'sha256').hexdigest()

    return {f.relative_to(root).as_posix(): digest(f) for f in sorted(root.rglob('*')) if f.is_file()}


def record_hash(record):
    """A canonical digest so legacy records survive line-ending changes."""
    return hashlib.sha256(json.dumps(record, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def runtime_hashes(args):
    """Compare the host, native bridge and two Java classpaths by content, not path."""
    def digest(path):
        if path.is_dir():
            entries = hashes(path)
            check(entries, 'empty runtime classpath', path)
            return record_hash(entries)
        with path.open('rb') as stream:
            return hashlib.file_digest(stream, 'sha256').hexdigest()

    return {'host': digest(args.host), 'bridge': digest(args.host.with_name('mcchajian_bridge.dll')),
            'classes': digest(args.classes), 'demo': digest(args.demo)}


def runtime_key(data):
    value = data.get('runtime')
    if value is None:
        return None
    check(isinstance(value, dict) and set(value) == {'host', 'bridge', 'classes', 'demo'}
          and all(isinstance(h, str) and len(h) == 64 and not set(h).difference('0123456789abcdef')
                  for h in value.values()), 'invalid runtime hashes', value)
    return record_hash(value)


class Attempt:
    """One CLI invocation. Never append to an earlier or a resumed world."""
    def __init__(self, args, *, runtime=None):
        self.run = {'id': uuid.uuid4().hex, 'origin': 'resume' if args.resume else 'fresh', 'leg': 0}
        self.runtime = runtime
        self.path = args.out.resolve() / ('survival-attempt-' + self.run['id'] + '.jsonl')
        self.started = time.monotonic()
        self.leg = {}
        with self.path.open('x', encoding='utf8') as stream:
            stream.write(json.dumps(dict(self.run, event='start', source=args.resume.name if args.resume else None,
                                         journey=args.journey, via_crystal=args.via_crystal,
                                          runtime=self.runtime, input_first=getattr(args, 'input_first', False),
                                         take_egg=getattr(args, 'take_egg', False),
                                         rapid_pick_switch=getattr(args, 'rapid_pick_switch', False),
                                         armor=getattr(args, 'armor', False))) + '\n')
        print('Attempt log', self.path, flush=True)

    def report(self, event, **details):
        with self.path.open('a', encoding='utf8') as stream:
            stream.write(json.dumps(dict(self.run, **self.leg, event=event,
                                         seconds=round(time.monotonic() - self.started, 2), **details)) + '\n')

    def begin(self, out, stage, checkpoint=None):
        self.run['leg'] += 1
        self.run['previous'] = record_hash(checkpoint.data) if checkpoint else None
        self.leg = {'stage': stage, 'directory': out.name}
        before = checkpoint.data if checkpoint else {}
        self.report('begin', health=before.get('health'), food=before.get('food'),
                    eyes=before.get('items', {}).get('ENDER_EYE', 0), pos=before.get('saved_pos'))

    def write(self, out, summary):
        if self.runtime is not None:
            summary['runtime'] = dict(self.runtime)
        else:
            summary.pop('runtime', None)
        summary['attempt'] = dict(self.run)
        summary.pop('performance', None)
        performance = out / 'survival-metrics.json'
        if performance.is_file():
            summary['performance'] = json.loads(performance.read_text(encoding='utf8'))
        (out / 'results.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf8')
        self.report('saved', digest=record_hash(summary), health=summary['health'], food=summary['food'],
                    eyes=summary['items'].get('ENDER_EYE', 0), pos=summary['saved_pos'])


def check_history(root, current, *, runtimes=None):
    """Check every retained leg, including pre-numbered legacy histories."""
    past = [json.loads(path.read_text(encoding='utf8')) for path in (root / 'history').glob('*.json')]
    past.sort(key=lambda row: row['elapsed_seconds'])
    last_time = 0.
    last_travel = []
    mined = {}
    placed = [frame for frame in required_frames().values() if frame not in NATURAL_EYES]
    blazes = endermen = eyes = 0
    previous, runs = None, set()
    for row in (*past, current):
        runtime = runtime_key(row)
        if runtimes is not None:
            runtimes[runtime] += 1
        attempt = row.get('attempt')
        if attempt is not None:
            uid = attempt['id']
            prior = previous.get('attempt') if previous else None
            check(isinstance(uid, str) and len(uid) == 32 and
                  attempt['previous'] == (record_hash(previous) if previous else None),
                  'invalid attempt or previous record', attempt)
            if prior and prior['id'] == uid:
                check(runtime == runtime_key(previous), 'runtime changed within the same invocation', uid)
                check(attempt['origin'] == prior['origin'] and attempt['leg'] == prior['leg'] + 1,
                      'changed attempt start or skipped leg', attempt)
            else:
                check(uid not in runs and attempt['leg'] == 1 and
                      attempt['origin'] == ('resume' if previous else 'fresh'),
                      'an invocation from a checkpoint must be marked as resumed', attempt)
                runs.add(uid)
        else:
            check(not runs, 'missing attempt after annotated history')
        elapsed = row['elapsed_seconds']
        check(math.isfinite(elapsed) and elapsed > last_time and row['account'] == PLAYER and
              row['seed'] == SEED and tuple(row['spawn']) == SPAWN and
              row['permission_level'] == 0 and row['difficulty'] == 2 and 0 < row['health'] <= 20,
              'inconsistent journey settings or time', row.get('stage'), elapsed)
        sent = row['outgoing_play']
        check(sent and all(int(key, 16) in SURVIVAL_PACKETS and type(count) is int and count > 0
                           for key, count in sent.items()), 'unexpected recorded PLAY packets', sent)
        travel = row['travel']
        check(travel[:len(last_travel)] == last_travel,
              'changed journey history', row.get('stage'), elapsed)
        frames = [tuple(position) for tag, position in travel if tag == 'frame']
        stage = row.get('stage')
        expected = 10 if stage in (*IN_END, 'home') else 1 if stage == 'frame' else 0
        check(frames == placed[:expected], 'unexpected portal frame history', stage, frames)
        trophies = sum(tag == 'egg' for tag, _ in travel)
        prior_stage = previous.get('stage') if previous else None
        if previous and ('wire' in previous or 'wire' in row):
            wire = row.get('wire', {})
            older = previous.get('wire', {})
            check(older.get('release') and older['release'] == wire.get('release')
                  and older['protocol'] == wire.get('protocol')
                  and wire.get('stage') == stage and older.get('stage') == wire.get('source_stage')
                  and wire.get('trace_sha256') != older.get('trace_sha256'),
                  'missing or mismatched wire stage', stage)
        if stage == 'cache':
            from survival_cache import check_deposit
            check_deposit(previous, row)
        else:
            check(row.get('cache') == (previous or {}).get('cache'), 'storage changed outside the cache stage')
        check(sum(tag == 'cache' for tag, _ in travel) == int('cache' in row),
              'missing or repeated chest visit')
        if stage == 'iron':
            check(prior_stage == 'reserve', 'iron mine must follow reserve')
            broken = Counter(previous['mined'])
            broken.update(stone=115, iron_ore=15, coal_ore=2)
            check(Counter(row['mined']) == broken and row['damage'].get('STONE_PICKAXE') == 46,
                  'armor mine or replacement pick mismatch')
            items = Counter(previous['items'])
            items.update(COBBLESTONE=112, STICK=-2, RAW_IRON=15, COAL=2)
            check(all(row['items'].get(key) == items[key] for key in
                      ('COBBLESTONE', 'STICK', 'RAW_IRON', 'COAL', 'STONE_PICKAXE')),
                  'armor mine inventory mismatch')
        if stage == 'armor':
            check(prior_stage == 'iron' and row['items'].get('IRON_INGOT') == 1
                  and not row['items'].get('RAW_IRON') and not row['items'].get('COAL')
                  and all(row['items'].get(key) == 1 for key in ARMOR_SLOTS.values()),
                  'missing armor or incorrect furnace balance')
        if stage == 'stock':
            from survival_armor import check_stock_logs
            check(previous and any(tag == 'farm' for tag, _ in last_travel) and
                  not any(tag == 'stock' for tag, _ in last_travel), 'missing farm or reused mine')
            check_stock_logs(previous, row)
            for name, amount in (('stone', 81), ('iron_ore', 6), ('coal_ore', 1)):
                check(row['mined'].get(name) == previous['mined'].get(name, 0) + amount,
                      'incorrect shield stock harvest', name)
            check(row['items'].get('RAW_IRON') == 6 and row['items'].get('COAL') == 1
                  and row['items'].get('OAK_PLANKS', 0) >= 36
                  and row['damage']['STONE_PICKAXE'] == previous['damage']['STONE_PICKAXE'] + 88 - 131,
                  'incorrect shield ore or pick wear')
        if stage == 'shields':
            check(prior_stage == 'stock' and not row['items'].get('RAW_IRON') and not row['items'].get('COAL')
                  and previous['items']['OAK_PLANKS'] == row['items'].get('OAK_PLANKS', 0) + 36
                  and sum(part['id'] == 'minecraft:shield' and
                          not part.get('components', {}).get('minecraft:damage') for part in row['gear']) >= 6,
                  'incorrect stock furnace balance or missing new shields')
        armored = sum(tag == 'armor' for tag, _ in travel)
        check(armored == sum(tag == 'armor' for tag, _ in last_travel) + int(stage == 'armor')
              and armored <= 1, 'armor was not crafted at the recorded stage')
        check(all(row['items'].get(key, 0) == armored for key in ARMOR_SLOTS.values()),
              'unexpected armor change', stage)
        check(stage != 'egg' or prior_stage == 'dragon', 'egg requires a preceding dragon kill')
        expected_eggs = int(stage == 'egg' or stage == 'home' and prior_stage == 'egg')
        check(trophies == row['items'].get('DRAGON_EGG', 0) == expected_eggs,
              'dragon egg count or acquisition stage mismatch', stage, trophies)
        if stage == 'egg':
            items = Counter(previous['items'])
            items.update(COBBLESTONE=-3, TORCH=1, END_STONE=2, DRAGON_EGG=1)
            broken = Counter(previous['mined'])
            broken.update(wall_torch=1, end_stone=4, torch=1)
            check(items == Counter(row['items']) and broken == Counter(row['mined']),
                  'egg bridge, excavation or recovered torch mismatch')
        if stage == 'home' and prior_stage == 'egg':
            check(previous['items'] == row['items'] and previous.get('gear') == row.get('gear'),
                  'trophy inventory changed during the return')
        check(all(row['mined'].get(key, 0) >= count for key, count in mined.items()),
              'mining history decreased', stage)
        mined = row['mined']
        total = len(frames) + row['items'].get('ENDER_EYE', 0)
        check(eyes <= total <= 10 and len(set(frames)) == len(frames)
              and row['blaze_kills'] >= blazes and row['enderman_kills'] >= endermen,
              'inconsistent eye or combat counts', row.get('stage'), total, frames)
        blazes, endermen, eyes = row['blaze_kills'], row['enderman_kills'], total
        last_time, last_travel = elapsed, travel
        previous = row
    return len(past) + 1


def verify(root, *, quiet=False):
    """Read a trusted local result. Never open a socket or rewrite the world."""
    data = json.loads((root / 'results.json').read_text(encoding='utf8'))
    recorded = json.loads((root / 'sha256.json').read_text(encoding='utf8'))
    check(recorded and recorded == hashes(root / 'world'), 'save hash mismatch', root)
    from survival_route_metrics import validate
    validate(root, data)
    if 'wire' in data:
        from survival_route_compat import check_trace
        check_trace(root, data['wire'])
    runtimes = Counter()
    legs = check_history(root, data, runtimes=runtimes)
    if 'cache' in data:
        from survival_cache import read_disk
        read_disk(root, data['cache'])
    player = profile(root, PLAYER)
    stage = data.get('stage')
    dimension = ('minecraft:the_end' if stage in IN_END else
                 'minecraft:the_nether' if stage == 'wing' else 'minecraft:overworld')
    check(player['Dimension'] == dimension and player['playerGameType'] == 0 and
          player['Pos'] == data['saved_pos'] and player['Health'] == data['health'] and
          player['foodLevel'] == data['food'], 'unexpected final player state', root)
    counts, damage, seen = Counter(), {}, set()
    for stack in player['Inventory']:
        slot, name = stack['Slot'], stack['id'].removeprefix('minecraft:').upper()
        inventory_index(slot, name, stack['count'])
        check(slot not in seen, 'duplicate inventory slot', stack)
        seen.add(slot)
        counts[name] += stack['count']
        wear = stack.get('components', {}).get('minecraft:damage', 0)
        if wear:
            damage[name] = max(damage.get(name, 0), wear)
    check(counts == data['items'] and damage == data['damage'], 'inventory or durability mismatch', root)
    if 'gear' in data:
        check(data['gear'] == gear(player['Inventory']), 'individual equipment mismatch', root)
    if stage in ('dragon', 'egg', 'home'):
        battle = data['battle']
        check(battle['hits'] > 0 and battle['damage'] - battle['healed'] == 200,
              'invalid final battle record', battle)
    if stage in ('egg', 'home'):
        check(player['XpTotal'] == data['xp_total'] and player['XpLevel'] == data['xp_level']
              and data['xp_total'] == data['xp_before_dragon'] + 12000, 'incorrect XP on return')
    if quiet:
        return data
    result(f'checked {legs} successful legs, {len(recorded)} hashed files and {len(seen)} inventory slots')
    missing = runtimes.pop(None, 0)
    print('RUNTIME', {key[:16]: count for key, count in runtimes.items()},
          'legacy stages without runtime hashes', missing, flush=True)
    if (run := data.get('attempt')) is None:
        result('legacy save, earlier invocations and retries are not recorded')
    elif run['origin'] == 'fresh':
        result(f'one invocation from a fresh world, completed stages = {run["leg"]}')
    else:
        result(f'resumed from a checkpoint, stages in this invocation = {run["leg"]}')
    return data


def verify_attempt(path):
    """Audit one local invocation. A valid journal can still report a failed run."""
    events = [json.loads(line) for line in path.read_text(encoding='utf8').splitlines()]
    check(events and events[0]['event'] == 'start' and events[0]['leg'] == 0, 'missing attempt start')
    first = events[0]
    runtime = runtime_key(first)
    origin = 'resume' if first['source'] is not None else 'fresh'
    check(first['origin'] == origin and uuid.UUID(first['id']).hex == first['id'], 'invalid start', first)

    def state(data):
        return (data.get('health'), data.get('food'), data.get('items', {}).get('ENDER_EYE', 0),
                data.get('saved_pos'))

    def recorded(row):
        return row['health'], row['food'], row['eyes'], row['pos']

    leg, saved, elapsed = 0, 0, 0.
    last, begin, data = {}, None, None
    status = 'open'
    for event in events[1:]:
        kind, seconds = event['event'], event['seconds']
        check(status == 'open' and event['id'] == first['id'] and event['origin'] == origin
              and math.isfinite(seconds) and seconds >= elapsed, 'inconsistent attempt', event)
        elapsed = seconds
        if kind == 'begin':
            leg += 1
            check(begin is None and event['leg'] == leg, 'skipped or unfinished leg', leg)
            begin = event
            if data or origin == 'fresh':
                check(event['previous'] == (record_hash(data) if data else None)
                      and recorded(event) == state(data or {}), 'starting state or record changed', leg)
            else:
                check(isinstance(event['previous'], str) and len(event['previous']) == 64,
                      'missing source digest', leg)
            last = {key: event[key] for key in ('stage', 'directory', 'previous')}
            continue
        check(event['leg'] == leg and all(event.get(k) == v for k, v in last.items()), 'leg mismatch', event)
        if kind == 'saved':
            check(begin is not None, 'unpaired save', leg)
            folder = (path.parent / event['directory']).resolve()
            check(folder.parent == path.parent.resolve() and folder.name == event['directory'],
                  'expected a sibling run directory', leg)
            data = verify(folder, quiet=True)
            check(runtime_key(data) == runtime, 'journal runtime differs from leg', leg)
            check(data['attempt'] == {k: event[k] for k in ('id', 'origin', 'leg', 'previous')}
                  and event['digest'] == record_hash(data) and recorded(event) == state(data),
                  'journal differs from saved record', leg)
            stage = data.get('stage', 'eye' if data['items'].get('ENDER_EYE') else 'route')
            check(stage == event['stage'], 'stage mismatch', stage, event['stage'])
            check(first.get('rapid_pick_switch', False) == ('switched_pick' in data),
                  'missing or unexpected immediate pick switch')
            if leg == 1 and origin == 'resume':
                # Use only the copied history. The original need not be present.
                history = (folder / 'history').glob('*.json')
                prior = max((json.loads(f.read_text(encoding='utf8')) for f in history),
                            key=lambda row: row['elapsed_seconds'])
                check(recorded(begin) == state(prior), 'starting state differs from copied record')
            saved, begin = leg, None
        else:
            check(kind in ('complete', 'failed'), 'unexpected event', event)
            if kind == 'complete':
                check(saved > 0 and saved == leg and (not first['journey'] or last['stage'] == 'home'),
                      'premature completion', leg)
                if first.get('take_egg'):
                    check(data['items'].get('DRAGON_EGG') == 1, 'missing requested dragon egg')
                if first.get('armor'):
                    check(any(tag == 'armor' for tag, _ in data['travel']), 'missing requested iron armor')
                if first.get('via_crystal'):
                    check(any(tag == 'crystal' for tag, _ in data['travel']), 'missing requested End crystal')
            else:
                check(event.get('reason'), 'failure without a reason')
            status = kind
    print(f'{status.upper()} {origin} attempt {first["id"]}, {saved} verified saves, '
          f'last stage {last.get("stage", "-")}, last event at {elapsed:.2f}s', flush=True)
    if status == 'failed':
        print(events[-1]['reason'], events[-1].get('detail', ''), flush=True)
    return {'complete': 0, 'failed': 3, 'open': 4}[status]


def saved_inventory(route, data):
    """Require exact slots on both sides, including multiple tools of a single kind."""
    route.pocket.refresh()
    actual = route.pocket.slots
    keys = {}
    counts = Counter()
    damage = {}
    for row in data['Inventory']:
        idx, key, count = row['Slot'], row['id'].removeprefix('minecraft:').upper(), row['count']
        idx = inventory_index(idx, key, count)
        check(idx not in keys, 'duplicate slot', row)
        keys[idx] = key
        counts[key] += count
        amount = row.get('components', {}).get('minecraft:damage', 0)
        if amount:
            damage[key] = max(damage.get(key, 0), amount)
        check(actual[idx][:2] == (count, item(key)) and actual[idx][2].get(3, 0) == amount,
              'wire vs save', row, actual[idx])
    check(route.pocket.cursor == EMPTY and len(actual) == 46 and
          set(keys) == {i for i, slot in enumerate(actual) if slot != EMPTY}, 'unknown slot', actual)
    return counts, damage


class Checkpoint:
    def __init__(self, root, compatibility=None):
        self.root = root.resolve()
        self.data = data = json.loads((self.root / 'results.json').read_text(encoding='utf8'))
        from survival_route_metrics import validate
        validate(self.root, data)
        if compatibility is None:
            check('wire' not in data, 'cross-version trials are independent and cannot seed a 774 journey')
        else:
            from survival_route_compat import check_trace
            wire = data.get('wire', {})
            check(wire.get('release') == compatibility.profile.release and
                  wire.get('stage') == data.get('stage', 'eye'), 'mismatched release or stage on resume')
            check_trace(self.root, wire, profile=compatibility.profile)
        check_history(self.root, data)
        if 'cache' in data:
            from survival_cache import read_disk
            read_disk(self.root, data['cache'])
        self.player = profile(self.root, PLAYER)
        self.stage = data.get('stage', 'eye')
        at_end = self.stage in IN_END
        if at_end:
            frames = [tuple(p) for place, p in data['travel'] if place == 'frame']
            check(len(frames) == len(set(frames)) == 10 and
                  ['minecraft:the_end', [100.5, 50., .5]] in data['travel'],
                  'missing ten unique frame insertions and End crossing')
        if self.stage in PRE_PORTAL:
            items = data['items']
            check(data['saved_pos'] == [39.5, 67., -13.5] and 'ENDER_EYE' not in items and
                  items['IRON_INGOT'] == 1 and items['SHIELD'] == 5 and items['STONE_SWORD'] == 3 and
                  data['blaze_kills'] == data['enderman_kills'] == 0 and
                  data['travel'][-1][0] == ('supplies' if self.stage == 'reserve' else self.stage),
                  'missing pre-portal supplies', self.root)
        else:
            check(data['blaze_kills'] >= 1 and data['enderman_kills'] >= 1 and
                  (at_end or data['items'].get('ENDER_EYE', 0) > 0),
                  'missing valid Normal --eye results', self.root)
        dimension = ('minecraft:the_end' if at_end else
                     'minecraft:the_nether' if self.stage == 'wing' else 'minecraft:overworld')
        check(self.player['Dimension'] == dimension and self.player['playerGameType'] == 0
              and self.player['Pos'] == data['saved_pos'] and self.player['Health'] == data['health'] > 0,
              'inconsistent player save')
        self.before = hashes(self.root / 'world')
        if (self.root / 'sha256.json').exists():
            recorded = json.loads((self.root / 'sha256.json').read_text(encoding='utf8'))
            check(recorded == self.before, 'source save has changed')
        check(self.stage in (*PRE_PORTAL, 'eye', 'village', 'shaft', 'room', 'foray', 'wing', 'equipped', 'gather',
                            'supplies', 'mine', 'farm', 'harvest', 'stock', 'shields', 'cache', *IN_END),
              'unsupported starting stage', self.stage)

    def restore(self, r):
        check(tuple(self.player['Pos']) == r.pos, 'inexact rejoin', r.pos, self.player['Pos'])
        counts, damage = saved_inventory(r, self.player)
        check(counts == self.data['items'] and damage == self.data['damage'],
              'inventory does not match previous run', counts, damage)
        r.breaks.update(self.data['mined'])
        r.harvest.update(self.data.get('harvested', {}))
        r.eaten.update(self.data.get('eaten', {}))
        r.hot = next((fp.read_vi(body)[0] for pid, body, _ in reversed(r.bot.packets)
                      if pid == 0x67), self.player.get('SelectedItemSlot', 0))
        check(0 <= r.hot <= 8, 'invalid selected hotbar slot', r.hot)
        r.sword_hits = r.pocket.slots[r.pocket.slot('STONE_SWORD')][2].get(3, 0)
        if self.stage in PRE_PORTAL:
            r.sword_hits = damage.get('STONE_SWORD', 0)
            r.shield_uses.extend((0, row.get('components', {}).get('minecraft:damage', 0))
                                 for row in self.player['Inventory'] if row['id'] == 'minecraft:shield')
        r.stone_wear = self.data['damage']['STONE_PICKAXE']
        r.blaze_kills = self.data['blaze_kills']
        r.enderman_kills = self.data['enderman_kills']
        if self.stage == 'wing' or self.stage in IN_END:
            r.dimension, r.entity_start = (1 if self.stage == 'wing' else 2), 0
        r.stops = list(self.data['travel'])
        result(f'{PLAYER} rejoined in Normal survival at {r.pos} with matching inventory and no OP')


def walk(r, target, *, patrol=False):
    # The prechecked waypoints alone are fixed. Discover and validate the path
    # using only the packets received by this session, including changed chunks.
    r.block(target)
    x, y, z = target
    if patrol:
        settle(r)
    route = path_to(r, (x + .5, y, z + .5), .01)
    if route is None and patrol and not r.dimension:
        route = path_to(r, (x + .5, y, z + .5), .01, climb=min(r.pocket.total('COBBLESTONE'), 5))
    check(route is not None, 'no path', r.pos, target, sorted(r.chunks))
    if patrol:
        from survival_supplies import defend_path
        walked = defend_path(r, route)
    else:
        for cell in route:
            r.step(*cell)
        walked = len(route)
    result(f'walked {walked} steps to {r.pos}')


def health(r, start=0):
    for pid, body, _ in reversed(r.bot.packets[start:]):
        if pid == 0x66:
            return struct.unpack_from('>f', body)[0], fp.read_vi(body, 4)[0]
    raise AssertionError('no Set Health packet')


def eat(r, target=0, *, watch=None):
    deadline = time.monotonic() + (90 if target else 35)
    beginning = len(r.bot.packets)
    while time.monotonic() < deadline:
        check(not any(pid == 0x42 for pid, _, _ in r.bot.packets[beginning:]), 'death while resting')
        hp, food = health(r)
        # A full-health player with only one empty hunger point should
        # keep the remaining supplies for a later injury or a long chase.
        if hp >= max(19., target) and food >= 18:
            return
        if watch and not watch(food):
            return
        if food >= 20:
            if hp >= target:
                return
            time.sleep(.25)
            continue
        food_item = next((key for key in ('BAKED_POTATO', 'BREAD', 'CARROT')
                          if r.pocket.total(key)), None)
        if not food_item:
            return
        r.select(food_item)
        count = r.pocket.total(food_item)
        before = health(r)
        start = len(r.bot.packets)
        r.bot.send(0x40, fp.vi(0) + fp.vi(r.next_seq()) + struct.pack('>ff', 0., 0.))
        r.wait_for(food_item, count - 1)
        r.eaten[food_item] += 1
        check(r.bot.wait_packet(lambda p: p[0] == 0x66 and fp.read_vi(p[1], 4)[0] > before[1], 4, start),
              'food did not restore hunger', food_item, before, health(r))
        result(f'ate {food_item}, health and food {before} -> {health(r)}')


def village(r):
    walk(r, FARM)
    if any(place == 'village' for place, _ in r.stops):
        eat(r, target=19)
        return
    r.select()
    for z in (-12, -11, -10):
        for x, crop in ((10, 'wheat'), (11, 'carrots')):
            pos = (x, 89, z)
            check('age=7' in r.registry.state_string(r.block_state(pos)), 'immature crop', pos)
            r.dig(pos, crop, 0, 2)
        r.step(10, 89, z)
        r.step(11, 89, z)
        r.step(10, 89, z)
    for z in (-11, -12, -13):
        r.step(10, 89, z)
    r.wait_for('WHEAT', 3)
    check(r.pocket.total('CARROT') >= 3, 'missing carrots', r.pocket.slots)
    for resource in ('WHEAT', 'CARROT', 'WHEAT_SEEDS'):
        r.harvest[resource] = r.pocket.total(resource)
    result(f"harvested three wheat and {r.pocket.total('CARROT')} carrots")
    eat(r, target=19)
    r.stops.append(('village', r.pos))


def enter_nether(r):
    from survival_hunt import Encounter
    from survival_wing import Guard
    walk(r, (35, 77, -27), patrol=r.pocket.total('SHIELD') > 1 and r.pos != (35.5, 77., -26.5))
    r.step(36, 77, -27)
    start = len(r.bot.packets)
    r.step(36, 78, -28)
    guard = None
    if r.pocket.total('SHIELD'):
        encounter = Encounter(r)
        encounter.scan()
        # During the full survival-portal delay a zombie can land four
        # successive hits. Face the actual threats, including incoming arrows.
        surface_threats = (32, 115, 124, 150)
        if any(encounter.nearest(kind)[0] < 18 for kind in (*surface_threats, 6)):
            guard = Guard(r, encounter, species=32, other_threats=surface_threats[1:])
            guard.raise_shield()
            deadline = time.monotonic() + 6
            while time.monotonic() < deadline:
                if any(pid in (0x42, 0x50) for pid, _, _ in r.bot.packets[start:]):
                    break
                guard.face(r.pos[0], r.pos[2])
                time.sleep(.04)
    r.cross(start, 1)
    check(r.pos in ((.5, 40., -16.5), (1.5, 40., -16.5)), 'wrong arrival portal', r.pos)
    r.step(math.floor(r.pos[0]), 40, -18)
    if r.pos[0] == .5:
        r.step(1, 40, -18)
    if guard:
        guard.remove()
    # Eat on the sheltered side of the gateway, away from surface hostiles.
    earliest = time.monotonic() + 10.25
    eat(r, target=19)
    return len(r.bot.packets), earliest


def gather(r, eyes):
    from survival_hunt import pearls
    # A second rod can arrive while the player moves toward the first drop.
    # Render each also through a real two-by-two recipe, never as free powder.
    rods = r.pocket.total('BLAZE_ROD')
    if rods:
        before = r.pocket.total('BLAZE_POWDER')
        for _ in range(rods):
            r.pocket.craft('BLAZE_POWDER', 2, BLAZE_ROD=[1])
        r.pocket.close()
        r.wait_for('BLAZE_POWDER', before + 2 * rods)
    current = r.pocket.total('ENDER_EYE')
    powder = r.pocket.total('BLAZE_POWDER')
    goal = eyes or min(10, current + powder)
    need = goal - current
    check(0 < need <= powder, 'hunt additional blazes before gathering', current, powder, goal)
    first, earliest = enter_nether(r)
    r.step(0, 40, -18)
    pearls(r, need)
    for _ in range(need):
        r.pocket.craft('ENDER_EYE', 1, ENDER_PEARL=[1], BLAZE_POWDER=[2])
    r.pocket.close()
    check(r.pocket.total('ENDER_EYE') == goal and r.pocket.total('BLAZE_POWDER') == powder - need,
          'missing crafted eyes', r.pocket.slots)
    result(f'crafted {need} more eyes, {goal} now in inventory')
    r.cross_back((0, 40, -17), first, earliest)


def foray(r, stage):
    """Retake the full trip from the portal to the previously built staircase."""
    from survival_hunt import fortress_path, hunt
    if r.dimension:
        first = len(r.bot.packets)
        rest = health(r)[0] < 16
        if rest:
            from survival_hunt import Encounter
            from survival_wing import lane_targets
            # The mob replay follows the inventory on login. Check both
            # directions before walking back to the resting spot and eating.
            time.sleep(.15)
            fight = Encounter(r)
            fight.scan()
            patrols = lane_targets(r, fight.actors, math.floor(r.pos[0]))
            sides = {1 if fight.actors[key]['x'] > r.pos[0] else -1 for _, key in patrols}
            if patrols and (patrols[0][0] < 14. or len(sides) > 1):
                print('GUARD delaying rest for a nearby bridge patrol', patrols[0], flush=True)
                rest = False
        if rest:
            # Returning blazes can see down the full width of the bridge.
            # Use two mined blocks as cover, then dismantle it from behind.
            approach = fortress_path(r)
            # A shot travelling from the stairs can reach the resting
            # spot from the opposite side of the usual wall. Place cover
            # facing that patrol without walking towards it first.
            back = [] if sides else approach[-6:-1]
            for cell in reversed(back):
                r.step(*cell)
            wall = math.floor(r.pos[0]) + next(iter(sides)) if sides else approach[-5][0]
            for y in (65, 66):
                r.clear_fire(wall, y, 8)
                r.place((wall, y, 8), 'cobblestone')
            # Do not wait for full health next to a live spawner. A blaze
            # can walk around the temporary cover to attack from the side.
            eat(r, target=16)
            r.select('STONE_PICKAXE')
            for y in (65, 66):
                r.dig((wall, y, 8), 'cobblestone', 15, 4 if wall > r.pos[0] else 5)
            result(f'rested behind a temporary stone wall, health and food {health(r)}')
            if back:
                for cell in approach[-5:]:
                    r.step(*cell)
        hunt(r)
        r.cross_back((0, 40, -17), first, 0)
        return
    first, earliest = enter_nether(r)
    # The first two new stair blocks now occupy our original approach.
    for cell in [(1, 40, -19), (1, 40, -20), (1, 40, -21), (0, 40, -21),
                 (-1, 40, -21), (-2, 41, -21), (-2, 40, -20)]:
        r.step(*cell)
    for step in range(25):
        check(r.block((-2, 40 + step, -19 + step)) == 'netherrack', 'missing stair', step)
        r.step(-2, 41 + step, -19 + step)
    for z in (6, 7, 8):
        r.step(-2, 65, z)
    result('ascended all 25 player-built steps after the restart')
    if stage == 'wing':
        for cell in fortress_path(r)[1:]:
            r.step(*cell)
        r.stops.append(('wing', r.pos))
        result(f'reached the fortress wing at {r.pos}')
        return
    hunt(r)
    r.cross_back((0, 40, -17), first, earliest)


def prepare(r):
    walk(r, SHAFT, patrol=r.pocket.total('SHIELD') > 1)
    if r.pocket.total('SHIELD'):
        from survival_supplies import clear_worksite
        clear_worksite(r, minimum=4.)
    settle(r)
    r.pocket.refresh()
    sticks = r.pocket.total('STICK')
    bread = r.pocket.total('BREAD')
    baked_early = (r.pocket.total('WHEAT') == 0 and any(place == 'cache' for place, _ in r.stops)
                   and r.harvest['WHEAT'] == 6 and bread + r.eaten['BREAD'] == 2)
    r.pocket.craft('CRAFTING_TABLE', 1, OAK_PLANKS=[1, 2, 3, 4])
    r.pocket.close()
    x, y, z = map(math.floor, r.pos)
    spaces = [(x + dx, y + dy, z + dz)
              for dx, dz in ((1, 0), (0, -1), (-1, 0), (0, 1)) for dy in (0, 1, -1)]
    table = next((p for p in spaces if r.block(p) in AIR and
                  r.block((p[0], p[1] - 1, p[2])) in ('grass_block', 'dirt', 'stone')), None)
    if not table:
        # Blast craters sometimes leave the player on a narrow ledge.
        # Extend it before placing a bench rather than clicking in air.
        table = next((p for p in spaces if p[1] == y and
                      all(r.block((p[0], h, p[2])) in AIR for h in range(y - 1, y + 2))), None)
        check(table, 'no clear and supported space for the table', r.pos)
        r.select('COBBLESTONE')
        r.extend_edge(table[0] - x, table[2] - z, 'cobblestone')
        result('extended the damaged ledge with one cobblestone')
    if table != TABLE:
        result(f'chose a clear table location at {table}, original position contains {r.block(TABLE)}')
    r.place(table, 'crafting_table')
    bench = r.open(table)
    if not baked_early:
        bench.craft('BREAD', 1, WHEAT=[1, 2, 3])
    bench.craft('STONE_PICKAXE', 1, BLACKSTONE=[1, 2, 3], STICK=[5, 8])
    bench.close()
    r.pocket.refresh()
    check(r.pocket.total('BREAD') == bread + int(not baked_early) and r.pocket.total('STONE_PICKAXE') == 2
          and r.pocket.total('BLACKSTONE') == 2 and r.pocket.total('STICK') == sticks - 2,
          'blackstone pick and bread inventory', r.pocket.slots)
    eat(r)
    settle(r)
    r.stops.append(('shaft', r.pos))
    result(('accounted for the earlier loaf and crafted' if baked_early else 'crafted bread and')
           + ' a second stone pickaxe with Nether blackstone')


def drop_to(r, y, *, limit=4):
    """Walk off the broken floor. Gravity and drag apply until the first solid surface."""
    x, height, z = r.pos
    check(1 <= height - y <= limit and r.block((math.floor(x), y - 1, math.floor(z))) not in AIR,
          'unsafe drop', r.pos, y)
    speed = 0.
    mark = len(r.bot.packets)
    while height > y:
        speed = (speed + .08) * .98
        height = max(y, height - speed)
        r.bot.send(0x1d, struct.pack('>dddB', x, height, z, height == y))
        time.sleep(.05)
    r.pos = x, float(y), z
    received = {p for p, _, _ in r.bot.packets[mark:]}
    check(0x42 not in received, 'death during fall', r.pos)
    check(not received.intersection((0x46, 0x50)), 'unexpected teleport during fall', r.pos)


def settle(r):
    """Recheck support after every nearby explosion, including during combat."""
    x, top, z = map(math.floor, r.pos)
    if r.block((x, top - 1, z)) not in AIR:
        return
    footing = next((h for h in range(top - 2, top - 6, -1)
                    if r.block((x, h, z)) not in AIR), None)
    check(footing is not None, 'unsafe crater at the worksite', r.pos)
    drop_to(r, footing + 1)
    result(f'found solid ground below a damaged worksite at {r.pos}')


def received_cobble(bot, mark):
    """Count items collected by this player, including old drops in the crater."""
    seen, taken = {}, 0
    for index, (pid, body, _) in enumerate(bot.packets):
        if pid == 1:
            uid, pos = fp.read_vi(body)
            if fp.read_vi(body, pos + 16)[0] == 71:
                seen[uid] = 0
        elif pid == 0x61:
            uid, pos = fp.read_vi(body)
            if uid in seen and body[pos:pos+2] == b'\x08\x07':
                count, pos = fp.read_vi(body, pos + 2)
                seen[uid] = count if count and fp.read_vi(body, pos)[0] == item('COBBLESTONE') else 0
        elif pid == 0x7a and index >= mark:
            uid, pos = fp.read_vi(body)
            collector, pos = fp.read_vi(body, pos)
            if seen.get(uid) and collector == bot.entity_id:
                n, end = fp.read_vi(body, pos)
                check(end == len(body) and 0 < n <= seen[uid], 'invalid collected stack', uid, n)
                seen[uid] -= n
                taken += n
    return taken


def descend(r):
    x, original, z = SHAFT
    check(r.pos[0] == x + .5 and r.pos[2] == z + .5 and original - 4 <= r.pos[1] <= original,
          'unexpected entrance', r.pos)
    # A saved night-time worksite can acquire a new creeper on rejoin.
    # Guard before breaking the topsoil and follow any shallow crater down.
    settle(r)
    if r.pocket.total('SHIELD'):
        from survival_supplies import clear_worksite
        clear_worksite(r, minimum=7.)
    settle(r)
    top = int(r.pos[1])
    r.select()
    counts = Counter()
    mark = len(r.bot.packets)
    stone = r.pocket.total('COBBLESTONE')
    deepslate = r.pocket.total('COBBLED_DEEPSLATE')
    tool = None
    wear = 0
    sealed = False
    times = {'grass_block': 18, 'dirt': 15, 'stone': 12, 'cobblestone': 15, 'deepslate': 23,
             'chiseled_stone_bricks': 12}
    y = top - 1
    while y >= -32:
        pos = x, y, z
        block = r.block(pos)
        check(block in times, 'unexpected shaft contents', pos, block)
        below = r.block((x, y - 1, z))
        landing = y
        if y == -32:
            check(block == 'chiseled_stone_bricks' and
                  all(r.block((x, h, z)) in AIR for h in range(-35, -32)) and
                  r.block((x, -36, z)) == 'stone_bricks', 'unsafe roof opening')
            landing = -35
        elif y >= original - 4 and below in AIR:
            # Explosions can leave a floating grass block above a crater.
            # Only remove it after checking the entire drop and its floor.
            base = next((h for h in range(y - 2, y - 5, -1) if r.block((x, h, z)) not in AIR), None)
            check(base is not None and r.block((x, base, z)) in times, 'unsafe gap', pos)
            landing = base + 1
            result(f'checked the shallow gap below {pos}, landing at {landing}')
        else:
            check(below in times, 'unsafe shaft', y, below)
        if block in ('grass_block', 'dirt'):
            # A repaired entrance has mined cobblestone above the topsoil.
            # Leave the pick in the inventory while digging dirt by hand.
            if tool is not None:
                r.select()
                tool = None
        else:
            if tool is None:
                r.pocket.refresh()
                idx = r.pocket.slot('STONE_PICKAXE', wear)
                if idx < 36:
                    r.pocket.swap_hotbar(idx, 8)
                    idx = 44
                tool = idx
                r.hot = tool - 36
                r.bot.send(0x34, struct.pack('>h', r.hot))
                time.sleep(.1)
            wear += 1
        r.dig(pos, block, times[block])
        counts[block] += 1
        drop_to(r, landing)
        y = landing
        if landing < pos[1] and pos[1] >= original - 4 and r.pocket.total('SHIELD'):
            # An open crater can conceal a creeper below the old surface.
            # Face the new threats before opening the inventory or digging.
            clear_worksite(r, minimum=4.)
            settle(r)
            y = int(r.pos[1])
            r.select()
            tool = None
            result(f'defended the lower entrance at {r.pos}')
        if not sealed and y <= top - 3:
            # Seal the shaft from below before a zombie can follow us.
            # The roof must stand on a real side face above eye height.
            roof = x, y + 2, z
            for dx, dz, face in ((-1, 0, 5), (1, 0, 4), (0, -1, 3), (0, 1, 2)):
                anchor = x + dx, y + 2, z + dz
                if r.block(anchor) not in times:
                    continue
                r.select('DIRT')
                amount = r.pocket.total('DIRT')
                r.update(r.interact(anchor, face), roof, ('dirt',))
                r.wait_for('DIRT', amount - 1)
                r.select()
                # Selecting dirt may have swapped the pick into storage.
                # Look it up again by its verified wear before mining on.
                tool = None
                sealed = True
                result(f'sealed the shaft from below at {roof}')
                break
            # A blast may have taken out all four neighbouring walls. Seal
            # once we actually have a solid attachment beside our roof.
            check(sealed or y > top - 12, 'no solid wall to seal the entrance', roof)
        if tool is not None and y % 20 == 0:
            r.pocket.refresh()
            check(r.pocket.slots[tool][2].get(3) == wear,
                  'shaft tool wear', y, wear, r.pocket.slots[tool])
            print('SHAFT', y, 'fresh stone pick damage', wear, flush=True)
        y -= 1
    mined = counts['stone'] + counts['cobblestone']
    r.pocket.refresh()
    received = r.pocket.total('COBBLESTONE') - stone
    if received > mined:
        # A blast can also break the adjacent bridge. Only accept extra
        # material if actual pickup packets account for the complete delta.
        taken = received_cobble(r.bot, mark)
        check(taken == received, 'unaccounted cobblestone', mined, received, taken)
        result(f'confirmed {taken - mined} additional cobblestone from nearby item entities')
    r.wait_for('COBBLESTONE', stone + max(mined, received))
    r.wait_for('COBBLED_DEEPSLATE', deepslate + counts['deepslate'])
    check(r.pocket.slots[tool][2].get(3) == wear, 'final tool wear', wear, r.pocket.slots[tool])
    result(f'mined through {dict(counts)} to the stronghold at {r.pos}')
    r.stops.append(('room', r.pos))


def fill_ring(r, activate):
    check(r.pos == (22.5, -35., -42.5), 'not in the stronghold', r.pos)
    centre = [(x, -35, z) for x in range(23, 26) for z in range(-41, -38)]
    # Visit every frame from the outside, stepping around the two torches.
    # The waypoint key is where the player stands, not a frame to replace.
    frames = required_frames()
    route = ([(x, -43) for x in range(23, 28)] + [(27, z) for z in range(-42, -37)]
             + [(26, -38)] + [(x, -37) for x in range(26, 20, -1)]
             + [(21, z) for z in range(-38, -42, -1)])
    def ring():
        return {p: r.registry.state_string(r.block_state(p)) for p in frames.values()}

    expected = ring()
    check(all(v.startswith('minecraft:end_portal_frame[') for v in expected.values())
          and {p for p, v in expected.items() if 'eye=true' in v} == NATURAL_EYES
          and all(r.block(p) in AIR for p in centre), 'unexpected starting ring', expected)
    r.select('ENDER_EYE')
    amount = r.pocket.total('ENDER_EYE')
    check(amount >= (10 if activate else 1), 'not enough collected eyes', amount)
    used = 0
    for x, z in route:
        r.step(x, -35, z)
        pos = frames.get((x, z))
        if pos is None or 'eye=true' in expected[pos]:
            continue
        start = r.interact(pos)
        r.update(start, pos, ('end_portal_frame',))
        used += 1
        r.wait_for('ENDER_EYE', amount - used)
        expected[pos] = expected[pos].replace('eye=false', 'eye=true')
        check(ring() == expected, 'frame insertion changed an orientation or neighbor', pos, ring())
        if used < 10:
            check(all(r.block(p) in AIR for p in centre), 'premature portal activation', used)
        r.stops.append(('frame', pos))
        if not activate:
            check(pos == FRAME, 'unexpected first eye position', pos)
            result('placed one earned eye in the twelve-frame ring, 3/12 loaded, no premature portal')
            return
    check(used == 10, 'unfilled frames', used)
    for pos in centre:
        r.update(start, pos, ('end_portal',))
    result('ten collected eyes activated twelve frames and all nine portal cells')
    r.step(22, -34, -41)
    travel = len(r.bot.packets)
    r.step(23, -35, -41)
    r.cross(travel, 2)


def finish(r, checkpoint, out, stage, elapsed, attempt):
    player = profile(out, PLAYER)
    expected = ('minecraft:the_end' if stage in IN_END else
                'minecraft:the_nether' if stage == 'wing' else 'minecraft:overworld')
    check(player.get('Dimension') == expected and player.get('playerGameType') == 0
          and tuple(player['Pos']) == r.pos and player.get('Health', 0) > 0,
          'invalid final position or player state', player.get('Pos'), r.pos)
    counts, damage = saved_inventory(r, player)
    if stage == 'eye':
        r.check_loot(player, counts, damage)
    r.check_session(1 if stage in ('wing', 'end', 'home') or checkpoint.stage == 'wing' else
                    2 if stage in ('eye', 'foray', 'gather') else 0)
    check(checkpoint.before == hashes(checkpoint.root / 'world'), 'source save changed')
    history = out / 'history'
    if (checkpoint.root / 'history').exists():
        shutil.copytree(checkpoint.root / 'history', history)
    history.mkdir(exist_ok=True)
    index = len(list(history.glob('*.json')))
    shutil.copyfile(checkpoint.root / 'results.json', history / f'{index:03d}-{checkpoint.stage}.json')
    summary = dict(checkpoint.data, stage=stage, saved_pos=r.pos, health=player['Health'],
                   food=player['foodLevel'], items=counts, damage=damage, travel=r.stops,
                   gear=gear(player['Inventory']),
                   harvested=r.harvest, eaten=r.eaten,
                   blaze_kills=r.blaze_kills, enderman_kills=r.enderman_kills,
                   mined=r.breaks, elapsed_seconds=round(checkpoint.data['elapsed_seconds'] + elapsed, 2),
                   outgoing_play={hex(pid): n for pid, n in sorted(r.bot.sent.items())})
    if hasattr(r.bot, 'evidence'):
        summary['wire'] = r.bot.evidence()
    summary.pop('switched_pick', None)
    if hasattr(r, 'switched_pick'):
        summary['switched_pick'] = r.switched_pick
    if hasattr(r, 'battle'):
        summary['battle'] = r.battle
        summary['xp_before_dragon'] = checkpoint.player['XpTotal']
    if stage == 'cache':
        from survival_cache import check_deposit
        summary['cache'] = r.cache
        check_deposit(checkpoint.data, summary)
    if 'cache' in summary:
        from survival_cache import read_disk
        read_disk(out, summary['cache'])
    if stage in ('egg', 'home'):
        check((player['XpLevel'], player['XpTotal']) == r.end_xp, 'XP after save', player)
        summary['xp_level'], summary['xp_total'] = r.end_xp
        summary.setdefault('xp_before_dragon', checkpoint.player['XpTotal'])
    (out / 'sha256.json').write_text(json.dumps(hashes(out / 'world'), indent=2) + '\n', encoding='utf8')
    attempt.write(out, summary)
    result('survivor position and inventory match disk, original checkpoint unchanged')


def bundle(out):
    archive = out.with_suffix('.zip')
    with zipfile.ZipFile(archive, 'x', compression=zipfile.ZIP_DEFLATED) as z:
        for path in sorted(out.rglob('*')):
            rel = path.relative_to(out)
            if path.is_file() and (rel.parts[0] in ('world', 'history') or
                                   rel.as_posix() in ('results.json', 'sha256.json', 'host.log',
                                                      'server.properties', 'survival-trace.bin.gz',
                                                      'survival-metrics.json', 'survival-ticks.csv')):
                z.write(path, rel.as_posix())
    with zipfile.ZipFile(archive) as z:
        check(z.testzip() is None, 'corrupt checkpoint archive')
    result(f'checkpoint bundle verified at {archive}')


def next_stage(checkpoint, via_crystal=False, take_egg=False, armor=False):
    """Choose a leg from verified inventory. No assumed drops or block edits."""
    stage = checkpoint.stage
    items = checkpoint.data['items']
    visited = {place for place, _ in checkpoint.data['travel']}
    if stage == 'reserve' and armor:
        return 'iron', None
    if stage == 'iron':
        return 'armor', None
    if stage == 'stock':
        return 'shields', None
    if stage in ('reserve', 'armor'):
        return 'eye', None
    check(not armor or 'armor' in visited, 'choose --armor at the reserve before entering the Nether')
    if stage == 'island' and not via_crystal:
        return 'perch', None
    if stage in ('perch', 'dragon', 'egg') and via_crystal:
        check('crystal' in visited, 'choose --via-crystal before leaving the island stage')
    if stage == 'dragon' and not take_egg:
        return 'home', None
    if stage in IN_END:
        return (*IN_END, 'home')[IN_END.index(stage) + 1], None
    eyes = items['ENDER_EYE']
    if stage == 'wing':
        return 'foray', None
    occupied = sum(0 <= row['Slot'] < 36 for row in
                   getattr(checkpoint, 'player', {}).get('Inventory', ()))
    if ('cache' not in visited and 'farm' in visited and stage in ('farm', 'harvest', 'gather', 'foray', 'shields')
            and (eyes >= 10 or occupied >= 29)):
        return 'cache', None
    if stage in ('shaft', 'room') or eyes >= 10:
        check(eyes >= 10, 'shaft or room checkpoint lacks enough eyes for the End', eyes)
        return {'shaft': 'room', 'room': 'end'}.get(stage, 'shaft'), None
    if stage == 'mine':
        return 'supplies', None
    if 'supplies' not in visited:
        return 'mine', None
    if 'farm' not in visited and (eyes >= 3 or items.get('CARROT', 0) < 5 or checkpoint.data['health'] < 13):
        return 'farm', None
    food = 3 * items.get('CARROT', 0) + 5 * (items.get('BREAD', 0) + items.get('BAKED_POTATO', 0))
    if 'farm' in visited and 'harvest' not in visited and food < 12:
        return 'harvest', None
    if 'farm' in visited and 'stock' not in visited and 'gear' in checkpoint.data:
        durability = sum(336 - row.get('components', {}).get('minecraft:damage', 0)
                         for row in checkpoint.data['gear'] if row['id'] == 'minecraft:shield')
        if durability < (10 - eyes) * 150:
            # The mine can add several stacks of cobble before the six new
            # shields. Leave space for an empty hand and the chest itself.
            if occupied >= 25 and 'cache' not in visited:
                return 'cache', None
            return 'stock', None
    powder = items.get('BLAZE_POWDER', 0) + 2 * items.get('BLAZE_ROD', 0)
    batch = min(2, 10 - eyes)
    if powder < batch:
        return 'wing', None
    return 'gather', eyes + batch


def journey(args, registry, source):
    """Run the remaining legs once, keeping each successful world as evidence."""
    leg = copy(args)
    for index in range(1, 33):
        checkpoint = Checkpoint(source, getattr(args, 'compatibility', None))
        leg.stage, leg.eyes = next_stage(checkpoint, args.via_crystal, args.take_egg, args.armor)
        print('JOURNEY', index, leg.stage, 'eyes', checkpoint.data['items'].get('ENDER_EYE', 0),
              'target', leg.eyes or '-', flush=True)
        source = continue_route(leg, registry, source, checkpoint=checkpoint)
        if leg.stage == 'home':
            return source
    raise AssertionError(('route exceeded the 32-stage budget', source))


def continue_route(args, registry, parent, *, checkpoint=None):
    checkpoint = checkpoint or Checkpoint(parent, getattr(args, 'compatibility', None))
    stages = (*PRE_PORTAL, 'eye', 'village', 'equipped', 'mine', 'supplies', 'farm', 'harvest',
              'stock', 'shields', 'wing', 'foray', 'gather', 'cache',
              'shaft', 'room', 'frame', *IN_END, 'home')
    if checkpoint.stage in PRE_PORTAL or args.stage in ('iron', 'armor', 'eye'):
        allowed = {'reserve': ('iron', 'eye'), 'iron': ('armor',), 'armor': ('eye',)}
        check(args.stage in allowed.get(checkpoint.stage, ()), 'invalid pre-portal sequence', checkpoint.stage, args.stage)
    if args.stage == 'harvest':
        visited = {tag for tag, _ in checkpoint.data['travel']}
        check('farm' in visited and 'harvest' not in visited, 'harvest needs the first farm trip and an unused field')
    if args.stage == 'stock':
        visited = {tag for tag, _ in checkpoint.data['travel']}
        check('farm' in visited and 'stock' not in visited, 'stock needs an unused side branch after the farm')
    if args.stage == 'cache':
        visited = {tag for tag, _ in checkpoint.data['travel']}
        check('farm' in visited and 'cache' not in visited, 'cache requires a first visit after the farm')
    check((checkpoint.stage == 'stock') == (args.stage == 'shields'), 'stock must be followed by shields')
    check(args.stage != 'home' or checkpoint.stage in ('dragon', 'egg'), 'home requires a defeated dragon save')
    if args.stage in IN_END[1:]:
        previous = IN_END[IN_END.index(args.stage) - 1]
        check(checkpoint.stage == previous or args.stage == 'perch' and checkpoint.stage == 'island',
              'need the preceding End stage', previous)
    check(args.stage != 'end' or checkpoint.data['items'].get('ENDER_EYE', 0) >= 10,
          'need all ten collected eyes to reach the End')
    check(checkpoint.stage != 'wing' or args.stage == 'foray', 'leave the Nether via --stage foray')
    repeat = ((checkpoint.stage in ('foray', 'gather', 'cache') and args.stage in (
              'wing', 'foray', 'gather', 'mine', 'supplies', 'farm', 'harvest', 'stock'))
              or (checkpoint.stage == 'shields' and args.stage == 'harvest'))
    check(repeat or stages.index(args.stage) > stages.index(checkpoint.stage),
          'checkpoint already at or past requested stage', checkpoint.stage, args.stage)
    out = Path(tempfile.mkdtemp(prefix='survival-' + args.stage + '-', dir=args.out.resolve()))
    args.attempt.begin(out, args.stage, checkpoint)
    print('Resuming', checkpoint.root, 'in', out, flush=True)
    started = time.monotonic()
    with world(args, out, checkpoint.root) as bot:
        r = Route(bot, registry, blaze=args.stage == 'eye', pearls=args.stage == 'eye', resume=checkpoint)
        if checkpoint.stage == 'cache':
            from survival_cache import reopen
            reopen(r, checkpoint.data['cache'])
        if args.stage == 'iron':
            from survival_armor import extract
            extract(r)
        if args.stage == 'armor':
            from survival_armor import smith
            smith(r)
        if args.stage == 'stock':
            from survival_armor import restock
            r.rapid_pick_switch = getattr(args, 'rapid_pick_switch', False)
            restock(r)
            check(not r.rapid_pick_switch or hasattr(r, 'switched_pick'), 'rapid pick test missed wear 118')
        if args.stage == 'shields':
            from survival_armor import shields
            shields(r)
        if args.stage == 'cache':
            from survival_cache import deposit
            deposit(r)
        if args.stage == 'eye':
            r.gravel()
            r.portal()
            r.return_home(fortress=True)
        if checkpoint.stage == 'eye' and (args.stage == 'village' or
                                          not any(place == 'village' for place, _ in r.stops)):
            village(r)
        if args.stage in ('equipped', 'wing', 'foray', 'supplies', 'mine') and not r.pocket.total('SHIELD'):
            from survival_wing import equip
            walk(r, (39, 67, -14))
            equip(r)
        if args.stage in ('supplies', 'mine'):
            from survival_supplies import branch, fell, forge
            if checkpoint.stage != 'mine':
                fell(r)
                branch(r)
            if args.stage == 'supplies':
                forge(r)
        if args.stage in ('wing', 'foray'):
            foray(r, args.stage)
        if args.stage == 'gather':
            gather(r, args.eyes)
        if args.stage == 'farm':
            from survival_supplies import farm
            check(not any(place == 'farm' for place, _ in r.stops), 'farm already harvested')
            farm(r)
        if args.stage == 'harvest':
            from survival_supplies import harvest
            harvest(r)
        if args.stage in ('shaft', 'room', 'frame', 'end') and checkpoint.stage not in ('shaft', 'room'):
            prepare(r)
        if args.stage in ('room', 'frame', 'end') and checkpoint.stage != 'room':
            descend(r)
        if args.stage in ('frame', 'end'):
            fill_ring(r, args.stage == 'end')
        if args.stage == 'island':
            from survival_end import land
            land(r)
        if args.stage == 'crystal':
            from survival_spike import eastern
            eastern(r)
        if args.stage == 'perch':
            from survival_end import approach
            approach(r)
        if args.stage == 'dragon':
            from survival_end import fight
            fight(r)
        if args.stage == 'egg':
            from survival_end import collect_experience
            from survival_trophy import collect_egg
            collect_experience(r, checkpoint)
            collect_egg(r)
        if args.stage == 'home':
            from survival_end import return_home
            return_home(r, checkpoint)
    finish(r, checkpoint, out, args.stage, time.monotonic() - started, args.attempt)
    return out
