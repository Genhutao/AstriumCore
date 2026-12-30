#!/usr/bin/env python3
"""B1c protocol probe: potion drinking, milk/honey, effect settlement (regen/poison/wither),
environmental survival damage (fall/lava/fire-res/drown), natural regen.

Real 1.21.11 paths only: creative slot packets create real potions with component 49,
then `/gamemode survival`; Use Item 0x40 drinks them; `/effect` drives effect gameplay;
lava/water blocks + `/tp` + real Player Position(0x1D) descent drive environmental damage.
Ticks run at the fixture's fast rate (40 tps → 10 ticks = 0.25 s real).
"""
from __future__ import annotations

import argparse
import re
import shutil
import struct
import sys
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import Bot, free_port, item_id, offline_uuid, vi
from container_round2_probe import (start_host, connect, find_region, read_vi)
from enchanting_probe import Checks

POTION = item_id('POTION')
GLASS_BOTTLE = item_id('GLASS_BOTTLE')
MILK_BUCKET = item_id('MILK_BUCKET')
HONEY_BOTTLE = item_id('HONEY_BOTTLE')
# Potions.java registration order ids (BasePotionContents.TYPES)
P_HEALING = 24
P_REGEN = 31
P_POISON = 28
P_FIRE_RES = 11
SEQ = 100


def creative_potion(bot, index, value):
    raw = b'\x01' + vi(value) + bytes(3)
    bot.send(0x37, struct.pack('>h', index) + vi(1) + vi(POTION) + vi(1) + vi(0) +
             vi(49) + vi(len(raw)) + raw)


def hold(bot, slot):
    bot.send(0x34, struct.pack('>h', slot))
    time.sleep(0.35)


def use_item(bot):
    global SEQ
    SEQ += 1
    bot.send(0x40, vi(0) + vi(SEQ) + struct.pack('>ff', 0.0, 0.0))


def move(bot, x, y, z, ground=0):
    bot.send(0x1D, struct.pack('>dddB', x, y, z, 1 if ground else 0))


def healths(bot, start=0):
    out = []
    for p in bot.packets[start:]:
        if p[0] == 0x66:
            b = p[1]
            h = struct.unpack('>f', b[:4])[0]
            food, off = read_vi(b, 4)
            sat = struct.unpack('>f', b[off:off + 4])[0]
            out.append((h, food, sat))
    return out


def effects_added(bot, start=0):
    out = []
    for p in bot.packets[start:]:
        if p[0] == 0x82:
            b = p[1]
            off = 0
            eid, off = read_vi(b, off)
            eff, off = read_vi(b, off)
            amp, off = read_vi(b, off)
            dur, off = read_vi(b, off)
            out.append((eid, eff, amp, dur))
    return out


def effects_removed(bot, start=0):
    out = []
    for p in bot.packets[start:]:
        if p[0] == 0x4C:
            b = p[1]
            off = 0
            eid, off = read_vi(b, off)
            eff, off = read_vi(b, off)
            out.append((eid, eff))
    return out


def wait_for(fn, timeout=3.0, step=0.04):
    end = time.time() + timeout
    while time.time() < end:
        value = fn()
        if value:
            return value
        time.sleep(step)
    return fn()


def wait_health(bot, start, pred, timeout=3.0):
    return wait_for(lambda: next((h for h in healths(bot, start) if pred(h)), None), timeout)


