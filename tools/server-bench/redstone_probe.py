#!/usr/bin/env python3
"""Headless protocol redstone probe using /setblock + /cmdstate + right-click.

Exercises the real server path (command store writes -> neighbour notifications ->
redstone rules -> BlockUpdate 0x08; Use Item On -> mc_redstone_interact) for
repeater, comparator, observer, piston/sticky piston, support drops and interactions.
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
from functional_probe import Bot, free_port, offline_uuid, read_vi, unpack_block_pos
from functional_probe import nbt_texts


def cmd(bot, text, expect=None, timeout=3.0):
    st = len(bot.packets)
    bot.command(text)
    end = time.time() + timeout
    texts = []
    while time.time() < end:
        texts = []
        for p in bot.packets[st:]:
            if p[0] in (0x77, 0x3F, 0x21):
                texts.extend(nbt_texts(p[1]))
        joined = ' | '.join(texts)
        if expect is None or expect in joined:
            return joined
        time.sleep(0.03)
    return ' | '.join(texts)


def state(bot, x, y, z):
    # round 128: a single slow-host tick stall (observed 11s in /cmdstate exec) must not turn
    # into a false redstone failure; wait up to 12s for the real reply.
    joined = cmd(bot, f'cmdstate block {x} {y} {z}', 'STATE', 12.0)
    m = re.search(r'STATE %d %d %d = ([^|]+)' % (x, y, z), joined)
    if not m:
        return ''
    return m.group(1).strip()


def setblock(bot, x, y, z, spec, expect='Changed the block'):
    joined = cmd(bot, f'setblock {x} {y} {z} {spec}', expect, 3.0)
    return expect in joined, joined


def _read_varlong(data, off):
    value = 0
    for shift in range(0, 70, 7):
        b = data[off]
        off += 1
        value |= (b & 0x7F) << shift
        if not (b & 0x80):
            break
    return value, off


def updates_since(bot, start):
    """Decode 0x08 Block Update and 0x52 Section Blocks Update (round3).

    The host batches >=2 dirty positions in one section into 0x52 (latest state per
    position); single-position ticks stay 0x08. Both are flattened in packet order.
    """
    out = []
    for p in bot.packets[start:]:
        if p[0] == 0x08:
            x, y, z = unpack_block_pos(struct.unpack('>q', p[1][:8])[0])
            st, _ = read_vi(p[1], 8)
            out.append((x, y, z, st))
        elif p[0] == 0x52:
            try:
                key = struct.unpack('>q', p[1][:8])[0] & 0xFFFFFFFFFFFFFFFF
                sx = (key >> 42) & 0x3FFFFF
                if sx >= (1 << 21):
                    sx -= 1 << 22
                sz = (key >> 20) & 0x3FFFFF
                if sz >= (1 << 21):
                    sz -= 1 << 22
                sy = key & 0xFFFFF
                if sy >= (1 << 19):
                    sy -= 1 << 20
                count, off = read_vi(p[1], 8)
                for _ in range(count):
                    packed, off = _read_varlong(p[1], off)
                    state = packed >> 12
                    local = packed & 0xFFF
                    lx = (local >> 8) & 15
                    ly = local & 15
                    lz = (local >> 4) & 15
                    out.append((sx * 16 + lx, sy * 16 + ly, sz * 16 + lz, state))
            except Exception:
                continue
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--region', type=Path, required=True)
    ap.add_argument('--plugins', type=Path, required=True)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--seconds', type=int, default=60)
    ap.add_argument('--debug', action='store_true',
                    help='pass MCCHAJIAN_REDSTONE_DBG=1 to the host (piston/plan trace)')
    ap.add_argument('--piston-anim', action='store_true',
                    help='also assert moving_piston 0x08 intermediate updates during piston '
                         'extend/retract (round3; requires a host with moving_piston animation)')
    args = ap.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    world = out / 'world'
    shutil.copytree(args.region, world / 'region')
    for name in ('level.dat', 'data'):
        src = args.region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    (out / 'tools/codegen').mkdir(parents=True, exist_ok=True)
    (out / 'tools/codegen/deps-cp.txt').write_bytes(
        (root / 'tools/codegen/deps-cp.txt').read_bytes())
    plugins = out / 'plugins'
    plugins.mkdir()
    for jar in args.plugins.glob('*.jar'):
        (plugins / jar.name).write_bytes(jar.read_bytes())
    ops = out / 'ops.json'
    ops.write_text(json.dumps([{'uuid': str(uuid.UUID(bytes=offline_uuid('ProbeA'))),
                                'name': 'ProbeA', 'level': 4,
                                'bypassesPlayerLimit': False}]), encoding='utf8')
    port = free_port()
    classes = f'{root}/java/rt/build/classes;{root}/java/demo/build/classes'
    cmdline = [str(args.host), '40', '--fast', '--no-probe', '--net-port', str(port),
               '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
               '--store-area', '4', '--hold-seconds', str(args.seconds),
               '--classes', classes, '--max-players', '4', '--plugins', str(plugins)]
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    env['MCCHAJIAN_OPS_JSON'] = str(ops)
    if args.debug:
        env['MCCHAJIAN_REDSTONE_DBG'] = '1'
    log = (out / 'host.log').open('wb')
    proc = subprocess.Popen(cmdline, cwd=out, env=env, stdout=log, stderr=subprocess.STDOUT)
    log.close()
    result = {'checks': {}, 'scenes': {}}
    bot = None
    try:
        for _ in range(80):
            try:
                bot = Bot(port, 1, 'ProbeA', result)
                bot.start()
                if bot.ready.wait(3):
                    break
                if bot.error and '正在启动' in bot.error:
                    bot.close()
                    time.sleep(0.15)
                    continue
                raise RuntimeError('join failed: ' + str(bot.error))
            except OSError:
                time.sleep(0.15)
        else:
            raise RuntimeError('host not ready')
        time.sleep(1.0)
        # Stand next to the test area (y=100) so Use Item On passes the 5.5-block reach
        # check; /setblock writes are loaded-chunk only and do not depend on player pos.
        cmd(bot, 'tp 3.5 100 1.5', 'Teleported')
        time.sleep(0.3)
        bot.move(3.5, 100.0, 1.5)
        time.sleep(0.4)

        # ---------------- A. lever -> repeater(delay=2) -> lamp ----------------
        setblock(bot, 2, 99, 0, 'stone')  # floor lever needs sturdy support below
        ok1, _ = setblock(bot, 2, 100, 0, 'lever[face=floor,facing=east,powered=false]')
        ok2, _ = setblock(bot, 3, 100, 0,
                          'repeater[facing=west,delay=2,locked=false,powered=false]')
        ok3, _ = setblock(bot, 4, 100, 0, 'redstone_lamp[lit=false]')
        time.sleep(0.3)
        s_lever0 = state(bot, 2, 100, 0)
        s_rep0 = state(bot, 3, 100, 0)
        s_lamp0 = state(bot, 4, 100, 0)
        result['scenes']['repeater_initial'] = [s_lever0, s_rep0, s_lamp0]
        result['checks']['repeater_placed'] = (ok1 and ok2 and ok3 and
                                               'powered=false' in s_rep0 and 'lit=false' in s_lamp0)
        # right-click lever ON; record timing of block updates at lever/repeater/lamp.
        st_up = len(bot.packets)
        t0 = time.time()
        bot.use_item_on(2, 100, 0, 1, 1)
        time.sleep(0.9)
        up = updates_since(bot, st_up)
        result['scenes']['repeater_on_updates'] = up
        s_lever1 = state(bot, 2, 100, 0)
        s_rep1 = state(bot, 3, 100, 0)
        s_lamp1 = state(bot, 4, 100, 0)
        result['scenes']['repeater_on_states'] = [s_lever1, s_rep1, s_lamp1]
        result['checks']['lever_toggled_on'] = 'powered=true' in s_lever1
        result['checks']['repeater_on_after_delay'] = 'powered=true' in s_rep1
        result['checks']['lamp_on_from_repeater'] = 'lit=true' in s_lamp1
        # right-click lever OFF; repeater turns off after delay, lamp after 4 more ticks.
        bot.use_item_on(2, 100, 0, 1, 2)
        time.sleep(1.1)
        s_lever2 = state(bot, 2, 100, 0)
        s_rep2 = state(bot, 3, 100, 0)
        s_lamp2 = state(bot, 4, 100, 0)
        result['scenes']['repeater_off_states'] = [s_lever2, s_rep2, s_lamp2]
        result['checks']['repeater_off_after_delay'] = ('powered=false' in s_rep2 and
                                                        'powered=false' in s_lever2)
        result['checks']['lamp_off_after_delay'] = 'lit=false' in s_lamp2
        # right-click repeater cycles delay 2 -> 3.
        bot.use_item_on(3, 100, 0, 1, 3)
        time.sleep(0.4)
        s_rep_delay = state(bot, 3, 100, 0)
        result['scenes']['repeater_delay_after_interact'] = s_rep_delay
        result['checks']['repeater_interact_delay'] = 'delay=3' in s_rep_delay

        # ---------------- B. comparator compare / subtract ----------------
        setblock(bot, 2, 100, 2, 'redstone_block')
        setblock(bot, 3, 100, 2,
                 'comparator[facing=west,mode=compare,powered=false]')
        setblock(bot, 4, 100, 2, 'redstone_lamp[lit=false]')
        time.sleep(0.6)
        s_comp_cmp = state(bot, 3, 100, 2)
        s_lamp_cmp = state(bot, 4, 100, 2)
        result['scenes']['comparator_compare'] = [s_comp_cmp, s_lamp_cmp]
        result['checks']['comparator_compare_output'] = (
            'powered=true' in s_comp_cmp and 'lit=true' in s_lamp_cmp)
        # subtract: back 15, side 15 -> output 0.
        setblock(bot, 2, 100, 4, 'redstone_block')
        setblock(bot, 3, 100, 4,
                 'comparator[facing=west,mode=subtract,powered=false]')
        setblock(bot, 4, 100, 4, 'redstone_lamp[lit=false]')
        setblock(bot, 3, 100, 5, 'redstone_block')
        time.sleep(0.7)
        s_comp_sub = state(bot, 3, 100, 4)
        s_lamp_sub = state(bot, 4, 100, 4)
        result['scenes']['comparator_subtract'] = [s_comp_sub, s_lamp_sub]
        result['checks']['comparator_subtract_zero'] = (
            'powered=false' in s_comp_sub and 'lit=false' in s_lamp_sub)
        # toggle mode via right-click: subtract -> compare.
        bot.use_item_on(3, 100, 4, 1, 4)
        time.sleep(0.5)
        s_comp_mode = state(bot, 3, 100, 4)
        result['scenes']['comparator_mode_after_interact'] = s_comp_mode
        result['checks']['comparator_interact_mode'] = 'mode=compare' in s_comp_mode
        # Clean up comparator lanes: the subtract lane's side redstone_block at (3,100,5) is
        # adjacent to the normal-piston lane at z=6 and would power it as soon as it is
        # placed (piston would extend before its planks exist).
        for (cx, cz) in ((2, 2), (3, 2), (4, 2), (2, 4), (3, 4), (4, 4), (3, 5)):
            setblock(bot, cx, 100, cz, 'air')
        time.sleep(0.3)

        # ---------------- C. observer pulse ----------------
        setblock(bot, 4, 100, 8, 'stone')
        setblock(bot, 3, 100, 8, 'observer[facing=east,powered=false]')
        setblock(bot, 2, 100, 8, 'redstone_lamp[lit=false]')
        time.sleep(0.4)
        st_obs = len(bot.packets)
        setblock(bot, 4, 100, 8, 'air')
        seen_observer = []
        seen_lamp = []
        end = time.time() + 1.0
        while time.time() < end:
            for p in bot.packets[st_obs:]:
                if p[0] == 0x08:
                    x, y, z = unpack_block_pos(struct.unpack('>q', p[1][:8])[0])
                    if (x, y, z) == (3, 100, 8) or (x, y, z) == (2, 100, 8):
                        pass
            s_now = state(bot, 3, 100, 8)
            if 'powered=true' in s_now:
                seen_observer.append(s_now)
            s_l = state(bot, 2, 100, 8)
            if 'lit=true' in s_l:
                seen_lamp.append(s_l)
            if seen_observer and seen_lamp:
                break
            time.sleep(0.02)
        time.sleep(0.8)
        obs_updates = [(x, y, z, s) for (x, y, z, s) in updates_since(bot, st_obs)
                       if (x, y, z) in ((3, 100, 8), (2, 100, 8))]
        result['scenes']['observer_updates'] = obs_updates
        result['scenes']['observer_pulse_seen'] = seen_observer[:2]
        result['scenes']['observer_lamp_seen'] = seen_lamp[:2]
        s_obs_final = state(bot, 3, 100, 8)
        s_lamp_final = state(bot, 2, 100, 8)
        result['checks']['observer_pulsed'] = bool(seen_observer) or len(obs_updates) >= 2
        result['checks']['observer_rests_unpowered'] = 'powered=false' in s_obs_final
        result['checks']['observer_lamp_pulsed'] = bool(seen_lamp) or any(
            x == 2 and y == 100 and z == 8 for x, y, z, _ in obs_updates)
        result['checks']['observer_lamp_final_off'] = 'lit=false' in s_lamp_final

        # ---------------- D. piston / sticky piston / unpushable ----------------
        setblock(bot, 3, 100, 6, 'piston[facing=east,extended=false]')
        setblock(bot, 4, 100, 6, 'oak_planks')
        st_piston = len(bot.packets)
        setblock(bot, 2, 100, 6, 'redstone_block')
        time.sleep(0.7)
        p_updates = updates_since(bot, st_piston)
        p_ext = state(bot, 3, 100, 6)
        p_head = state(bot, 4, 100, 6)
        p_far = state(bot, 5, 100, 6)
        result['scenes']['piston_extend'] = [p_ext, p_head, p_far]
        result['checks']['piston_extended'] = 'extended=true' in p_ext
        result['checks']['piston_pushed_block'] = 'oak_planks' in p_far
        result['checks']['piston_head_placed'] = 'piston_head' in p_head
        st_retract = len(bot.packets)
        setblock(bot, 2, 100, 6, 'air')
        time.sleep(0.7)
        p_retract_updates = updates_since(bot, st_retract)
        p_ret = state(bot, 3, 100, 6)
        p_far2 = state(bot, 5, 100, 6)
        p_back = state(bot, 4, 100, 6)
        result['scenes']['piston_retract'] = [p_ret, p_far2, p_back]
        result['checks']['piston_retracted'] = 'extended=false' in p_ret
        # Vanilla normal piston retract only removes the head: the pushed block stays at
        # x=5 and x=4 (head position) becomes air. (Paper oracle: oracle-piston-retract.log)
        result['checks']['piston_retract_clears_head'] = 'air' in p_back
        result['checks']['piston_retract_leaves_pushed_block'] = 'oak_planks' in p_far2
        # round3 (opt-in --piston-anim): moving_piston (state ids 2109..2120 in the
        # 1.21.11 registry: 6 facing × 2 type) must be broadcast via 0x08 on extend
        # (head x=4 + pushed destination x=5) and on retract (base x=3).
        result['scenes']['piston_extend_updates'] = p_updates
        result['scenes']['piston_retract_updates'] = p_retract_updates
        if args.piston_anim:
            MOVING = range(2109, 2121)
            ext_moving = [(x, y, z) for x, y, z, st in p_updates if st in MOVING]
            ret_moving = [(x, y, z) for x, y, z, st in p_retract_updates if st in MOVING]
            result['checks']['piston_extend_moving_piston_0x08'] = (
                (4, 100, 6) in ext_moving and (5, 100, 6) in ext_moving)
            result['checks']['piston_retract_moving_piston_0x08'] = (3, 100, 6) in ret_moving

        # sticky piston pulls block back on retract.
        setblock(bot, 3, 100, 10, 'sticky_piston[facing=east,extended=false]')
        setblock(bot, 4, 100, 10, 'oak_planks')
        setblock(bot, 2, 100, 10, 'redstone_block')
        time.sleep(0.8)
        sp_ext = state(bot, 4, 100, 10)
        sp_far_on = state(bot, 5, 100, 10)
        setblock(bot, 2, 100, 10, 'air')
        time.sleep(0.8)
        sp_back = state(bot, 4, 100, 10)
        sp_far = state(bot, 5, 100, 10)
        result['scenes']['sticky'] = [sp_ext, sp_far_on, sp_back, sp_far]
        result['checks']['sticky_pushes'] = 'oak_planks' in sp_far_on
        result['checks']['sticky_pulls_back'] = ('oak_planks' in sp_back and 'air' in sp_far)

        # obsidian cannot be pushed -> piston does not extend.
        setblock(bot, 3, 100, 12, 'piston[facing=east,extended=false]')
        setblock(bot, 4, 100, 12, 'obsidian')
        setblock(bot, 2, 100, 12, 'redstone_block')
        time.sleep(0.7)
        un_ext = state(bot, 3, 100, 12)
        un_obs = state(bot, 4, 100, 12)
        result['scenes']['unpushable'] = [un_ext, un_obs]
        result['checks']['unpushable_blocks_piston'] = ('extended=false' in un_ext and
                                                        'obsidian' in un_obs)

        # ---------------- E. support drops ----------------
        setblock(bot, 6, 100, 0, 'stone')
        setblock(bot, 6, 101, 0, 'lever[face=floor,facing=east,powered=false]')
        time.sleep(0.3)
        setblock(bot, 6, 100, 0, 'air')
        time.sleep(0.5)
        drop = state(bot, 6, 101, 0)
        result['scenes']['support_drop'] = drop
        result['checks']['lever_drops_without_support'] = 'air' in drop

        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc.wait(timeout=args.seconds + 15)
    result['host_exit'] = proc.returncode
    failed = [k for k, v in result['checks'].items() if not v]
    result['failed'] = failed
    result['pass'] = not failed
    (out / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                     encoding='utf8')
    print(json.dumps({k: v for k, v in result.items() if k != 'scenes'}, ensure_ascii=False))
    return 0 if not failed else 1


if __name__ == '__main__':
    sys.exit(main())
