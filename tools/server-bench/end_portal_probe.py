#!/usr/bin/env python3
"""Protocol-774 probe: end portal loop (round 104 / 第 137 轮).

在世界生成的**地下要塞**（round 103）上验证末地传送门真实玩法闭环（无客户端，真实 host +
协议 bot + 真实区块/方块状态，非模拟）：

  A. 负例：端门未激活（中心 3×3 空气；12 框架仅 2 预置眼）→ `/tp` 到房间中心站立 ~70 tick，
     不触发维度切换（无 Respawn 0x50 / 无 DIMENSION SWITCH）。
  B. 填眼：创造模式把 16 个 `ender_eye` 放进快捷栏 0 → `/gamemode survival` → 对剩余 10 个
     `end_portal_frame` 发送 Use Item On(0x3F)：每眼写 `eye=true`（保留 facing）、广播
     Block Update(0x08)、扣 1 个末影之眼并回 Set Player Inventory(0x6A)；host 日志 10×
     `END PORTAL FRAME eye set ... survival(consumed 1)`，最后 `remaining=6`。
  C. 激活：第 10 眼后 12 框架全 eye=true → 中心 3×3 写 `end_portal` 并广播（同 tick ≥2 格
     聚合 Section Blocks Update(0x52)）；日志 `PORTAL OPENED: 12 eyes -> 3x3 end_portal`。
  D. 去末地：站入中心 `end_portal` 40 tick（2 s）→ 日志 `end portal travel requested ...
     overworld -> the_end` + `DIMENSION SWITCH: overworld -> the_end`；bot 收到
     Respawn(0x50) + Sync Position(0x46) 到末地平台 (100.5,50,0.5)，随后收到末地新区块
     (0x2C 增加)。
  E. 以命令给予力量和抗性，真实攻击龙身体直至移除。常规伤害、重启和双人战斗另见 dragon_battle_probe.py。
  F. 返回：`/tp` 到中央基岩祭坛上的末地返回门 (1.5,64,0.5)
     站立 40 tick → Respawn + Sync Position 回到进入前记录的要塞端门位置
     (base_x+0.5, fy, base_z+0.5)；日志 `the_end -> overworld`；200 tick 冷却内不重复传送。

战斗使用管理员传送到主岛中央以控制耗时。门框激活、末地往返、近战和死亡动画均由服务端处理。

用法：
  python -B -X utf8 tools/server-bench/end_portal_probe.py \
      --host build/native/msvc-x64-rel/mcchajian_host.exe \
      --out build/end-portal-r144
"""
from __future__ import annotations

import argparse
import ctypes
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
    Bot, free_port, nbt_texts, offline_uuid, read_vi, status_query,
)
import worldgen_probe as wp  # noqa: E402
from dragon_battle_probe import LANDING, PORTAL_STEP, attack, check_platform, despawns, dragons, metadata  # noqa: E402
from dimension_probe import parse_sync_pos  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_HOST = ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe'
DEFAULT_BRIDGE = ROOT / 'build/native/msvc-x64-rel/mcchajian_bridge.dll'
DEFAULT_REGION = Path('J:/MC-chajian/fixtures/world-20261209')
ENDER_EYE_ID = 1128          # items.json registry id（network item id == items.json id）
RESPAWN_PID = 0x50          # modern778 Respawn(0x50)（host 日志：Respawn(0x50)）
SYNC_POS_PID = 0x46
BLOCK_UPDATE_PID = 0x08
SECTION_UPDATE_PID = 0x52
SET_PLAYER_INV_PID = 0x6A
CHUNK_PID = 0x2C
PLAYER_NAME = 'HeavyProbe'

M64 = (1 << 64) - 1


def _mix64(z: int) -> int:
    z = (z + 0x9E3779B97F4A7C15) & M64
    z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & M64
    z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & M64
    return (z ^ (z >> 31)) & M64


def _rotl(v: int, n: int) -> int:
    return ((v << n) | (v >> (64 - n))) & M64


def hash3(seed: int, x: int, y: int, z: int, salt: int) -> int:
    h = (seed ^ ((salt * 0xD6E8FEB86659FD93) & M64)) & M64
    h ^= _mix64((x * 0x9E3779B97F4A7C15) & M64)
    h ^= _rotl(_mix64((y * 0xC2B2AE3D27D4EB4F) & M64), 21)
    h ^= _mix64((z * 0x165667B19E3779F9) & M64)
    return _mix64(h)


