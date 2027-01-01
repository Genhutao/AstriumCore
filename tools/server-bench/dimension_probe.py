#!/usr/bin/env python3
"""B2 protocol probe: multi-dimension (overworld / the_nether / the_end) + nether portal.

Coverage (fixture world copy, 20 tps):
  * `/setblock`/`/fill` obsidian 2x3 frame; flint_and_steel -> nether_portal blocks
    (Block Update 0x08 + host log PORTAL IGNITED);
  * stand in portal ~4 s -> Respawn(0x50) dimension "minecraft:the_nether", type 3;
    Sync Position at destination portal; full 25-chunk batch from DIM-1 store
    (real worldgen terrain chunk payloads, not empty);
  * place a stone block while in the nether (conn-thread TLS routes to DIM-1 store);
    overworld at same coords stays air (`/execute unless block ... stone`);
  * `/execute if dimension` reports the player's real dimension; `/execute in
    <the_nether> run setblock`, direct fill, masked clone, remote updates, portal return
    and restart verify independent state and packet routing in all dimensions;
  * `/execute in minecraft:the_end run tp` -> Respawn the_end (type 2) + 49 chunks
    from DIM1 worldgen; `/execute in minecraft:overworld run tp` -> back overworld;
  * portal return overworld -> the_nether reuses the existing nether portal;
  * disconnect in nether: dirty DIM-1 region written (`[worldsave] region 写回 dim=1`),
    playerdata Dimension=the_nether; restart host on the saved world: Join Game
    dimension is the_nether (type 3), 49 chunks load from DIM-1 region.
"""
from __future__ import annotations

import argparse
import gzip
import math
import shutil
import struct
import sys
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import Bot, free_port, item_id, nbt_texts, offline_uuid, vi
from container_round2_probe import start_host, connect, find_region, read_vi, wait_join_settled
from host_readiness import wait_for_host
from enchanting_probe import Checks

FLINT = item_id('FLINT_AND_STEEL')
STONE = item_id('STONE')
SEQ = 10


def texts_since(bot, start):
    texts = []
    for p in bot.packets[start:]:
        if p[0] in (0x77, 0x3F, 0x21):
            texts.extend(nbt_texts(p[1]))
    return ' | '.join(texts)


def run_cmd(bot, cmd, expect=None, timeout=3.0):
    st = len(bot.packets)
    bot.command(cmd)
    end = time.time() + timeout
    joined = ''
    while time.time() < end:
        joined = texts_since(bot, st)
        if expect is None or expect in joined:
            return joined
        time.sleep(0.04)
    return joined


def command_edit_wire(bot, start, pos):
    """Read the marker from every applicable dimension chunk, including the restart batch."""
    from worldgen_probe import parse_chunk_payload, section_state
    x, y, z = pos
    states = []
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x2C and struct.unpack_from('>ii', body) == (x >> 4, z >> 4):
            parsed = parse_chunk_payload(body, decode_blocks=True, section_count=16)
            states.append(section_state(parsed, y >> 4, y & 15, z & 15, x & 15))
    return states


def command_edit_checks(bot, ck, phase, commands):
    for label, command, fragment in commands:
        reply = run_cmd(bot, command, fragment, 2.0)
        ck.check('dim.command_edit.' + phase + '.' + label, fragment in reply, reply[:180])


def command_edit_update(bot, ck, phase, start, pos):
    from command_probe import decode_block_updates
    deadline = time.monotonic() + 1.0
    updates = decode_block_updates(bot.packets, start)
    while pos not in updates and time.monotonic() < deadline:
        time.sleep(0.04)
        updates = decode_block_updates(bot.packets, start)
    state = updates.get(pos, 0)
    ck.check('dim.command_edit.' + phase + '.broadcast', state > 0, str(updates)[:180])
    return state


def saved_command_containers(ck, world, phase, nether_count, end_count):
    """Inspect a chunk with no block changes on the second run. Only Items make it dirty."""
    from world_region_scan import read_region_payloads, _chunk_nbt_from_payload
    expected = {
        '': [{'Slot': 0, 'id': 'minecraft:bread', 'count': 7}],
        'DIM-1': [{'Slot': 0, 'id': 'minecraft:apple', 'count': nether_count,
                   'components': {'minecraft:custom_data': {'marker': 31}}},
                  {'Slot': 1, 'id': 'minecraft:conduit', 'count': 1}],
        'DIM1': [{'Slot': 0, 'id': 'minecraft:iron_ingot', 'count': end_count}],
    }
    for folder, wanted in expected.items():
        region = world / folder / 'region' / 'r.0.0.mca'
        payload = read_region_payloads(region).get((1, 1)) if region.is_file() else None
        entities = _chunk_nbt_from_payload(payload).get('block_entities', []) if payload else []
        matches = [e for e in entities if (e.get('x'), e.get('y'), e.get('z')) == (20, 219, 20)]
        staged = [e for e in entities if (e.get('x'), e.get('y'), e.get('z')) == (28, 235, 22)]
        if folder:
            stacks = [{'Slot': 1, 'id': 'minecraft:apple', 'count': 9 if folder == 'DIM-1' else 4,
                       'components': {'minecraft:custom_data': {'marker': 52}}},
                      {'Slot': 3, 'id': 'minecraft:stone', 'count': 2,
                       'components': {'probe:opaque': 'keep-me'}}]
            intact = len(staged) == 1 and staged[0].get('probe:extra') == 'kept' \
                and staged[0].get('Items') == stacks and staged[0].get('id') == 'minecraft:barrel'
        else:
            intact = not staged
        ck.check('dim.template_file.' + phase + '.' + (folder or 'overworld'), intact, str(staged)[:330])
        ck.check('dim.container_file.' + phase + '.' + (folder or 'overworld'),
                 len(matches) == 1 and matches[0].get('id') == 'minecraft:barrel'
                 and matches[0].get('Items') == wanted, str(matches)[:270])


def parse_respawn(body):
    dim_type, off = read_vi(body, 0)
    n, off = read_vi(body, off)
    name = body[off:off + n].decode('utf-8', 'replace')
    return dim_type, name


