#!/usr/bin/env python3
"""Exercise player crafting, station menus and cross-release re-entry on a writable 774 listener."""
import argparse
import json
from pathlib import Path
import secrets
import shutil
import struct

from play393 import MAX_NBT_TAGS
from native_stations import REGION, Stations, click as menu_click, saved_region, saved_stations
from release_chunks import bounded, require
from release_gameplay import TARGETS, field_name, read_menu, read_stack, saved_inventory
from release_wire import list_command, offline_id, probe, replay
from run_native773 import RELEASE_PROTOCOL, TABLES, TARGET, captured_config, config_sections, profile_for
from run_native_mixed import connection, creative
from run_play393_dual import bounded_int, sha256_file, stop_process, tree_snapshot, write_json
from run_release_play import ROOT, check_status, free_ports, stage, start_backend, stop_host, wait_log
from verify_native773 import SOURCES, official
from viaproxy import check_java

VERSIONS = ('1.17', '1.17.1', '1.18', '1.18.1', '1.18.2', '1.19', '1.19.1', '1.19.2', '1.19.3', '1.19.4', '1.20', '1.20.1', '1.20.2', '1.20.3', '1.20.4', '1.20.5', '1.20.6', '1.21', '1.21.1',
            '1.21.2', '1.21.3', '1.21.4', '1.21.5', '1.21.6',
            '1.21.7', '1.21.8',
            '1.21.9', '1.21.10', '1.21.11',
            '26.1', '26.1.1', '26.1.2', '26.2', '26.3', '26.4')
# oak_log, oak_planks, birch_planks, stick, oak_button, iron_pickaxe. These
# are the numeric item IDs in the pinned server reports for each release.
ITEMS = {
    755: (101, 22, 24, 729, 611, 716),
    756: (101, 22, 24, 729, 611, 716),
    757: (101, 22, 24, 729, 611, 716),
    758: (101, 22, 24, 729, 611, 716),
    759: (104, 23, 25, 765, 634, 752),
    760: (104, 23, 25, 765, 634, 752),
    761: (106, 23, 25, 782, 644, 769),
    762: (109, 23, 25, 803, 658, 790),
    763: (110, 23, 25, 807, 662, 794),
    764: (110, 23, 25, 807, 662, 794),
    765: (131, 36, 38, 844, 683, 831),
    766: (132, 36, 38, 847, 684, 834),
    767: (132, 36, 38, 848, 684, 835),
    768: (134, 36, 38, 870, 698, 857),
    769: (134, 36, 38, 879, 707, 866),
    770: (134, 36, 38, 888, 714, 875),
    771: (134, 36, 38, 905, 715, 892), 772: (134, 36, 38, 905, 715, 892),
    773: (134, 36, 38, 946, 751, 933), 774: (134, 36, 38, 946, 751, 933),
    775: (134, 36, 38, 947, 752, 934), 776: (161, 63, 65, 974, 779, 961),
    777: (163, 63, 65, 1060, 858, 1047), 778: (175, 75, 77, 1083, 881, 1070),
}


def click(protocol, state, slot, button=0, mode=0, *, carried=None, changed=()):
    return menu_click(protocol, 0, state, slot, button, mode, carried=carried, changed=changed)


