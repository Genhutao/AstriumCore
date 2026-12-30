#!/usr/bin/env python3
"""Protocol-774 probe for the native mob subsystem (mobs.* + acceptor network sync).

Launches the host on a disposable world copy (never the fixture), joins one
protocol-774 bot, and verifies:

  1. /summon zombie -> chat feedback + Add Entity(0x01, type=150) with the
     returned network entity id;
  2. AI chase -> Sync Entity Position(0x23) for that mob id;
  3. player melee (Use Entity ATTACK, diamond sword) -> Entity Event(0x22 hurt)
     + eventual Remove Entities(0x4B) + item drop Add Entity(0x01, type=71);
  4. mob melee -> Damage Event(0x19, mob_attack=28) / Hurt(0x29) / Set Health(0x66)
     on the player;
  5. natural hostile spawning at night (a hostile Add Entity not produced by
     /summon);
  6. /summon error paths (unknown type / chunk not loaded) are explicit errors.

Usage:
  python tools/server-bench/mob_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe \
      --region J:/MC-chajian/fixtures/world-20261209/region --out build/mob-probe-run
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import time
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import (  # noqa: E402
    Bot, body_has, free_port, nbt_texts, offline_uuid, read_vi, status_query, vi,
)

HOSTILE_ENTITY_TYPES = {150, 115, 32, 124}  # zombie / skeleton / creeper / spider
DIAMOND_SWORD_ID = 936


def parse_add_entity(body: bytes):
    """774 Add Entity: VarInt id + UUID(16) + VarInt type + Vec3(3*f64)
    + LpVec3 velocity (0x00 = zero) + 3*i8 rotation + VarInt data."""
    eid, off = read_vi(body, 0)
    uid = body[off:off + 16]
    off += 16
    etype, off = read_vi(body, off)
    x, y, z = struct.unpack('>ddd', body[off:off + 24])
    off += 24
    b0 = body[off]
    off += 1
    if b0 != 0:
        # Non-zero LpVec3: 2-byte header + 4-byte middle (+ optional VarInt tail).
        off += 5
        if (b0 & 3) == 3:
            _, off = read_vi(body, off)
    pitch, yaw, head = struct.unpack('>bbb', body[off:off + 3])
    off += 3
    data, off = read_vi(body, off)
    return {'id': eid, 'type': etype, 'x': x, 'y': y, 'z': z,
            'uuid': uid.hex(), 'pitch': pitch, 'yaw': yaw, 'head': head, 'data': data}


def parse_remove(body: bytes):
    n, off = read_vi(body, 0)
    ids = []
    for _ in range(n):
        v, off = read_vi(body, off)
        ids.append(v)
    return ids


def parse_sync_position(body: bytes):
    eid, off = read_vi(body, 0)
    x, y, z = struct.unpack('>ddd', body[off:off + 24])
    return {'id': eid, 'x': x, 'y': y, 'z': z}


def parse_damage_event(body: bytes):
    eid, off = read_vi(body, 0)
    dtype, off = read_vi(body, off)
    cause, off = read_vi(body, off)
    direct, off = read_vi(body, off)
    return {'id': eid, 'damage_type': dtype, 'cause': cause - 1, 'direct': direct - 1}


def parse_entity_event(body: bytes):
    if len(body) < 5:
        return None
    return {'id': struct.unpack('>i', body[:4])[0], 'event': body[4]}


def parse_set_health(body: bytes):
    health = struct.unpack('>f', body[:4])[0]
    return {'health': health}


def chat_text(packets, start, contain=None):
    texts = []
    for p in packets[start:]:
        if p[0] in (0x77, 0x3F, 0x21):
            texts.extend(nbt_texts(p[1]))
    joined = ' | '.join(texts)
    if contain is not None:
        return joined if contain in joined else ''
    return joined


def wait_for(pred, timeout=3.0, interval=0.05):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        v = pred()
        if v:
            return v
        time.sleep(interval)
    return None


def movement_course(bot, result):
    """Exercise collision through the actual mob AI, world store and 0x23 stream."""
    def run(line, containing=None):
        start = len(bot.packets)
        bot.command(line)
        reply = wait_for(lambda: chat_text(bot.packets, start, containing), 5.0)
        if not reply:
            raise AssertionError(f'No response for {line}: {chat_text(bot.packets, start)[:180]}')
        return reply

    run('gamemode creative')
    run('gamerule doMobSpawning false')
    # Place a fresh floor well above the flat fixture. The old mobs remain
    # outside pursuit range, so they cannot satisfy these checks.
    for line in ('fill -12 79 -10 12 79 10 minecraft:stone',
                 'fill -9 80 -3 -6 80 3 minecraft:stone_slab',
                 'fill 4 80 -2 4 80 2 minecraft:stone_slab',
                 'fill -2 80 4 2 80 4 minecraft:stone',
                 'fill -12 80 -4 12 82 -4 minecraft:glass'):
        run(line)
    run('tp ProbeA 0.5 80 0.5')
    if not wait_for(lambda: abs(bot.pos[1] - 80) < 1e-5, 4.0):
        raise AssertionError(f'Course teleport was not confirmed: {bot.pos}')
    # Creative and spectator players do not draw aggro. Keep ProbeA a
    # living target for the entire detour without damage displacing the bot.
    run('effect give ProbeA resistance 60 4', 'Applied effect')
    run('gamemode survival', 'Survival')
    cursor = len(bot.packets)
    ids = {}
    for label, args in (('pig', 'pig -7.5 84 0.5'), ('step', 'zombie 7.5 80 0.5'),
                        ('jump', 'zombie 0.5 80 7.5'), ('wall', 'zombie 0.5 80 -7.5')):
        reply = run('summon ' + args, 'Summoned new')
        match = re.search(r'network entity id (\d+)', reply)
        if not match:
            raise AssertionError(f'No entity id: {args}, {reply}')
        ids[int(match.group(1))] = label
    history = {label: [] for label in ids.values()}
    result['details']['movement'] = history
    end = time.monotonic() + 7.5
    while time.monotonic() < end:
        batch = bot.packets[cursor:]
        cursor += len(batch)
        for packet in batch:
            if packet[0] != 0x23:
                continue
            point = parse_sync_position(packet[1])
            if point['id'] in ids:
                history[ids[point['id']]].append([round(point[d], 6) for d in 'xyz'])
        if (any(p[0] < 2 for p in history['step']) and any(p[2] < 2 for p in history['jump'])
                and history['wall'] and history['wall'][-1][2] >= -4.301):
            break
        time.sleep(.1)

    pig, step, jump, wall = (history[key] for key in ('pig', 'step', 'jump', 'wall'))
    result['checks'].update({
        'mob_lands_on_lower_slab': any(y == 80.5 and -9 < x < -6 for x, y, z in pig),
        'mob_steps_onto_slab': any(y == 80.5 and 4 < x < 5 for x, y, z in step),
        'mob_steps_down_from_slab': any(y == 80 and x < 3 for x, y, z in step),
        'mob_jumps_full_block': any(81.1 < y < 81.4 for x, y, z in jump),
        'mob_passes_obstacle': any(y == 80 and z < 3 for x, y, z in jump),
        'mob_body_stops_at_wall': (any(abs(z + 4.3) < .001 for x, y, z in wall)
                                   and all(z <= -4.299 for x, y, z in wall)),
    })


    # The long wall is impassable on this platform. Open only its ends after
    # contact. Observe the same mob go around the remaining five-block wall.
    run('fill -12 80 -4 -3 82 -4 minecraft:air')
    run('fill 3 80 -4 12 82 -4 minecraft:air')
    detour = []
    result['details']['detour'] = detour
    end = time.monotonic() + 12.0
    while time.monotonic() < end and not (detour and abs(detour[-1][0] - .5) < 1.5
                                          and detour[-1][2] > -1.5):
        batch = bot.packets[cursor:]
        cursor += len(batch)
        for packet in batch:
            if packet[0] != 0x23:
                continue
            point = parse_sync_position(packet[1])
            if ids.get(point['id']) == 'wall':
                detour.append([round(point[d], 6) for d in 'xyz'])
        time.sleep(.1)
    run('gamemode creative', 'Creative')
    run('effect clear ProbeA')
    through = [(x, z) for x, y, z in detour if -4.299 < z < -2.701]
    result['checks'].update({
        'mob_detour_keeps_body_outside_wall': (bool(through) and
            all(x <= -2.299 or x >= 3.299 for x, z in through)),
        'mob_detour_resumes_pursuit': any(abs(x - .5) < 1.5 and z > -1.5 for x, y, z in detour),
    })


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--region', type=Path, required=True)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--seconds', type=int, default=45)
    ap.add_argument('--classes', type=Path, help='Override the runtime classes directory')
    ap.add_argument('--demo', type=Path, help='Override the demo classes directory')
    ap.add_argument('--movement', action='store_true', help='Also run a slab, jump and wall course')
    args = ap.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    root = Path(__file__).resolve().parents[2]
    runtime = args.classes.resolve() if args.classes else root / 'java/rt/build/classes'
    demo = args.demo.resolve() if args.demo else root / 'java/demo/build/classes'
    classes = os.pathsep.join((str(runtime), str(demo)))
    port = free_port()
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    deps_dir = out / 'tools/codegen'
    deps_dir.mkdir(parents=True, exist_ok=True)
    (deps_dir / 'deps-cp.txt').write_bytes((root / 'tools/codegen/deps-cp.txt').read_bytes())

    world = out / 'world'
    if world.exists():
        shutil.rmtree(world)
    (world / 'region').parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(args.region, world / 'region')
    fixture_root = args.region.parent
    for name in ('level.dat', 'data'):
        src = fixture_root / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())

    # --world-time 18000 = night: natural hostile spawning is allowed.
    cmd = [str(args.host), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', str(args.seconds),
           '--classes', classes, '--max-players', '8', '--motd', 'MobProbe',
           '--world-time', '18000']
    ops = [{'uuid': str(uuid.UUID(bytes=offline_uuid('ProbeA'))), 'name': 'ProbeA',
            'level': 4, 'bypassesPlayerLimit': False}]
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    env['MCCHAJIAN_OPS_JSON'] = str(out / 'ops.json')

    log_path = out / 'host.log'
    log = log_path.open('wb')
    proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=log, stderr=subprocess.STDOUT)
    result = {'checks': {}, 'details': {}, 'host_exit': None}
    a = None
    try:
        st = None
        for _ in range(200):
            try:
                st = status_query(port)
                break
            except OSError:
                time.sleep(0.05)
        if st is None:
            raise RuntimeError('host listener did not start')
        result['status'] = st

        for _attempt in range(60):
            a = Bot(port, 1, 'ProbeA', result)
            a.start()
            if a.ready.wait(3):
                break
            if a.error and '正在启动' in a.error:
                a.close()
                time.sleep(0.15)
                continue
            raise RuntimeError('ProbeA failed to reach PLAY: ' + str(a.error))
        else:
            raise RuntimeError('ProbeA failed to reach PLAY: ' + str(a.error))
        for _ in range(200):
            if a.chunks >= 16:
                break
            time.sleep(0.05)
        time.sleep(1.0)
        px, py, pz = a.pos
        result['player_pos'] = [px, py, pz]
        result['checks']['join'] = a.entity_id is not None and a.pos is not None

        # Snapshot entity ids that already existed before we interact (natural
        # spawning is triggered below by setting the world time to midnight).
        known_ids = set()
        for p in a.packets:
            if p[0] == 0x01:
                try:
                    known_ids.add(parse_add_entity(p[1])['id'])
                except Exception:
                    pass
        st_time = len(a.packets)
        a.command('time set midnight')
        # round 128: slow-host safety — wait for the real reply instead of a fixed 0.6s.
        time_ok = wait_for(lambda: chat_text(a.packets, st_time, '18000'), 4.0) or ''
        result['details']['time_set_midnight'] = (time_ok or '')[:120]
        result['checks']['time_midnight'] = bool(time_ok)

        # round 129: doMobSpawning=false right at night start — the whole summon/attack phase
        # must see zero non-summoned hostile entities (natural spawns suppressed before the
        # hostile cap can fill), then section 5 re-enables it for the positive control.
        st_off_cmd = len(a.packets)
        a.command('gamerule doMobSpawning false')
        off_ack = wait_for(lambda: chat_text(a.packets, st_off_cmd, 'now set to: false'), 4.0)
        result['details']['mobspawn_off_reply'] = (off_ack or '')[:160]

        start_mode = len(a.packets)
        a.command('gamemode survival')
        if not wait_for(lambda: chat_text(a.packets, start_mode, 'Survival'), 4.0):
            raise AssertionError('ProbeA did not enter Survival for the chase')
        # ---- 1) /summon zombie 3 blocks east of the player ----
        sx, sy, sz = px + 3.0, py, pz
        st0 = len(a.packets)
        a.command('summon zombie %.2f %.2f %.2f' % (sx, sy, sz))
        text = wait_for(lambda: chat_text(a.packets, st0, 'Summoned new'), 4.0)
        m = re.search(r'network entity id (\d+)', text or '')
        summoned_id = int(m.group(1)) if m else None
        result['details']['summon_text'] = (text or '')[:240]
        result['details']['summoned_id'] = summoned_id
        result['checks']['summon_feedback'] = summoned_id is not None

        mob = wait_for(lambda: next(
            (parse_add_entity(p[1]) for p in a.packets[st0:]
             if p[0] == 0x01 and parse_add_entity(p[1])['id'] == summoned_id), None), 4.0)
        result['details']['summon_add_entity'] = mob
        result['checks']['add_entity_zombie'] = (mob is not None and mob['type'] == 150
                                                 and abs(mob['x'] - sx) < 2.0)
        if summoned_id is None or mob is None:
            raise RuntimeError('summon did not produce Add Entity')

        # ---- 2) AI chase: mob moves toward the player (Sync Entity Position 0x23) ----
        st1 = len(a.packets)
        sync = wait_for(lambda: next(
            (parse_sync_position(p[1]) for p in a.packets[st1:]
             if p[0] == 0x23 and parse_sync_position(p[1])['id'] == summoned_id), None), 4.0)
        result['details']['chase_sync'] = sync
        moved = sync is not None and ((sync['x'] - px) ** 2 + (sync['z'] - pz) ** 2 <
                                      (mob['x'] - px) ** 2 + (mob['z'] - pz) ** 2)
        result['checks']['ai_chase_move'] = moved

        # ---- 3) Player melee with a diamond sword (7 dmg -> 3 hits kill 20 hp) ----
        a.command('gamemode creative')
        time.sleep(0.4)
        a.creative_slot(36, 1, DIAMOND_SWORD_ID)
        time.sleep(0.5)
        a.command('gamemode survival')
        st_hurt = len(a.packets)
        hurt_seen = False
        removed = False
        drop_seen = None
        for hit in range(8):
            a.send(0x19, vi(summoned_id) + vi(1) + b'\x00')
            time.sleep(0.62)
            for p in a.packets[st_hurt:]:
                if p[0] == 0x22:
                    ev = parse_entity_event(p[1])
                    if ev and ev['id'] == summoned_id and ev['event'] == 2:
                        hurt_seen = True
                if p[0] == 0x4B and summoned_id in parse_remove(p[1]):
                    removed = True
            if removed:
                break
        result['checks']['player_attack_hurt_event'] = hurt_seen
        result['checks']['player_attack_kill_remove'] = removed
        # Drop: item Add Entity (type=71) near the mob position after death.
        drop_seen = wait_for(lambda: next(
            (parse_add_entity(p[1]) for p in a.packets[st_hurt:]
             if p[0] == 0x01 and parse_add_entity(p[1])['type'] == 71
             and abs(parse_add_entity(p[1])['x'] - mob['x']) < 3.0), None), 3.0)
        result['details']['drop_entity'] = drop_seen
        # Round 48: vanilla zombie loot is genuinely random (rotten flesh count 0-2; no
        # guaranteed drop), so a zombie kill may legitimately produce no item entity. The
        # drop path is proven deterministically with a pig (porkchop 1-3 -> always drops).
        result['details']['zombie_drop_entity'] = drop_seen
        # round 130: doMobLoot real gate — pig1 killed with doMobLoot=false must be removed
        # without a porkchop drop (porkchop 1-3 is a guaranteed drop when enabled);
        # pig2 killed after re-enabling must drop the guaranteed porkchop.
        st_loot_off = len(a.packets)
        a.command('gamerule doMobLoot false')
        loot_off_ack = wait_for(
            lambda: chat_text(a.packets, st_loot_off, 'now set to: false'), 4.0)
        result['details']['mobloot_off_reply'] = (loot_off_ack or '')[:160]

        st_pig = len(a.packets)
        a.command('summon pig %.2f %.2f %.2f' % (mob['x'], mob['y'], mob['z']))
        pig_text = wait_for(lambda: chat_text(a.packets, st_pig, 'Summoned new'), 4.0)
        mp = re.search(r'network entity id (\d+)', pig_text or '')
        pig_id = int(mp.group(1)) if mp else None
        result['details']['summoned_pig_id'] = pig_id
        pig_removed = False
        if pig_id is not None:
            for hit in range(6):
                a.send(0x19, vi(pig_id) + vi(1) + b'\x00')
                time.sleep(0.62)
                for p in a.packets[st_pig:]:
                    if p[0] == 0x4B and pig_id in parse_remove(p[1]):
                        pig_removed = True
                if pig_removed:
                    break
        time.sleep(1.2)
        pig_drop_off = next(
            (parse_add_entity(p[1]) for p in a.packets[st_pig:]
             if p[0] == 0x01 and parse_add_entity(p[1])['type'] == 71
             and abs(parse_add_entity(p[1])['x'] - mob['x']) < 3.0), None)
        result['details']['pig_drop_when_disabled'] = pig_drop_off
        result['checks']['mob_loot_suppressed_when_disabled'] = (
            bool(loot_off_ack) and pig_removed and pig_drop_off is None)

        st_loot_on = len(a.packets)
        a.command('gamerule doMobLoot true')
        loot_on_ack = wait_for(
            lambda: chat_text(a.packets, st_loot_on, 'now set to: true'), 4.0)
        result['details']['mobloot_on_reply'] = (loot_on_ack or '')[:160]

        st_pig2 = len(a.packets)
        a.command('summon pig %.2f %.2f %.2f' % (mob['x'], mob['y'], mob['z']))
        pig2_text = wait_for(lambda: chat_text(a.packets, st_pig2, 'Summoned new'), 4.0)
        mp2 = re.search(r'network entity id (\d+)', pig2_text or '')
        pig2_id = int(mp2.group(1)) if mp2 else None
        result['details']['summoned_pig2_id'] = pig2_id
        pig2_removed = False
        if pig2_id is not None:
            for hit in range(6):
                a.send(0x19, vi(pig2_id) + vi(1) + b'\x00')
                time.sleep(0.62)
                for p in a.packets[st_pig2:]:
                    if p[0] == 0x4B and pig2_id in parse_remove(p[1]):
                        pig2_removed = True
                if pig2_removed:
                    break
        pig_drop = wait_for(lambda: next(
            (parse_add_entity(p[1]) for p in a.packets[st_pig2:]
             if p[0] == 0x01 and parse_add_entity(p[1])['type'] == 71
             and abs(parse_add_entity(p[1])['x'] - mob['x']) < 3.0), None), 3.0) if pig2_id else None
        result['details']['pig_drop_entity'] = pig_drop
        result['checks']['pig_kill_remove'] = pig_removed and pig2_removed
        result['checks']['mob_drop_item_entity'] = pig_drop is not None and bool(loot_on_ack)
        pids_hurt = sorted({p[0] for p in a.packets[st_hurt:]})
        result['details']['attack_pids'] = pids_hurt

        # ---- 4) Mob melee on player (survival): summon adjacent zombie ----
        a.command('gamemode survival')
        time.sleep(0.5)
        st2 = len(a.packets)
        st2_cmd = len(a.packets)
        a.command('summon zombie %.2f %.2f %.2f' % (px + 1.0, py, pz))
        text2 = wait_for(lambda: chat_text(a.packets, st2_cmd, 'Summoned new'), 4.0)
        m2 = re.search(r'network entity id (\d+)', text2 or '')
        zombie2 = int(m2.group(1)) if m2 else None
        result['details']['summoned_id_2'] = zombie2
        result['checks']['summon_second'] = zombie2 is not None

        before = next((parse_set_health(p[1])['health'] for p in reversed(a.packets[:st2])
                       if p[0] == 0x66), 20.0)

        def mob_hit_player():
            damage, hurt = None, False
            for pid, body, _ in a.packets[st2:]:
                if pid == 0x19:
                    info = parse_damage_event(body)
                    if (info['id'] == a.entity_id and info['damage_type'] == 28
                            and info['cause'] == info['direct'] == zombie2):
                        damage = info
                elif pid == 0x29 and read_vi(body)[0] == a.entity_id:
                    hurt = True
                elif pid == 0x66 and damage and hurt:
                    after = parse_set_health(body)['health']
                    if 0 < after < before:
                        return {'damage_event': damage, 'hurt': hurt, 'health': [before, after]}
            return None

        hit = wait_for(mob_hit_player, 8.0)
        result['details']['mob_hit_player'] = hit
        pids_mob = sorted({p[0] for p in a.packets[st2:]})
        result['details']['mob_attack_pids'] = pids_mob
        result['checks']['mob_attack_player'] = hit is not None
        # Isolate spawn timing from repeated melee damage.
        a.command('gamemode creative')

        # ---- 5) Natural hostile spawn at night (world time was set to midnight) ----
        # round 129: doMobSpawning real gate — false suppresses natural spawns for a window,
        # true resumes (positive control). /summon & existing-mob AI are unaffected.
        def seen_hostile_ids():
            ids = set()
            for p in a.packets:
                if p[0] == 0x01:
                    try:
                        e = parse_add_entity(p[1])
                    except Exception:
                        continue
                    if e['type'] in HOSTILE_ENTITY_TYPES:
                        ids.add(e['id'])
            return ids

        def hostiles_new(start_pkt, excluded):
            out = []
            for p in a.packets[start_pkt:]:
                if p[0] == 0x01:
                    try:
                        e = parse_add_entity(p[1])
                    except Exception:
                        continue
                    if e['id'] not in excluded and e['type'] in HOSTILE_ENTITY_TYPES:
                        out.append(e)
            return out

        excluded_ids = set(known_ids)
        excluded_ids.add(summoned_id)
        if zombie2:
            excluded_ids.add(zombie2)
        excluded_off = seen_hostile_ids() | excluded_ids

        st_off_window = len(a.packets)
        time.sleep(4.5)
        suppressed_all = hostiles_new(0, excluded_off)
        suppressed_window = hostiles_new(st_off_window, excluded_off)
        result['details']['mobspawn_off_window'] = suppressed_window
        result['details']['mobspawn_off_all'] = suppressed_all
        result['checks']['natural_spawn_suppressed_when_disabled'] = (
            bool(off_ack) and not suppressed_all and not suppressed_window)

        st_on_cmd = len(a.packets)
        a.command('gamerule doMobSpawning true')
        on_ack = wait_for(lambda: chat_text(a.packets, st_on_cmd, 'now set to: true'), 4.0)
        st_wait = len(a.packets)
        spawned = wait_for(
            lambda: (hostiles_new(st_wait, excluded_off) or [None])[0], 18.0)
        result['details']['mobspawn_on_reply'] = (on_ack or '')[:160]
        result['details']['natural_spawn'] = spawned
        result['details']['known_ids_before'] = sorted(known_ids)
        result['checks']['natural_spawn_hostile'] = spawned is not None and bool(on_ack)

        # ---- 6) /summon error paths ----
        st3 = len(a.packets)
        a.command('summon definitely_not_a_mob %.2f %.2f %.2f' % (px, py, pz))
        bad = wait_for(lambda: chat_text(a.packets, st3, 'Unknown entity type'), 3.0)
        result['checks']['summon_unknown_type_error'] = bool(bad)
        result['details']['unknown_type_text'] = (bad or '')[:200]

        # ---- 7) /summon into an unloaded chunk must fail explicitly ----
        st4 = len(a.packets)
        a.command('summon zombie 3000.0 100.0 3000.0')
        unloaded = wait_for(lambda: chat_text(a.packets, st4, 'not loaded'), 4.0)
        result['checks']['summon_unloaded_chunk_error'] = bool(unloaded)
        result['details']['unloaded_text'] = (unloaded or '')[:240]

        if args.movement:
            movement_course(a, result)
        result['keepalive_answered'] = sum(1 for p in a.packets if p[0] == 0x2B)
        result['bot_error'] = a.error
        a.command('stop')
        proc.wait(timeout=45)
    except Exception as exc:  # noqa: BLE001 - recorded in JSON
        result['error'] = repr(exc)
    finally:
        try:
            if a is not None:
                a.close()
        except Exception:
            pass
        try:
            proc.wait(timeout=max(10, args.seconds + 15))
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=10)
        log.close()
        result['host_exit'] = proc.returncode

    checks = result.get('checks', {})
    checks['clean_host_exit'] = result['host_exit'] == 0
    failed = [k for k, v in checks.items() if not v]
    result['failed'] = failed
    result['pass'] = not failed and 'error' not in result
    (out / 'mob_probe.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf8')
    for k, v in checks.items():
        print(('PASS ' if v else 'FAIL ') + k)
    if 'error' in result:
        print('ERROR', result['error'])
    print(json.dumps({k: result[k] for k in ('checks', 'failed', 'pass', 'host_exit')},
                     ensure_ascii=False))
    return 0 if result['pass'] else 1


if __name__ == '__main__':
    sys.exit(main())