def gen_chunk_list():
    view = [(cx, cz) for cz in range(-3, 4) for cx in range(13, 20)
            if not (-11 <= cx <= 14 and -11 <= cz <= 14)]
    far = [(-12, 0), (-12, -12), (0, -12), (0, 15), (15, 0), (15, 15),
           (20, 20), (40, 40), (-20, -20), (-20, 20), (20, -20),
           (40, 0), (0, 40), (-40, 0), (0, -40), (17, -14), (-15, 31)]
    return view + far


def find_stronghold(seed: int, bridge_path: Path):
    """与 worldgen.cpp 同公式：salt 438 / mod 8；y0=-40+((sh>>8)%9)；足迹 h>=0。"""
    b = wp.Bridge(str(bridge_path))
    hits = []
    for (cx, cz) in gen_chunk_list():
        sh = hash3(seed, cx, 950, cz, 438)
        if sh % 8 != 0:
            continue
        ok = all(b.lib.mc_worldgen_height(seed, cx * 16 + lx, cz * 16 + lz) >= 0
                 for lz in range(4, 13) for lx in range(0, 13))
        if not ok:
            continue
        y0 = -40 + ((sh >> 8) % 9)
        hits.append((cx, cz, y0))
    return hits


def ring_offsets():
    out = []
    for dz in range(-2, 3):
        for dx in range(-2, 3):
            ax, az = abs(dx), abs(dz)
            if ax != 2 and az != 2:
                continue
            if ax == 2 and az == 2:
                continue
            out.append((dx, dz))
    return out


def unpack_block_pos(v: int):
    x = (v >> 38) & 0x3FFFFFF
    z = (v >> 12) & 0x3FFFFFF
    y = v & 0xFFF
    if x >= 1 << 25:
        x -= 1 << 26
    if z >= 1 << 25:
        z -= 1 << 26
    if y >= 1 << 11:
        y -= 1 << 12
    return x, y, z


def send_cmd(bot, cmdline: str, timeout: float = 4.0, expect: str | None = None):
    st = len(bot.packets)
    bot.command(cmdline)
    end = time.time() + timeout
    joined = ''
    while time.time() < end:
        texts = []
        for p in bot.packets[st:]:
            if p[0] in (0x77, 0x3F, 0x21):
                texts.extend(nbt_texts(p[1]))
        joined = ' | '.join(texts)
        if expect is None or expect in joined:
            break
        time.sleep(0.04)
    return joined


def sync_positions(bot, start: int):
    return [struct.unpack('>ddd', p[1][1:25]) for p in bot.packets[start:]
            if p[0] == SYNC_POS_PID]


def wait_sync(bot, start: int, pred, timeout: float = 5.0):
    end = time.time() + timeout
    while time.time() < end:
        for p in bot.packets[start:]:
            if p[0] == SYNC_POS_PID:
                pos = parse_sync_pos(p[1])[1:]
                if pred(pos):
                    return pos
        time.sleep(0.05)
    return None