class Pocket:
    """One outstanding click at a time. Validate every slot and the cursor before advancing."""
    target = TARGETS[0]

    def __init__(self, profile, readback):
        self.profile, self.readback = profile, readback
        self.p = profile.protocol
        self.state = self.old_state = None
        self.delta, self.waiting, self.awaiting_list = {}, True, False
        self.offhand = 0
        self.stage = 'reload' if readback else 'start'
        log, oak, birch, stick, button, pick = ITEMS[self.p]
        self.slots = {
            'start': {36: (1, 64), 37: (pick, 1)},
            'seed': {36: (log, 2), 37: (birch, 4)},
            'out': {36: (log, 2), 9: (birch, 4)},
            'back': {36: (log, 2), 37: (birch, 4)},
            'logs': {0: (oak, 4), 2: (log, 2), 37: (birch, 4)},
            'take': {0: (oak, 4), 2: (log, 1), 37: (birch, 4)},
            'stale': {0: (oak, 4), 2: (log, 1), 37: (birch, 4)},
            'put': {0: (oak, 4), 2: (log, 1), 36: (oak, 4), 37: (birch, 4)},
            'batch': {36: (oak, 8), 37: (birch, 4)},
            'planks': {0: (button, 1), 2: (oak, 8), 37: (birch, 4)},
            'sticks': {0: (stick, 4), 2: (oak, 8), 4: (birch, 4)},
            'finish': {0: (button, 1), 2: (oak, 4), 44: (stick, 16)},
            'reload': {36: (oak, 4), 44: (stick, 16)},
        }
        self.cursor = (oak, 4)

    def observe(self, kind, data, row):
        cb = self.profile.cb
        if self.awaiting_list:
            return  # the close response is checked in the save and the next login
        phase = self.stage
        cursor = kind == cb.get('SET_CURSOR_ITEM')
        if self.p < 768 and kind == cb['CONTAINER_SET_SLOT'] and data.data[data.offset:data.offset + 1] == b'\xff':
            require(data.unpack('>b')[0] == -1 and (self.p == 755 or data.varint() == 0) and data.unpack('>h')[0] == -1,
                    'unexpected old cursor slot')
            cursor = True
        if kind == cb['CONTAINER_SET_SLOT'] and not cursor:
            require(self.waiting and phase in ('start', 'reload', 'out', 'back'), f'{phase} unexpected differential packet')
            require(data.varint() == 0, 'wrong player inventory ID')
            state = None if self.p == 755 else bounded(data, 32767, 'inventory revision')
            if not self.delta:
                require(self.p == 755 or state != self.state, 'stale slot packet')
                self.state = state
            slot = data.unpack('>h')[0]
            if phase in ('start', 'reload'):
                require(self.offhand < 2 and slot == 45 and read_stack(data, self.p, [MAX_NBT_TAGS]) is None,
                        'expected the initial empty offhand update')
                data.finish()
                self.offhand += 1
                row['revisions'].append(['offhand', self.state])
                self.waiting = self.offhand < 2
                return
            require(state == self.state and slot in (9, 37) and slot not in self.delta, 'invalid slot update')
            self.delta[slot] = read_stack(data, self.p, [MAX_NBT_TAGS])
            data.finish()
            return
        if cursor:
            require(phase in ('out', 'back') and self.waiting and read_stack(data, self.p, [MAX_NBT_TAGS]) is None,
                    f'{phase} unexpected cursor')
            data.finish()
            require(self.delta == {k: self.slots[phase].get(k) for k in (9, 37)}, f'{phase} wrong deltas {self.delta}')
            self.delta.clear()
        elif kind == cb['CONTAINER_SET_CONTENT']:
            require(self.waiting and phase not in ('out', 'back'), f'{phase} unexpected full snapshot')
            cursor = self.cursor if phase in ('take', 'stale') else None
            state, slots = read_menu(data, self.p, 0, 46, expected_carried=cursor)
            present = {k: item for k, item in enumerate(slots) if item is not None}
            require(self.slots[phase] == present, f'{phase}: expected {self.slots[phase]}, got {present}')
            require(self.p == 755 or state != self.state, f'{phase} stale grid')
            self.state = state
        else:
            return
        row.setdefault('revisions', []).append(['outside' if self.p == 755 and phase == 'stale' else phase, self.state])
        self.waiting = phase in ('start', 'reload')

    def step(self, wire, chunk, row, timestamp):
        if self.waiting or self.awaiting_list:
            return
        sb = self.profile.sb
        phase, state = self.stage, self.state
        if phase in ('reload', 'finish'):
            if phase == 'finish':
                wire.send(sb['CONTAINER_CLOSE'], b'\0')
            wire.send(*list_command(self.profile, timestamp))
            self.awaiting_list = True
            return
        if phase == 'start':
            for slot, (item, count) in self.slots['seed'].items():
                wire.send(sb['SET_CREATIVE_MODE_SLOT'], struct.pack('>h', slot) + creative(item, count, self.p)[2:])
        if phase == 'logs':
            self.old_state = state
        next_phase, slot, button, mode = {
            'start': ('seed', 0, 0, 0), 'seed': ('out', 9, 1, 2), 'out': ('back', 9, 1, 2),
            'back': ('logs', 2, 0, 2), 'logs': ('take', 0, 0, 0), 'take': ('stale', 0, 0, 0),
            'stale': ('put', 36, 0, 0), 'put': ('batch', 0, 0, 1), 'batch': ('planks', 2, 0, 2),
            'planks': ('sticks', 4, 1, 2), 'sticks': ('finish', 0, 0, 1)
        }[phase]
        revision = 32767 if phase == 'start' else self.old_state if phase == 'take' else state
        if self.p == 755 and phase in ('start', 'take'):
            slot = 99  # no menu revision in the original 1.17 packet
        changed = [(slot, self.slots[next_phase].get(slot)) for slot in (9, 37)] if next_phase in ('out', 'back') else []
        if slot == 99:
            changed = [(99, None)]
        carried = self.cursor if next_phase in ('take', 'stale') else None
        wire.send(sb['CONTAINER_CLICK'], click(self.p, revision, slot, button, mode, carried=carried, changed=changed))
        self.stage, self.waiting = next_phase, True