def parse_sync_pos(body):
    tid, off = read_vi(body, 0)
    x, y, z = struct.unpack('>ddd', body[off:off + 24])
    return tid, x, y, z


def parse_block_update(body):
    packed = struct.unpack('>q', body[:8])[0]
    state, off = read_vi(body, 8)
    x = packed >> 38
    z = (((packed >> 12) & 0x3ffffff) ^ 0x2000000) - 0x2000000
    y = ((packed & 0xfff) ^ 0x800) - 0x800
    return (x, y, z), state


def parse_join_dim(body):
    off = 4 + 1
    cnt, off = read_vi(body, off)
    for _ in range(cnt):
        n, off = read_vi(body, off)
        off += n
    for _ in range(3):
        _, off = read_vi(body, off)
    off += 3
    dim_type, off = read_vi(body, off)
    n, off = read_vi(body, off)
    return dim_type, body[off:off + n].decode('utf-8', 'replace')


def find_packet(bot, start, pid):
    for p in bot.packets[start:]:
        if p[0] == pid:
            return p
    return None


def wait_packet(bot, start, pid, timeout=7.0):
    end = time.time() + timeout
    while time.time() < end:
        p = find_packet(bot, start, pid)
        if p is not None:
            return p
        time.sleep(0.05)
    return None


def dim_switch_info(bot, start):
    """Return (respawn, sync_pos, chunk_sizes) for the first dimension switch after start."""
    resp = wait_packet(bot, start, 0x50, 7.0)
    if resp is None:
        return None, None, []
    dim_type, name = parse_respawn(resp[1])
    time.sleep(0.9)
    sync = None
    for p in bot.packets[start:]:
        if p[0] == 0x46:
            sync = parse_sync_pos(p[1])
            break
    sizes = [len(p[1]) for p in bot.packets[start:] if p[0] == 0x2C]
    return (dim_type, name), sync, sizes


def move(bot, x, y, z):
    bot.send(0x1D, struct.pack('>dddB', x, y, z, 1))


def hold(bot, slot):
    bot.send(0x34, struct.pack('>h', slot))
    time.sleep(0.3)


def biome_cells(bot, start=0, x=0, y=80, z=0):
    """Decode every visible copy of this cell in a 16-section DIM-1 or DIM1 packet."""
    from worldgen_probe import parse_chunk_payload
    values = []
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x2C and struct.unpack_from('>ii', body) == (x >> 4, z >> 4):
            sections = parse_chunk_payload(body, decode_blocks=False, section_count=16)['sections']
            cell = ((y & 15) >> 2) * 16 + (z & 12) + ((x & 15) >> 2)
            values.append(sections[y >> 4]['biomes'][cell])
    return values