def full_health(bot, ck, label):
    """Top the player up to 20 HP through a strong regeneration effect, then clear effects."""
    bot.command('effect clear ProbeA')
    time.sleep(0.25)
    bot.command('effect give ProbeA regeneration 8 4')
    end = time.time() + 4.0
    while time.time() < end:
        hs = healths(bot)
        if hs and hs[-1][0] >= 20.0:
            break
        time.sleep(0.08)
    bot.command('effect clear ProbeA')
    time.sleep(0.4)
    hs = healths(bot)
    cur = hs[-1][0] if hs else -1
    ck.check(label, cur >= 19.5, f'health={cur}')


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
    ops = out / 'ops.json'
    ops.write_text('[{"uuid": "%s", "name": "ProbeA", "level": 4, '
                   '"bypassesPlayerLimit": false}]'
                   % uuid.UUID(bytes=offline_uuid('ProbeA')), encoding='utf8')
    classes = f'{args.classes.resolve()};{args.demo.resolve()}'
    result = {'checks': {}}
    port = free_port()
    log_path = out / 'host.log'
    proc = start_host(host, out, world, port, args.seconds + 14, ops, classes)
    bot = None
    try:
        bot = connect(port, result)
        time.sleep(0.9)
        # creative item setup: real potions with component 49 + milk/honey in hotbar
        for idx, pid in ((36, P_HEALING), (37, P_REGEN), (38, P_POISON), (39, P_FIRE_RES)):
            creative_potion(bot, idx, pid)
            time.sleep(0.08)
        bot.creative_slot(40, 1, MILK_BUCKET)
        time.sleep(0.1)
        bot.creative_slot(41, 1, HONEY_BOTTLE)
        time.sleep(0.5)
        # Isolate potion healing and poison from the independent 10-tick food
        # regeneration cycle. The food probe covers the default enabled rule.
        start = len(bot.packets)
        bot.command('gamerule naturalRegeneration false')
        ck.check('survival.isolate_potion_healing',
                 bool(bot.wait_text('naturalRegeneration is now set to: false', start=start)),
                 'naturalRegeneration=false')
        bot.command('gamemode survival')
        time.sleep(0.5)
        bot.command('effect clear ProbeA')
        time.sleep(0.3)

        # A timed use takes 32 ticks (40 for honey), plus scheduling on slow builders.
        # ---- T1: healing potion (instant health 4) -> health 10 -> 14, glass bottle ----
        bot.command('damage ProbeA 10')
        time.sleep(0.5)
        hold(bot, 0)
        st1 = len(bot.packets)
        use_item(bot)
        h14 = wait_health(bot, st1, lambda h: abs(h[0] - 14.0) < 0.01, 8.0)
        ev = wait_for(lambda: next((p for p in bot.packets[st1:]
                                    if p[0] == 0x22 and len(p[1]) >= 5 and p[1][4] == 9), None), 1.0)
        time.sleep(0.4)
        log_t1 = log_path.read_text(encoding='utf-8', errors='replace')
        ck.check('survival.healing_potion_instant_health',
                 bool(h14 and ev and 'DRINK APPLIED: health=14.00' in log_t1 and
                      '(use_item: drink consumed)' in log_t1),
                 f'h14={h14} complete_using_item={bool(ev)} '
                 f'drink_log={"DRINK APPLIED: health=14.00" in log_t1}')

        # ---- T2: regeneration potion -> 0x82 effect 9 + periodic real heal ----
        bot.command('effect clear ProbeA')
        time.sleep(0.25)
        bot.command('damage ProbeA 8')
        time.sleep(0.45)
        hold(bot, 1)
        st3 = len(bot.packets)
        use_item(bot)
        eff9 = wait_for(lambda: next((e for e in effects_added(bot, st3) if e[1] == 9), None), 8.0)
        time.sleep(2.9)
        hs = healths(bot, st3)
        healed = hs[-1][0] if hs else None
        log_t2 = log_path.read_text(encoding='utf-8', errors='replace')
        drink_healths = [float(x) for x in re.findall(r'DRINK APPLIED: health=([0-9.]+)', log_t2)]
        h_before = drink_healths[1] if len(drink_healths) >= 2 else None
        ck.check('survival.regeneration_potion_effect_and_heal',
                 bool(eff9 and h_before is not None and healed is not None and healed > h_before),
                 f'effect={eff9} health_before={h_before} health_after={healed}')

        # ---- T3: poison potion -> periodic damage clamped >=1; milk clears effect ----
        bot.command('effect clear ProbeA')
        time.sleep(0.25)
        full_health(bot, ck, 'survival.health_restored_before_poison')
        bot.command('damage ProbeA 15')
        time.sleep(0.5)
        hold(bot, 2)
        st5 = len(bot.packets)
        use_item(bot)
        eff18 = wait_for(lambda: next((e for e in effects_added(bot, st5) if e[1] == 18), None), 8.0)
        time.sleep(3.1)
        h_poison = healths(bot, st5)
        hp = h_poison[-1][0] if h_poison else None
        log_p = log_path.read_text(encoding='utf-8', errors='replace')
        ck.check('survival.poison_potion_damages_not_below_1',
                 bool(eff18 and hp is not None and 1.0 <= hp < 5.0 and
                      'cause=poison' in log_p),
                 f'effect={eff18} health_after_poison={hp} '
                 f'poison_log={"cause=poison" in log_p}')
        hold(bot, 4)  # milk bucket
        st6 = len(bot.packets)
        use_item(bot)
        rm18 = wait_for(lambda: next((e for e in effects_removed(bot, st6) if e[1] == 18), None), 8.0)
        hs_after_milk = healths(bot, st6)
        hp2 = hs_after_milk[-1][0] if hs_after_milk else None
        time.sleep(1.6)
        hs_later = healths(bot, st6)
        hp3 = hs_later[-1][0] if hs_later else None
        ck.check('survival.milk_clears_poison',
                 bool(rm18 and hp2 is not None and hp3 is not None and hp3 >= hp2),
                 f'removed={rm18} health_after_milk={hp2} health_later={hp3}')

        # ---- T4: honey bottle -> food + clears poison + glass bottle ----
        bot.command('effect give ProbeA poison 6 0')
        time.sleep(1.5)
        hold(bot, 5)
        st7 = len(bot.packets)
        use_item(bot)
        rm18b = wait_for(lambda: next((e for e in effects_removed(bot, st7) if e[1] == 18), None), 8.0)
        ev_honey = wait_for(lambda: next((p for p in bot.packets[st7:]
                                          if p[0] == 0x22 and len(p[1]) >= 5 and p[1][4] == 9), None), 1.0)
        ck.check('survival.honey_clears_poison_and_eats',
                 bool(rm18b and ev_honey),
                 f'removed={rm18b} complete_using_item={bool(ev_honey)}')

        # ---- T5: fire resistance blocks lava; clearing it re-enables lava damage ----
        full_health(bot, ck, 'survival.health_restored_before_lava')
        hold(bot, 3)  # fire resistance potion
        st8 = len(bot.packets)
        use_item(bot)
        eff11 = wait_for(lambda: next((e for e in effects_added(bot, st8) if e[1] == 11), None), 8.0)
        bot.command('setblock 4 -59 4 lava')
        time.sleep(0.3)
        bot.command('tp ProbeA 4.5 -59 4.5')
        time.sleep(0.25)
        move(bot, 4.5, -59.0, 4.5, 1)  # confirm real position to the native position authority
        time.sleep(1.2)
        hs_fr = healths(bot, st8)
        h_fr = hs_fr[-1][0] if hs_fr else None
        log1 = log_path.read_text(encoding='utf-8', errors='replace')
        lava_while_fr = 'cause=lava' in log1
        bot.command('effect clear ProbeA')
        time.sleep(0.68)
        hs_lv = healths(bot, st8)
        h_lv = hs_lv[-1][0] if hs_lv else None
        bot.command('fill 1 -59 1 8 -59 8 air')
        time.sleep(0.3)
        bot.command('tp ProbeA 0.5 -59 0.5')
        time.sleep(0.25)
        move(bot, 0.5, -59.0, 0.5, 1)
        time.sleep(0.5)
        log2 = log_path.read_text(encoding='utf-8', errors='replace')
        ck.check('survival.fire_resistance_blocks_lava',
                 bool(eff11 and not lava_while_fr and h_fr is not None and h_fr >= 19.5),
                 f'effect={eff11} lava_while_fr={lava_while_fr} health={h_fr}')
        log_after_cleanup = log_path.read_text(encoding='utf-8', errors='replace')
        lava_lines = log_after_cleanup.count('cause=lava')
        ck.check('survival.lava_damage_after_effect_cleared',
                 bool(h_lv is not None and h_fr is not None and h_lv <= h_fr - 4.0 and
                      'cause=lava' in log2 and h_lv >= 8.0),
                 f'health {h_fr} -> {h_lv} lava_log={"cause=lava" in log2} lava_lines={lava_lines}')

        # ---- T6: fall damage from real descent (0x1D moves) ----
        full_health(bot, ck, 'survival.health_restored_before_fall')
        st9 = len(bot.packets)
        bot.command('tp ProbeA 0.5 -48 0.5')
        time.sleep(0.45)
        for y in (-49.5, -51.0, -52.5, -54.0, -55.5, -57.0, -58.5):
            move(bot, 0.5, y, 0.5, 0)
            time.sleep(0.07)
        move(bot, 0.5, -59.0, 0.5, 1)
        time.sleep(1.1)
        hs_fall = healths(bot, st9)
        h_fall = hs_fall[-1][0] if hs_fall else None
        log_f = log_path.read_text(encoding='utf-8', errors='replace')
        ck.check('survival.fall_damage_on_landing',
                 bool(h_fall is not None and h_fall <= 15.0 and
                      'play survival fall:' in log_f and 'cause=fall' in log_f),
                 f'health_after_fall={h_fall} fall_log={"play survival fall:" in log_f}')

        # ---- T7: drowning (air 300 ticks) after entering real water ----
        full_health(bot, ck, 'survival.health_restored_before_drown')
        st10 = len(bot.packets)
        bot.command('setblock 0 -59 0 water')
        bot.command('setblock 0 -58 0 water')
        bot.command('tp ProbeA 0.5 -59 0.5')
        time.sleep(0.25)
        bot.command('damage ProbeA 18')
        time.sleep(17.2)
        hs_dr = healths(bot, st10)
        h_dr = min(h[0] for h in hs_dr) if hs_dr else None
        log_d = log_path.read_text(encoding='utf-8', errors='replace')
        ck.check('survival.drown_damage_after_air_depleted',
                 bool('cause=drown' in log_d and h_dr is not None and h_dr <= 8.0),
                 f'min_health={h_dr} drown_log={"cause=drown" in log_d}')
        bot.command('setblock 0 -59 0 air')
        bot.command('setblock 0 -58 0 air')
        time.sleep(0.3)
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        try:
            proc.wait(timeout=args.seconds + 60)
        except Exception:
            proc.kill()
    ck.check('host.exit_zero', proc.returncode == 0, f'rc={proc.returncode}')
    log = log_path.read_text(encoding='utf-8', errors='replace') if log_path.exists() else ''
    ck.check('host.log_drink_applied',
             log.count('DRINK APPLIED') >= 4 and 'APPLIED' in log,
             f'drink_lines={log.count("DRINK APPLIED")} eat_lines={log.count("EAT APPLIED")}')
    ck.check('host.log_regen_heal_sync',
             'play survival heal: player=1 regeneration' in log,
             f'regen_heal_lines={log.count("play survival heal: player=1 regeneration")}')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path,
                    default=ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_host.exe')
    ap.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    ap.add_argument('--demo', type=Path, default=ROOT / 'java/demo/build/classes')
    ap.add_argument('--region', type=Path, default=None)
    ap.add_argument('--out', type=Path, default=ROOT / 'build' / 'survival-probe')
    ap.add_argument('--seconds', type=int, default=58)
    args = ap.parse_args()
    region = args.region or find_region()
    if region is None or not Path(region).is_dir():
        raise SystemExit('fixture region not found (pass --region)')
    if not args.host.is_file():
        raise SystemExit(f'host not found: {args.host}')
    ck = Checks()
    print(f'[survival] host={args.host}')
    print(f'[survival] region={region}')
    run(args.host, Path(region), args.out, args, ck)
    total = ck.n
    passed = total - ck.fails
    print(f'[survival] RESULT {"PASS" if ck.fails == 0 else "FAIL"} ({passed}/{total} checks passed)')
    return 0 if ck.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