# bowl, brown mushroom, red mushroom, oxeye daisy, suspicious stew,
# suspicious_stew_effects component. The oxeye daisy gives regeneration
# for 140 ticks. Effect IDs were one-based before 1.20.2.
STEW_IDS = {
    755: (730, 187, 188, 182, 1033, 'Effects'),
    756: (730, 187, 188, 182, 1033, 'Effects'),
    757: (730, 187, 188, 182, 1034, 'Effects'),
    758: (730, 187, 188, 182, 1034, 'Effects'),
    759: (766, 197, 198, 192, 1079, 'Effects'),
    760: (766, 197, 198, 192, 1079, 'Effects'),
    761: (783, 201, 202, 196, 1113, 'Effects'),
    762: (804, 210, 211, 204, 1138, 'Effects'),
    763: (808, 212, 213, 205, 1144, 'Effects'),
    764: (808, 212, 213, 205, 1144, 'effects'),
    765: (845, 233, 234, 226, 1183, 'effects'),
    766: (848, 234, 235, 227, 1190, 32),
    767: (799, 234, 235, 227, 1193, 32),
    768: (821, 241, 242, 234, 1234, 42),
    769: (830, 243, 244, 236, 1244, 42),
    770: (839, 247, 248, 240, 1255, 44),
    771: (856, 247, 248, 240, 1274, 44), 772: (856, 247, 248, 240, 1275, 44),
    773: (892, 247, 248, 240, 1323, 44), 774: (892, 247, 248, 240, 1340, 51),
    775: (893, 248, 249, 241, 1341, 53), 776: (920, 275, 276, 268, 1371, 53),
    777: (1006, 317, 318, 310, 1492, 55), 778: (1029, 329, 330, 322, 1518, 56),
}
MUSHROOM_STEW = {755: 731, 756: 731, 757: 731, 758: 731, 759: 767, 760: 767, 761: 784, 762: 805, 763: 809, 764: 809, 765: 846, 766: 849, 767: 849, 768: 871, 769: 880,
                 770: 889, 771: 906, 772: 906, 773: 947, 774: 947,
                 775: 948, 776: 975, 777: 1061, 778: 1084}


def saved_stew(data, key=b'minecraft:suspicious_stew_effects'):
    require(data.unpack('>B')[0] == 9 and field_name(data) == key and
            data.unpack('>Bi') == (10, 1), 'missing or extra stew effects')
    value = {}
    while kind := data.unpack('>B')[0]:
        key = field_name(data)
        require(key not in value and (kind, key) in ((8, b'id'), (3, b'duration')), 'invalid effect field')
        value[key] = field_name(data) if kind == 8 else data.unpack('>i')[0]
    require(value == {b'id': b'minecraft:regeneration', b'duration': 140} and data.unpack('>B')[0] == 0,
            'missing, extra or changed stew components')
    return value