def run(host, region, out, args, ck):
    out = out.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    world = out / 'world'
    shutil.copytree(region, world / 'region')
    for name in ('level.dat', 'data'):
        src = region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    from heavy_join_probe import write_place_template_pack
    from template_fixture import write_container_templates
    write_place_template_pack(world)
    write_container_templates(world)
    ops = out / 'ops.json'
    ops.write_text('[{"uuid": "%s", "name": "ProbeA", "level": 4, '
                   '"bypassesPlayerLimit": false}]'
                   % uuid.UUID(bytes=offline_uuid('ProbeA')), encoding='utf8')
    classes = args.classes or f'{ROOT}/java/rt/build/classes;{ROOT}/java/demo/build/classes'
    result = {'checks': {}}
    log1 = out / 'host.log'
    port = free_port()
    proc = start_host(host, out, world, port, args.seconds + 20, ops, classes)
    bot = None
    oy = None
    try:
        wait_for_host(proc, log1, args.startup_timeout)
        bot = connect(port, result)
        wait_join_settled(bot, 10.0)
        bot.command('gamemode creative')
        time.sleep(0.3)
        # obsidian 2x3 frame at x=4..7, y=-60..-56, z=5 (inner 5..6, -59..-57, 5)
        for cmd in ('fill 4 -60 5 7 -60 5 obsidian', 'fill 4 -56 5 7 -56 5 obsidian',
                    'fill 4 -59 5 4 -57 5 obsidian', 'fill 7 -59 5 7 -57 5 obsidian',
                    'fill 5 -59 5 6 -57 5 air'):
            bot.command(cmd)
            time.sleep(0.14)
        bot.creative_slot(36, 1, FLINT)
        time.sleep(0.1)
        bot.creative_slot(37, 1, STONE)
        time.sleep(0.35)
        move(bot, 3.5, -59.0, 6.5)
        time.sleep(0.6)
        # Click the eastern face so fire would occupy the inside at (5,-59,5).
        st_ig = len(bot.packets)
        global SEQ
        SEQ += 1
        bot.use_item_on(4, -59, 5, 5, SEQ)
        deadline = time.monotonic() + 6.0
        while time.monotonic() < deadline:
            if any(p[0] in (0x08, 0x52) for p in bot.packets[st_ig:]):
                break
            time.sleep(0.04)
        portal_ok = run_cmd(bot, '/execute if block 5 -59 5 minecraft:nether_portal run say portal_ok',
                            'portal_ok', 6.0)
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        upd_pkts = [p[0] for p in bot.packets[st_ig:] if p[0] in (0x08, 0x52)]
        ck.check('dim.portal_ignited_from_obsidian_frame',
                 bool('PORTAL IGNITED' in log_t and 'portal_ok' in portal_ok and
                      len(upd_pkts) >= 1),
                 f'ignited_log={"PORTAL IGNITED" in log_t} portal_ok={"portal_ok" in portal_ok} '
                 f'block_update_pkts={upd_pkts[:6]}')
        # survival for portal travel; stand inside portal block (5,-59,5)
        # Creative players use a zero dwell time by default. A disabled entry
        # rule must still block the trip without destroying the portal.
        blocked = run_cmd(bot, '/gamerule allow_entering_nether_using_portals false',
                          'is now set to: false', 5)
        gate_start = len(bot.packets)
        move(bot, 5.5, -59.0, 5.5)
        time.sleep(0.7)
        stayed = run_cmd(bot, '/execute if dimension minecraft:overworld run say portal_blocked',
                         'portal_blocked', 5)
        ck.check('dim.portal_entry_rule_blocks_creative',
                 'is now set to: false' in blocked and 'portal_blocked' in stayed and
                 find_packet(bot, gate_start, 0x50) is None,
                 f'gate={blocked[:90]} stayed={stayed[:80]}')
        move(bot, 3.5, -59.0, 6.5)
        run_cmd(bot, '/gamemode survival', 'Survival', 5)
        run_cmd(bot, '/gamerule allow_entering_nether_using_portals true', 'is now set to: true', 5)
        run_cmd(bot, '/gamerule players_nether_portal_default_delay 2000', 'is now set to: 2000', 5)
        st1 = len(bot.packets)
        move(bot, 5.5, -59.0, 5.5)
        time.sleep(0.6)
        waiting = run_cmd(bot, '/execute if dimension minecraft:overworld run say portal_waiting',
                          'portal_waiting', 5)
        ck.check('dim.portal_default_delay_waits',
                 'portal_waiting' in waiting and find_packet(bot, st1, 0x50) is None, waiting[:90])
        # Restore the default while standing inside and retain elapsed portal time.
        run_cmd(bot, '/gamerule players_nether_portal_default_delay 80', 'is now set to: 80', 5)
        resp, sync, chunk_sizes = dim_switch_info(bot, st1)
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        ck.check('dim.portal_overworld_to_nether_respawn',
                 bool(resp == (3, 'minecraft:the_nether') and sync is not None and
                      'DIMENSION SWITCH: minecraft:overworld -> minecraft:the_nether' in log_t),
                 f'respawn={resp} sync={sync}')
        # Portal search scales the origin, then selects a safe column within
        # the creation radius. Its actual coordinates may differ from (0,0).
        arrival = tuple(math.floor(v) for v in sync[1:4]) if sync else (0, 0, 0)
        ax, ay, az = arrival
        safe_frame = run_cmd(bot, f'/execute if block {ax} {ay - 1} {az} obsidian '
                            f'if block {ax} {ay} {az} nether_portal '
                            f'if block {ax} {ay + 1} {az} nether_portal '
                            f'if block {ax} {ay + 3} {az} obsidian', 'Test passed')
        ck.check('dim.nether_sync_position_scaled_and_placed',
                 bool(sync and abs(ax - math.floor(5.5 / 8)) <= 16 and abs(az - math.floor(5.5 / 8)) <= 16
                      and sync[1:4] == (ax + .5, ay, az + .5) and 2 <= ay <= 123
                      and 'Test passed, count: 1' in safe_frame),
                 f'sync={sync} frame={safe_frame[:90]!r}')
        ck.check('dim.nether_full_chunk_batch_worldgen',
                 bool(len(chunk_sizes) == 49 and max(chunk_sizes) > 10000 and
                      sum(chunk_sizes) > 400000),
                 f'chunks={len(chunk_sizes)} sizes_min={min(chunk_sizes) if chunk_sizes else 0} '
                 f'max={max(chunk_sizes) if chunk_sizes else 0} sum={sum(chunk_sizes)}')
        if sync is not None:
            oy = int(round(sync[2]))
        # Click the actual top frame above the arrival panel, not the
        # unadjusted dimension transform. Check the receiving chunk too.
        tx_place, ty_place, tz_place = ax, ay + 4, az
        before_marker = command_edit_wire(bot, st1, (tx_place, ty_place, tz_place))
        ck.check('dim.nether_placement_target_air', before_marker == [0], before_marker)
        if oy is not None:
            hold(bot, 1)
            st_p = len(bot.packets)
            SEQ += 1
            bot.use_item_on(ax, ay + 3, az, 1, SEQ)
            time.sleep(0.9)
            placed = [parse_block_update(p[1]) for p in bot.packets[st_p:] if p[0] == 0x08]
            log_p = log1.read_text(encoding='utf-8', errors='replace')
            raw_upd = [(p[1][:16].hex()) for p in bot.packets[st_p:] if p[0] == 0x08]
            ck.check('dim.nether_place_block_routed_to_dim1_store',
                     bool(any(u[0] == (tx_place, ty_place, tz_place) and u[1] == 1
                              for u in placed) and
                          ('place=(%d,%d,%d)' % (tx_place, ty_place, tz_place)) in log_p and
                          'store_write=applied' in log_p and 'ROLLBACK' not in log_p),
                     f'updates={placed[:6]} raw={raw_upd[:4]} target={(tx_place, ty_place, tz_place)}')
        # Read the existing Nether edit back through the captured sender, a positioned cursor
        # and an explicit Overworld source. These checks leave both portal frames untouched.
        nether_marker = f'{tx_place} {ty_place} {tz_place}'
        marker = run_cmd(bot, '/execute positioned ' + nether_marker
                         + ' if loaded ~ 500 ~ if block ~ ~ ~ stone', 'Test passed')
        isolated = run_cmd(bot, '/execute in overworld unless block ' + nether_marker + ' stone', 'Test passed')
        ck.check('dim.execute_block_loaded_isolation', 'Test passed, count: 1' in marker
                 and 'Test passed, count: 1' in isolated, f'marker={marker[:90]} other={isolated[:90]}')
        # /execute if dimension (real player dimension via native), and unsupported run
        dim_ok = run_cmd(bot, '/execute if dimension minecraft:the_nether run say nether_dim_ok',
                         'nether_dim_ok', 2.5)
        dim_no = run_cmd(bot, '/execute if dimension minecraft:the_end run say nether_dim_bad',
                         'Condition failed', 2.0)
        ck.check('dim.execute_if_dimension_real_player_dim',
                 'nether_dim_ok' in dim_ok and 'nether_dim_bad' not in dim_no and
                 'Condition failed' in dim_no,
                 f'ok={dim_ok[:120]!r} no={dim_no[:120]!r}')
        # Exercise direct writes from a captured Nether player, an explicit dimension and
        # a positioned cursor. The marker stays high above all portals and terrain.
        edit_pos = (14, 220, 6)
        edit_start = len(bot.packets)
        command_edit_checks(bot, ck, 'nether', (
            ('setblock', '/execute in the_nether run setblock 14 220 6 gold_block', 'Changed the block at 14, 220, 6'),
            ('fill', '/fill 15 220 6 16 221 6 diamond_block', 'Successfully filled 4 block(s)'),
            ('clone', '/execute positioned 14 220 6 run clone ~ ~ ~ ~2 ~1 ~ ~ ~ ~1 masked',
             'Successfully cloned 5 block(s)'),
            ('compare', '/execute if blocks 14 220 6 16 221 6 14 220 7 all', 'Test passed, count: 6'),
            ('loaded', '/execute if block 14 220 7 gold_block if block 16 221 7 diamond_block', 'Test passed'),
            ('isolated', '/execute in overworld if block 14 220 6 air if block 16 221 6 air '
                         'if block 14 220 7 air', 'Test passed'),
            ('bad_height', '/setblock 14 -1 6 stone', 'out of this world'),
            ('unsupported', '/execute in the_nether run weather clear', 'supports only'),
            ('template', '/place template r19place:place_test 15 233 12', 'Loaded template "r19place:place_test"'),
            ('template_remote', '/execute in overworld if block 16 233 12 air', 'Test passed'),
            ('template_items', '/place template r19place:items 27 235 22', 'Loaded template'),
            ('template_edit', '/data modify block 28 235 22 Items[0].count set value 9', 'Modified block data'),
            ('feature_soil', '/setblock 22 231 14 dirt', 'Changed the block'),
            ('feature', '/execute in the_nether run place feature oak 22 232 14', 'Generated feature')))
        nether_state = command_edit_update(bot, ck, 'nether', edit_start, edit_pos)
        from command_probe import decode_block_updates
        edits = decode_block_updates(bot.packets, edit_start)
        ck.check('dim.command_edit.nether.cross_chunk_sections',
                 edits.get((16, 221, 7), 0) > 0 and edits.get((16, 221, 7)) == edits.get((15, 220, 6))
                 and edits.get((14, 220, 7)) == nether_state and nether_state != edits.get((15, 220, 6)),
                 str(edits)[:250])
        command_edit_checks(bot, ck, 'nether_container', (
            ('place', '/setblock 20 219 20 barrel', 'Changed the block'),
            ('main_place', '/execute in overworld run setblock 20 219 20 barrel', 'Changed the block'),
            ('main_item', '/execute in overworld run item replace block 20 219 20 container.0 with bread 7',
             'Replaced container.0'),
            ('item', '/item replace block 20 219 20 container.0 with apple[custom_data={marker:31}] 4',
             'Replaced container.0'),
            ('loot', '/loot insert 20 219 20 loot minecraft:blocks/conduit', 'Inserted 1 item stack(s)'),
            ('bound', '/execute store result block 20 219 20 Items[0].count int 2 '
                      'in overworld if items block 20 219 20 container.0 bread', 'Test passed, count: 7'),
            ('check', '/execute if items block 20 219 20 container.0 apple[custom_data~{marker:31}]',
             'Test passed, count: 14')))
        # /execute in the_end run tp -> end world
        st2 = len(bot.packets)
        joined = run_cmd(bot, '/execute in minecraft:the_end run tp @s 0.5 72 0.5 125 -31',
                         'Teleported', 3.0)
        resp_e, sync_e, chunks_e = dim_switch_info(bot, st2)
        packet = find_packet(bot, st2, 0x46)
        angles = None
        if packet is not None:
            _, off = read_vi(packet[1], 0)
            if len(packet[1]) >= off + 56:
                angles = struct.unpack_from('>ff', packet[1], off + 48)
        facing = run_cmd(bot, '/execute if entity @s[y_rotation=125,x_rotation=-31]', 'Test passed')
        ck.check('dim.teleport_rotation_packet_and_actor', angles == (125.0, -31.0)
                 and 'Test passed, count: 1' in facing, f'angles={angles} actor={facing[:100]}')
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        ck.check('dim.execute_in_end_respawn_and_chunks',
                 bool(resp_e == (2, 'minecraft:the_end') and sync_e is not None and
                      abs(sync_e[1] - 0.5) < 0.2 and abs(sync_e[3] - 0.5) < 0.2 and
                      len(chunks_e) == 49 and max(chunks_e) > 6000 and
                      sum(chunks_e) > 120000 and
                      'DIMENSION SWITCH: minecraft:the_nether -> minecraft:the_end' in log_t),
                 f'respawn={resp_e} sync={sync_e} chunks={len(chunks_e)} '
                 f'max={max(chunks_e) if chunks_e else 0} '
                 f'sum={sum(chunks_e) if chunks_e else 0}')
        for label, command, wanted in (
                ('remote', '/execute in the_nether if block ' + nether_marker + ' stone',
                 'Test passed, count: 1'),
                ('all', '/execute if blocks 0 230 0 1 231 1 4 231 4 all', 'Test passed, count: 8'),
                ('masked', '/execute if blocks 0 230 0 1 231 1 4 231 4 masked', 'Test passed, count: 0'),
                ('unloaded', '/execute unless blocks 0 230 0 1 231 1 8192 230 8192 masked', 'position is not loaded'),
                ('height', '/execute if blocks 0 255 0 1 256 1 4 231 4 all', 'position is out of this world')):
            reply = run_cmd(bot, command, wanted)
            ck.check('dim.execute_blocks.' + label, wanted in reply, reply[:110])
        edit_start = len(bot.packets)
        command_edit_checks(bot, ck, 'end', (
            ('fresh', '/execute if block 14 220 6 air if block 16 221 7 air', 'Test passed'),
            ('setblock', '/setblock 14 220 6 emerald_block', 'Changed the block'),
            ('remote', '/execute in the_nether run setblock 14 220 8 lapis_block', 'Changed the block'),
            ('other', '/execute in the_nether if block 14 220 6 gold_block if block 14 220 8 lapis_block',
             'Test passed'),
            ('isolated', '/execute if block 14 220 6 emerald_block if block 14 220 8 air', 'Test passed')))
        end_state = command_edit_update(bot, ck, 'end', edit_start, edit_pos)
        ck.check('dim.command_edit.end.remote_packet_isolation',
                 end_state != nether_state and (14, 220, 8) not in decode_block_updates(bot.packets, edit_start),
                 str(decode_block_updates(bot.packets, edit_start))[:150])
        command_edit_checks(bot, ck, 'end_place', (
            ('empty', '/execute if block 16 233 12 air if block 22 232 14 air', 'Test passed'),
            ('template_items', '/execute in the_end run place template r19place:items_legacy 27 235 22',
             'Loaded template'),
            ('jigsaw', '/place jigsaw r19place:jig_start_pool r19place:start 1 16 233 12', 'Generated jigsaw'),
            ('structure', '/execute in the_end run place structure r19place:jig_struct 22 232 14',
             'Generated structure'),
            ('other', '/execute in the_nether if block 16 233 12 oak_stairs if block 22 232 14 oak_log',
             'Test passed')))
        command_edit_checks(bot, ck, 'end_container', (
            ('place', '/setblock 20 219 20 barrel', 'Changed the block'),
            ('item', '/execute in the_end run item replace block 20 219 20 container.0 with iron_ingot 3',
             'Replaced container.0'),
            ('main', '/execute in overworld if items block 20 219 20 container.0 bread', 'Test passed, count: 7'),
            ('nether', '/execute in the_nether if data block 20 219 20 Items[{Slot:1b,id:"minecraft:conduit"}]',
             'Test passed')))
        end_locate = run_cmd(bot, '/locate structure minecraft:end_city', 'The nearest', 3.0)
        ck.check('locate.end_city_after_dimension_change',
                 'The nearest minecraft:end_city is at [104, ~, 104] (147 blocks away)' in end_locate,
                 end_locate[:190])
        end_biome = run_cmd(bot, '/locate biome minecraft:the_end', 'The nearest', 3.0)
        ck.check('locate.end_biome_after_dimension_change',
                 'The nearest minecraft:the_end is at [0,' in end_biome
                 and '0 blocks away; searched worldgen' in end_biome, end_biome[:190])
        base_end = biome_cells(bot, st2)
        remote_start = len(bot.packets)
        remote = run_cmd(bot, '/execute in minecraft:the_nether run fillbiome '
                         '0 80 0 0 80 0 forest replace #is_nether', 'biome entry/entries set')
        remote_check = run_cmd(bot, '/execute in minecraft:the_nether if biome 0 80 0 forest',
                               'Test passed')
        local_check = run_cmd(bot, '/execute if biome 0 80 0 the_end', 'Test passed')
        time.sleep(0.4)
        ck.check('fillbiome.remote_dimension_isolated', bool(
                 '1 biome entry/entries set' in remote and 'Test passed' in remote_check
                 and 'Test passed' in local_check and base_end
                 and not any(p[0] == 0x2C for p in bot.packets[remote_start:])),
                 f'end={base_end} nether={remote[:140]!r} checks={remote_check[:80]!r} {local_check[:80]!r}')
        bad_y = run_cmd(bot, '/fillbiome 0 -1 0 0 0 0 desert', 'out of this world')
        ck.check('fillbiome.end_y_range', 'out of this world' in bad_y, bad_y[:110])
        local_start = len(bot.packets)
        local = run_cmd(bot, '/fillbiome 0 80 0 0 80 0 badlands replace the_end',
                        'biome entry/entries set')
        wait_packet(bot, local_start, 0x2C, 1.0)
        time.sleep(0.25)
        local_updates = biome_cells(bot, local_start)
        ck.check('fillbiome.end_local_wire', '1 biome entry/entries set' in local
                 and local_updates == [0] and sum(p[0] == 0x2C for p in bot.packets[local_start:]) == 1,
                 f'wire={local_updates} reply={local[:110]!r}')
        # /execute in overworld run tp -> back overworld + overworld untouched at nether edit
        st3 = len(bot.packets)
        run_cmd(bot, '/execute in minecraft:overworld run tp ProbeA 3.5 -59 6.5',
                'Teleported', 3.0)
        resp_o, sync_o, chunks_o = dim_switch_info(bot, st3)
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        command_edit_checks(bot, ck, 'overworld', (
            ('untouched', '/execute if block 14 220 6 air if block 16 221 7 air if block 14 220 8 air', 'Test passed'),
            ('remote_end', '/execute in the_end if block 14 220 6 emerald_block', 'Test passed'),
            ('remote_nether', '/execute in the_nether if block 14 220 6 gold_block', 'Test passed')))
        untouched = run_cmd(bot, '/execute unless block %d %d %d minecraft:stone run say ow_untouched'
                            % (tx_place, ty_place, tz_place), 'ow_untouched', 2.5)
        ck.check('dim.execute_in_overworld_return',
                 bool(resp_o == (0, 'minecraft:overworld') and sync_o is not None and
                      abs(sync_o[1] - 3.5) < 0.2 and abs(sync_o[3] - 6.5) < 0.2 and
                      len(chunks_o) == 49 and
                      'DIMENSION SWITCH: minecraft:the_end -> minecraft:overworld' in log_t),
                 f'respawn={resp_o} sync={sync_o} chunks={len(chunks_o)}')
        ck.check('dim.overworld_untouched_by_nether_edit',
                 'ow_untouched' in untouched,
                 f'reply={untouched[:160]!r} y={((oy + 1) if oy is not None else None)}')
        untouched_biome = run_cmd(bot, '/execute if biome 0 80 0 plains', 'Test passed')
        ck.check('fillbiome.overworld_isolated', 'Test passed, count: 1' in untouched_biome
                 and not (world / 'biomes.dat').exists(), untouched_biome[:120])
        # portal return overworld -> nether (reuse existing nether portal; cooldown elapsed)
        time.sleep(2.2)
        run_cmd(bot, '/gamemode creative', 'Creative', 5)
        run_cmd(bot, '/gamerule playersNetherPortalCreativeDelay 2000', 'is now set to: 2000', 5)
        st4 = len(bot.packets)
        move(bot, 5.5, -59.0, 5.5)
        time.sleep(0.65)
        wait_creative = run_cmd(bot, '/execute if dimension minecraft:overworld run say creative_waiting',
                                'creative_waiting', 5)
        ck.check('dim.portal_creative_delay_waits',
                 'creative_waiting' in wait_creative and find_packet(bot, st4, 0x50) is None,
                 wait_creative[:80])
        run_cmd(bot, '/gamerule players_nether_portal_creative_delay 0', 'is now set to: 0', 5)
        resp_r, sync_r, chunks_r = dim_switch_info(bot, st4)
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        ck.check('dim.portal_return_reuses_nether_portal',
                 bool(resp_r == (3, 'minecraft:the_nether') and sync_r is not None and
                      'DIMENSION SWITCH: minecraft:overworld -> minecraft:the_nether' in log_t),
                 f'respawn={resp_r} sync={sync_r} chunks={len(chunks_r)}')
        ck.check('dim.portal_return_same_frame',
                 sync is not None and sync_r is not None and sync_r[2] == ay and
                 abs(sync_r[1] - sync[1]) + abs(sync_r[3] - sync[3]) <= 1.0,
                 f'first={sync} second={sync_r}')
        nether_cells = biome_cells(bot, st4)
        ck.check('fillbiome.nether_on_arrival', nether_cells == [21],
                 f'nether forest wire={nether_cells}')
        # ---- round 145：运行期 gamerules 持久化（关停写回 level.dat；下一 host 重启读回）----
        gr_sets = [
            ('pvp', 'false'),
            ('doTileDrops', 'false'),
            ('doMobLoot', 'false'),
            ('doMobSpawning', 'false'),
            ('randomTickSpeed', '7'),
            ('doFireTick', 'false'),
            ('doWeatherCycle', 'false'),
            ('keepInventory', 'true'),
            ('doImmediateRespawn', 'true'),
            ('max_block_modifications', '8'),
        ]
        gr_set_results = {}
        for rule, val in gr_sets:
            gr_set_results[rule] = run_cmd(
                bot, '/gamerule %s %s' % (rule, val),
                'Gamerule %s is now set to: %s' % (rule, val), 2.5)
        ck.check('gr.persist.set_all_before_shutdown',
                 all(('Gamerule %s is now set to: %s' % (r, v)) in gr_set_results[r]
                     for r, v in gr_sets),
                 {r: gr_set_results[r][:70] for r in gr_set_results})
        # leave in the nether so playerdata Dimension=the_nether and DIM-1 dirty flush runs
        bot.close()
        bot = None
        try:
            proc.wait(timeout=args.seconds + 45)
        except Exception:
            proc.kill()
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        dim1_region = world / 'DIM-1' / 'region'
        dim1_files = list(dim1_region.glob('*.mca')) if dim1_region.is_dir() else []
        ck.check('dim.nether_save_written_on_shutdown',
                 bool(proc.returncode == 0 and '[worldsave] region 写回 dim=1' in log_t and
                      dim1_files and any(f.stat().st_size > 0 for f in dim1_files)),
                 f'rc={proc.returncode} write_log={"[worldsave] region 写回 dim=1" in log_t} '
                 f'files={[f.name for f in dim1_files]} log_tail={log_t[-300:]!r}')
        # playerdata persisted Dimension=minecraft:the_nether
        pd_dir = world / 'playerdata'
        pd_dim = False
        if pd_dir.is_dir():
            for f in pd_dir.glob('*.dat'):
                try:
                    raw = gzip.decompress(f.read_bytes())
                    if b'minecraft:the_nether' in raw:
                        pd_dim = True
                except Exception:
                    pass
        ck.check('dim.playerdata_dimension_saved', pd_dim, f'playerdata_dir={pd_dir}')
        portal_tag = b'\x03\x00\x0ePortalCooldown' + struct.pack('>i', 10)
        ck.check('dim.playerdata_cooldown_saved', any(
                 gzip.decompress(f.read_bytes()).count(portal_tag) == 1 for f in pd_dir.glob('*.dat')),
                 f'playerdata_dir={pd_dir}')

        ck.check('fillbiome.separate_sidecars', all(
                 (world / name / 'biomes.dat').read_bytes().startswith(b'MCBIOME1')
                 for name in ('DIM-1', 'DIM1') if (world / name / 'biomes.dat').is_file())
                 and all((world / name / 'biomes.dat').is_file() for name in ('DIM-1', 'DIM1'))
                 and not (world / 'biomes.dat').exists(), str(world))
        saved_command_containers(ck, world, 'first_stop', 14, 3)
        # ---- restart on saved world: join directly in the_nether ----
        log2 = out / 'host2.log'
        port2 = free_port()
        proc2 = start_host(host, out, world, port2, 24, ops, classes, log_name='host2.log')
        bot2 = None
        try:
            wait_for_host(proc2, log2, args.startup_timeout)
            bot2 = connect(port2, result)
            wait_join_settled(bot2, 10.0)
            join = next((p for p in bot2.packets if p[0] == 0x30), None)
            join_dim = parse_join_dim(join[1]) if join is not None else None
            join_ok = join_dim == (3, 'minecraft:the_nether')
            log2_t = log2.read_text(encoding='utf-8', errors='replace')
            ck.check('dim.rejoin_in_nether_join_game',
                     bool(join_ok and 'Join Game(0x30)' in log2_t and
                          'dim=minecraft:the_nether (type=3)' in log2_t),
                     f'join_dim={join_dim} log={"dim=minecraft:the_nether (type=3)" in log2_t}')
            position = next((parse_sync_pos(p[1]) for p in bot2.packets if p[0] == 0x46), None)
            ck.check('dim.rejoin_at_return_panel',
                     position and sync_r and position[1:] == sync_r[1:],
                     f'rejoin={position} before_disconnect={sync_r}')
            # The original arrival remains inside an active frame. Rejoin
            # and stay there for longer than one full ten-tick cooldown.
            time.sleep(.8)
            still = run_cmd(bot2, '/execute if dimension minecraft:the_nether', 'Test passed')
            ck.check('dim.no_rejoin_bounce', 'Test passed' in still and find_packet(bot2, 0, 0x50) is None,
                     still[:120])
            loaded_edits = command_edit_wire(bot2, 0, edit_pos)
            ck.check('dim.command_edit.rejoin_nether.chunk',
                     bool(loaded_edits) and all(state == nether_state > 0 for state in loaded_edits), loaded_edits)
            command_edit_checks(bot2, ck, 'rejoin_nether', (
                ('stored', '/execute if block 14 220 6 gold_block if block 16 221 7 diamond_block '
                           'if block 14 220 8 lapis_block', 'Test passed'),
                ('compared', '/execute if blocks 14 220 6 16 221 6 14 220 7 all', 'Test passed, count: 6'),
                ('main', '/execute in overworld if block 14 220 6 air if block 14 220 8 air', 'Test passed')))
            command_edit_checks(bot2, ck, 'rejoin_nether_place', (
                ('items', '/execute if items block 28 235 22 container.1 apple[custom_data~{marker:52}]',
                 'Test passed, count: 9'),
                ('opaque', '/execute if items block 28 235 22 container.3 stone', 'Test passed, count: 2'),
                ('placed', '/execute if block 15 233 12 stone if block 16 233 12 oak_stairs '
                           'if block 17 233 12 oak_log[axis=x] if block 22 232 14 oak_log[axis=y]', 'Test passed'),
                ('isolated', '/execute in overworld if block 16 233 12 air if block 22 232 14 air', 'Test passed')))
            command_edit_checks(bot2, ck, 'rejoin_nether_container', (
                ('component', '/execute if items block 20 219 20 container.0 apple[custom_data~{marker:31}]',
                 'Test passed, count: 14'),
                ('loot', '/execute if items block 20 219 20 container.1 conduit', 'Test passed, count: 1'),
                ('main', '/execute in overworld if items block 20 219 20 container.0 bread', 'Test passed, count: 7'),
                ('edit', '/data modify block 20 219 20 Items[0].count set value 17', 'Modified block data'),
                ('updated', '/execute if items block 20 219 20 container.0 apple[custom_data~{marker:31}]',
                 'Test passed, count: 17')))
            biome_join = biome_cells(bot2)
            saved = run_cmd(bot2, '/execute if biome 0 80 0 #is_forest', 'Test passed')
            ck.check('fillbiome.rejoin_nether_sidecar', biome_join == [21]
                     and 'Test passed' in saved, f'wire={biome_join} reply={saved[:100]!r}')
            # round 145/146：重启后运行期 gamerules 从 level.dat 读回（7 条 native 规则 +
            # 2 条 Java 死亡规则 + max_block_modifications；host2.log 含 [gamerules] 加载行）。
            gr_queries = [
                ('pvp', 'false'), ('doTileDrops', 'false'), ('doMobLoot', 'false'),
                ('doMobSpawning', 'false'), ('randomTickSpeed', '7'),
                ('doFireTick', 'false'), ('doWeatherCycle', 'false'),
                ('keepInventory', 'true'), ('doImmediateRespawn', 'true'),
                ('max_block_modifications', '8'),
            ]
            gr_after = {}
            for rule, val in gr_queries:
                gr_after[rule] = run_cmd(bot2, '/gamerule %s' % rule,
                                         'currently set to: %s' % val, 2.5)
            ck.check('gr.persist.native_rules_reloaded_after_restart',
                     all(('Gamerule %s is currently set to: %s' % (r, v)) in gr_after[r]
                         for r, v in gr_queries[:7]),
                     {r: gr_after[r][:70] for r, _ in gr_queries[:7]})
            ck.check('gr.persist.java_rules_reloaded_after_restart',
                     all(('Gamerule %s is currently set to: %s' % (r, v)) in gr_after[r]
                         for r, v in gr_queries[7:9]),
                     {r: gr_after[r][:70] for r, _ in gr_queries[7:9]})
            # round 146：max_block_modifications 重启后 = 8 且真实约束 /fill（9 格被拒、4 格成功）。
            fill_big = run_cmd(bot2, '/fill 0 100 0 2 100 2 minecraft:stone',
                               '(maximum 8, but specified 9)', 3.0)
            fill_ok = run_cmd(bot2, '/fill 0 100 0 1 100 1 minecraft:stone',
                              'Successfully filled 4 block(s)', 3.0)
            ck.check('gr.persist.max_block_modifications_reloaded_after_restart',
                     ('Gamerule max_block_modifications is currently set to: 8')
                     in gr_after['max_block_modifications'],
                     gr_after['max_block_modifications'][:100])
            ck.check('gr.persist.max_block_modifications_fill_limit_after_restart',
                     '(maximum 8, but specified 9)' in fill_big and
                     'Successfully filled 4 block(s)' in fill_ok,
                     f'big={fill_big[:110]!r} ok={fill_ok[:110]!r}')
            # A flat overworld must never disable worldgen in the player's own dimension.
            for key, expected in (('village_plains', 'overworld'), ('end_city', 'the_end')):
                msg = 'current: minecraft:the_nether, expected: minecraft:' + expected
                reply = run_cmd(bot2, '/locate structure minecraft:' + key, msg)
                ck.check('locate.nether_excludes_' + key,
                         msg in reply and 'flat world' not in reply, reply[:210])
            # The structure coordinates come from the seed. Distance is measured
            # from the player's block on the return panel, including negative Z.
            px, pz = (math.floor(sync_r[1]), math.floor(sync_r[3])) if sync_r else (0, 0)
            for key, name, x, z in (
                    ('fortress', 'fortress', 0, 8),
                    ('nether_fortress', 'fortress', 0, 8),
                    ('bastion_remnant', 'bastion_remnant', 87, 87),
                    ('nether_fossil', 'nether_fossil', 229, 133)):
                distance = math.floor(math.hypot(x - px, z - pz) + .5)
                reply = run_cmd(bot2, '/locate structure minecraft:' + key, 'The nearest')
                msg = f'The nearest minecraft:{name} is at [{x}, ~, {z}] ({distance} blocks away)'
                ck.check('locate.nether_' + key, msg in reply, reply[:190])
            for key in ('nether_wastes', 'crimson_forest', 'soul_sand_valley',
                        'basalt_deltas', 'warped_forest'):
                reply = run_cmd(bot2, '/locate biome ' + key, 'The nearest')
                ck.check('locate.nether_biome_' + key,
                         'The nearest minecraft:' + key in reply and 'searched worldgen' in reply,
                         reply[:180])
            wrong = run_cmd(bot2, '/locate biome plains', 'Could not find biome')
            ck.check('locate.nether_excludes_overworld_attrs',
                     'Could not find biome minecraft:plains' in wrong
                     and 'biome at origin is minecraft:' in wrong
                     and 'flat world' not in wrong and 'at origin is minecraft:plains' not in wrong, wrong[:260])
            ck.check('gr.persist.host_log_loaded_from_leveldat',
                     '[gamerules] loaded from level.dat:' in log2_t and
                     'pvp=0' in log2_t and 'block_drops=0' in log2_t and
                     'mob_drops=0' in log2_t and 'spawn_mobs=0' in log2_t and
                     'random_tick_speed=7' in log2_t and 'advance_weather=0' in log2_t and
                     'fire_tick=0' in log2_t and 'keep_inventory=1' in log2_t and
                     'immediate_respawn=1' in log2_t and
                     'max_block_modifications=8' in log2_t,
                     [ln for ln in log2_t.splitlines() if '[gamerules]' in ln][-2:])
            # A coordinate query in an unvisited dimension has no loaded source.
            # Enter DIM1 before checking both the saved overlay and packet data.
            re_end = len(bot2.packets)
            run_cmd(bot2, '/execute in minecraft:the_end run tp ProbeA 0.5 72 0.5', 'Teleported')
            resp2, _, _ = dim_switch_info(bot2, re_end)
            loaded_edits = command_edit_wire(bot2, re_end, edit_pos)
            ck.check('dim.command_edit.rejoin_end.chunk',
                     bool(loaded_edits) and all(state == end_state > 0 for state in loaded_edits), loaded_edits)
            command_edit_checks(bot2, ck, 'rejoin_end', (
                ('stored', '/execute if block 14 220 6 emerald_block if block 14 220 8 air', 'Test passed'),
                ('other', '/execute in the_nether if block 14 220 6 gold_block', 'Test passed')))
            command_edit_checks(bot2, ck, 'rejoin_end_place', (
                ('items', '/execute if items block 28 235 22 container.1 apple[custom_data~{marker:52}]',
                 'Test passed, count: 4'),
                ('opaque', '/execute if items block 28 235 22 container.3 stone', 'Test passed, count: 2'),
                ('placed', '/execute if block 16 233 12 gold_block if block 16 233 10 emerald_block '
                           'if block 22 232 14 gold_block if block 22 232 12 emerald_block', 'Test passed'),
                ('isolated', '/execute in the_nether if block 16 233 12 oak_stairs '
                             'if block 22 232 14 oak_log', 'Test passed')))
            command_edit_checks(bot2, ck, 'rejoin_end_container', (
                ('source', '/execute if items block 20 219 20 container.0 iron_ingot', 'Test passed, count: 3'),
                ('nether', '/execute in the_nether if items block 20 219 20 container.0 apple[custom_data~{marker:31}]',
                 'Test passed, count: 17'),
                ('edit', '/execute positioned 20 219 20 run data modify block ~ ~ ~ Items[0].count set value 8',
                 'Modified block data')))
            other = run_cmd(bot2, '/execute if biome 0 80 0 badlands', 'Test passed')
            ck.check('fillbiome.rejoin_end_sidecar', resp2 == (2, 'minecraft:the_end')
                     and biome_cells(bot2, re_end) == [0] and 'Test passed' in other,
                     f'respawn={resp2} wire={biome_cells(bot2, re_end)} reply={other[:110]!r}')
            bot2.close()
            bot2 = None
            try:
                proc2.wait(timeout=30)
            except Exception:
                proc2.kill()
                proc2.wait(timeout=5)
            ck.check('dim.container_file.shutdown', proc2.returncode == 0, proc2.returncode)
            saved_command_containers(ck, world, 'second_stop', 17, 8)
        finally:
            if bot2 is not None:
                bot2.close()
            if proc2.poll() is None:
                proc2.kill()
    finally:
        if bot is not None:
            bot.close()
        if proc.poll() is None:
            proc.kill()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path,
                    default=ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_host.exe')
    ap.add_argument('--region', type=Path, default=None)
    ap.add_argument('--out', type=Path, default=ROOT / 'build' / 'dimension-probe')
    ap.add_argument('--seconds', type=int, default=32)
    ap.add_argument('--startup-timeout', type=float, default=180.0)
    ap.add_argument('--classes', help='Optional absolute host runtime classpath')
    args = ap.parse_args()
    region = args.region or find_region()
    if region is None or not Path(region).is_dir():
        raise SystemExit('fixture region not found (pass --region)')
    if not args.host.is_file():
        raise SystemExit(f'host not found: {args.host}')
    ck = Checks()
    print(f'[dimension] host={args.host}')
    print(f'[dimension] region={region}')
    run(args.host, Path(region), args.out, args, ck)
    total = ck.n
    passed = total - ck.fails
    print(f'[dimension] RESULT {"PASS" if ck.fails == 0 else "FAIL"} ({passed}/{total} checks passed)')
    return 0 if ck.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