def count_pid(bot, start: int, pid: int) -> int:
    return sum(1 for p in bot.packets[start:] if p[0] == pid)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--host', type=Path, default=DEFAULT_HOST)
    ap.add_argument('--bridge', type=Path, default=DEFAULT_BRIDGE)
    ap.add_argument('--region', type=Path, default=DEFAULT_REGION)
    ap.add_argument('--out', type=Path, default=ROOT / 'build/end-portal-r144')
    ap.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    ap.add_argument('--demo', type=Path, default=ROOT / 'java/demo/build/classes')
    ap.add_argument('--seconds', type=int, default=140)
    ap.add_argument('--deps-cp', type=Path, default=ROOT / 'tools/codegen/deps-cp.txt')
    args = ap.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    host = args.host.resolve()
    bridge = args.bridge.resolve()

    checks = {}
    result = {'checks': checks, 'steps': {}}
    proc = None
    bot = None

    def check(name, ok, detail=None):
        checks[name] = bool(ok)
        if detail is not None:
            result['steps'][name] = detail
        print(('PASS ' if ok else 'FAIL ') + name + ('' if detail is None else
              ' :: ' + str(detail)[:220]), flush=True)

    try:
        # ---- disposable noise world（仅 level.dat generator flat→noise）----
        world = out / 'world'
        if world.exists():
            shutil.rmtree(world)
        wp.stage_world(world, args.region.resolve(), patch_noise=True)
        seed = wp.leveldat_seed(world)
        hits = find_stronghold(seed, bridge)
        if not hits:
            raise RuntimeError('no stronghold site for seed')
        scx, scz, y0 = hits[0]
        fy = y0 + 1
        bx = scx * 16 + 8
        bz = scz * 16 + 8
        result['seed'] = seed
        result['stronghold'] = {'chunk': [scx, scz], 'y0': y0, 'center': [bx, fy, bz],
                               'all_sites': hits}
        print('stronghold', result['stronghold'], flush=True)

        port = free_port()
        classes = os.pathsep.join(map(str, (args.classes.resolve(), args.demo.resolve())))
        deps_dir = out / 'tools/codegen'
        deps_dir.mkdir(parents=True, exist_ok=True)
        (deps_dir / 'deps-cp.txt').write_bytes(args.deps_cp.read_bytes())
        ops = [{'uuid': str(uuid.UUID(bytes=offline_uuid(PLAYER_NAME))),
                'name': PLAYER_NAME, 'level': 4, 'bypassesPlayerLimit': False}]
        (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
        env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
        env['ASTRIUM_LITE'] = '0'
        env['MCCHAJIAN_OPS_JSON'] = str(out / 'ops.json')
        cmd = [str(host), '40', '--fast', '--no-probe', '--net-port', str(port),
               '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
               '--store-area', '4', '--hold-seconds', str(args.seconds),
               '--classes', classes, '--max-players', '8', '--motd', 'EndPortalProbe',
               '--world-time', '6000']
        log_path = out / 'host.log'
        log_f = log_path.open('wb')
        proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=log_f,
                                stderr=subprocess.STDOUT)

        st = None
        for _ in range(200):
            try:
                st = status_query(port)
                break
            except OSError:
                time.sleep(0.05)
        if st is None:
            raise RuntimeError('host listener did not start')
        check('status_protocol_774', st.get('version', {}).get('protocol') == 774,
              st.get('version'))

        for _attempt in range(60):
            bot = Bot(port, 1, PLAYER_NAME, result)
            bot.start()
            if bot.ready.wait(3):
                break
            # 第 158 轮（round 114）：3s 就绪等待超时且 bot.error is None 也按瞬态
            # 重试（同 round 112 connect / round 114 worldgen join 加固）；明确错误仍抛。
            if (bot.error and '正在启动' in bot.error) or bot.error is None:
                booting = bool(bot.error and '正在启动' in bot.error)
                bot.close()
                bot = None
                time.sleep(0.15 if booting else 0.3)
                continue
            raise RuntimeError('bot failed to reach PLAY: ' + str(bot.error))
        if bot is None:
            raise RuntimeError('bot join failed')
        for _ in range(200):
            if bot.chunks >= 16:
                break
            time.sleep(0.05)
        time.sleep(0.6)
        check('join_and_chunks', bot.entity_id is not None and bot.pos is not None
              and bot.chunks >= 16, {'entity_id': bot.entity_id, 'pos': bot.pos,
                                     'chunks': bot.chunks})

        cx_d = bx + 0.5
        cy_d = float(fy)
        cz_d = bz + 0.5

        # ---- A. /tp 到要塞房间中心；未激活：站立 70 tick 不传送 ----
        st = len(bot.packets)
        feedback = send_cmd(bot, f'tp {cx_d} {cy_d} {cz_d}', timeout=4.0)
        # round 128: slow-host safety — first command after join can wait behind chunk burst /
        # tick stall; wait up to 6s and re-send /tp once before judging the sync packet.
        tp_pred = (lambda p: abs(p[0] - cx_d) < 0.3 and abs(p[2] - cz_d) < 0.3
                   and abs(p[1] - cy_d) < 1.5)
        pos_tp = wait_sync(bot, st, tp_pred, timeout=6.0)
        if pos_tp is None:
            feedback = send_cmd(bot, f'tp {cx_d} {cy_d} {cz_d}', timeout=4.0)
            pos_tp = wait_sync(bot, st, tp_pred, timeout=6.0)
        result['tp_feedback'] = feedback[:200]
        result['tp_sync'] = pos_tp
        # tp 的日志证据在末尾用 log_final 统一断言（host stdout 重定向为全缓冲，早期读不到）。
        # 确认服务端位置（Move Player Pos 0x1D）并保持站立；等 ~70 tick（3.5 s）。
        st_dir = len(bot.packets)
        for _ in range(18):
            bot.move(cx_d, cy_d, cz_d)
            time.sleep(0.2)
        respawns_neg = count_pid(bot, st_dir, RESPAWN_PID)
        log_now = log_path.read_text(encoding='utf-8', errors='replace')
        check('dormant_no_teleport', respawns_neg == 0 and 'DIMENSION SWITCH' not in log_now,
              {'respawns': respawns_neg, 'dim_switch_in_log': 'DIMENSION SWITCH' in log_now})

        # ---- B. 16 末影之眼 → 生存；填剩余 10 框架 ----
        bot.creative_slot(36, 16, ENDER_EYE_ID)
        time.sleep(0.45)
        gm_fb = send_cmd(bot, 'gamemode survival', timeout=4.0)
        result['gamemode_feedback'] = gm_fb[:200]
        # gamemode 的日志证据在末尾用 log_final 断言（行为侧由 survival(consumed 1) 证明）。
        bot.move(cx_d, cy_d, cz_d)
        time.sleep(0.25)

        pre_eyes = {(0, -2), (2, 0)}
        fill_frames = [(bx + dx, fy, bz + dz) for (dx, dz) in ring_offsets()
                       if (dx, dz) not in pre_eyes]
        check('fill_frames_count', len(fill_frames) == 10, len(fill_frames))
        fill_start = len(bot.packets)
        seq = 100
        for (fx, fyy, fz) in fill_frames:
            bot.use_item_on(fx, fyy, fz, 1, seq)
            seq += 1
            time.sleep(0.22)
            bot.move(cx_d, cy_d, cz_d)
        time.sleep(1.0)
        log_after_fill = log_path.read_text(encoding='utf-8', errors='replace')
        eye_lines = [ln for ln in log_after_fill.splitlines()
                     if 'END PORTAL FRAME eye set:' in ln]
        opened_lines = [ln for ln in log_after_fill.splitlines()
                        if 'PORTAL OPENED: 12 eyes -> 3x3 end_portal' in ln]
        result['eye_log_count'] = len(eye_lines)
        result['opened_log_count'] = len(opened_lines)
        result['eye_log_sample'] = eye_lines[-1][-220:] if eye_lines else ''
        check('ten_eyes_set', len(eye_lines) == 10
              and all('survival(consumed 1)' in ln for ln in eye_lines)
              and all('END PORTAL FRAME eye set:' in ln for ln in eye_lines),
              {'count': len(eye_lines), 'last': result['eye_log_sample']})
        check('eyes_consumed_survival', bool(eye_lines)
              and 'remaining=6' in eye_lines[-1]
              and all('survival(consumed 1)' in ln for ln in eye_lines),
              eye_lines[-1][-200:] if eye_lines else '')
        check('portal_opened', len(opened_lines) == 1, {'count': len(opened_lines)})

        # 客户端可见性：10 次框架 Block Update(0x08) + 激活 9 格（同 tick 聚合 0x52）。
        frame_coords = {(bx + dx, fy, bz + dz) for (dx, dz) in ring_offsets()}
        bupd = []
        for p in bot.packets[fill_start:]:
            if p[0] == BLOCK_UPDATE_PID:
                try:
                    x, y, z = unpack_block_pos(struct.unpack('>q', p[1][:8])[0])
                    sstate, _ = read_vi(p[1], 8)
                    bupd.append((x, y, z, sstate))
                except Exception:
                    pass
        frame_updates = [u for u in bupd if (u[0], u[1], u[2]) in frame_coords]
        sec_updates = count_pid(bot, fill_start, SECTION_UPDATE_PID)
        inv_updates = count_pid(bot, fill_start, SET_PLAYER_INV_PID)
        result['client_updates'] = {'frame_0x08': len(frame_updates),
                                    'section_0x52': sec_updates,
                                    'set_player_inv_0x6a': inv_updates}
        # 10 次框架 update：前 9 次各 0x08；第 10 次与 9 格 end_portal 同 tick 同 section
        # 聚合为 Section Blocks Update(0x52)（故 0x08 直接计数 9 + 1 个 0x52 批）。
        check('client_block_updates', len(frame_updates) >= 9 and sec_updates >= 1
              and len(frame_updates) + sec_updates >= 10, result['client_updates'])
        check('client_inventory_sync', inv_updates >= 10, inv_updates)

        # ---- C. 去末地：站入中心 end_portal 40 tick → Respawn + Sync 到独立平台 ----
        st_travel = len(bot.packets)
        chunks_before_end = sum(1 for p in bot.packets if p[0] == CHUNK_PID)
        target_end = LANDING
        end_pos = None
        end_deadline = time.time() + 6.0
        while time.time() < end_deadline:
            bot.move(cx_d, cy_d, cz_d)
            time.sleep(0.12)
            for p in bot.packets[st_travel:]:
                if p[0] == SYNC_POS_PID:
                    pp = parse_sync_pos(p[1])[1:]
                    if (abs(pp[0] - target_end[0]) < 0.3
                            and abs(pp[1] - target_end[1]) < 0.3
                            and abs(pp[2] - target_end[2]) < 0.3):
                        end_pos = pp
                        break
            if end_pos is not None:
                break
        time.sleep(0.8)
        travels_end = host_log_count(log_path, 'play end portal travel requested:')
        sw_end = host_log_count(log_path, 'DIMENSION SWITCH: minecraft:overworld -> minecraft:the_end')
        respawns_end = count_pid(bot, st_travel, RESPAWN_PID)
        chunks_after_end = sum(1 for p in bot.packets if p[0] == CHUNK_PID)
        result['travel_end'] = {'sync': end_pos, 'respawns': respawns_end,
                                'travel_log': travels_end, 'switch_log': sw_end,
                                'chunks_before': chunks_before_end,
                                'chunks_after': chunks_after_end}
        check('travel_to_end', end_pos is not None and respawns_end == 1
              and travels_end == 1 and sw_end == 1,
              result['travel_end'])
        check('end_chunks_received', chunks_after_end > chunks_before_end,
              [chunks_before_end, chunks_after_end])
        check_platform(bot, st_travel)
        check('end_landing_platform', end_pos == LANDING, end_pos)

        # The return gate now opens on a confirmed kill. Keep this geometry
        # probe short with explicit effects instead of bypassing the fight.
        for effect, level in [('resistance', 4), ('strength', 99)]:
            send_cmd(bot, f'effect give {PLAYER_NAME} {effect} 90 {level}', expect='Applied effect')
        at = len(bot.packets)
        send_cmd(bot, 'tp 0.5 65 3.5', expect='Teleported')
        perched = wait_sync(bot, at, lambda p: p == (.5, 65, 3.5), timeout=10)
        check('tp_to_main_island', perched is not None, perched)
        bot.move(.5, 65, 3.5)
        end_fight = time.monotonic() + 62
        while time.monotonic() < end_fight and not dragons(bot):
            time.sleep(.05)
        dragon, = dragons(bot)
        root = dragon['id']
        while time.monotonic() < end_fight and not despawns(bot, root):
            hp, phases = metadata(bot, root)
            if phases and phases[-1] == 6:
                attack(bot, root + 3)
                time.sleep(.65)
            else:
                time.sleep(.1)
        hp, phases = metadata(bot, root)
        check('dragon_defeated', hp and hp[0] == 200 and len(hp) > 1 and despawns(bot, root),
              {'id': root, 'health': hp, 'phases': phases})

        # ---- D. 末地返回门：/tp 到 (1.5,64,0.5) → 回到要塞端门 ----
        st_ret = len(bot.packets)
        fb_ret = send_cmd(bot, 'tp 1.5 64 0.5', timeout=4.0)
        tp2_pred = lambda p: p == PORTAL_STEP
        pos_tp2 = wait_sync(bot, st_ret, tp2_pred, timeout=6.0)
        if pos_tp2 is None:
            fb_ret = send_cmd(bot, 'tp 1.5 64 0.5', timeout=4.0)
            pos_tp2 = wait_sync(bot, st_ret, tp2_pred, timeout=6.0)
        # tp 返回门的日志证据在末尾用 log_final 断言（行为侧由返回同步坐标证明）。
        ret_target = (cx_d, cy_d, cz_d)
        st_ret2 = len(bot.packets)
        back_pos = None
        ret_deadline = time.time() + 8.0
        while time.time() < ret_deadline:
            bot.move(*PORTAL_STEP)
            time.sleep(0.12)
            for p in bot.packets[st_ret2:]:
                if p[0] == SYNC_POS_PID:
                    pp = parse_sync_pos(p[1])[1:]
                    if (abs(pp[0] - ret_target[0]) < 0.35
                            and abs(pp[1] - ret_target[1]) < 0.35
                            and abs(pp[2] - ret_target[2]) < 0.35):
                        back_pos = pp
                        break
            if back_pos is not None:
                break
        time.sleep(1.2)
        travels_back = host_log_count(log_path, 'play end portal travel requested:')
        sw_back = host_log_count(log_path, 'DIMENSION SWITCH: minecraft:the_end -> minecraft:overworld')
        respawns_back = count_pid(bot, st_ret2, RESPAWN_PID)
        result['travel_back'] = {'sync': back_pos, 'respawns': respawns_back,
                                 'travel_log_total': travels_back,
                                 'switch_log': sw_back}
        check('travel_back_to_overworld', back_pos is not None and respawns_back == 1
              and travels_back == 2 and sw_back == 1, result['travel_back'])
        # 40 tick 冷却：回到端门中心后 1 s 内不再被再次传送（2 s 冷却窗内）。
        time.sleep(0.35)
        st_cool = len(bot.packets)
        for _ in range(4):
            bot.move(cx_d, cy_d, cz_d)
            time.sleep(0.12)
        check('return_cooldown_no_bounce', count_pid(bot, st_cool, RESPAWN_PID) == 0,
              count_pid(bot, st_cool, RESPAWN_PID))

        # 汇总日志证据
        log_final = log_path.read_text(encoding='utf-8', errors='replace')
        result['log_counts'] = {
            'eye_set': log_final.count('END PORTAL FRAME eye set:'),
            'portal_opened': log_final.count('PORTAL OPENED: 12 eyes -> 3x3 end_portal'),
            'travel_requested': log_final.count('play end portal travel requested:'),
            'dim_switch_overworld_end': log_final.count('DIMENSION SWITCH: minecraft:overworld -> minecraft:the_end'),
            'dim_switch_end_overworld': log_final.count('DIMENSION SWITCH: minecraft:the_end -> minecraft:overworld'),
            'inventory_sync_6a': log_final.count('Set Player Inventory(0x6A)'),
        }
        tp_log_ok = ('Java /tp adopted: server position ->' in log_final
                     and f'cmd="/tp {cx_d}' in log_final)
        check('tp_to_stronghold', pos_tp is not None and tp_log_ok,
              {'sync': pos_tp, 'log': tp_log_ok, 'feedback': feedback[:80]})
        gm_ok = ('Set own game mode to Survival mode' in log_final
                 and 'gamemode sync entity_id=1 mode=SURVIVAL' in log_final)
        check('survival_mode', gm_ok, {'log': gm_ok, 'feedback': gm_fb[:80]})
        # 末地内 `/tp` 走同维度 server teleport（日志 `[player] server teleport ... pos=(1.5,64.0,0.5)`），
        # 非 overworld 跨区块中心的 `Java /tp adopted`。
        tp2_ok = ('[player] server teleport entity_id=1 pos=(1.5,64.0,0.5)' in log_final
                  and 'cmd="/tp 1.5 64 0.5"' in log_final)
        check('tp_to_end_exit_portal', pos_tp2 is not None and tp2_ok,
              {'sync': pos_tp2, 'log': tp2_ok, 'feedback': fb_ret[:80]})
        check('log_evidence_complete',
              result['log_counts']['eye_set'] == 10
              and result['log_counts']['portal_opened'] == 1
              and result['log_counts']['travel_requested'] == 2
              and result['log_counts']['dim_switch_overworld_end'] == 1
              and result['log_counts']['dim_switch_end_overworld'] == 1,
              result['log_counts'])
        result['bot_error'] = bot.error
    except Exception as exc:  # noqa: BLE001
        result['error'] = repr(exc)
        print('ERROR:', repr(exc), flush=True)
        import traceback
        traceback.print_exc()
    finally:
        try:
            if bot is not None:
                bot.close()
        except Exception:
            pass
        if proc is not None:
            try:
                proc.wait(timeout=args.seconds + 15)
            except subprocess.TimeoutExpired:
                proc.kill()
        result['host_exit'] = proc.returncode if proc is not None else None
        failed = [k for k, v in checks.items() if not v]
        result['failed'] = failed
        result['pass'] = bool(checks) and not failed and 'error' not in result
        (out / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                         encoding='utf8')
        print('RESULT:', 'PASS' if result['pass'] else 'FAIL',
              '(%d checks, %d failed)' % (len(checks), len(failed)), flush=True)
    return 0 if result['pass'] else 1


def host_log_count(log_path: Path, needle: str) -> int:
    try:
        text = log_path.read_text(encoding='utf-8', errors='replace')
    except OSError:
        return 0
    return text.count(needle)


if __name__ == '__main__':
    sys.exit(main())