class Stew:
    target = TARGETS[0]

    def __init__(self, profile, readback):
        self.profile, self.p, self.readback = profile, profile.protocol, readback
        self.items = STEW_IDS[self.p]
        self.state, self.next_step = None, 0
        self.offhand = 0
        self.waiting, self.awaiting_list = True, False

    def observe(self, kind, data, row):
        cb = self.profile.cb
        if self.awaiting_list:
            return
        if kind == cb['CONTAINER_SET_SLOT']:
            require(self.next_step == 0 and self.offhand < 2 and data.varint() == 0, 'unexpected slot change')
            delta = None if self.p == 755 else bounded(data, 32767, 'offhand revision')
            require((self.p == 755 or self.state is not None and self.state != delta) and data.unpack('>h')[0] == 45 and
                    data.varint() == 0, 'unexpected offhand stack')
            data.finish()
            self.state = delta
            self.offhand += 1
            self.waiting = self.offhand < 2
        elif kind == cb['CONTAINER_SET_CONTENT']:
            step = self.next_step
            require(self.waiting and data.varint() == 0, 'wrong stew inventory')
            state = None if self.p == 755 else bounded(data, 32767, 'stew menu revision')
            size = data.unpack('>h')[0] if self.p == 755 else data.varint()
            require((self.p == 755 or state != self.state) and size == 46, 'stale or incomplete menu')
            self.state = state
            if self.readback or step == 6:
                expected = {36: (self.items[4], 1)}
            elif not step:
                expected = {36: (1, 64), 37: (ITEMS[self.p][-1], 1)}
            else:
                require(1 <= step <= 5, 'invalid stew stage')
                expected = {i + 1 if i < step - 1 else i + 36: (item, 1)
                            for i, item in enumerate(self.items[:4])}
                if step == 4:
                    # Three ingredients already make a plain mushroom stew. A flower
                    # must replace that preview without paying either recipe yet.
                    expected[0] = (MUSHROOM_STEW[self.p], 1)
                elif step == 5:
                    expected[0] = (self.items[4], 1)
            for slot in range(46):
                if self.p < 766:
                    present = data.unpack('>B')[0]
                    require(present <= 1, 'bad NBT stack flag')
                    item = data.varint() if present else None
                    count = data.unpack('>b')[0] if present else 0
                    require(not present or count > 0, 'bad NBT stack count')
                else:
                    count = data.varint()
                    item = data.varint() if count else None
                require(((item, count) if count else None) == expected.get(slot),
                        f'step {step} slot {slot}: expected {expected.get(slot)}, saw {(item, count)}')
                if self.p < 766 and count:
                    if item in (self.items[4], ITEMS[self.p][-1]):
                        require(data.unpack('>B')[0] == 10, 'missing NBT stack')
                        if self.p < 764:
                            require(field_name(data) == b'', 'named NBT root must have an empty name')
                    if item == self.items[4]:
                        effect = 10 if self.p < 764 else 9
                        if self.p < 764:
                            require(data.unpack('>B')[0] == 9 and field_name(data) == b'Effects' and
                                    data.unpack('>BiB') == (10, 1, 1) and field_name(data) == b'EffectId' and
                                    data.unpack('>BB') == (effect, 3) and field_name(data) == b'EffectDuration' and
                                    data.unpack('>iBB') == (140, 0, 0), 'wrong legacy stew NBT')
                        else:
                            saved_stew(data, b'effects')
                        row.setdefault('stew', []).append([step, slot, item, self.items[5], effect, 140])
                    elif item == ITEMS[self.p][-1]:
                        require(data.unpack('>B')[0] == 3 and field_name(data) == b'Damage'
                                and data.unpack('>iB') == (0, 0), 'unexpected pickaxe default NBT')
                    else:
                        require(data.unpack('>B')[0] == 0, 'unexpected ingredient NBT')
                elif item == self.items[4]:
                    values = [data.varint() for _ in range(6)]
                    require(values == [1, 0, self.items[5], 1, 9, 140], f'bad stew patch {values}')
                    row.setdefault('stew', []).append([step, slot, item, self.items[5], 9, 140])
                elif count:
                    require(data.varint() == 0 and data.varint() == 0, 'unexpected ingredient components')
            if self.p != 755:
                require(data.varint() == 0, 'unexpected stew cursor')
            data.finish()
            row.setdefault('revisions', []).append([step, state])
            self.waiting = step == 0

    def step(self, wire, chunk, row, timestamp):
        if self.waiting or self.awaiting_list:
            return
        sb = self.profile.sb
        step = self.next_step
        if self.readback or step == 6:
            if not self.readback:
                wire.send(sb['CONTAINER_CLOSE'], b'\0')
            wire.send(*list_command(self.profile, timestamp))
            self.awaiting_list = True
            return
        if not step:
            for i, item in enumerate(self.items[:4]):
                wire.send(sb['SET_CREATIVE_MODE_SLOT'], struct.pack('>h', 36 + i) + creative(item, 1, self.p)[2:])
            wire.send(sb['CONTAINER_CLICK'], click(self.p, 32767, 99, changed=[(99, None)]) if self.p == 755
                      else click(self.p, 32767, 0))
        elif step <= 4:
            wire.send(sb['CONTAINER_CLICK'], click(self.p, self.state, step, step - 1, 2))
        else:
            wire.send(sb['CONTAINER_CLICK'], click(self.p, self.state, 0, 0, 2))
        self.waiting = True
        self.next_step += 1


def read_saved(path, stew):
    if stew:
        inventory = saved_inventory(path, components=saved_stew)
        require(set(inventory) == {0} and inventory[0][b'id'] == b'minecraft:suspicious_stew' and
                inventory[0][b'count'] == 1 and b'components' in inventory[0], 'wrong saved stew or ingredients')
        return sha256_file(path)
    inventory = saved_inventory(path)
    items = {slot: (stack[b'id'], stack[b'count']) for slot, stack in inventory.items()}
    require(items == {0: (b'minecraft:oak_planks', 4), 8: (b'minecraft:stick', 16)}, f'invalid saved items: {items}')
    return sha256_file(path)


def versions_for(tables):
    return tuple(v for v in VERSIONS if RELEASE_PROTOCOL[v] == 774 or RELEASE_PROTOCOL[v] in tables)


def variants(readback, versions):
    for index, release in enumerate(versions):
        target = versions[(index + len(versions) // 2) % len(versions)] if readback else release
        require(not readback or RELEASE_PROTOCOL[release] != RELEASE_PROTOCOL[target], 'test must switch protocols')
        yield f'Bag{index}', target


class SeparateCursor:
    """1.17 carries the authoritative cursor in a second Set Slot frame."""
    def __init__(self, game):
        self.game = game
        self.pending = False

    def __getattr__(self, key):
        return getattr(self.game, key)

    def observe(self, kind, data, row):
        cb = self.profile.cb
        if self.pending:
            require(kind == cb['CONTAINER_SET_SLOT'] and data.unpack('>bh') == (-1, -1),
                    'missing separate cursor after 1.17 menu')
            actual = read_stack(data, 755, [MAX_NBT_TAGS])
            data.finish()
            require(actual == self.expected, f'wrong 1.17 cursor {actual} != {self.expected}')
            row.setdefault('cursor_frames', []).append(list(actual) if actual else None)
            self.pending = False
            return
        if kind == cb['CONTAINER_SET_CONTENT'] and not self.awaiting_list:
            self.pending = True
            phase = getattr(self.game, 'stage', None)
            self.expected = self.game.planks if phase == 'cursor' else (
                self.game.cursor if isinstance(self.game, Pocket) and phase in ('take', 'stale') else None)
        self.game.observe(kind, data, row)

    def step(self, *args):
        if not self.pending:
            self.game.step(*args)


def scenario(profile, readback, role, players, stew, stations):
    if stations:
        game = Stations(profile, readback, int(role[3:]), players, ITEMS[profile.protocol])
    else:
        game = (Stew if stew else Pocket)(profile, readback)
    return SeparateCursor(game) if profile.protocol == 755 else game


def saved_result(path, readback, role, stew, stations):
    if stations:
        return saved_stations(path, int(role[3:]), readback)
    return read_saved(path, stew)


def session(tables, folder, row, readback, role, release, nonce, log, stew, stations=False):
    protocol = RELEASE_PROTOCOL[release]
    profile = profile_for(tables.get(protocol, tables[773]), release)
    player = role + nonce
    trace = folder / (role + '.bin.gz')
    data = folder / (role + '.dat')
    core = release if protocol >= 766 and readback and TARGET.get(protocol) == release else None
    require(row['username'] == player and row['uuid'] == str(offline_id(player)) and
            row['protocol'] == protocol and row['release'] == release and row['pass'] and
            row['trace_sha256'] == sha256_file(trace) and
            row['saved'] == saved_result(data, readback, role, stew, stations) and
            row['status']['advertised_protocol'] == protocol and
            row['status']['ping_sent'] == row['status']['pong_received'], 'wrong session or file digest')
    if protocol in tables:
        section = config_sections(tables[protocol] / TABLES[protocol][0], protocol)
        require(captured_config(trace, protocol) == section[bool(core)], 'wrong CONFIG registry and tag frames')
    game = scenario(profile, readback, role, len(versions_for(tables)), stew, stations)
    outcome = replay(trace, profile, row, game=game, known_core=core)
    require(all(row.get(k) == val for k, val in json.loads(json.dumps(outcome)).items()), 'live vs replay mismatch')
    conn = connection(log, row)
    require(f'[net] playerdata conn={conn} save uuid={row["uuid"]} name="{player}"' in log, 'missing player save')
    if stations:
        require(len(row['screens']) == (1 if readback else 2), 'missing station menu')
        local = log[log.index(f'[net] play conn={conn} player registry:'):]
        local = local[:local.index(f'[net] conn={conn} play stats:')]
        chest, table = (','.join(map(str, point)) for point in (game.target, game.table))
        expected = (f'container click committed: window={row["screens"][-1][0]} slot={game.slot} '
                    'mode=2 changes=2 cursor_after=0')
        require(local.count('container click committed:') == 1 and expected in local and
                f'play conn={conn} chest GUI: hit=({chest})' in local,
                'missing authoritative chest swap')
        if not readback:
            require(f'play conn={conn} crafting GUI: hit=({table})' in local and
                    f'slot=37 (menu) count={game.owner + 1} itemId=1240 -> applied' in local,
                    'missing backend workbench or nether star')
    elif not readback:
        events = [line for line in log.splitlines() if f'play conn={conn} Window Click(' in line]
        if protocol == 755:
            require(sum('slot=99 ' in line and 'result=rejected reason=prediction-slot-outside-window' in line
                        for line in events) == (1 if stew else 2), 'wrong 1.17 outside-window rejection')
        else:
            require(sum('result=rejected reason=stale-state' in l for l in events) == (1 if stew else 2),
                    'stale rejection mismatch')
        require(sum('Set Slot(0x14) x2' in l for l in events) == (0 if stew else 2),
                'missing differential updates')
    return trace, bool(core)


def archive(tables, out, report):
    require(report['schema'] == 'astrium.direct-pocket.v1' and report['source_unchanged'] and
            report['tables'] == {str(p): TABLES[p][1] for p in tables}, 'wrong pocket archive')
    versions = versions_for(tables)
    traces = {version: [] for version in versions}
    stations = report.get('stations', False)
    require(not (stations and report.get('stew')), 'ambiguous station archive')
    for readback, label in enumerate(('craft', 'restart')):
        phase = report[label]
        folder = out / label
        log_path = folder / 'host.log'
        log = log_path.read_text('utf-8', errors='replace')
        require(phase['shutdown']['exit_code'] == 0 and phase['shutdown']['stopped'] and
                phase['log'] == sha256_file(log_path) and len(phase['sessions']) == len(versions), 'incomplete phase')
        if stations:
            require(phase['region'] == saved_region(folder, len(versions), readback), 'changed physical chest')
        for role, release in variants(readback, versions):
            row = phase['sessions'][role]
            traces[release].append(session(tables, folder, row, readback, role, release, report['nonce'], log,
                                           report.get('stew', False), stations))
    return traces

def stock(args, traces, tables, out, paired=None):
    destination = args.stock_out.resolve()
    require(args.references and args.java and args.java25, 'expected references and both Java runtimes')
    for source in (*tables.values(), args.references, out):
        require(not destination.is_relative_to(source.resolve(strict=True)), 'output inside inputs')
    if paired is not None:
        require(not destination.is_relative_to(paired), 'output inside paired archive')
    destination.mkdir(parents=True)
    runtimes = {773: check_java(args.java), 775: check_java(args.java25)}
    results = {'schema': 'astrium.direct-pocket.stock.v1', 'source': sha256_file(out / 'report.json'),
               'stock': {}, 'pass': False}
    if paired is not None:
        results.update(schema='astrium.direct-pocket.stock-pair.v1', stew_source=sha256_file(paired / 'report.json'))
    expected_sessions = 4 if paired is not None else 2
    expected_inventories = 20 if paired is not None else 8 if args.stew else 12
    try:
        for release, pairs in traces.items():
            protocol = RELEASE_PROTOCOL[release]
            if protocol == 774:
                continue  # The unadapted sessions are covered by the Python replay.
            java, version = runtimes[773 if protocol <= 773 else 775]
            count = sum(int(core) for _, core in pairs)
            values = official(java, args.references, release, [path for path, _ in pairs], destination,
                              expected=(expected_sessions - count, count, 0))
            require(values['inventories'] == expected_inventories, 'missing stock full snapshots')
            results['stock'][release] = dict(values, java=version, adapter_sha256=sha256_file(SOURCES[protocol]))
            print(f'PASS {release} stock frames={values["frames"]} inventories={values["inventories"]}', flush=True)
        results['pass'] = True
    finally:
        write_json(destination / 'report.json', results)


def run(args):
    out = args.out.resolve()
    tables = {p: path.resolve(strict=True) for p in TABLES if (path := getattr(args, f'tables{p}'))}
    versions = versions_for(tables)
    paired = getattr(args, 'paired_stew', None)
    require(paired is None or (args.replay and not args.stew and not args.stations and args.stock_out),
            '--paired-stew needs a wood --replay and --stock-out')
    if args.replay:
        report = json.loads((out / 'report.json').read_text('utf8'))
        require(report['pass'] and report.get('stew', False) == args.stew and
                report.get('stations', False) == args.stations, 'failed source or incorrect scenario')
        traces = archive(tables, out, report)
        if paired is not None:
            # Reuse the pinned stock JVM for the same release across both
            # archived scenarios. Each trace still gets a fresh registry
            # negotiation, PLAY sequence and complete section decoding.
            paired = paired.resolve(strict=True)
            other = json.loads((paired / 'report.json').read_text('utf8'))
            require(other['pass'] and other['stew'] and
                    all(other[field] == report[field] for field in ('source', 'host', 'bridge', 'tables')),
                    'paired recordings use different builds or incomplete fixtures')
            second = archive(tables, paired, other)
            for release, files in traces.items():
                require(len(files) == len(second[release]) == 2, 'missing craft/restart pair')
                files.extend(second[release])
        print('PASS pocket grid offline replay', flush=True)
        if args.stock_out:
            stock(args, traces, tables, out, paired)
        return
    require(all((args.host, args.classes, args.demo, args.world)) and not args.stock_out, 'need live host inputs')
    for source in (*tables.values(), args.world, args.classes, args.demo, args.host.parent):
        require(not out.is_relative_to(source.resolve(strict=True)), 'output inside inputs')
    before = tree_snapshot(args.world)
    out.mkdir(parents=True)
    nonce, port = secrets.token_hex(3), free_ports()[0]
    admin, motd = 'Ctl' + nonce, 'Pockets' + nonce
    native = profile_for(tables[773], '1.21.11')
    server = stage(args, out, admin, port, motd)
    world = server / 'world'
    require(tree_snapshot(world)['sha256_manifest'] == before['sha256_manifest'], 'world copy mismatch')
    report = {'schema': 'astrium.direct-pocket.v1', 'nonce': nonce, 'stew': args.stew, 'stations': args.stations,
              'source': before, 'host': sha256_file(args.host),
              'bridge': sha256_file(args.host.with_name('mcchajian_bridge.dll')), 'pass': False,
              'tables': {str(p): TABLES[p][1] for p in tables}}
    host = None
    try:
        for readback, label in enumerate(('craft', 'restart')):
            folder = out / label
            folder.mkdir()
            log = folder / 'host.log'
            phase = report[label] = {'sessions': {}}
            host = start_backend(args, server, port, log, len(versions) + 1, compatibility=tables)
            wait_log(log, '[host] holding for ', host, args.startup_timeout)
            for role, release in variants(readback, versions):
                protocol = RELEASE_PROTOCOL[release]
                profile = profile_for(tables.get(protocol, tables[773]), release)
                core = release if protocol >= 766 and readback and TARGET.get(protocol) == release else None
                player = role + nonce
                path = folder / (role + '.bin.gz')
                status = check_status(port, protocol, motd)
                game = scenario(profile, readback, role, len(versions), args.stew, args.stations)
                row = phase['sessions'][role] = probe(port, profile, player, args.timeout, path,
                                                     game=game, known_core=core)
                require(row['wire_pass'], f'{role} {release}: {row.get("error")}, stages={row.get("revisions")}')
                log_text = wait_log(log, f'unregister player "{player}"', host, 12)
                conn = connection(log_text, row)
                wait_log(log, f'[net] close conn={conn}\n', host, 12)
                data = folder / (role + '.dat')
                shutil.copy2(world / 'playerdata' / (row['uuid'] + '.dat'), data)
                row.update(status=status, saved=saved_result(data, readback, role, args.stew, args.stations),
                           trace_sha256=sha256_file(path))
                row['pass'] = True
                print('PASS', label, role, release, flush=True)
            stop_host(host, port, motd, admin, native)
            phase['shutdown'] = stop_process(host, 'Astrium')
            host = None
            phase['log'] = sha256_file(log)
            if args.stations:
                shutil.copy2(world / 'region' / REGION, folder / REGION)
                phase['region'] = saved_region(folder, len(versions), readback)
        report['source_unchanged'] = tree_snapshot(args.world) == before
        archive(tables, out, report)
        report['pass'] = True
        print(f'PASS {len(versions)} releases crafted, restarted and switched releases with offline replay')
    finally:
        if host:
            report['cleanup'] = stop_process(host, 'Astrium')
        report['source_unchanged'] = tree_snapshot(args.world) == before
        report['pass'] &= report['source_unchanged']
        write_json(out / 'report.json', report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for p in TABLES:
        parser.add_argument(f'--tables{p}', type=Path, required=p >= 773)
    for path in ('host', 'classes', 'demo', 'world', 'references', 'java', 'java25', 'stock-out'):
        parser.add_argument('--' + path, type=Path)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--deps-cp', type=Path, default=ROOT / 'tools/codegen/deps-cp.txt')
    parser.add_argument('--timeout', type=bounded_int(10, 180), default=30)
    parser.add_argument('--startup-timeout', type=bounded_int(30, 300), default=120)
    parser.add_argument('--replay', action='store_true')
    scenarios = parser.add_mutually_exclusive_group()
    scenarios.add_argument('--stew', action='store_true', help='craft and persist a component-bearing suspicious stew')
    scenarios.add_argument('--stations', action='store_true', help='craft at a workbench and share a physical chest')
    parser.add_argument('--paired-stew', type=Path, help='replay both recorded scenarios in one stock JVM per release')
    run(parser.parse_args())
