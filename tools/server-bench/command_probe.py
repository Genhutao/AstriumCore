#!/usr/bin/env python3
"""Headless protocol-774 probe for the second/third batch of built-in commands.

Runs the real host on a disposable world copy (never the repository fixtures) with
a small in-host state probe plugin (`command-probe/CommandStateProbe.jar`) and
two protocol bots (ProbeA = OP, ProbeB = non-OP) plus transient third bots for
ban/whitelist login checks.  It exercises the real executors and asserts both the
protocol evidence (System Chat replies, BlockUpdate 0x08 / SectionBlocksUpdate
0x52, Set Experience 0x65, Update/Remove Mob Effect 0x82/0x4C, Container Set
Slot 0x14, Add Entity item drops 0x01, Disconnect 0x20) and the in-host state
(world store states, player effects/xp/main-hand enchants, ops.json, ban/
whitelist JSON files, region file write-back).

Usage (from repo root):
  python3 tools/server-bench/command_probe.py \
      --host build/lite-host/check39/final/mcchajian_host.exe \
      --world-dir build/functional-probe-listener/world \
      --plugins build/cmd-probe/plugins \
      --out build/cmd-probe/run1
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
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
import functional_probe as fp  # noqa: E402

PROTOCOL = 774


# ---------------------------------------------------------------------------
# packet decoding helpers
# ---------------------------------------------------------------------------
def hex_u64(v: int) -> int:
    return v & 0xFFFFFFFFFFFFFFFF


def decode_block_updates(packets, start: int):
    """Decode 0x08 Block Update and 0x52 Section Blocks Update into {(x,y,z): state}."""
    out = {}
    for pid, body, _rid in packets[start:]:
        try:
            if pid == 0x08:
                pos = struct.unpack('>q', body[:8])[0]
                state, _ = fp.read_vi(body, 8)
                x, y, z = fp.unpack_block_pos(pos)
                out[(x, y, z)] = state
            elif pid == 0x52:
                key = hex_u64(struct.unpack('>q', body[:8])[0])
                sx = (key >> 42) & 0x3FFFFF
                if sx >= (1 << 21):
                    sx -= 1 << 22
                sz = (key >> 20) & 0x3FFFFF
                if sz >= (1 << 21):
                    sz -= 1 << 22
                sy = key & 0xFFFFF
                if sy >= (1 << 19):
                    sy -= 1 << 20
                count, off = fp.read_vi(body, 8)
                for _ in range(count):
                    packed, off = read_varlong(body, off)
                    state = packed >> 12
                    local = packed & 0xFFF
                    lx = (local >> 8) & 15
                    ly = local & 15
                    lz = (local >> 4) & 15
                    out[(sx * 16 + lx, sy * 16 + ly, sz * 16 + lz)] = state
        except Exception:
            continue
    return out


def read_varlong(data: bytes, off: int):
    value = 0
    for shift in range(0, 70, 7):
        b = data[off]
        off += 1
        value |= (b & 0x7F) << shift
        if b < 128:
            if value >= (1 << 63):
                value -= (1 << 64)
            return value, off
    raise ValueError('bad varlong')


def decode_add_entities(packets, start: int):
    """Decode Add Entity (0x01) -> [(entity_id, type_id, x, y, z)]."""
    out = []
    for pid, body, _rid in packets[start:]:
        if pid != 0x01:
            continue
        try:
            eid, off = fp.read_vi(body, 0)
            off += 16
            etype, off = fp.read_vi(body, off)
            x, y, z = struct.unpack('>ddd', body[off:off + 24])
            out.append((eid, etype, x, y, z))
        except Exception:
            continue
    return out


def texts_since(bot, start: int):
    texts = []
    for p in bot.packets[start:]:
        if p[0] in (0x77, 0x3F, 0x21):
            texts.extend(fp.nbt_texts(p[1]))
    return ' | '.join(texts)


def pids_since(bot, start: int):
    return [p[0] for p in bot.packets[start:]]


def item_spawns_since(bot, start: int):
    """Count Add Entity(0x01, type=71 item) packets since start (round 142 death drops)."""
    count = 0
    for p in bot.packets[start:]:
        if p[0] != 0x01:
            continue
        body = p[1]
        try:
            _, off = fp.read_vi(body, 0)   # entity id
            off += 16                       # UUID
            typ, off = fp.read_vi(body, off)
            if typ == 71:
                count += 1
        except Exception:  # noqa: BLE001
            pass
    return count


def read_mcstr(data: bytes, off: int = 0):
    n, off = fp.read_vi(data, off)
    return data[off:off + n].decode('utf8', 'replace'), off + n


def decode_set_scores(packets, start: int):
    """Decode Set Score (0x6C) -> [(owner, objective, score)]."""
    out = []
    for pid, body, _rid in packets[start:]:
        if pid != 0x6C:
            continue
        try:
            owner, off = read_mcstr(body, 0)
            obj, off = read_mcstr(body, off)
            score, off = fp.read_vi(body, off)
            if score >= (1 << 31):
                score -= (1 << 32)
            out.append((owner, obj, score))
        except Exception:
            continue
    return out


def decode_set_health(packets, start: int):
    """Decode Set Health (0x66) -> [health float]."""
    out = []
    for pid, body, _rid in packets[start:]:
        if pid != 0x66:
            continue
        try:
            out.append(struct.unpack('>f', body[:4])[0])
        except Exception:
            continue
    return out


def decode_boss_events(packets, start: int):
    """Decode Boss Event (0x09) -> [(op, body)]; op = body[16] (UUID is 16 bytes)."""
    out = []
    for pid, body, _rid in packets[start:]:
        if pid != 0x09:
            continue
        out.append((body[16] if len(body) > 16 else -1, body))
    return out


def packets_with(bot, start: int, pid: int, needle: str):
    return [p for p in bot.packets[start:] if p[0] == pid and fp.body_has(p[1], needle)]


def decode_sound_events(packets, start: int):
    """Decode Sound Effect (0x73) -> [(holder, source, x8, y8, z8, volume, pitch)]."""
    out = []
    for pid, body, _rid in packets[start:]:
        if pid != 0x73:
            continue
        try:
            off = 0
            holder, off = fp.read_vi(body, off)
            source, off = fp.read_vi(body, off)
            x8, y8, z8 = struct.unpack('>iii', body[off:off + 12])
            off += 12
            volume, pitch = struct.unpack('>ff', body[off:off + 8])
            out.append((holder, source, x8, y8, z8, volume, pitch))
        except Exception:
            continue
    return out


def decode_stop_sounds(packets, start: int):
    """Decode Stop Sound (0x75) -> [(flags, source, sound)].

    Paper 1.21.11 ClientboundStopSoundPacket#write: u8 flags
    (1=HAS_SOURCE, 2=HAS_SOUND) + optional VarInt(SoundSource ordinal)
    + optional Identifier (VarInt length + UTF-8).  The whole body must be
    consumed and no unknown flag bits may be set (strict wire check).
    """
    out = []
    for pid, body, _rid in packets[start:]:
        if pid != 0x75:
            continue
        try:
            if not body:
                continue
            flags = body[0]
            if flags & ~3:
                continue
            off = 1
            source = None
            sound = None
            if flags & 1:
                source, off = fp.read_vi(body, off)
            if flags & 2:
                n, off = fp.read_vi(body, off)
                sound = body[off:off + n].decode('utf8')
                off += n
            if off != len(body):
                continue
            out.append((flags, source, sound))
        except Exception:
            continue
    return out


def decode_level_particles(packets, start: int):
    """Decode Level Particles (0x2E) -> [(override, always, x, y, z, dx, dy, dz, speed, count, type_id)].

    Paper 1.21.11 ClientboundLevelParticlesPacket#write: bool overrideLimiter,
    bool alwaysShow, f64 x/y/z, f32 xDist/yDist/zDist, f32 maxSpeed, i32 count,
    then ParticleTypes.STREAM_CODEC = VarInt(registryId) for SimpleParticleType
    (no +1; no extra option bytes).  The whole body must be consumed.
    """
    out = []
    for pid, body, _rid in packets[start:]:
        if pid != 0x2E:
            continue
        try:
            if len(body) < 47:
                continue
            override = body[0]
            always = body[1]
            x, y, z = struct.unpack('>ddd', body[2:26])
            dx, dy, dz, speed = struct.unpack('>ffff', body[26:42])
            count = struct.unpack('>i', body[42:46])[0]
            ptype, off = fp.read_vi(body, 46)
            if off != len(body):
                continue
            out.append((override, always, x, y, z, dx, dy, dz, speed, count, ptype))
        except Exception:
            continue
    return out


def decode_passengers(packets, start: int):
    """Decode Set Passengers (0x69) -> [(vehicle, [passenger...])]."""
    out = []
    for pid, body, _rid in packets[start:]:
        if pid != 0x69:
            continue
        try:
            off = 0
            vehicle, off = fp.read_vi(body, off)
            count, off = fp.read_vi(body, off)
            ids = []
            for _ in range(count):
                value, off = fp.read_vi(body, off)
                ids.append(value)
            out.append((vehicle, ids))
        except Exception:
            continue
    return out


def wait_until(fn, timeout: float = 2.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        v = fn()
        if v:
            return v
        time.sleep(0.03)
    return fn()


# ---------------------------------------------------------------------------
# probe state
# ---------------------------------------------------------------------------
class Probe:
    def __init__(self, out: Path, port: int):
        self.out = out
        self.port = port
        self.result = {'checks': {}, 'commands': {}, 'details': {}}
        self.failed = []

    def check(self, name: str, ok: bool, detail=''):
        ok = bool(ok)
        self.result['checks'][name] = ok
        if not ok:
            self.failed.append(name)
            self.result['details'][name] = str(detail)[:500]
        print(('PASS ' if ok else 'FAIL ') + name + ('' if ok else ' :: ' + str(detail)[:240]))

    def run(self, bot, cmdline: str, expect=None, timeout: float = 3.0):
        start = len(bot.packets)
        bot.command(cmdline)
        if expect is None:
            time.sleep(timeout)
            return texts_since(bot, start), start
        end = time.monotonic() + timeout
        joined = ''
        while time.monotonic() < end:
            joined = texts_since(bot, start)
            if expect in joined:
                return joined, start
            time.sleep(0.03)
        return joined, start

    def expect(self, label: str, bot, cmdline: str, text: str, timeout: float = 3.0):
        joined, start = self.run(bot, cmdline, text, timeout)
        ok = text in joined
        self.result['commands'][label] = {'cmd': cmdline, 'ok': ok, 'text': joined[:300]}
        self.check(label, ok, 'cmd=' + cmdline + ' got=' + joined[:240])
        return joined, start

    def state(self, label: str, bot, cmdline: str, prefix: str, timeout: float = 3.0):
        """Run a /cmdstate query; return the text after '<prefix> ... = '."""
        joined, _ = self.run(bot, cmdline, '=', timeout)
        out = None
        for part in joined.split(' | '):
            p = part.strip()
            if p.startswith(prefix):
                idx = p.find('=')
                if idx >= 0:
                    out = p[idx + 1:].strip()
                    break
        self.result['commands'][label] = {'cmd': cmdline, 'ok': out is not None,
                                          'text': joined[:300]}
        self.check(label, out is not None, 'cmd=' + cmdline + ' got=' + joined[:240])
        return out or ''

    def _start_bot(self, name: str, index: int, timeout: float = 5.0,
                   deadline_s: float = 45.0):
        """Start a bot, retrying while the host reports 'server starting'.

        第 145 轮（round 108）：并发高负载下 host 启动可能 >15s；旧实现 60 次×~0.25s
        会耗尽并误报。改为 45s 截止（每轮失败后 0.3s 再试；正常路径 1 次成功即返回）。
        """
        bot = None
        ok = False
        last_err = None
        deadline = time.monotonic() + deadline_s
        while time.monotonic() < deadline:
            bot = fp.Bot(self.port, index, name, self.result)
            bot.start()
            end = time.monotonic() + timeout
            while time.monotonic() < end:
                if bot.ready.is_set() or bot.error is not None or not bot.is_alive():
                    break
                time.sleep(0.05)
            last_err = bot.error
            ok = (last_err is None and bot.state == 'play' and bot.entity_id is not None)
            if ok:
                break
            # round 128: 慢机瞬态 — 无明确错误但 timeout 内未到 PLAY（如 pardon 后重连赶上
            # 一次 tick 卡顿）也关闭重试，而不是立刻失败；明确错误（重名/白名单等）仍立即返回。
            if last_err and '正在启动' in last_err:
                try:
                    bot.close()
                except Exception:
                    pass
                time.sleep(0.3)
                continue
            if last_err is None:
                try:
                    bot.close()
                except Exception:
                    pass
                bot = None
                time.sleep(0.35)
                continue
            break
        if not ok and bot is not None:
            try:
                bot.close()
            except Exception:
                pass
        return bot, ok, last_err

    def wait_list(self, bot, expected: str, timeout: float = 5.0):
        """Poll /list until the reply contains `expected` (player reaping is async)."""
        end = time.monotonic() + timeout
        joined = ''
        while time.monotonic() < end:
            joined, _ = self.run(bot, '/list', expected, 1.5)
            if expected in joined:
                return joined
            time.sleep(0.15)
        return joined

    def run_bot(self, name: str, index: int, timeout: float = 6.0):
        bot, ok, err = self._start_bot(name, index, timeout)
        if not ok or err:
            raise RuntimeError(name + ' did not reach PLAY: ' + str(err))
        return bot

    def try_login(self, name: str, index: int, timeout: float = 5.0):
        """Attempt login; returns (reached_play, error_text). Always closes the bot."""
        bot, ok, err = self._start_bot(name, index, timeout)
        time.sleep(0.25)
        reached = (ok and err is None and bot.state == 'play'
                   and bot.entity_id is not None)
        try:
            bot.close()
        except Exception:
            pass
        return reached, err


def region_digest(world: Path):
    files = []
    region = world / 'region'
    if region.is_dir():
        for f in sorted(region.iterdir()):
            if f.is_file():
                files.append((f.name, f.stat().st_size,
                              hashlib.sha256(f.read_bytes()).hexdigest()))
    return files


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--world-dir', type=Path, required=True)
    ap.add_argument('--plugins', type=Path)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--seconds', type=int, default=60)
    args = ap.parse_args()

    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    root = Path(__file__).resolve().parents[2]
    classes = f'{root}/java/rt/build/classes;{root}/java/demo/build/classes'
    port = fp.free_port()
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    # host reads <cwd>/tools/codegen/deps-cp.txt to extend the JVM classpath
    deps_dir = out / 'tools/codegen'
    deps_dir.mkdir(parents=True, exist_ok=True)
    (deps_dir / 'deps-cp.txt').write_bytes((root / 'tools/codegen/deps-cp.txt').read_bytes())

    # disposable world copy: region + level.dat + data only (never the fixture itself)
    world = out / 'world'
    if world.exists():
        shutil.rmtree(world)
    (world / 'region').parent.mkdir(parents=True, exist_ok=True)
    src_world = args.world_dir.resolve()
    src_region = src_world / 'region'
    if not src_region.is_dir():
        raise SystemExit(f'world dir has no region/: {src_world}')
    shutil.copytree(src_region, world / 'region')
    for name in ('level.dat', 'data'):
        src = src_world / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())

    # plugin dir: copy jars into the run dir
    plugins_dir = None
    if args.plugins and args.plugins.is_dir():
        plugins_dir = out / 'plugins'
        plugins_dir.mkdir(exist_ok=True)
        for jar in sorted(args.plugins.glob('*.jar')):
            (plugins_dir / jar.name).write_bytes(jar.read_bytes())

    # initial ops: ProbeA is OP, ProbeB is not (so /op + /deop have a real effect)
    ops = [{'uuid': str(uuid.UUID(bytes=fp.offline_uuid('ProbeA'))), 'name': 'ProbeA',
            'level': 4, 'bypassesPlayerLimit': False}]
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    env['MCCHAJIAN_OPS_JSON'] = str(out / 'ops.json')
    for stale in ('banned-players.json', 'banned-ips.json', 'whitelist.json'):
        try:
            (out / stale).unlink()
        except FileNotFoundError:
            pass

    cmd = [str(args.host), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', str(args.seconds),
           '--classes', classes, '--max-players', '8', '--motd', 'CmdProbe',
           '--world-time', '6000']
    if plugins_dir:
        cmd += ['--plugins', str(plugins_dir)]
    log_path = out / 'host.log'
    logf = log_path.open('wb')
    proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=logf, stderr=subprocess.STDOUT)
    p = Probe(out, port)
    a = b = None
    stopped = False
    try:
        # ---- listener up ----
        st = None
        for _ in range(200):
            try:
                st = fp.status_query(port)
                break
            except OSError:
                time.sleep(0.05)
        if st is None:
            raise RuntimeError('host listener did not start')
        p.check('status.protocol_774', st.get('version', {}).get('protocol') == 774)

        a = p.run_bot('ProbeA', 1)
        for _ in range(120):
            if a.chunks >= 16:
                break
            time.sleep(0.05)
        b = p.run_bot('ProbeB', 2)
        time.sleep(1.0)
        p.check('join.a', a.entity_id is not None and a.pos is not None)
        p.check('join.b', b.entity_id is not None and b.pos is not None)

        # ================= 1. op / deop（真实 ops.json + 在线权限即时生效） =================
        a_op = p.state('op.initial.a', a, '/cmdstate op ProbeA', 'OP ProbeA')
        p.check('op.initial ProbeA is op', 'true' in a_op, a_op)
        b_op = p.state('op.initial.b', a, '/cmdstate op ProbeB', 'OP ProbeB')
        p.check('op.initial ProbeB is not op', 'false' in b_op, b_op)
        p.expect('nonop.seed.denied', b, '/seed', 'do not have permission')
        p.expect('op.make ProbeB operator', a, '/op ProbeB', 'Made ProbeB a server operator')
        p.expect('op.idempotent', a, '/op ProbeB',
                 'Nothing changed. The player already is an operator')
        b_op = p.state('op.after.op.b', a, '/cmdstate op ProbeB', 'OP ProbeB')
        p.check('op.after online ProbeB is op (immediate)', 'true' in b_op, b_op)
        p.expect('op.effective ProbeB can now /seed', b, '/seed', 'Seed: [')
        ops_file = out / 'ops.json'
        p.check('op.persisted ops.json has ProbeB',
                ops_file.is_file() and 'ProbeB' in ops_file.read_text(encoding='utf8'))
        p.expect('deop.revoke', a, '/deop ProbeB', 'Made ProbeB no longer a server operator')
        p.expect('deop.idempotent', a, '/deop ProbeB',
                 "Nothing changed. The player isn't an operator")
        p.expect('deop.effective ProbeB denied again', b, '/seed', 'do not have permission')

        # ================= 2. gamerule（真实 advancetime + fill 上限） =================
        p.expect('gamerule.advance.false', a, '/gamerule advance_time false',
                 'Gamerule advance_time is now set to: false')
        p.expect('gamerule.advance.query', a, '/gamerule advance_time',
                 'Gamerule advance_time is currently set to: false')
        p.expect('gamerule.alias.query', a, '/gamerule doDaylightCycle',
                 'Gamerule doDaylightCycle is currently set to: false')
        p.expect('gamerule.alias.true', a, '/gamerule doDaylightCycle true',
                 'Gamerule doDaylightCycle is now set to: true')
        p.expect('gamerule.advance.restored', a, '/gamerule advance_time',
                 'Gamerule advance_time is currently set to: true')
        p.expect('gamerule.keepInventory query live default false', a,
                 '/gamerule keepInventory', 'Gamerule keepInventory is currently set to: false')
        p.expect('gamerule.keepInventory set false live', a,
                 '/gamerule keepInventory false', 'Gamerule keepInventory is now set to: false')
        p.expect('gamerule.unknown query', a, '/gamerule bogusRule',
                 'Unknown game rule: bogusRule')
        p.expect('gamerule.unknown set', a, '/gamerule bogusRule true',
                 'Unknown game rule: bogusRule')

        # doWeatherCycle（真实 gate：false 冻结天气倒计时，true 恢复）。
        # 客户端天气由 0x26 Game Event 驱动：RAIN_LEVEL_CHANGE(7) 每 tick ±0.01 斜坡，
        # START/STOP_RAINING(1/2) 在雨量跨越 0.2 阈值时发出；用斜坡方向判定真实效果：
        # cycle on → 8t 后自动放晴（升后回 0）；cycle off → 雨量只升不降（雨持续）；
        # 重新 true → 剩余倒计时耗尽后雨量开始下降。
        def _rain_levels(bot, start):
            out = []
            for pid, body, _rid in bot.packets[start:]:
                if pid == 0x26 and len(body) >= 5 and body[0] == 7:
                    out.append(struct.unpack('>f', body[1:5])[0])
            return out

        p.expect('gamerule.weather.initial', a, '/gamerule doWeatherCycle',
                 'Gamerule doWeatherCycle is currently set to: true')
        p.expect('gamerule.weather.bad value', a, '/gamerule doWeatherCycle maybe',
                 'Expected true or false')
        p.expect('weather.clear.baseline', a, '/weather clear', 'Set the weather to clear')
        time.sleep(0.6)
        st_wx = len(a.packets)
        p.expect('weather.rain.8t cycle on', a, '/weather rain 8t', 'Set the weather to rain')
        time.sleep(1.4)
        lv_on = _rain_levels(a, st_wx)
        p.check('gamerule.weather.cycle on: 8t rain ramps then auto-clears to 0.0',
                bool(lv_on) and max(lv_on) >= 0.05 and abs(lv_on[-1]) < 1e-6,
                {'n': len(lv_on), 'first': lv_on[:3], 'peak': max(lv_on) if lv_on else None,
                 'last': lv_on[-3:]})
        p.expect('gamerule.weather.off', a, '/gamerule doWeatherCycle false',
                 'Gamerule doWeatherCycle is now set to: false')
        p.expect('gamerule.weather.off.query', a, '/gamerule doWeatherCycle',
                 'Gamerule doWeatherCycle is currently set to: false')
        p.expect('weather.clear.before off test', a, '/weather clear', 'Set the weather to clear')
        time.sleep(0.6)
        st_wx2 = len(a.packets)
        p.expect('weather.rain.8t cycle off', a, '/weather rain 8t', 'Set the weather to rain')
        time.sleep(1.4)
        lv_off = _rain_levels(a, st_wx2)
        p.check('gamerule.weather.cycle off: rain frozen (level ramps up, never clears)',
                bool(lv_off) and min(lv_off) > 0.0 and max(lv_off) >= 0.1
                and lv_off[-1] > 0.05 and lv_off[-1] >= lv_off[0],
                {'n': len(lv_off), 'first': lv_off[:3], 'peak': max(lv_off) if lv_off else None,
                 'last': lv_off[-3:]})
        p.expect('gamerule.weather.on', a, '/gamerule doWeatherCycle true',
                 'Gamerule doWeatherCycle is now set to: true')
        time.sleep(1.6)
        lv_resume = _rain_levels(a, st_wx2)
        p.check('gamerule.weather.cycle resumed: timer expires -> rain ramps back down',
                bool(lv_resume) and max(lv_resume) >= 0.2
                and lv_resume[-1] < max(lv_resume) - 0.05,
                {'n': len(lv_resume), 'peak': max(lv_resume) if lv_resume else None,
                 'last': lv_resume[-4:]})
        p.expect('gamerule.weather.on.query', a, '/gamerule doWeatherCycle',
                 'Gamerule doWeatherCycle is currently set to: true')
        p.expect('weather.clear.cleanup', a, '/weather clear', 'Set the weather to clear')

        # doMobSpawning（真实自然刷怪门控；实际抑制/恢复效果由 mob_probe 在同一 host 路径验证）
        p.expect('gamerule.mobspawn.initial', a, '/gamerule doMobSpawning',
                 'Gamerule doMobSpawning is currently set to: true')
        p.expect('gamerule.mobspawn.bad value', a, '/gamerule doMobSpawning maybe',
                 'Expected true or false')
        p.expect('gamerule.mobspawn.off', a, '/gamerule doMobSpawning false',
                 'Gamerule doMobSpawning is now set to: false')
        p.expect('gamerule.mobspawn.off.query', a, '/gamerule doMobSpawning',
                 'Gamerule doMobSpawning is currently set to: false')
        p.expect('gamerule.mobspawn.on', a, '/gamerule doMobSpawning true',
                 'Gamerule doMobSpawning is now set to: true')
        p.expect('gamerule.mobspawn.on.query', a, '/gamerule doMobSpawning',
                 'Gamerule doMobSpawning is currently set to: true')

        # doMobLoot（真实击杀掉落门控；实际抑制/恢复效果由 mob_probe 用必掉猪排验证）
        p.expect('gamerule.mobloot.initial', a, '/gamerule doMobLoot',
                 'Gamerule doMobLoot is currently set to: true')
        p.expect('gamerule.mobloot.bad value', a, '/gamerule doMobLoot maybe',
                 'Expected true or false')
        p.expect('gamerule.mobloot.off', a, '/gamerule doMobLoot false',
                 'Gamerule doMobLoot is now set to: false')
        p.expect('gamerule.mobloot.off.query', a, '/gamerule doMobLoot',
                 'Gamerule doMobLoot is currently set to: false')
        p.expect('gamerule.mobloot.on', a, '/gamerule doMobLoot true',
                 'Gamerule doMobLoot is now set to: true')
        p.expect('gamerule.mobloot.on.query', a, '/gamerule doMobLoot',
                 'Gamerule doMobLoot is currently set to: true')

        # doFireTick（真实火方块刻门控；实际抑制/恢复由 worldsim_probe 的 worldplay 场景验证）
        p.expect('gamerule.firetick.initial', a, '/gamerule doFireTick',
                 'Gamerule doFireTick is currently set to: true')
        p.expect('gamerule.firetick.bad value', a, '/gamerule doFireTick maybe',
                 'Expected true or false')
        p.expect('gamerule.firetick.off', a, '/gamerule doFireTick false',
                 'Gamerule doFireTick is now set to: false')
        p.expect('gamerule.firetick.off.query', a, '/gamerule doFireTick',
                 'Gamerule doFireTick is currently set to: false')
        p.expect('gamerule.firetick.on', a, '/gamerule doFireTick true',
                 'Gamerule doFireTick is now set to: true')
        p.expect('gamerule.firetick.on.query', a, '/gamerule doFireTick',
                 'Gamerule doFireTick is currently set to: true')

        # randomTickSpeed（真实随机刻采样门控；实际抑制/恢复由 worldsim_probe 的 worldplay 场景验证）
        p.expect('gamerule.rts.initial', a, '/gamerule randomTickSpeed',
                 'Gamerule randomTickSpeed is currently set to: 3')
        p.expect('gamerule.rts.bad', a, '/gamerule randomTickSpeed abc',
                 'Invalid value for gamerule randomTickSpeed: abc (expected an integer between 0 and 4096)')
        p.expect('gamerule.rts.range', a, '/gamerule randomTickSpeed 5000',
                 'expected an integer between 0 and 4096')
        p.expect('gamerule.rts.zero', a, '/gamerule randomTickSpeed 0',
                 'Gamerule randomTickSpeed is now set to: 0')
        p.expect('gamerule.rts.zero.query', a, '/gamerule randomTickSpeed',
                 'Gamerule randomTickSpeed is currently set to: 0')
        p.expect('gamerule.rts.high', a, '/gamerule randomTickSpeed 64',
                 'Gamerule randomTickSpeed is now set to: 64')
        p.expect('gamerule.rts.high.query', a, '/gamerule randomTickSpeed',
                 'Gamerule randomTickSpeed is currently set to: 64')
        p.expect('gamerule.rts.restore', a, '/gamerule randomTickSpeed 3',
                 'Gamerule randomTickSpeed is now set to: 3')

        # ================= 3. setblock（默认 state / 属性 / 模式 / 错误） =================
        joined, st = p.run(a, '/setblock 10 100 10 stone', 'Changed the block at 10, 100, 10')
        time.sleep(0.35)
        p.check('setblock.stone reply', 'Changed the block at 10, 100, 10' in joined, joined[:200])
        ups = decode_block_updates(a.packets, st)
        p.check('setblock.stone BlockUpdate 0x08 at (10,100,10)',
                (10, 100, 10) in ups and ups[(10, 100, 10)] != 0, {str(k): v for k, v in ups.items()})
        val = p.state('setblock.stone store state', a, '/cmdstate block 10 100 10', 'STATE 10 100 10')
        p.check('setblock.stone canonical state', val.strip() == 'minecraft:stone', val)

        joined, st = p.run(a, '/setblock 11 100 10 oak_stairs[facing=east,half=top]',
                           'Changed the block at 11, 100, 10')
        time.sleep(0.35)
        p.check('setblock.props reply', 'Changed the block at 11, 100, 10' in joined, joined[:200])
        ups = decode_block_updates(a.packets, st)
        p.check('setblock.props BlockUpdate at (11,100,10)',
                (11, 100, 10) in ups and ups[(11, 100, 10)] != 0, {str(k): v for k, v in ups.items()})
        val = p.state('setblock.props store state', a, '/cmdstate block 11 100 10', 'STATE 11 100 10')
        p.check('setblock.props parsed state (facing=east,half=top)',
                'facing=east' in val and 'half=top' in val, val)

        p.expect('setblock.default state', a, '/setblock 10 100 11 oak_stairs',
                 'Changed the block at 10, 100, 11')
        val = p.state('setblock.default store state', a, '/cmdstate block 10 100 11',
                      'STATE 10 100 11')
        p.check('setblock.default = facing=north,half=bottom',
                'facing=north' in val and 'half=bottom' in val, val)

        p.expect('setblock.keep on non-air fails', a, '/setblock 10 100 10 glass keep',
                 'Could not set the block')
        val = p.state('setblock.keep untouched', a, '/cmdstate block 10 100 10', 'STATE 10 100 10')
        p.check('setblock.keep left stone intact', val.strip() == 'minecraft:stone', val)
        p.expect('setblock.keep on air succeeds', a, '/setblock 20 100 20 air keep',
                 'Changed the block at 20, 100, 20')

        # destroy: replace with air, old stone drops as a real item entity
        p.expect('setblock.destroy prep', a, '/setblock 14 100 10 stone',
                 'Changed the block at 14, 100, 10')
        joined, st = p.run(a, '/setblock 14 100 10 air destroy', 'Changed the block at 14, 100, 10')
        time.sleep(0.9)
        p.check('setblock.destroy reply', 'Changed the block at 14, 100, 10' in joined, joined[:200])
        ents = decode_add_entities(a.packets, st)
        items = [(eid, x, y, z) for eid, et, x, y, z in ents if et == 71]
        p.check('setblock.destroy spawned item entity (type 71) near (14.5,100.5,10.5)',
                any(abs(x - 14.5) < 0.8 and abs(z - 10.5) < 0.8 and 99.5 <= y <= 101.5
                    for _eid, x, y, z in items), items)
        val = p.state('setblock.destroy target air', a, '/cmdstate block 14 100 10',
                      'STATE 14 100 10')
        p.check('setblock.destroy target = air', val.strip() == 'minecraft:air', val)

        # error paths (target (12,100,10) must stay air throughout)
        p.expect('setblock.unknown block', a, '/setblock 12 100 10 notablock',
                 "Unknown block type 'notablock'")
        p.expect('setblock.item-alias not a block', a, '/setblock 12 100 10 redstone',
                 "Unknown block type 'redstone'")
        p.expect('setblock.unknown property', a, '/setblock 12 100 10 stone[foo=bar]',
                 "Block stone does not have property 'foo'")
        p.expect('setblock.invalid property value', a, '/setblock 12 100 10 oak_stairs[facing=up]',
                 "Block oak_stairs does not accept 'up' for facing property")
        p.expect('setblock.unclosed props', a, '/setblock 12 100 10 stone[half=top',
                 'Expected closing ] for block state properties')
        p.expect('setblock.duplicate property', a,
                 '/setblock 12 100 10 oak_stairs[facing=east,facing=west]',
                 "Property 'facing' can only be set once for block oak_stairs")
        p.expect('setblock.not loaded', a, '/setblock 500 100 500 stone',
                 'That position is not loaded')
        p.expect('setblock.out of world', a, '/setblock 10 400 10 stone',
                 'That position is out of this world!')
        p.expect('setblock.invalid coordinate', a, '/setblock x 100 10 stone',
                 'Invalid coordinate: x')
        val = p.state('setblock.errors left target air', a, '/cmdstate block 12 100 10',
                      'STATE 12 100 10')
        p.check('setblock.errors did not write target', val.strip() == 'minecraft:air', val)

        # ================= 4. fill（replace/filter/keep/hollow/outline/destroy/limit） =================
        joined, st = p.run(a, '/fill 12 100 10 14 100 12 stone',
                           'Successfully filled 9 block(s)')
        time.sleep(0.4)
        p.check('fill.replace 3x1x3', 'Successfully filled 9 block(s)' in joined, joined[:200])
        ups = decode_block_updates(a.packets, st)
        p.check('fill.replace BlockUpdates cover 9 positions',
                sum(1 for k in [(x, 100, z) for x in range(12, 15) for z in range(10, 13)]
                    if k in ups) == 9, len(ups))
        for coord in ((12, 100, 10), (13, 100, 11), (14, 100, 12)):
            val = p.state('fill.replace state ' + str(coord), a,
                          '/cmdstate block %d %d %d' % coord, 'STATE %d %d %d' % coord)
            p.check('fill.replace block %s = stone' % (coord,), val.strip() == 'minecraft:stone', val)

        p.expect('fill.replace with filter', a,
                 '/fill 12 100 10 14 100 12 air replace stone',
                 'Successfully filled 9 block(s)')
        val = p.state('fill.filter replaced', a, '/cmdstate block 13 100 11', 'STATE 13 100 11')
        p.check('fill.replace<filter> matched stone and replaced with air',
                val.strip() == 'minecraft:air', val)
        p.expect('fill.replace filter no match', a,
                 '/fill 12 100 10 14 100 12 stone replace stone', 'No blocks were filled')

        # hollow: boundary stone, interior air (3x3x3 = 27)
        joined, _ = p.run(a, '/fill 20 100 20 22 102 22 stone hollow',
                          'Successfully filled 27 block(s)')
        p.check('fill.hollow 3x3x3', 'Successfully filled 27 block(s)' in joined, joined[:200])
        val = p.state('fill.hollow boundary', a, '/cmdstate block 20 100 20', 'STATE 20 100 20')
        p.check('fill.hollow boundary = stone', val.strip() == 'minecraft:stone', val)
        val = p.state('fill.hollow interior', a, '/cmdstate block 21 101 21', 'STATE 21 101 21')
        p.check('fill.hollow interior = air', val.strip() == 'minecraft:air', val)

        # outline: interior untouched (pre-place stone at center), boundary glass (26 blocks)
        p.expect('fill.outline prep center', a, '/setblock 31 101 31 stone',
                 'Changed the block at 31, 101, 31')
        joined, _ = p.run(a, '/fill 30 100 30 32 102 32 glass outline',
                          'Successfully filled 26 block(s)')
        p.check('fill.outline 3x3x3', 'Successfully filled 26 block(s)' in joined, joined[:200])
        val = p.state('fill.outline boundary', a, '/cmdstate block 30 100 30', 'STATE 30 100 30')
        p.check('fill.outline boundary = glass', val.strip() == 'minecraft:glass', val)
        val = p.state('fill.outline interior untouched', a, '/cmdstate block 31 101 31',
                      'STATE 31 101 31')
        p.check('fill.outline center still stone', val.strip() == 'minecraft:stone', val)

        # keep: only air is replaced
        p.expect('fill.keep prep', a, '/setblock 40 100 40 stone',
                 'Changed the block at 40, 100, 40')
        p.expect('fill.keep non-air skipped', a, '/fill 40 100 40 40 100 40 glass keep',
                 'No blocks were filled')
        p.expect('fill.keep air filled', a, '/fill 41 100 40 41 100 40 glass keep',
                 'Successfully filled 1 block(s)')
        val = p.state('fill.keep untouched stone', a, '/cmdstate block 40 100 40',
                      'STATE 40 100 40')
        p.check('fill.keep left stone', val.strip() == 'minecraft:stone', val)
        val = p.state('fill.keep filled air', a, '/cmdstate block 41 100 40',
                      'STATE 41 100 40')
        p.check('fill.keep filled air with glass', val.strip() == 'minecraft:glass', val)

        # fill destroy: stone -> air + item drops
        p.expect('fill.destroy prep 1', a, '/setblock 16 100 10 stone',
                 'Changed the block at 16, 100, 10')
        p.expect('fill.destroy prep 2', a, '/setblock 17 100 10 stone',
                 'Changed the block at 17, 100, 10')
        joined, st = p.run(a, '/fill 16 100 10 17 100 10 air destroy',
                           'Successfully filled 2 block(s)')
        time.sleep(0.9)
        p.check('fill.destroy reply', 'Successfully filled 2 block(s)' in joined, joined[:200])
        ents = decode_add_entities(a.packets, st)
        items = [(x, y, z) for _eid, et, x, y, z in ents if et == 71]
        p.check('fill.destroy spawned 2 item entities',
                sum(1 for x, y, z in items if abs(z - 10.5) < 0.8 and 15.5 <= x <= 18.5) >= 2,
                items)
        val = p.state('fill.destroy target 1 air', a, '/cmdstate block 16 100 10',
                      'STATE 16 100 10')
        p.check('fill.destroy target 1 = air', val.strip() == 'minecraft:air', val)

        # limit: gamerule max_block_modifications / commandModificationBlockLimit
        p.expect('gamerule.limit.set 8', a, '/gamerule max_block_modifications 8',
                 'Gamerule max_block_modifications is now set to: 8')
        p.expect('gamerule.limit.query 8', a, '/gamerule max_block_modifications',
                 'Gamerule max_block_modifications is currently set to: 8')
        p.expect('fill.limit 12 > 8 rejected', a, '/fill 0 100 0 2 101 1 stone',
                 'Too many blocks in the specified area (maximum 8, but specified 12)')
        p.expect('fill.limit 8 <= 8 allowed', a, '/fill 0 100 0 1 101 1 stone',
                 'Successfully filled 8 block(s)')
        val = p.state('fill.limit corner state', a, '/cmdstate block 1 101 1', 'STATE 1 101 1')
        p.check('fill.limit wrote corner (1,101,1) = stone', val.strip() == 'minecraft:stone', val)
        p.expect('gamerule.limit alias set 6', a, '/gamerule commandModificationBlockLimit 6',
                 'Gamerule commandModificationBlockLimit is now set to: 6')
        p.expect('gamerule.limit cross-read 6', a, '/gamerule max_block_modifications',
                 'Gamerule max_block_modifications is currently set to: 6')
        p.expect('gamerule.limit alias query 6', a, '/gamerule commandModificationBlockLimit',
                 'Gamerule commandModificationBlockLimit is currently set to: 6')
        p.expect('fill.limit alias enforced 6', a, '/fill 0 100 0 1 101 1 stone',
                 'Too many blocks in the specified area (maximum 6, but specified 8)')
        p.expect('gamerule.limit bad value', a, '/gamerule max_block_modifications 0',
                 'Invalid value for gamerule max_block_modifications: 0')
        p.expect('gamerule.limit restore', a, '/gamerule max_block_modifications 32768',
                 'Gamerule max_block_modifications is now set to: 32768')

        # fill errors
        p.expect('fill.not loaded corner', a, '/fill 60 100 60 70 100 60 stone',
                 'That position is not loaded')
        p.expect('fill.out of world', a, '/fill 10 100 10 10 400 10 stone',
                 'That position is out of this world!')
        p.expect('fill.filter tag unsupported', a,
                 '/fill 12 100 10 14 100 12 stone replace #minecraft:logs',
                 'Block tag predicates are not supported')
        p.expect('fill.filter bad block', a,
                 '/fill 12 100 10 14 100 12 stone replace notablock',
                 "Unknown block type 'notablock'")
        p.expect('fill.filter prop invalid', a,
                 '/fill 12 100 10 14 100 12 stone replace oak_stairs[facing=up]',
                 "Block oak_stairs does not accept 'up' for facing property")

        # ================= 4b. 第 134 轮：负坐标 / 动态装载区块回归 =================
        # 初始 store-area 4 仅 16 chunk（x/z 0..63），但玩家视距会加载近处负 chunk；
        # 远处 chunk (-7,-7)（fixture r.-1.-1 内）未加载：必须 forceload 才能装载。
        # round 97 修复 BlockStates.loadState 误用 StoreView 静态矩形拒绝负坐标；
        # 这里锁死：未装载负坐标仍拒绝、forceload 后可写/可读/移除、跨零 4 chunk 可写。
        p.expect('fill.negative unloaded before forceload', a,
                 '/fill -100 100 -100 -98 100 -98 stone',
                 'That position is not loaded')
        p.expect('forceload.negative add', a, '/forceload add -7 -7',
                 'Force-loaded chunk (-7, -7)')
        joined, _ = p.run(a, '/fill -100 100 -100 -98 100 -98 stone',
                          'Successfully filled 9 block(s)')
        p.check('fill.negative coords 3x1x3', 'Successfully filled 9 block(s)' in joined,
                joined[:200])
        val = p.state('fill.negative corner state', a,
                      '/cmdstate block -100 100 -100', 'STATE -100 100 -100')
        p.check('fill.negative corner = stone', val.strip() == 'minecraft:stone', val)
        val = p.state('fill.negative center state', a,
                      '/cmdstate block -99 100 -99', 'STATE -99 100 -99')
        p.check('fill.negative center = stone', val.strip() == 'minecraft:stone', val)
        p.expect('fill.negative outside loaded still rejected', a,
                 '/fill -120 100 -120 -118 100 -118 stone',
                 'That position is not loaded')
        p.expect('forceload.negative remove', a, '/forceload remove -7 -7',
                 'Removed force-load for chunk (-7, -7)')
        # 跨零写：(-1,100,-1)..(0,100,0) 覆盖 chunk (-1,-1),(0,-1),(-1,0),(0,0)。
        p.expect('forceload.negative add again', a, '/forceload add -1 -1',
                 'Force-loaded chunk (-1, -1)')
        joined, _ = p.run(a, '/fill -1 100 -1 0 100 0 glass',
                          'Successfully filled 4 block(s)')
        p.check('fill.cross-zero 2x1x2', 'Successfully filled 4 block(s)' in joined,
                joined[:200])
        for coord in ((0, 100, 0), (-1, 100, 0), (0, 100, -1), (-1, 100, -1)):
            val = p.state('fill.cross-zero %s' % (coord,), a,
                          '/cmdstate block %d %d %d' % coord, 'STATE %d %d %d' % coord)
            p.check('fill.cross-zero block %s = glass' % (coord,),
                    val.strip() == 'minecraft:glass', val)

        # ================= 5. effect / experience / enchant（真实状态 + 包） =================
        st_b = len(b.packets)
        p.expect('effect.give speed', a, '/effect give ProbeB speed 10 1 false',
                 'Applied effect speed to ProbeB')
        time.sleep(0.6)
        p.check('effect.give Update Mob Effect 0x82 to ProbeB', 0x82 in pids_since(b, st_b),
                pids_since(b, st_b))
        eff = p.state('effect.speed state', a, '/cmdstate effect ProbeB speed',
                      'EFFECT ProbeB speed')
        m = re.search(r'amp=(\d+) dur=(-?\d+) particles=(true|false) icon=(true|false)', eff)
        p.check('effect.speed amp=1, duration ~200t, particles=true (hideParticles=false), icon=true',
                m is not None and m.group(1) == '1' and 150 <= int(m.group(2)) <= 200
                and m.group(3) == 'true' and m.group(4) == 'true', eff)
        st_b = len(b.packets)
        p.expect('effect.clear specific', a, '/effect clear ProbeB speed',
                 'Removed effect speed from ProbeB')
        time.sleep(0.6)
        p.check('effect.clear Remove Mob Effect 0x4C to ProbeB', 0x4C in pids_since(b, st_b),
                pids_since(b, st_b))
        eff = p.state('effect.speed cleared', a, '/cmdstate effect ProbeB speed',
                      'EFFECT ProbeB speed')
        p.check('effect.speed absent after clear', eff.strip() == 'absent', eff)
        p.expect('effect.clear specific again fails', a, '/effect clear ProbeB speed',
                 "Target doesn't have the requested effect")
        p.expect('effect.give regeneration', a, '/effect give ProbeB regeneration 5 0 true',
                 'Applied effect regeneration to ProbeB')
        eff = p.state('effect.regen state', a, '/cmdstate effect ProbeB regeneration',
                      'EFFECT ProbeB regeneration')
        p.check('effect.regen particles=false icon=true',
                'particles=false' in eff and 'icon=true' in eff, eff)
        p.expect('effect.clear all', a, '/effect clear ProbeB',
                 'Removed every effect from ProbeB')
        eff = p.state('effect.regen cleared', a, '/cmdstate effect ProbeB regeneration',
                      'EFFECT ProbeB regeneration')
        p.check('effect.regen absent after clear all', eff.strip() == 'absent', eff)
        p.expect('effect.instant rejected', a, '/effect give ProbeB instant_health',
                 'Unable to apply instant effect instant_health')
        p.expect('effect.unknown', a, '/effect give ProbeB notaneffect',
                 'Unknown effect: notaneffect')

        st_b = len(b.packets)
        p.expect('xp.set 3 levels', a, '/xp set ProbeB 3 levels',
                 'Set 3 experience levels on ProbeB')
        xp = p.state('xp.level state', a, '/cmdstate xp ProbeB', 'XP ProbeB')
        p.check('xp.set levels -> level=3 points=0', 'level=3' in xp and 'points=0' in xp, xp)
        p.expect('xp.query levels', a, '/xp query ProbeB levels',
                 'ProbeB has 3 experience levels')
        p.expect('xp.add 10 points', a, '/experience add ProbeB 10 points',
                 'Gave 10 experience points to ProbeB')
        xp = p.state('xp.points state', a, '/cmdstate xp ProbeB', 'XP ProbeB')
        p.check('xp.add 10 points at level 3 -> points=10 level=3',
                'level=3' in xp and 'points=10' in xp, xp)
        p.expect('xp.query points', a, '/xp query ProbeB points',
                 'ProbeB has 10 experience points')
        p.check('xp Set Experience 0x65 to ProbeB', 0x65 in pids_since(b, st_b),
                pids_since(b, st_b))
        p.expect('xp.set points above max rejected', a, '/xp set ProbeB 13 points',
                 'Cannot set experience points above the maximum points')
        p.expect('xp.add 0 levels keeps state', a, '/xp add ProbeB 0 levels',
                 'Gave 0 experience levels to ProbeB')
        p.expect('xp.add -5 levels clamps at 0', a, '/xp add ProbeB -5 levels',
                 'Gave -5 experience levels to ProbeB')
        xp = p.state('xp.clamped state', a, '/cmdstate xp ProbeB', 'XP ProbeB')
        p.check('xp.negative levels -> level=0 points=0', 'level=0' in xp and 'points=0' in xp, xp)

        # enchant: real main-hand item (creative slot 36 = hotbar slot 0)
        p.expect('gamemode.creative for enchant test', a, '/gamemode creative', 'Creative')
        a.creative_slot(36, 1, fp.item_id('DIAMOND_SWORD'))
        time.sleep(0.6)
        st_a = len(a.packets)
        p.expect('enchant.sharpness 2', a, '/enchant ProbeA sharpness 2',
                 "Applied enchantment sharpness II to ProbeA's item")
        time.sleep(0.6)
        p.check('enchant inventory sync 0x14 to ProbeA', 0x14 in pids_since(a, st_a),
                pids_since(a, st_a))
        hand = p.state('enchant.hand state', a, '/cmdstate hand ProbeA', 'HAND ProbeA')
        p.check('enchant.hand diamond_sword sharpness:2',
                'item=diamond_sword' in hand and 'sharpness:2' in hand, hand)
        p.expect('enchant.same enchant rejected (vanilla compatible check)', a,
                 '/enchant ProbeA sharpness 3',
                 'diamond_sword cannot support that enchantment')
        p.expect('enchant.conflict rejected (sharpness vs smite)', a,
                 '/enchant ProbeA smite 1',
                 'diamond_sword cannot support that enchantment')
        p.expect('enchant.compatible second enchant', a, '/enchant ProbeA unbreaking 2',
                 "Applied enchantment unbreaking II to ProbeA's item")
        hand = p.state('enchant.hand two enchants', a, '/cmdstate hand ProbeA', 'HAND ProbeA')
        p.check('enchant.hand has sharpness:2 and unbreaking:2',
                'sharpness:2' in hand and 'unbreaking:2' in hand, hand)
        p.expect('enchant.level too high', a, '/enchant ProbeA sharpness 6',
                 '6 is higher than the maximum level of 5 supported by that enchantment')
        p.expect('enchant.unknown', a, '/enchant ProbeA notanenchant',
                 'Unknown enchantment: notanenchant')
        hand_b = p.state('enchant.hand ProbeB (debug)', a, '/cmdstate hand ProbeB',
                         'HAND ProbeB')
        # Default player inventory carries stone; clear the target first so the
        # itemless branch is actually exercised.
        p.expect('enchant.prep clear ProbeB', a, '/clear ProbeB', 'Cleared')
        p.expect('enchant.itemless target', a, '/enchant ProbeB sharpness 2',
                 'ProbeB is not holding any item')
        a.creative_slot(36, 1, fp.item_id('STONE'))
        time.sleep(0.5)
        p.expect('enchant.incompatible item', a, '/enchant ProbeA sharpness 1',
                 'stone cannot support that enchantment')

        # ================= 6. tellraw / help / plugins / version =================
        st_b = len(b.packets)
        st_a = len(a.packets)
        joined, _ = p.run(a, '/tellraw ProbeB {"text":"tellraw-json-ok"}', None, 0.5)
        got = b.wait_text('tellraw-json-ok', 2.5, st_b)
        p.check('tellraw delivered to ProbeB as 0x77', got is not None,
                pids_since(b, st_b))
        p.check('tellraw not echoed to sender ProbeA',
                'tellraw-json-ok' not in texts_since(a, st_a),
                texts_since(a, st_a)[:200])
        p.expect('tellraw.invalid json', a, '/tellraw ProbeB {"text":',
                 'Invalid JSON text component')
        p.expect('tellraw.no player', a, '/tellraw Nobody {"text":"x"}',
                 'No player was found')

        # round 128: /help 输出分多条 System Chat 到达；固定/提前返回在慢机下会只收到表头。
        # 轮询直到帮助文本连续 ~0.2s 不再增长（或 3s 超时），再对完整文本做原断言。
        def _help_text(bot, timeout=3.0):
            st_h = len(bot.packets)
            bot.command('/help')
            end_h = time.monotonic() + timeout
            joined_h = ''
            stable = 0
            while time.monotonic() < end_h:
                now = texts_since(bot, st_h)
                if now and now == joined_h:
                    stable += 1
                    if stable >= 4:
                        break
                else:
                    stable = 0
                    joined_h = now
                time.sleep(0.05)
            return joined_h

        joined = _help_text(a)
        p.check('help.op lists new commands', 'Available commands (' in joined, joined[:160])
        p.check('help.op contains setblock/fill/ban/effect/whitelist',
                all(name in joined for name in ('setblock', 'fill', 'ban', 'effect', 'whitelist')),
                joined[:300])
        p.expect('help.topic setblock', a, '/help setblock',
                 'Usage: /setblock <x> <y> <z> <block>[state] [replace|destroy|keep]')
        p.expect('help.topic fill', a, '/help fill', 'Usage: /fill <x1> <y1> <z1>')
        joined = _help_text(b)
        p.check('help.nonop hides op commands (setblock/ban/op)',
                'Available commands (' in joined and 'setblock' not in joined
                and 'ban' not in joined.split('Available commands')[1], joined[:300])

        joined, _ = p.run(a, '/plugins', 'Server Plugins (')
        p.check('plugins lists CommandStateProbe + DemoPlugin',
                'Server Plugins (2):' in joined and 'CommandStateProbe 1.0.0' in joined
                and 'DemoPlugin 1.0.0' in joined, joined[:300])
        joined, _ = p.run(a, '/version', 'Server version info:')
        p.check('version real host metadata',
                'Server version info:' in joined and 'name = 1.21.11' in joined
                and 'protocol = 774 (0x306)' in joined and 'bukkit = ' in joined, joined[:300])

        # non-OP permission denials (real OP gating)
        for label, cmd in [
            ('nonop.setblock', '/setblock 10 100 10 glass'),
            ('nonop.fill', '/fill 12 100 10 12 100 10 glass'),
            ('nonop.gamerule', '/gamerule keepInventory true'),
            ('nonop.effect', '/effect give ProbeB speed 5'),
            ('nonop.xp', '/xp add ProbeB 5 points'),
            ('nonop.enchant', '/enchant ProbeA sharpness 1'),
            ('nonop.ban', '/ban Nobody'),
            ('nonop.kick', '/kick ProbeA'),
            ('nonop.whitelist', '/whitelist list'),
            ('nonop.save-all', '/save-all'),
            ('nonop.stop', '/stop'),
        ]:
            p.expect(label, b, cmd, 'do not have permission')

        # tab completion over the real command_suggestion packet (0x0E -> 0x0F)
        def suggest(bot, text):
            st = len(bot.packets)
            bot.send(0x0E, fp.vi(1) + fp.mcstr(text))
            end = time.monotonic() + 2.5
            while time.monotonic() < end:
                for pid, body, _rid in bot.packets[st:]:
                    if pid == 0x0F:
                        try:
                            rid, off = fp.read_vi(body, 0)
                            start, off = fp.read_vi(body, off)
                            length, off = fp.read_vi(body, off)
                            count, off = fp.read_vi(body, off)
                            out = []
                            for _ in range(count):
                                n, off = fp.read_vi(body, off)
                                out.append(body[off:off + n].decode('utf8'))
                                off += n
                                # each entry is String + optional tooltip (bool + component)
                                has_tooltip = body[off] if off < len(body) else 0
                                off += 1
                                if has_tooltip:
                                    break
                            return out
                        except Exception:
                            return None
                time.sleep(0.03)
            return None

        cands = suggest(a, '/gamerule adv')
        p.check('tab.gamerule adv -> advance_time', cands is not None and 'advance_time' in cands,
                cands)
        cands = suggest(a, '/gamerule advance_time t')
        p.check('tab.gamerule advance_time t -> true', cands == ['true'], cands)
        cands = suggest(a, '/xp q')
        p.check('tab.xp q -> query', cands == ['query'], cands)
        cands = suggest(a, '/whitelist re')
        p.check('tab.whitelist re -> reload/remove',
                cands is not None and set(cands) == {'reload', 'remove'}, cands)
        cands = suggest(a, '/banlist i')
        p.check('tab.banlist i -> ips', cands == ['ips'], cands)
        cands = suggest(a, '/effect give ProbeB sp')
        p.check('tab.effect name sp -> speed', cands == ['speed'], cands)
        cands = suggest(a, '/enchant ProbeA sha')
        p.check('tab.enchant sha -> sharpness', cands == ['sharpness'], cands)
        cands = suggest(a, '/setblock 10 100 10 sto')
        p.check('tab.setblock sto -> stone', cands is not None and 'stone' in cands, cands)

        # ================= 6b. /bossbar（真实 BossRegistry + 0x09 Boss Event 包） =================
        p.expect('bossbar.add', a, '/bossbar add probered Probe Boss Bar',
                 "Created bossbar 'minecraft:probered'")
        p.expect('bossbar.set color', a, '/bossbar set probered color red',
                 "Set color of bossbar 'minecraft:probered' to red")
        p.expect('bossbar.set style', a, '/bossbar set probered style segmented_6',
                 "Set style of bossbar 'minecraft:probered' to segmented_6")
        p.expect('bossbar.set max', a, '/bossbar set probered max 200',
                 "Set max of bossbar 'minecraft:probered' to 200")
        p.expect('bossbar.set value', a, '/bossbar set probered value 50',
                 "Set value of bossbar 'minecraft:probered' to 50 (max 200)")
        p.expect('bossbar.set name', a, '/bossbar set probered name Probe Boss Updated',
                 "Set name of bossbar 'minecraft:probered' to 'Probe Boss Updated'")
        p.expect('bossbar.set visible', a, '/bossbar set probered visible true',
                 "Set visible of bossbar 'minecraft:probered' to true")
        st_b = len(b.packets)
        p.expect('bossbar.set players', a, '/bossbar set probered players ProbeA ProbeB',
                 "Set players of bossbar 'minecraft:probered' to 2 player(s)")
        ops = wait_until(lambda: [o for o in decode_boss_events(b.packets, st_b) if o[0] == 0], 2.0)
        p.check('bossbar 0x09 ADD delivered to ProbeB with updated title',
                bool(ops) and any(fp.body_has(body, 'Probe Boss Updated') for _, body in ops),
                decode_boss_events(b.packets, st_b)[:2])
        p.expect('bossbar.get value', a, '/bossbar get probered value',
                 "Bossbar 'minecraft:probered' value = 50")
        p.expect('bossbar.get max', a, '/bossbar get probered max',
                 "Bossbar 'minecraft:probered' max = 200")
        p.expect('bossbar.get color', a, '/bossbar get probered color',
                 "Bossbar 'minecraft:probered' color = red")
        p.expect('bossbar.get style', a, '/bossbar get probered style',
                 "Bossbar 'minecraft:probered' style = segmented_6")
        p.expect('bossbar.get players', a, '/bossbar get probered players',
                 "Bossbar 'minecraft:probered' players = ProbeA, ProbeB")
        joined, _ = p.run(a, '/bossbar list', 'There are')
        p.check('bossbar.list includes minecraft:probered', 'minecraft:probered' in joined, joined[:200])
        st_b = len(b.packets)
        p.expect('bossbar.remove', a, '/bossbar remove probered',
                 "Removed bossbar 'minecraft:probered'")
        ops = wait_until(lambda: [o for o in decode_boss_events(b.packets, st_b) if o[0] == 1], 2.0)
        p.check('bossbar 0x09 REMOVE delivered to ProbeB', bool(ops),
                decode_boss_events(b.packets, st_b)[:2])
        p.expect('bossbar.get missing after remove', a, '/bossbar get probered value',
                 "No bossbar exists with id 'minecraft:probered'")
        p.expect('nonop.bossbar', b, '/bossbar list', 'do not have permission')

        # ================= 6c. /scoreboard（真实 McScoreboard + 0x68/0x60/0x6C/0x4D 包） =================
        p.expect('scoreboard.objectives add', a,
                 '/scoreboard objectives add sbprobe dummy Probe Objective',
                 "Added objective 'sbprobe' with criteria 'dummy'")
        st_b = len(b.packets)
        p.expect('scoreboard.players set ProbeA 7', a, '/scoreboard players set ProbeA sbprobe 7',
                 "Set ProbeA's score on 'sbprobe' to 7")
        scores = wait_until(lambda: [s for s in decode_set_scores(b.packets, st_b)
                                     if s == ('ProbeA', 'sbprobe', 7)], 2.0)
        p.check('scoreboard 0x6C Set Score ProbeA=7 delivered to ProbeB', bool(scores),
                decode_set_scores(b.packets, st_b))
        p.expect('scoreboard.players set ProbeB 3', a, '/scoreboard players set ProbeB sbprobe 3',
                 "Set ProbeB's score on 'sbprobe' to 3")
        st_b = len(b.packets)
        p.expect('scoreboard.players add ProbeB 4', a, '/scoreboard players add ProbeB sbprobe 4',
                 "Added 4 to ProbeB's score on 'sbprobe' (now 7)")
        scores = wait_until(lambda: [s for s in decode_set_scores(b.packets, st_b)
                                     if s == ('ProbeB', 'sbprobe', 7)], 2.0)
        p.check('scoreboard 0x6C updated score ProbeB=7 delivered', bool(scores),
                decode_set_scores(b.packets, st_b))
        p.expect('scoreboard.players get ProbeB', a, '/scoreboard players get ProbeB sbprobe',
                 "Score for ProbeB on 'sbprobe' is 7")
        p.expect('scoreboard.players remove ProbeB 2', a,
                 '/scoreboard players remove ProbeB sbprobe 2',
                 "Removed 2 from ProbeB's score on 'sbprobe' (now 5)")
        p.expect('scoreboard.players list ProbeA', a, '/scoreboard players list ProbeA',
                 'Scores for ProbeA: sbprobe=7')
        st_b = len(b.packets)
        p.expect('scoreboard.objectives setdisplay sidebar', a,
                 '/scoreboard objectives setdisplay sidebar sbprobe',
                 "Set display slot sidebar to objective 'sbprobe'")
        disp = wait_until(lambda: packets_with(b, st_b, 0x60, 'sbprobe'), 2.0)
        p.check('scoreboard 0x60 Set Display Objective delivered', bool(disp),
                pids_since(b, st_b))
        st_b = len(b.packets)
        p.expect('scoreboard.players reset ProbeB', a,
                 '/scoreboard players reset ProbeB sbprobe',
                 "Reset score for ProbeB on 'sbprobe'")
        reset = wait_until(lambda: [pkt for pkt in packets_with(b, st_b, 0x4D, 'ProbeB')], 2.0)
        p.check('scoreboard 0x4D Reset Score delivered to ProbeB', bool(reset),
                pids_since(b, st_b))
        p.expect('scoreboard.objectives list', a, '/scoreboard objectives list',
                 'There are 1 objective(s): sbprobe(dummy)')
        st_b = len(b.packets)
        p.expect('scoreboard.objectives remove', a, '/scoreboard objectives remove sbprobe',
                 "Removed objective 'sbprobe'")
        rem = wait_until(lambda: packets_with(b, st_b, 0x68, 'sbprobe'), 2.0)
        p.check('scoreboard 0x68 Set Objective REMOVE delivered', bool(rem),
                pids_since(b, st_b))
        p.expect('scoreboard.objectives list empty', a, '/scoreboard objectives list',
                 'There are no objectives')
        p.expect('scoreboard.objectives clear display', a,
                 '/scoreboard objectives setdisplay sidebar', 'Cleared display slot sidebar')
        p.expect('nonop.scoreboard', b, '/scoreboard objectives list', 'do not have permission')

        # ================= 6d. /team + /teammsg（真实 McTeam + 0x6B 包 + 同队消息） =================
        p.expect('team.add', a, '/team add probes', "Added team 'probes'")
        st_b = len(b.packets)
        joined, _ = p.run(a, '/team join probes ProbeA ProbeB', "Added ProbeB to team 'probes'", 2.5)
        p.check('team.join both members replied',
                "Added ProbeA to team 'probes'" in joined
                and "Added ProbeB to team 'probes'" in joined, joined[:300])
        tj = wait_until(lambda: packets_with(b, st_b, 0x6B, 'probes'), 2.0)
        p.check('team 0x6B join packet delivered to ProbeB', bool(tj), pids_since(b, st_b))
        st_b = len(b.packets)
        p.expect('team.prefix', a, '/team prefix probes [P]',
                 "Set prefix of team 'probes' to '[P]'")
        tp = wait_until(lambda: packets_with(b, st_b, 0x6B, '[P]'), 2.0)
        p.check('team 0x6B update carries prefix [P]', bool(tp), pids_since(b, st_b))
        p.expect('team.color', a, '/team color probes aqua',
                 "Set color of team 'probes' to aqua")
        p.expect('team.friendlyfire', a, '/team friendlyfire probes false',
                 "Set friendlyfire of team 'probes' to false")
        p.expect('team.option', a, '/team option probes nametagvisibility never',
                 "Set option nametagvisibility of team 'probes' to never")
        p.expect('team.list summary', a, '/team list', 'There are 1 team(s): probes(2)')
        joined, _ = p.run(a, '/team list probes', "Team 'probes':", 2.0)
        p.check('team.list detail properties + members',
                "prefix='[P]'" in joined and 'color=AQUA' in joined
                and 'friendlyFire=false' in joined
                and 'members=[ProbeA, ProbeB]' in joined, joined[:300])
        # /teammsg 来自非 OP 的同队成员 ProbeB：只发同队（ProbeA 收到），发送者收到回执。
        st_a = len(a.packets)
        st_b = len(b.packets)
        joined_b, _ = p.run(b, '/teammsg team-hi-from-b', 'You whisper to your team', 2.0)
        got_a = a.wait_text('ProbeB whispers to your team: team-hi-from-b', 2.0, st_a)
        p.check('teammsg from ProbeB delivered to teammate ProbeA', got_a is not None,
                texts_since(a, st_a)[:200])
        p.check('teammsg sender ProbeB gets self receipt',
                'You whisper to your team: team-hi-from-b' in joined_b, joined_b[:200])
        st_b = len(b.packets)
        p.run(a, '/teammsg team-hi-from-a', None, 0.5)
        got_b = b.wait_text('ProbeA whispers to your team: team-hi-from-a', 2.0, st_b)
        p.check('teammsg from ProbeA delivered to teammate ProbeB', got_b is not None,
                texts_since(b, st_b)[:200])

        # ================= 6d-pvp. /gamerule pvp（真实玩家互攻门控） =================
        # 攻击者 ProbeB（保持 survival，血量 20）→ 受害者 ProbeA（先切回 survival；后续
        # /damage 只断言 ProbeB 血量，故 ProbeA 掉血不影响后续断言）。
        p.expect('pvp.gamemode ProbeA survival', a, '/gamemode survival', 'Survival')
        p.expect('pvp.gamemode ProbeB survival', a, '/gamemode survival ProbeB', 'Survival')
        time.sleep(0.3)
        p.expect('pvp.initial', a, '/gamerule pvp',
                 'Gamerule pvp is currently set to: true')
        p.expect('pvp.bad value', a, '/gamerule pvp maybe', 'Expected true or false')
        p.expect('pvp.off', a, '/gamerule pvp false',
                 'Gamerule pvp is now set to: false')
        p.expect('pvp.off.query', a, '/gamerule pvp',
                 'Gamerule pvp is currently set to: false')
        st_a = len(a.packets)
        st_b = len(b.packets)
        b.send(0x19, fp.vi(a.entity_id) + fp.vi(1) + b'\x00')
        time.sleep(0.9)
        blocked_a = pids_since(a, st_a)
        blocked_b = pids_since(b, st_b)
        p.check('pvp=false: player attack rejected on ProbeA (no 0x19/0x29/0x66/0x61/0x42)',
                not ({0x19, 0x29, 0x66, 0x61, 0x42} & set(blocked_a)),
                {'a': blocked_a[:40], 'b': blocked_b[:40]})
        p.expect('pvp.on', a, '/gamerule pvp true',
                 'Gamerule pvp is now set to: true')
        p.expect('pvp.on.query', a, '/gamerule pvp',
                 'Gamerule pvp is currently set to: true')
        st_a = len(a.packets)
        b.send(0x19, fp.vi(a.entity_id) + fp.vi(1) + b'\x00')
        time.sleep(0.9)
        hit_a = pids_since(a, st_a)
        hit_health = decode_set_health(a.packets, st_a)
        p.check('pvp=true: player attack hits ProbeA (0x19 + 0x29 + 0x66 health drop)',
                {0x19, 0x29, 0x66}.issubset(set(hit_a))
                and any(h < 20.0 for h in hit_health),
                {'pids': hit_a[:50], 'set_health': hit_health[:6]})

        # ================= 6e. /damage（真实 entityDamage 池结算 + 0x66 Set Health） =================
        p.expect('damage ProbeB 4', a, '/damage ProbeB 4',
                 'Damaged ProbeB for 4.0 (health 20.0 -> 16.0)')
        p.expect('damage ProbeB 2 magic (health persists in pool)', a,
                 '/damage ProbeB 2 magic',
                 'Damaged ProbeB for 2.0 (health 16.0 -> 14.0) [cause=magic]')
        p.expect('damage ProbeB 1 generic', a, '/damage ProbeB 1 generic',
                 'Damaged ProbeB for 1.0 (health 14.0 -> 13.0) [cause=generic]')
        p.expect('damage.zero rejected', a, '/damage ProbeB 0', 'Invalid damage amount: 0')
        p.expect('damage.unknown cause', a, '/damage ProbeB 1 bogus_cause',
                 'Unknown damage cause: bogus_cause')
        p.expect('damage.missing player', a, '/damage Nobody 1', 'Player not found: Nobody')
        p.expect('nonop.damage', b, '/damage ProbeA 1', 'do not have permission')

        # ================= 6f. /clone（真实方块复制 + 0x08 BlockUpdate） =================
        st_a = len(a.packets)
        p.expect('clone source stone 10,100,10 -> 15,100,15', a,
                 '/clone 10 100 10 10 100 10 15 100 15', 'Successfully cloned 1 block(s)')
        time.sleep(0.35)
        ups = decode_block_updates(a.packets, st_a)
        p.check('clone emitted BlockUpdate 0x08 at (15,100,15)',
                (15, 100, 15) in ups and ups[(15, 100, 15)] != 0,
                {str(k): v for k, v in ups.items()})
        val = p.state('clone dest state', a, '/cmdstate block 15 100 15', 'STATE 15 100 15')
        p.check('clone destination = minecraft:stone', val.strip() == 'minecraft:stone', val)
        p.expect('clone overwrite replace', a,
                 '/setblock 15 100 14 glass', 'Changed the block at 15, 100, 14')
        p.expect('clone replace over glass', a,
                 '/clone 15 100 15 15 100 15 15 100 14 replace',
                 'Successfully cloned 1 block(s)')
        val = p.state('clone replace dest state', a, '/cmdstate block 15 100 14', 'STATE 15 100 14')
        p.check('clone replace overwrote glass with stone', val.strip() == 'minecraft:stone', val)
        # 12,100,10 是前面 setblock 错误路径验证过的空气格；masked 应跳过空气不写入。
        joined, _ = p.run(a, '/clone 12 100 10 12 100 10 13 100 10 masked', 'No blocks', 2.0)
        p.check('clone masked all-air -> no blocks', 'No blocks were cloned' in joined, joined[:200])
        val = p.state('clone masked air untouched', a, '/cmdstate block 13 100 10', 'STATE 13 100 10')
        p.check('clone masked left destination air', val.strip() == 'minecraft:air', val)
        p.expect('clone.usage', a, '/clone 0 0 0 1 1 1 2 2', 'Usage: /clone')
        p.expect('clone.unknown mode', a, '/clone 10 100 10 10 100 10 15 100 15 bogus',
                 'Unknown clone mode: bogus')
        p.expect('nonop.clone', b, '/clone 10 100 10 10 100 10 15 100 15',
                 'do not have permission')

        # ================= 6g. /execute（as/at/positioned/run 递归分发） =================
        p.expect('execute.run seed', a, '/execute run seed', 'Seed: [')
        st_a = len(a.packets)
        p.expect('execute.positioned setblock', a,
                 '/execute positioned 6 100 6 run setblock 6 100 6 glass',
                 'Changed the block at 6, 100, 6')
        time.sleep(0.35)
        ups = decode_block_updates(a.packets, st_a)
        p.check('execute positioned setblock emitted BlockUpdate 0x08 at (6,100,6)',
                (6, 100, 6) in ups and ups[(6, 100, 6)] != 0,
                {str(k): v for k, v in ups.items()})
        val = p.state('execute positioned dest state', a,
                      '/cmdstate block 6 100 6', 'STATE 6 100 6')
        p.check('execute positioned wrote glass at (6,100,6)', val.strip() == 'minecraft:glass', val)
        # at/positioned 的 Player 代理位置：/spawnpoint 无参数把发送者位置写进回执。
        p.expect('execute.positioned overrides sender location', a,
                 '/execute positioned 31 100 31 run spawnpoint',
                 'Set spawn point for ProbeA to 31, 100, 31')
        bx = int(math.floor(b.pos[0])) if b.pos else 0
        by = int(math.floor(b.pos[1])) if b.pos else 0
        bz = int(math.floor(b.pos[2])) if b.pos else 0
        joined, _ = p.run(a, '/execute as ProbeA at ProbeB run spawnpoint',
                          'Set spawn point for ProbeA', 2.0)
        p.check('execute.at uses target ProbeB position for command source',
                ('Set spawn point for ProbeA to %d, %d, %d' % (bx, by, bz)) in joined,
                'expected=(%d,%d,%d) got=%s' % (bx, by, bz, joined[:240]))
        st_b = len(b.packets)
        p.run(a, '/execute as ProbeB run seed', None, 0.5)
        got = b.wait_text('do not have permission', 2.0, st_b)
        p.check('execute.as ProbeB (non-op) inner command denied to ProbeB',
                got is not None, texts_since(b, st_b)[:200])
        p.expect('execute.as missing player', a, '/execute as Nobody run seed',
                 'No player was found matching Nobody')
        p.expect('execute.unsupported subcommand', a, '/execute bogus',
                 'Unsupported execute subcommand: bogus')
        p.expect('execute.missing run', a, '/execute as ProbeA',
                 "Missing 'run <command>' in /execute")
        p.expect('nonop.execute', b, '/execute run seed', 'do not have permission')

        # ================= 6g-2. /data get block（容器 BE 只读 NBT 视图） =================
        p.expect('data.block.place chest', a, '/setblock 20 100 20 chest',
                 'Changed the block at 20, 100, 20')
        p.expect('data.block.place sign', a, '/setblock 20 100 21 oak_sign',
                 'Changed the block at 20, 100, 21')
        p.expect('data.block.place air', a, '/setblock 20 100 23 air',
                 'Changed the block at 20, 100, 23')
        p.expect('data.block.chest.query', a, '/data get block 20 100 20',
                 '20, 100, 20 has the following block data: '
                 '{id:"minecraft:chest",x:20,y:100,z:20,Items:[]}')
        p.expect('data.block.chest.id', a, '/data get block 20 100 20 id',
                 '20, 100, 20 has the following block data: "minecraft:chest"')
        p.expect('data.block.chest.items', a, '/data get block 20 100 20 Items',
                 '20, 100, 20 has the following block data: []')
        p.expect('data.block.chest.missing', a, '/data get block 20 100 20 Items[0]',
                 "Can't get Items[0]; tag doesn't exist")
        p.expect('data.block.chest.scale', a, '/data get block 20 100 20 x 2',
                 'x on block 20, 100, 20 after scale factor of 2.00 is 40')
        p.expect('data.block.not_be', a, '/data get block 20 100 23',
                 'The target block is not a block entity')
        p.expect('data.block.sign.unsupported', a, '/data get block 20 100 21',
                 'Block entity minecraft:oak_sign at 20, 100, 21 has no NBT view in this runtime')
        p.expect('data.block.write.other_field_chest_rejected', a,
                 '/data merge block 20 100 20 {a:1}',
                 'Block-entity NBT writes other than Items are not supported')

        # ================= 6g-3. /execute if data（真实 block/entity/storage 条件） =================
        p.expect('execute.if.data.block.hit', a,
                 '/execute if data block 20 100 20 id run data get block 20 100 20 x',
                 '20, 100, 20 has the following block data: 20')
        p.expect('execute.if.data.block.list', a,
                 '/execute if data block 20 100 20 Items run data get block 20 100 20 x',
                 '20, 100, 20 has the following block data: 20')
        p.expect('execute.if.data.block.empty_list', a,
                 '/execute if data block 20 100 20 Items[] run data get block 20 100 20 x',
                 'Condition failed: if data block 20 100 20 Items[]')
        p.expect('execute.if.data.block.missing', a,
                 '/execute if data block 20 100 20 nope run data get block 20 100 20 x',
                 'Condition failed: if data block 20 100 20 nope')
        p.expect('execute.if.data.block.not_be', a,
                 '/execute if data block 20 100 23 id run data get block 20 100 20 x',
                 'Condition failed: if data block 20 100 23 id')
        p.expect('execute.if.data.block.sign_no_view', a,
                 '/execute if data block 20 100 21 id run tps',
                 'if data block: Block entity minecraft:oak_sign at 20, 100, 21 has no NBT view')
        p.expect('execute.if.data.block.unless', a,
                 '/execute unless data block 20 100 20 nope run data get block 20 100 20 x',
                 '20, 100, 20 has the following block data: 20')
        p.expect('execute.if.data.entity.hit', a,
                 '/execute if data entity ProbeA Health run data get entity ProbeA Dimension',
                 'ProbeA has the following entity data: "minecraft:overworld"')
        p.expect('execute.if.data.entity.missing', a,
                 '/execute if data entity ProbeA NoSuch run data get entity ProbeA Dimension',
                 'Condition failed: if data entity ProbeA NoSuch')
        p.expect('execute.if.data.entity.not_found', a,
                 '/execute if data entity Nobody Health run tps',
                 'No entity was found: Nobody')
        p.expect('execute.if.data.entity.multi', a,
                 '/execute if data entity @a Health run tps',
                 'Only one entity is allowed, but the provided selector allows more than one')
        p.expect('execute.if.data.storage.setup', a,
                 '/data merge storage exec:cond {a:1,b:[1,2]}', 'Modified storage exec:cond')
        p.expect('execute.if.data.storage.hit', a,
                 '/execute if data storage exec:cond a run data get storage exec:cond a',
                 'Storage exec:cond has the following contents: 1')
        p.expect('execute.if.data.storage.multi', a,
                 '/execute if data storage exec:cond b[] run tps',
                 'Condition failed: if data storage exec:cond b[]')
        p.expect('execute.if.data.storage.miss', a,
                 '/execute if data storage exec:cond nope run tps',
                 'Condition failed: if data storage exec:cond nope')

        # ================= 6g-4. /execute if loaded（真实区块加载查询） =================
        p.expect('execute.if.loaded.relative', a,
                 '/execute if loaded ~ ~ ~ run data get block 20 100 20 x',
                 '20, 100, 20 has the following block data: 20')
        p.expect('execute.if.loaded.abs_loaded', a,
                 '/execute if loaded 20 100 20 run data get block 20 100 20 x',
                 '20, 100, 20 has the following block data: 20')
        p.expect('execute.if.loaded.far_unloaded', a,
                 '/execute if loaded 1000000 64 1000000 run data get block 20 100 20 x',
                 'Condition failed: if loaded 1000000 64 1000000')
        p.expect('execute.unless.loaded.far', a,
                 '/execute unless loaded 1000000 64 1000000 run data get block 20 100 20 x',
                 '20, 100, 20 has the following block data: 20')
        p.expect('execute.if.loaded.forceload_add', a, '/forceload add -8 -8',
                 'Force-loaded chunk (-8, -8)')
        p.expect('execute.if.loaded.forceload_hit', a,
                 '/execute if loaded -120 100 -120 run data get block 20 100 20 x',
                 '20, 100, 20 has the following block data: 20')
        p.expect('execute.if.loaded.forceload_remove', a, '/forceload remove -8 -8',
                 'Removed force-load for chunk (-8, -8)')
        p.expect('execute.if.loaded.usage', a, '/execute if loaded 1 2',
                 'Usage: if|unless loaded <x> <y> <z>')

        # ================= 6g-5. /loot insert（确定性战利品表 → 真实容器槽位） =================
        p.expect('loot.insert.place chest', a, '/setblock 20 100 24 chest',
                 'Changed the block at 20, 100, 24')
        p.expect('loot.insert.chest.conduit', a,
                 '/loot insert 20 100 24 minecraft:blocks/conduit',
                 'Inserted 1 item stack(s) (1 item(s)) from loot table minecraft:blocks/conduit'
                 ' into 20, 100, 24')
        p.expect('loot.insert.chest.snbt_after_first', a, '/data get block 20 100 24',
                 '20, 100, 24 has the following block data: '
                 '{id:"minecraft:chest",x:20,y:100,z:24,Items:[{Slot:0b,id:"minecraft:conduit",'
                 'count:1}]}')
        p.expect('loot.insert.chest.pumpkin_seeds', a,
                 '/loot insert 20 100 24 minecraft:carve/pumpkin',
                 'Inserted 1 item stack(s) (4 item(s)) from loot table minecraft:carve/pumpkin'
                 ' into 20, 100, 24')
        p.expect('loot.insert.chest.items_after_second', a,
                 '/data get block 20 100 24 Items',
                 '20, 100, 24 has the following block data: '
                 '[{Slot:0b,id:"minecraft:conduit",count:1},'
                 '{Slot:1b,id:"minecraft:pumpkin_seeds",count:4}]')
        p.expect('loot.insert.place hopper', a, '/setblock 20 100 25 hopper',
                 'Changed the block at 20, 100, 25')
        for _i in range(5):
            p.expect('loot.insert.hopper.fill_%d' % _i, a,
                     '/loot insert 20 100 25 minecraft:blocks/conduit',
                     'Inserted 1 item stack(s) (1 item(s)) from loot table'
                     ' minecraft:blocks/conduit into 20, 100, 25')
        # 5-item SNBT list spans more than one System Chat chunk: wait for the tail.
        joined, _ = p.run(a, '/data get block 20 100 25 Items',
                          'Slot:4b,id:"minecraft:conduit",count:1}]', 2.5)
        hopper_text = joined.split(' | ')[0]
        p.check('loot.insert.hopper.full_5_slots',
                'Slot:4b' in hopper_text and 'Slot:5b' not in hopper_text
                and hopper_text.count('id:"minecraft:conduit"') == 5
                and hopper_text.count('count:1') == 5,
                hopper_text[:400])
        # Overflow uses a dispenser (9 slots, no item-entity pickup; a full hopper would
        # really suck the dropped overflow entity back up and merge it, see audit).
        p.expect('loot.insert.place dispenser', a, '/setblock 20 100 29 dispenser',
                 'Changed the block at 20, 100, 29')
        for _i in range(9):
            p.expect('loot.insert.dispenser.fill_%d' % _i, a,
                     '/loot insert 20 100 29 minecraft:blocks/conduit',
                     'Inserted 1 item stack(s) (1 item(s)) from loot table'
                     ' minecraft:blocks/conduit into 20, 100, 29')
        p.expect('loot.insert.dispenser.overflow', a,
                 '/loot insert 20 100 29 minecraft:blocks/conduit',
                 'Inserted 0 item stack(s) (0 item(s)) from loot table minecraft:blocks/conduit'
                 ' into 20, 100, 29; dropped 1 overflow stack(s) (1 item(s)) at container position')
        joined, _ = p.run(a, '/data get block 20 100 29 Items',
                          'Slot:8b,id:"minecraft:conduit",count:1}]', 2.5)
        dispenser_text = joined.split(' | ')[0]
        p.check('loot.insert.dispenser.full_9_slots',
                'Slot:8b' in dispenser_text and 'Slot:9b' not in dispenser_text
                and dispenser_text.count('id:"minecraft:conduit"') == 9
                and dispenser_text.count('count:1') == 9,
                dispenser_text[:500])
        p.expect('loot.insert.place barrel', a, '/setblock 20 100 26 barrel',
                 'Changed the block at 20, 100, 26')
        p.expect('loot.insert.barrel.pumpkin', a,
                 '/loot insert 20 100 26 minecraft:carve/pumpkin',
                 'Inserted 1 item stack(s) (4 item(s)) from loot table minecraft:carve/pumpkin'
                 ' into 20, 100, 26')
        p.expect('loot.insert.barrel.items', a, '/data get block 20 100 26 Items',
                 '[{Slot:0b,id:"minecraft:pumpkin_seeds",count:4}]')
        p.expect('loot.insert.place furnace', a, '/setblock 20 100 27 furnace',
                 'Changed the block at 20, 100, 27')
        p.expect('loot.insert.unsupported_furnace', a,
                 '/loot insert 20 100 27 minecraft:blocks/conduit',
                 'Loot insert is not supported for container minecraft:furnace at 20, 100, 27')
        p.expect('loot.insert.place stone', a, '/setblock 20 100 28 stone',
                 'Changed the block at 20, 100, 28')
        p.expect('loot.insert.not_container', a,
                 '/loot insert 20 100 28 minecraft:blocks/conduit',
                 'Loot insert target at 20, 100, 28 is not a container')
        p.expect('loot.insert.unloaded', a,
                 '/loot insert 1000000 64 1000000 minecraft:blocks/conduit',
                 'That position is not loaded')
        p.expect('loot.insert.unknown_table', a,
                 '/loot insert 20 100 24 minecraft:nope',
                 'Unknown loot table: minecraft:nope')
        p.expect('loot.insert.bad_coords', a,
                 '/loot insert x 0 0 minecraft:blocks/conduit',
                 'Invalid coordinates: expected integer x y z.')
        p.expect('loot.insert.usage', a, '/loot insert 1 2 3', 'Usage: /loot')

        # ================= 6g-6. /data merge|modify|remove block（容器 Items 写回） =================
        p.expect('data.block.write.place chest', a, '/setblock 20 100 30 chest',
                 'Changed the block at 20, 100, 30')
        p.expect('data.block.write.merge', a,
                 '/data merge block 20 100 30 {Items:[{Slot:0b,id:"minecraft:stone",count:5},'
                 '{Slot:2b,id:"minecraft:oak_log",count:3}]}',
                 'Modified block data of 20, 100, 30')
        p.expect('data.block.write.merge_readback', a, '/data get block 20 100 30 Items',
                 '20, 100, 30 has the following block data: '
                 '[{Slot:0b,id:"minecraft:stone",count:5},'
                 '{Slot:2b,id:"minecraft:oak_log",count:3}]')
        p.expect('data.block.write.modify_count', a,
                 '/data modify block 20 100 30 Items[0].count set value 7',
                 'Modified block data of 20, 100, 30')
        p.expect('data.block.write.modify_count_readback', a,
                 '/data get block 20 100 30 Items[0]',
                 '{Slot:0b,id:"minecraft:stone",count:7}')
        p.expect('data.block.write.modify_append', a,
                 '/data modify block 20 100 30 Items append value'
                 ' {Slot:4b,id:"minecraft:bread",count:2}',
                 'Modified block data of 20, 100, 30')
        p.expect('data.block.write.modify_append_readback', a,
                 '/data get block 20 100 30 Items[2]',
                 '{Slot:4b,id:"minecraft:bread",count:2}')
        p.expect('data.block.write.modify_id', a,
                 '/data modify block 20 100 30 Items[0].id set value "minecraft:dirt"',
                 'Modified block data of 20, 100, 30')
        p.expect('data.block.write.modify_id_readback', a,
                 '/data get block 20 100 30 Items[0]',
                 '{Slot:0b,id:"minecraft:dirt",count:7}')
        p.expect('data.block.write.modify_from_block', a,
                 '/data modify block 20 100 30 Items set from block 20 100 24 Items',
                 'Modified block data of 20, 100, 30')
        p.expect('data.block.write.modify_from_block_readback', a,
                 '/data get block 20 100 30 Items',
                 '20, 100, 30 has the following block data: '
                 '[{Slot:0b,id:"minecraft:conduit",count:1},'
                 '{Slot:1b,id:"minecraft:pumpkin_seeds",count:4}]')
        p.expect('data.block.write.remove_index', a,
                 '/data remove block 20 100 30 Items[1]',
                 'Modified block data of 20, 100, 30')
        p.expect('data.block.write.remove_index_readback', a,
                 '/data get block 20 100 30 Items',
                 '20, 100, 30 has the following block data: '
                 '[{Slot:0b,id:"minecraft:conduit",count:1}]')
        p.expect('data.block.write.remove_all', a,
                 '/data remove block 20 100 30 Items',
                 'Modified block data of 20, 100, 30')
        p.expect('data.block.write.remove_all_readback', a,
                 '/data get block 20 100 30',
                 '20, 100, 30 has the following block data: '
                 '{id:"minecraft:chest",x:20,y:100,z:30,Items:[]}')
        p.expect('data.block.write.other_field_rejected', a,
                 '/data merge block 20 100 30 {CustomName:"x"}',
                 'Block-entity NBT writes other than Items are not supported')
        p.expect('data.block.write.coord_field_rejected', a,
                 '/data modify block 20 100 30 x set value 99',
                 "Block-entity NBT writes other than Items are not supported by this runtime"
                 " (cannot change 'x'")
        p.expect('data.block.write.missing_count_rejected', a,
                 '/data merge block 20 100 30 {Items:[{Slot:0b,id:"minecraft:stone"}]}',
                 'Block-entity Items entries must contain exactly Slot, id, and count')
        p.expect('data.block.write.extra_tag_rejected', a,
                 '/data merge block 20 100 30'
                 ' {Items:[{Slot:0b,id:"minecraft:stone",count:1,tag:{}}]}',
                 'Block-entity Items entries must contain exactly Slot, id, and count')
        p.expect('data.block.write.bad_slot_rejected', a,
                 '/data merge block 20 100 30 {Items:[{Slot:99b,id:"minecraft:stone",count:1}]}',
                 'Invalid slot in block Items: 99b')
        p.expect('data.block.write.dup_slot_rejected', a,
                 '/data merge block 20 100 30 {Items:[{Slot:0b,id:"minecraft:stone",count:1},'
                 '{Slot:0b,id:"minecraft:dirt",count:1}]}',
                 'Duplicate slot in block Items: 0')
        p.expect('data.block.write.items_not_list_rejected', a,
                 '/data merge block 20 100 30 {Items:5}',
                 'Block-entity Items must be a list of {Slot,id,count} compounds')
        p.expect('data.block.write.non_be_rejected', a,
                 '/data merge block 20 100 28 {Items:[]}',
                 'The target block is not a block entity')
        p.expect('data.block.write.sign_no_view_rejected', a,
                 '/data merge block 20 100 21 {Items:[]}',
                 'Block entity minecraft:oak_sign at 20, 100, 21 has no NBT view')
        p.expect('data.block.write.furnace_place', a, '/setblock 20 100 31 furnace',
                 'Changed the block at 20, 100, 31')
        p.expect('data.block.write.furnace_merge', a,
                 '/data merge block 20 100 31 {Items:[{Slot:1b,id:"minecraft:coal",count:2}]}',
                 'Modified block data of 20, 100, 31')
        p.expect('data.block.write.furnace_readback', a, '/data get block 20 100 31 Items',
                 '20, 100, 31 has the following block data: '
                 '[{Slot:1b,id:"minecraft:coal",count:2}]')
        p.expect('data.block.write.timer_rejected', a,
                 '/data merge block 20 100 31 {BurnTime:100}',
                 "Block-entity NBT writes other than Items are not supported by this runtime"
                 " (cannot change 'BurnTime'")

        # ================= 6g-7. /execute align + store（round 141） =================
        p.expect('execute.align.setup_x', a, '/setblock 2 -59 3 minecraft:glass',
                 'Changed the block at 2, -59, 3')
        p.expect('execute.align.xyz', a,
                 '/execute positioned 2.7 -58.3 3.9 align xyz run execute if block ~ ~ ~'
                 ' minecraft:glass run say r140-align-xyz',
                 'r140-align-xyz')
        p.expect('execute.align.y', a,
                 '/execute positioned 2 -58.3 3 align y run execute if block ~ ~ ~'
                 ' minecraft:glass run say r140-align-y',
                 'r140-align-y')
        p.expect('execute.align.setup_xz', a, '/setblock 2 -58 3 minecraft:glass',
                 'Changed the block at 2, -58, 3')
        p.expect('execute.align.xz', a,
                 '/execute positioned 2.7 -58 3.9 align xz run execute if block ~ ~ ~'
                 ' minecraft:glass run say r140-align-xz',
                 'r140-align-xz')
        p.expect('execute.align.invalid.duplicate', a, '/execute align xx run say hi',
                 'Invalid axes: xx (expected a non-repeating combination of x, y, z)')
        p.expect('execute.align.invalid.char', a, '/execute align q run say hi',
                 'Invalid axes: q')
        p.expect('execute.align.missing', a, '/execute align',
                 'align requires <axes>')
        p.expect('execute.store.score.setup', a,
                 '/scoreboard objectives add storeres dummy', "Added objective 'storeres'")
        p.expect('execute.store.score.result.cmd', a,
                 '/execute store result score ProbeA storeres run random value 7',
                 'The random value is 7 (range 7..7)')
        p.expect('execute.store.score.result.read', a,
                 '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is 7")
        p.expect('execute.store.score.success.cmd', a,
                 '/execute store success score ProbeB storeres run random value 7',
                 'The random value is 7 (range 7..7)')
        p.expect('execute.store.score.success.read', a,
                 '/scoreboard players get ProbeB storeres',
                 "Score for ProbeB on 'storeres' is 1")
        p.expect('execute.store.score.fail.cmd', a,
                 '/execute store result score ProbeA storeres run setblock 20 100 28'
                 ' minecraft:notablock',
                 "Unknown block type 'minecraft:notablock'")
        p.expect('execute.store.score.fail.read', a,
                 '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is 0")
        p.expect('execute.store.score.nested.success.cmd', a,
                 '/execute store result score ProbeA storeres run execute if block 20 100 24'
                 ' minecraft:chest run random value 9',
                 'The random value is 9 (range 9..9)')
        p.expect('execute.store.score.nested.success.read', a,
                 '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is 9")
        p.expect('execute.store.score.nested.fail.cmd', a,
                 '/execute store success score ProbeB storeres run execute if block 20 100 28'
                 ' minecraft:bedrock run say r140-never',
                 'Condition failed: if block 20 100 28 minecraft:bedrock')
        p.expect('execute.store.score.nested.fail.read', a,
                 '/scoreboard players get ProbeB storeres',
                 "Score for ProbeB on 'storeres' is 0")
        p.expect('execute.store.score.multi.cmd', a,
                 '/execute store result score @a storeres run random value 3',
                 'The random value is 3 (range 3..3)')
        p.expect('execute.store.score.multi.a', a,
                 '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is 3")
        p.expect('execute.store.score.multi.b', a,
                 '/scoreboard players get ProbeB storeres',
                 "Score for ProbeB on 'storeres' is 3")
        p.expect('execute.store.score.fill.cmd', a,
                 '/execute store result score ProbeA storeres run fill 20 100 33 20 100 34'
                 ' minecraft:glass',
                 'Successfully filled 2 block(s)')
        p.expect('execute.store.score.fill.read', a,
                 '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is 2")
        p.expect('execute.store.storage.int.cmd', a,
                 '/execute store result storage r140:store a int 1 run random value 5',
                 'The random value is 5 (range 5..5)')
        p.expect('execute.store.storage.int.read', a,
                 '/data get storage r140:store a',
                 'Storage r140:store has the following contents: 5')
        p.expect('execute.store.storage.int.scale.cmd', a,
                 '/execute store result storage r140:store b int 3 run random value 4',
                 'The random value is 4 (range 4..4)')
        p.expect('execute.store.storage.int.scale.read', a,
                 '/data get storage r140:store b',
                 'Storage r140:store has the following contents: 12')
        p.expect('execute.store.storage.double.cmd', a,
                 '/execute store result storage r140:store c double 0.5 run random value 6',
                 'The random value is 6 (range 6..6)')
        p.expect('execute.store.storage.double.read', a,
                 '/data get storage r140:store c',
                 'Storage r140:store has the following contents: 3.0d')
        p.expect('execute.store.storage.success.cmd', a,
                 '/execute store success storage r140:store ok byte 1 run random value 1',
                 'The random value is 1 (range 1..1)')
        p.expect('execute.store.storage.success.read', a,
                 '/data get storage r140:store ok',
                 'Storage r140:store has the following contents: 1b')
        p.expect('execute.store.storage.nested.cmd', a,
                 '/execute store result storage r140:store nested.x long 2 run random value 3',
                 'The random value is 3 (range 3..3)')
        p.expect('execute.store.storage.nested.read', a,
                 '/data get storage r140:store nested',
                 'Storage r140:store has the following contents: {x:6L}')
        p.expect('execute.store.storage.byte.range', a,
                 '/execute store result storage r140:store bad byte 100 run random value 2',
                 'Scaled value 200.0 is out of range for type byte (-128..127)')
        p.expect('execute.store.bossbar.setup', a,
                 '/bossbar add r140:bar Store Bar', "Created bossbar 'r140:bar'")
        p.expect('execute.store.bossbar.value.cmd', a,
                 '/execute store result bossbar r140:bar value run random value 30',
                 'The random value is 30 (range 30..30)')
        p.expect('execute.store.bossbar.value.read', a, '/bossbar get r140:bar value',
                 "Bossbar 'r140:bar' value = 30")
        p.expect('execute.store.bossbar.max.cmd', a,
                 '/execute store result bossbar r140:bar max run random value 50',
                 'The random value is 50 (range 50..50)')
        p.expect('execute.store.bossbar.max.read', a, '/bossbar get r140:bar max',
                 "Bossbar 'r140:bar' max = 50")
        p.expect('execute.store.bossbar.value_after_max', a, '/bossbar get r140:bar value',
                 "Bossbar 'r140:bar' value = 30")
        p.expect('execute.store.bossbar.success.cmd', a,
                 '/execute store success bossbar r140:bar value run random value 1',
                 'The random value is 1 (range 1..1)')
        p.expect('execute.store.bossbar.success.read', a, '/bossbar get r140:bar value',
                 "Bossbar 'r140:bar' value = 1")
        p.expect('execute.store.bossbar.missing', a,
                 '/execute store result bossbar r140:nope value run random value 1',
                 "No bossbar exists with id 'r140:nope'")
        p.expect('execute.store.score.missing_objective', a,
                 '/execute store result score ProbeA no_such_obj run random value 1',
                 'Unknown scoreboard objective: no_such_obj')
        p.expect('execute.store.without_run', a,
                 '/execute store result score ProbeA storeres',
                 'execute store requires a final run <command> in this runtime')
        p.expect('execute.store.block.unsupported', a,
                 '/execute store result block 20 100 24 Items int 1 run random value 1',
                 'execute store block is not supported by this runtime')
        p.expect('execute.store.entity.unsupported', a,
                 '/execute store result entity ProbeA Pos int 1 run random value 1',
                 'Unable to modify player data')
        p.expect('execute.store.invalid_type', a,
                 '/execute store result storage r140:store x bogus 1 run random value 1',
                 'Invalid store type: bogus')
        p.expect('execute.store.invalid_scale', a,
                 '/execute store result storage r140:store x int abc run random value 1',
                 'Invalid scale: abc')
        p.expect('execute.store.unknown_mode', a,
                 '/execute store bogus score ProbeA storeres run random value 1',
                 'Unknown store mode: bogus')
        p.expect('execute.store.unknown_target', a,
                 '/execute store result bogus x 1 run random value 1',
                 'Unknown store target: bogus')
        p.expect('execute.store.score.cleanup', a,
                 '/scoreboard objectives remove storeres', "Removed objective 'storeres'")
        p.expect('execute.store.bossbar.cleanup', a,
                 '/bossbar remove r140:bar', "Removed bossbar 'r140:bar'")

        # ================= 6g-8. 玩家死亡掉落 + keepInventory（round 142） =================
        p.expect('death.keepinv.query.default', a, '/gamerule keepInventory',
                 'Gamerule keepInventory is currently set to: false')
        p.expect('death.setup.gamemode_a', a, '/gamemode survival', 'Survival')
        p.expect('death.setup.gamemode_b', a, '/gamemode survival ProbeB', 'Survival')
        p.expect('death.off.clear', a, '/clear ProbeA', 'Cleared the inventory of ProbeA')
        p.expect('death.off.effect_set', a, '/effect give ProbeA speed 30 0',
                 'Applied effect speed to ProbeA')
        p.expect('death.off.mainhand_apple', a,
                 '/item replace entity ProbeA mainhand with apple 5',
                 'Replaced mainhand of ProbeA with 5 apple')
        p.expect('death.off.offhand_shield', a,
                 '/item replace entity ProbeA offhand with shield',
                 'Replaced offhand of ProbeA with 1 shield')
        p.expect('death.off.xp_set', a, '/xp set ProbeA 5 levels',
                 'Set 5 experience levels on ProbeA')
        p.expect('death.off.xp_before', a, '/xp query ProbeA levels',
                 'ProbeA has 5 experience levels')
        st_d = len(b.packets)
        st_ka = len(a.packets)
        p.expect('death.off.kill', a, '/kill ProbeA', 'Killed ProbeA')
        time.sleep(1.5)
        dropped = item_spawns_since(b, st_d)
        p.check('death.off.dropped_two_stacks', dropped == 2,
                'item spawns=%d pids=%s' % (dropped, pids_since(b, st_d)[:40]))
        p.check('death.off.death_event', 0x42 in pids_since(a, st_ka),
                'pids=%s' % (pids_since(a, st_ka)[:40],))
        # 死亡状态下（尸体不拾取）：背包确实已清空、物品停在地上。
        p.expect('death.off.inventory_empty_mainhand', a,
                 '/execute unless items entity ProbeA mainhand * run say r142-empty-main',
                 'r142-empty-main')
        p.expect('death.off.inventory_empty_offhand', a,
                 '/execute unless items entity ProbeA offhand * run say r142-empty-off',
                 'r142-empty-off')
        st_r = len(a.packets)
        a.send(0x0B, b'\x00')  # Client Command PERFORM_RESPAWN
        got_respawn = wait_until(lambda: any(pkt[0] == 0x50 for pkt in a.packets[st_r:]), 3.0)
        p.check('death.off.respawn_packet', bool(got_respawn), pids_since(a, st_r)[:30])
        time.sleep(0.9)
        # 掉落物被在场存活玩家 ProbeB 真实拾走（尸体不拾取；改为 ProbeB 主手苹果）。
        p.expect('death.off.picked_by_living_player', a,
                 '/execute if items entity ProbeB mainhand minecraft:apple run say r142-b-picked',
                 'r142-b-picked')
        p.expect('death.off.inventory_empty_after_respawn', a,
                 '/execute unless items entity ProbeA mainhand * run say r142-still-empty',
                 'r142-still-empty')
        p.expect('death.off.xp_zero_after', a, '/xp query ProbeA levels',
                 'ProbeA has 0 experience levels')
        eff = p.state('death.off.effect_after', a, '/cmdstate effect ProbeA speed',
                      'EFFECT ProbeA speed')
        p.check('death.off.effects_cleared', eff.strip() == 'absent', eff)
        # keepInventory=true：背包与 XP 保留，无掉落物
        p.expect('death.keepinv.set_true', a, '/gamerule keepInventory true',
                 'Gamerule keepInventory is now set to: true')
        p.expect('death.keepinv.query_true', a, '/gamerule keepInventory',
                 'Gamerule keepInventory is currently set to: true')
        p.expect('death.on.clear', a, '/clear ProbeA', 'Cleared the inventory of ProbeA')
        p.expect('death.on.effect_set', a, '/effect give ProbeA speed 30 0',
                 'Applied effect speed to ProbeA')
        p.expect('death.on.mainhand_apple', a,
                 '/item replace entity ProbeA mainhand with apple 4',
                 'Replaced mainhand of ProbeA with 4 apple')
        p.expect('death.on.offhand_shield', a,
                 '/item replace entity ProbeA offhand with shield',
                 'Replaced offhand of ProbeA with 1 shield')
        p.expect('death.on.xp_set', a, '/xp set ProbeA 7 levels',
                 'Set 7 experience levels on ProbeA')
        st_d2 = len(b.packets)
        st_ka2 = len(a.packets)
        p.expect('death.on.kill', a, '/kill ProbeA', 'Killed ProbeA')
        time.sleep(1.5)
        dropped2 = item_spawns_since(b, st_d2)
        p.check('death.on.no_block_item_drops', dropped2 == 0,
                'item spawns=%d pids=%s' % (dropped2, pids_since(b, st_d2)[:40]))
        p.check('death.on.death_event', 0x42 in pids_since(a, st_ka2),
                'pids=%s' % (pids_since(a, st_ka2)[:40],))
        st_r2 = len(a.packets)
        a.send(0x0B, b'\x00')
        got_respawn2 = wait_until(lambda: any(pkt[0] == 0x50 for pkt in a.packets[st_r2:]), 3.0)
        p.check('death.on.respawn_packet', bool(got_respawn2), pids_since(a, st_r2)[:30])
        time.sleep(0.9)
        p.expect('death.on.inventory_kept_mainhand', a,
                 '/execute if items entity ProbeA mainhand minecraft:apple run say r142-kept-main',
                 'r142-kept-main')
        p.expect('death.on.inventory_kept_offhand', a,
                 '/execute if items entity ProbeA offhand minecraft:shield run say r142-kept-off',
                 'r142-kept-off')
        p.expect('death.on.xp_kept', a, '/xp query ProbeA levels',
                 'ProbeA has 7 experience levels')
        eff = p.state('death.on.effect_after', a, '/cmdstate effect ProbeA speed',
                      'EFFECT ProbeA speed')
        p.check('death.on.effects_cleared', eff.strip() == 'absent', eff)
        p.expect('death.cleanup.gamerule_false', a, '/gamerule keepInventory false',
                 'Gamerule keepInventory is now set to: false')
        p.expect('death.cleanup.clear', a, '/clear ProbeA', 'Cleared the inventory of ProbeA')
        p.expect('death.cleanup.clear_b', a, '/clear ProbeB', 'Cleared the inventory of ProbeB')

        # ================= 6g-9. doImmediateRespawn（round 144：死亡后自动重生） =================
        p.expect('imm.default.query', a, '/gamerule doImmediateRespawn',
                 'Gamerule doImmediateRespawn is currently set to: false')
        p.expect('imm.alias.query', a, '/gamerule immediate_respawn',
                 'Gamerule immediate_respawn is currently set to: false')
        p.expect('imm.bad_value', a, '/gamerule doImmediateRespawn maybe',
                 'Expected true or false')
        p.expect('imm.set_true', a, '/gamerule immediate_respawn true',
                 'Gamerule immediate_respawn is now set to: true')
        p.expect('imm.query_true', a, '/gamerule doImmediateRespawn',
                 'Gamerule doImmediateRespawn is currently set to: true')
        # keepInventory=false + doImmediateRespawn=true：6,-59,6 死亡（掉落留原地），
        # 无需客户端 0x0B 自动重生回出生点；掉落/清背包/清 XP/清效果照常。
        p.expect('imm.off.tp_away', a, '/tp ProbeA 6 -59 6',
                 'Teleported ProbeA to 6, -59, 6')
        time.sleep(0.6)
        p.expect('imm.off.spawn_glass', a, '/setblock 0 -58 0 minecraft:glass',
                 'Changed the block at 0, -58, 0')
        p.expect('imm.off.clear', a, '/clear ProbeA', 'Cleared the inventory of ProbeA')
        p.expect('imm.off.effect_set', a, '/effect give ProbeA speed 30 0',
                 'Applied effect speed to ProbeA')
        p.expect('imm.off.mainhand_apple', a,
                 '/item replace entity ProbeA mainhand with apple 5',
                 'Replaced mainhand of ProbeA with 5 apple')
        p.expect('imm.off.offhand_shield', a,
                 '/item replace entity ProbeA offhand with shield',
                 'Replaced offhand of ProbeA with 1 shield')
        p.expect('imm.off.xp_set', a, '/xp set ProbeA 5 levels',
                 'Set 5 experience levels on ProbeA')
        st_b = len(b.packets)
        st_a = len(a.packets)
        p.expect('imm.off.kill', a, '/kill ProbeA', 'Killed ProbeA')
        time.sleep(1.6)
        pids = pids_since(a, st_a)
        p.check('imm.off.death_event', 0x42 in pids, 'pids=%s' % (pids[:40],))
        p.check('imm.off.auto_respawn_no_client_0x0b', 0x50 in pids, 'pids=%s' % (pids[:40],))
        p.check('imm.off.death_then_respawn_order',
                0x42 in pids and 0x50 in pids and pids.index(0x42) < pids.index(0x50),
                'pids=%s' % (pids[:40],))
        p.check('imm.off.dropped_two_stacks', item_spawns_since(b, st_b) == 2,
                'item spawns=%d pids=%s' % (item_spawns_since(b, st_b),
                                           pids_since(b, st_b)[:40]))
        p.check('imm.off.health_restored_20',
                any(abs(h - 20.0) < 1e-6 for h in decode_set_health(a.packets, st_a)),
                'set_health=%s' % (decode_set_health(a.packets, st_a)[:8],))
        p.expect('imm.off.respawned_at_spawn', a,
                 '/execute as ProbeA at @s if block ~ ~1 ~ minecraft:glass run say r144-at-spawn',
                 'r144-at-spawn')
        p.expect('imm.off.inventory_empty_mainhand', a,
                 '/execute unless items entity ProbeA mainhand * run say r144-empty-main',
                 'r144-empty-main')
        p.expect('imm.off.inventory_empty_offhand', a,
                 '/execute unless items entity ProbeA offhand * run say r144-empty-off',
                 'r144-empty-off')
        p.expect('imm.off.xp_zero', a, '/xp query ProbeA levels',
                 'ProbeA has 0 experience levels')
        eff = p.state('imm.off.effect_after', a, '/cmdstate effect ProbeA speed',
                      'EFFECT ProbeA speed')
        p.check('imm.off.effects_cleared', eff.strip() == 'absent', eff)
        p.expect('imm.off.drops_not_picked_by_b', a,
                 '/execute unless items entity ProbeB mainhand * run say r144-b-empty',
                 'r144-b-empty')
        # 第二次死亡同样自动重生（重生标记已清除、可重复）。
        p.expect('imm.repeat.tp_away', a, '/tp ProbeA 6 -59 6',
                 'Teleported ProbeA to 6, -59, 6')
        time.sleep(0.6)
        p.expect('imm.repeat.xp_set', a, '/xp set ProbeA 3 levels',
                 'Set 3 experience levels on ProbeA')
        st_a2 = len(a.packets)
        p.expect('imm.repeat.kill', a, '/kill ProbeA', 'Killed ProbeA')
        time.sleep(1.5)
        pids2 = pids_since(a, st_a2)
        p.check('imm.repeat.death_event', 0x42 in pids2, 'pids=%s' % (pids2[:40],))
        p.check('imm.repeat.auto_respawn_again', 0x50 in pids2, 'pids=%s' % (pids2[:40],))
        p.expect('imm.repeat.xp_zero', a, '/xp query ProbeA levels',
                 'ProbeA has 0 experience levels')
        # keepInventory=true + doImmediateRespawn=true：自动重生且背包/XP 保留、无掉落。
        p.expect('imm.on.keepinv_true', a, '/gamerule keepInventory true',
                 'Gamerule keepInventory is now set to: true')
        p.expect('imm.on.clear', a, '/clear ProbeA', 'Cleared the inventory of ProbeA')
        p.expect('imm.on.effect_set', a, '/effect give ProbeA speed 30 0',
                 'Applied effect speed to ProbeA')
        p.expect('imm.on.mainhand_apple', a,
                 '/item replace entity ProbeA mainhand with apple 4',
                 'Replaced mainhand of ProbeA with 4 apple')
        p.expect('imm.on.offhand_shield', a,
                 '/item replace entity ProbeA offhand with shield',
                 'Replaced offhand of ProbeA with 1 shield')
        p.expect('imm.on.xp_set', a, '/xp set ProbeA 7 levels',
                 'Set 7 experience levels on ProbeA')
        st_b3 = len(b.packets)
        st_a3 = len(a.packets)
        p.expect('imm.on.kill', a, '/kill ProbeA', 'Killed ProbeA')
        time.sleep(1.5)
        pids3 = pids_since(a, st_a3)
        p.check('imm.on.death_event', 0x42 in pids3, 'pids=%s' % (pids3[:40],))
        p.check('imm.on.auto_respawn', 0x50 in pids3, 'pids=%s' % (pids3[:40],))
        p.check('imm.on.no_drops', item_spawns_since(b, st_b3) == 0,
                'item spawns=%d pids=%s' % (item_spawns_since(b, st_b3),
                                           pids_since(b, st_b3)[:40]))
        p.expect('imm.on.inventory_kept_mainhand', a,
                 '/execute if items entity ProbeA mainhand minecraft:apple run say r144-kept-main',
                 'r144-kept-main')
        p.expect('imm.on.inventory_kept_offhand', a,
                 '/execute if items entity ProbeA offhand minecraft:shield run say r144-kept-off',
                 'r144-kept-off')
        p.expect('imm.on.xp_kept', a, '/xp query ProbeA levels',
                 'ProbeA has 7 experience levels')
        eff = p.state('imm.on.effect_after', a, '/cmdstate effect ProbeA speed',
                      'EFFECT ProbeA speed')
        p.check('imm.on.effects_cleared', eff.strip() == 'absent', eff)
        p.expect('imm.on.keepinv_false', a, '/gamerule keepInventory false',
                 'Gamerule keepInventory is now set to: false')
        # 关闭 doImmediateRespawn：不再自动 0x50；客户端显式 0x0B 仍可手动重生。
        p.expect('imm.off_flag.set_false', a, '/gamerule doImmediateRespawn false',
                 'Gamerule doImmediateRespawn is now set to: false')
        p.expect('imm.off_flag.query_false', a, '/gamerule doImmediateRespawn',
                 'Gamerule doImmediateRespawn is currently set to: false')
        p.expect('imm.off_flag.clear', a, '/clear ProbeA', 'Cleared the inventory of ProbeA')
        st_a4 = len(a.packets)
        p.expect('imm.off_flag.kill', a, '/kill ProbeA', 'Killed ProbeA')
        time.sleep(1.3)
        pids4 = pids_since(a, st_a4)
        p.check('imm.off_flag.death_event', 0x42 in pids4, 'pids=%s' % (pids4[:40],))
        p.check('imm.off_flag.no_auto_respawn', 0x50 not in pids4, 'pids=%s' % (pids4[:40],))
        a.send(0x0B, b'\x00')  # 客户端手动点重生（正常路径仍生效）
        got_manual = wait_until(lambda: any(pkt[0] == 0x50 for pkt in a.packets[st_a4:]), 3.0)
        p.check('imm.off_flag.manual_respawn_works', bool(got_manual),
                pids_since(a, st_a4)[:40])
        time.sleep(0.8)
        p.expect('imm.cleanup.spawn_glass_air', a, '/setblock 0 -58 0 minecraft:air',
                 'Changed the block at 0, -58, 0')
        p.expect('imm.cleanup.clear', a, '/clear ProbeA', 'Cleared the inventory of ProbeA')

        # ================= 6h. /random（真实 ThreadLocalRandom） =================
        joined, _ = p.run(a, '/random roll 1..6', 'Random value is', 2.0)
        m = re.search(r'Random value is (-?\d+) \(range 1\.\.6\)', joined)
        p.check('random.roll 1..6 within range',
                m is not None and 1 <= int(m.group(1)) <= 6, joined[:200])
        p.expect('random.value 42 exact', a, '/random value 42',
                 'The random value is 42 (range 42..42)')
        p.expect('random.roll single value 5', a, '/random roll 5',
                 'Random value is 5 (range 5..5)')
        p.expect('random.invalid range', a, '/random roll 9..2',
                 'Invalid range: minimum (9) is greater than maximum (2)')
        p.expect('random.invalid range token', a, '/random roll abc', 'Invalid range: abc')
        p.expect('random.unknown action', a, '/random bogus 1..2', 'Unknown random action: bogus')
        p.expect('nonop.random', b, '/random value 1', 'do not have permission')

        # ================= 6i. /locate biome（真实存档群系扫描） =================
        origin_x = int(math.floor(a.pos[0])) if a.pos else 0
        origin_y = int(math.floor(a.pos[1])) if a.pos else -59
        origin_z = int(math.floor(a.pos[2])) if a.pos else 0
        origin_biome_key = 'minecraft:plains'
        found_biome = None
        found_text = ''
        # 先试 vanila 常见的 plains；未命中时从错误回执里读出发送者所在群系 key 再精确查找。
        joined, _ = p.run(a, '/locate biome plains', 'The nearest', 1.2)
        found_text = joined
        if 'The nearest' in joined:
            found_biome = 'plains'
            origin_biome_key = 'minecraft:plains'
        else:
            mo = re.search(r'biome at origin is (minecraft:[a-z0-9_]+)', joined)
            if mo is not None:
                origin_biome_key = mo.group(1)
                found_biome = mo.group(1).split(':', 1)[1]
                joined2, _ = p.run(a, '/locate biome ' + found_biome, 'The nearest', 1.5)
                found_text = joined2
                if 'The nearest' not in joined2:
                    found_biome = None
        lm = re.search(r'The nearest (minecraft:[a-z0-9_]+) is at \[(-?\d+), (-?\d+), (-?\d+)\] '
                       r'\((\d+) blocks? away', found_text)
        p.check('locate.biome found in loaded save with real coords',
                found_biome is not None and lm is not None
                and lm.group(1) == 'minecraft:' + str(found_biome),
                'found=' + str(found_biome) + ' text=' + repr(found_text[:300]))
        if lm is not None:
            lx, ly, lz, ldist = int(lm.group(2)), int(lm.group(3)), int(lm.group(4)), int(lm.group(5))
            p.check('locate.biome coords within +/-64 of origin',
                    abs(lx - origin_x) <= 64 and abs(lz - origin_z) <= 64,
                    f'origin=({origin_x},{origin_z}) got=({lx},{lz})')
            exp = int(round(math.hypot(lx - origin_x, lz - origin_z)))
            p.check('locate.biome distance matches reported coords', abs(ldist - exp) <= 1,
                    f'reported={ldist} expected={exp}')
            joined2, _ = p.run(a, '/locate biome ' + str(found_biome), 'The nearest', 2.0)
            p.check('locate.biome deterministic repeat same coords',
                    ('[%d, %d, %d]' % (lx, ly, lz)) in joined2, joined2[:200])
        p.expect('locate.unknown biome', a, '/locate biome notabiome', 'Unknown biome: notabiome')
        # round 147: /locate structure（本 host 世界无 worldgen 结构 -> 如实报 flat/未找到）
        flat_struct, _ = p.run(a, '/locate structure minecraft:village_plains',
                               'Could not find structure', 3.0)
        p.check('locate.structure flat worldgen disabled honest',
                'Could not find structure minecraft:village_plains within 1024 blocks' in flat_struct
                and 'worldgen disabled for flat world' in flat_struct,
                flat_struct[:260])
        p.expect('locate.structure unknown id', a, '/locate structure notastructure',
                 'Unknown structure: notastructure')
        p.expect('locate.structure known unindexed', a, '/locate structure minecraft:stronghold',
                 'Structure minecraft:stronghold is known but not indexed')
        p.expect('locate.structure tag unsupported', a, '/locate structure #mineshaft',
                 'Structure tags are not supported')
        p.expect('locate.structure village tag alias flat', a, '/locate structure #village',
                 'Could not find structure minecraft:village_plains within 1024 blocks')
        p.expect('locate.structure missing arg usage', a, '/locate structure',
                 'Usage: /locate')
        # round 128: flat fixture (worldgen disabled) -> loaded-save search within 1024; no
        # fabricated worldgen hit; absent biome reported honestly.
        joined, _ = p.run(a, '/locate biome plains', 'The nearest', 4.0)
        p.check('locate.biome flat loaded-save reply notes worldgen disabled',
                'The nearest minecraft:plains is at [' in joined
                and 'worldgen disabled for flat world' in joined
                and 'searched loaded save chunks within 1024 blocks' in joined, joined[:300])
        joined, _ = p.run(a, '/locate biome mushroom_fields', 'Could not find biome', 6.0)
        p.check('locate.biome flat absent biome not found within 1024 (no fabrication)',
                'Could not find biome minecraft:mushroom_fields within 1024 blocks' in joined
                and 'worldgen disabled for flat world' in joined
                and 'loaded save chunks within 1024 blocks' in joined, joined[:320])
        p.expect('nonop.locate', b, '/locate biome plains', 'do not have permission')
        p.expect('nonop.locate.structure', b, '/locate structure minecraft:village_plains',
                 'do not have permission')

        # ================= 6i-2. /execute 扩展（if/unless + rotated/facing/anchored/positioned as） =================
        p.expect('execute.if block true', a, '/execute if block 10 100 10 stone run tps', 'TPS')
        p.expect('execute.if block false -> condition failed', a,
                 '/execute if block 10 100 10 glass run tps',
                 'Condition failed: if block 10 100 10 glass')
        p.expect('execute.unless block false -> runs', a,
                 '/execute unless block 10 100 10 glass run tps', 'TPS')
        p.expect('execute.if blocks matching columns', a,
                 '/execute if blocks 10 100 10 10 100 10 15 100 15 run tps', 'TPS')
        p.expect('execute.if blocks mismatch', a,
                 '/execute if blocks 10 100 10 10 100 10 12 100 10 run tps',
                 'Condition failed: if blocks')
        p.expect('execute.if entity true', a, '/execute if entity ProbeA run tps', 'TPS')
        p.expect('execute.if entity false', a, '/execute if entity Nobody run tps',
                 'Condition failed: if entity Nobody')
        p.expect('execute.if dimension overworld', a,
                 '/execute if dimension minecraft:overworld run tps', 'TPS')
        p.expect('execute.if dimension nether false', a,
                 '/execute if dimension minecraft:the_nether run tps',
                 'Condition failed: if dimension minecraft:the_nether')
        p.expect('execute.if biome at origin true', a,
                 '/execute if biome %d %d %d %s run tps'
                 % (origin_x, origin_y, origin_z, origin_biome_key), 'TPS')
        other_biome = ('minecraft:desert' if origin_biome_key != 'minecraft:desert'
                       else 'minecraft:plains')
        p.expect('execute.if biome other false', a,
                 '/execute if biome %d %d %d %s run tps'
                 % (origin_x, origin_y, origin_z, other_biome),
                 'Condition failed: if biome')
        p.expect('execute.if score objective setup', a,
                 '/scoreboard objectives add exscores dummy', "Added objective 'exscores'")
        p.expect('execute.if score set ProbeA 7', a,
                 '/scoreboard players set ProbeA exscores 7',
                 "Set ProbeA's score on 'exscores' to 7")
        p.expect('execute.if score matches 5..9 true', a,
                 '/execute if score ProbeA exscores matches 5..9 run tps', 'TPS')
        p.expect('execute.if score >= 8 false', a,
                 '/execute if score ProbeA exscores >= 8 run tps',
                 'Condition failed: if score ProbeA exscores >= 8')
        p.expect('execute.unless score < 5 true', a,
                 '/execute unless score ProbeA exscores < 5 run tps', 'TPS')
        p.expect('execute.if score = 7 true', a,
                 '/execute if score ProbeA exscores = 7 run tps', 'TPS')
        p.expect('execute.if score objective cleanup', a,
                 '/scoreboard objectives remove exscores', "Removed objective 'exscores'")
        p.expect('execute rotated 0 + local ^ ^ ^2', a,
                 '/execute positioned 30 100 30 rotated 0 0 positioned ^ ^ ^2 run spawnpoint',
                 'Set spawn point for ProbeA to 30, 100, 32')
        p.expect('execute rotated 90 + local ^ ^ ^2', a,
                 '/execute positioned 30 100 30 rotated 90 0 positioned ^ ^ ^2 run spawnpoint',
                 'Set spawn point for ProbeA to 28, 100, 30')
        p.expect('execute anchored eyes + local ^ ^ ^2', a,
                 '/execute positioned 30 100 30 rotated 0 0 anchored eyes positioned ^ ^ ^2'
                 ' run spawnpoint',
                 'Set spawn point for ProbeA to 30, 101, 32')
        p.expect('execute facing pos then local ^ ^ ^2', a,
                 '/execute positioned 30 100 30 facing 30 100 34 positioned ^ ^ ^2 run spawnpoint',
                 'Set spawn point for ProbeA to 30, 100, 32')
        pbx = int(math.floor(b.pos[0])) if b.pos else 0
        pby = int(math.floor(b.pos[1])) if b.pos else 0
        pbz = int(math.floor(b.pos[2])) if b.pos else 0
        p.expect('execute positioned as ProbeB', a,
                 '/execute positioned as ProbeB run spawnpoint',
                 'Set spawn point for ProbeA to %d, %d, %d' % (pbx, pby, pbz))
        joined, _ = p.run(a,
                          '/execute positioned 30 100 30 facing entity ProbeB feet positioned ^ ^ ^2'
                          ' run spawnpoint', 'Set spawn point for ProbeA', 2.0)
        p.check('execute facing entity + local coords moved toward ProbeB',
                'Set spawn point for ProbeA to' in joined
                and 'Set spawn point for ProbeA to 30, 100, 30' not in joined, joined[:240])
        p.expect('execute.if blocks air-vs-stone mismatch', a,
                 '/execute if blocks 12 100 10 12 100 10 15 100 15 all run tps',
                 'Condition failed: if blocks')
        p.expect('execute.if unknown condition', a, '/execute if bogus run tps',
                 'Unsupported execute condition: bogus')

        # ================= 6i-3. /playsound（真实 0x73 Sound Effect 包） =================
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('playsound block.chest.open @a at 10 100 10 0.8 1.2', a,
                 '/playsound block.chest.open block @a 10 100 10 0.8 1.2',
                 "Played sound 'block.chest.open' (id=329, source=block) for 2 player(s)")
        sa = wait_until(lambda: [s for s in decode_sound_events(a.packets, st_a)
                                 if s[0] == 330 and s[1] == 4], 2.0)
        sb = wait_until(lambda: [s for s in decode_sound_events(b.packets, st_b)
                                 if s[0] == 330 and s[1] == 4], 2.0)
        p.check('playsound 0x73 to ProbeA: holder=330(329+1) source=4 BLOCK pos=(80,800,80) vol=.8 pitch=1.2',
                bool(sa) and (sa[0][2], sa[0][3], sa[0][4]) == (80, 800, 80)
                and abs(sa[0][5] - 0.8) < 0.01 and abs(sa[0][6] - 1.2) < 0.01,
                sa[:2])
        p.check('playsound 0x73 to ProbeB: same holder/source/pos/vol/pitch',
                bool(sb) and (sb[0][2], sb[0][3], sb[0][4]) == (80, 800, 80)
                and abs(sb[0][5] - 0.8) < 0.01 and abs(sb[0][6] - 1.2) < 0.01,
                sb[:2])
        st_b = len(b.packets)
        p.expect('playsound block.chest.close ProbeB at target position', a,
                 '/playsound block.chest.close block ProbeB',
                 "Played sound 'block.chest.close' (id=327, source=block) for 1 player(s)")
        sb = wait_until(lambda: [s for s in decode_sound_events(b.packets, st_b)
                                 if s[0] == 328 and s[1] == 4], 2.0)
        if sb and b.pos:
            near = (abs(sb[0][2] - b.pos[0] * 8.0) <= 8 and
                    abs(sb[0][3] - b.pos[1] * 8.0) <= 8 and
                    abs(sb[0][4] - b.pos[2] * 8.0) <= 8)
        else:
            near = False
        p.check('playsound 0x73 no-pos uses target position (fixed-point x8)', near,
                (sb[:1], b.pos))
        p.expect('playsound.unknown sound', a, '/playsound not_a_sound block ProbeA',
                 'Unknown sound: not_a_sound')
        p.expect('playsound.unknown source', a, '/playsound block.chest.open bogus ProbeA',
                 'Unknown sound source: bogus')
        p.expect('nonop.playsound', b, '/playsound block.chest.open block ProbeA',
                 'do not have permission')

        # ================= 6i-3b. /stopsound（真实 0x75 Stop Sound 包） =================
        # 真源：ids_result.txt:120 `0x75 clientbound/minecraft:stop_sound`；
        # payload：u8 flags(1=source,2=sound) + 可选 VarInt(SoundSource) + 可选 Identifier(VarInt len+UTF8)
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('stopsound @a (all sounds)', a, '/stopsound @a',
                 'Stopped all sounds for 2 player(s)')
        sa = wait_until(lambda: [x for x in decode_stop_sounds(a.packets, st_a)
                                 if x == (0, None, None)], 2.0)
        sb = wait_until(lambda: [x for x in decode_stop_sounds(b.packets, st_b)
                                 if x == (0, None, None)], 2.0)
        p.check('stopsound 0x75 to ProbeA: flags=0 (payload exactly one 0x00 byte)',
                bool(sa), decode_stop_sounds(a.packets, st_a)[:3])
        p.check('stopsound 0x75 to ProbeB: flags=0', bool(sb),
                decode_stop_sounds(b.packets, st_b)[:3])
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('stopsound ProbeB block (source only)', a, '/stopsound ProbeB block',
                 "Stopped all 'block' sounds for 1 player(s)")
        sb = wait_until(lambda: [x for x in decode_stop_sounds(b.packets, st_b)
                                 if x == (1, 4, None)], 2.0)
        time.sleep(0.2)
        p.check('stopsound 0x75 source-only: ProbeB flags=1 source=4 (BLOCK), no sound', bool(sb),
                decode_stop_sounds(b.packets, st_b)[:3])
        p.check('stopsound 0x75 source-only targets ProbeB only (ProbeA gets none)',
                not decode_stop_sounds(a.packets, st_a),
                decode_stop_sounds(a.packets, st_a)[:3])
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('stopsound ProbeB * block.chest.open (sourceless sound)', a,
                 '/stopsound ProbeB * block.chest.open',
                 "Stopped sound 'minecraft:block.chest.open' for 1 player(s)")
        sb = wait_until(lambda: [x for x in decode_stop_sounds(b.packets, st_b)
                                 if x == (2, None, 'minecraft:block.chest.open')], 2.0)
        time.sleep(0.2)
        p.check('stopsound 0x75 * + sound: ProbeB flags=2 identifier=minecraft:block.chest.open',
                bool(sb), decode_stop_sounds(b.packets, st_b)[:3])
        p.check('stopsound 0x75 * + sound targets ProbeB only (ProbeA gets none)',
                not decode_stop_sounds(a.packets, st_a),
                decode_stop_sounds(a.packets, st_a)[:3])
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('stopsound @a block entity.player.hurt (source+sound)', a,
                 '/stopsound @a block entity.player.hurt',
                 "Stopped sound 'minecraft:entity.player.hurt' on source 'block' for 2 player(s)")
        sa = wait_until(lambda: [x for x in decode_stop_sounds(a.packets, st_a)
                                 if x == (3, 4, 'minecraft:entity.player.hurt')], 2.0)
        sb = wait_until(lambda: [x for x in decode_stop_sounds(b.packets, st_b)
                                 if x == (3, 4, 'minecraft:entity.player.hurt')], 2.0)
        p.check('stopsound 0x75 source+sound to ProbeA: flags=3 source=4 sound=minecraft:entity.player.hurt',
                bool(sa), decode_stop_sounds(a.packets, st_a)[:3])
        p.check('stopsound 0x75 source+sound to ProbeB: same payload', bool(sb),
                decode_stop_sounds(b.packets, st_b)[:3])
        st_b = len(b.packets)
        p.expect('stopsound ProbeB * minecraft:block.chest.close (explicit namespace)', a,
                 '/stopsound ProbeB * minecraft:block.chest.close',
                 "Stopped sound 'minecraft:block.chest.close' for 1 player(s)")
        sb = wait_until(lambda: [x for x in decode_stop_sounds(b.packets, st_b)
                                 if x == (2, None, 'minecraft:block.chest.close')], 2.0)
        p.check('stopsound 0x75 explicit namespace kept verbatim in identifier', bool(sb),
                decode_stop_sounds(b.packets, st_b)[:3])
        p.expect('stopsound.unknown source', a, '/stopsound ProbeB bogus',
                 'Unknown sound source: bogus')
        p.expect('stopsound.invalid identifier (uppercase)', a, '/stopsound ProbeB * BadSound',
                 'Invalid sound identifier: BadSound')
        p.expect('stopsound.* without sound', a, '/stopsound ProbeB *',
                 "Missing sound after '*'")
        p.expect('stopsound.missing player', a, '/stopsound Nobody', 'Player not found: Nobody')
        p.expect('nonop.stopsound', b, '/stopsound ProbeA', 'do not have permission')
        cands = suggest(a, '/stopsound ProbeB b')
        p.check('tab.stopsound source b -> block', cands == ['block'], cands)
        cands = suggest(a, '/stopsound ProbeB block block.chest')
        p.check('tab.stopsound sound block.chest -> close/locked/open',
                cands is not None
                and {'block.chest.close', 'block.chest.locked', 'block.chest.open'} <= set(cands),
                cands)

        # ================= 6i-3c. /particle（真实 0x2E Level Particles 包） =================
        # 真源：ids_result.txt:49 `0x2E clientbound/minecraft:level_particles`；
        # payload：bool overrideLimiter + bool alwaysShow + f64 x,y,z + f32 delta(3)
        # + f32 speed + i32 count + VarInt(particle registry id)（SimpleParticleType 无 options）
        # registry: build/tmp/particle_dump/particle_ids.tsv（flame=32, smoke=60, end_rod=20,
        # happy_villager=43）
        def _particles(bot, st, ptype):
            return [x for x in decode_level_particles(bot.packets, st) if x[10] == ptype]

        def _pt_close(rec, override, always, pos, delta, speed, count, ptype, tol=1e-6):
            return (rec is not None and rec[0] == override and rec[1] == always
                    and all(abs(rec[2 + i] - pos[i]) < tol for i in range(3))
                    and all(abs(rec[5 + i] - delta[i]) < tol for i in range(3))
                    and abs(rec[8] - speed) < 1e-5 and rec[9] == count and rec[10] == ptype)

        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('particle flame 10 100 10 0 0 0 0 1', a,
                 '/particle flame 10 100 10 0 0 0 0 1',
                 'Displaying particle minecraft:flame for 2 player(s)')
        sa = wait_until(lambda: _particles(a, st_a, 32), 2.0)
        sb = wait_until(lambda: _particles(b, st_b, 32), 2.0)
        p.check('particle 0x2E to ProbeA: flame id=32 force=0 always=0 pos=(10,100,10) delta=0 speed=0 count=1',
                bool(sa) and _pt_close(sa[0], 0, 0, (10.0, 100.0, 10.0), (0.0, 0.0, 0.0),
                                       0.0, 1, 32), sa[:1])
        p.check('particle 0x2E to ProbeB: same payload (default viewers=all online)',
                bool(sb) and bool(sa) and sb[0] == sa[0], (sa[:1], sb[:1]))
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('particle smoke ... force ProbeB', a,
                 '/particle smoke 10 100 10 0.5 0.25 0.5 0.1 20 force ProbeB',
                 'Displaying particle minecraft:smoke for 1 player(s)')
        sb = wait_until(lambda: _particles(b, st_b, 60), 2.0)
        time.sleep(0.2)
        p.check('particle 0x2E force=1 always=0 smoke id=60 delta=(0.5,0.25,0.5) speed~0.1 count=20 to ProbeB',
                bool(sb) and _pt_close(sb[0], 1, 0, (10.0, 100.0, 10.0),
                                       (0.5, 0.25, 0.5), 0.1, 20, 60), sb[:1])
        p.check('particle 0x2E force ProbeB only (ProbeA gets none)',
                not _particles(a, st_a, 60), decode_level_particles(a.packets, st_a)[:3])
        pos_a = a.pos
        st_a = len(a.packets)
        p.expect('particle end_rod ~ ~1 ~ 0 0 0 0 3 (player-relative position)', a,
                 '/particle end_rod ~ ~1 ~ 0 0 0 0 3',
                 'Displaying particle minecraft:end_rod for 2 player(s)')
        sa = wait_until(lambda: _particles(a, st_a, 20), 2.0)
        p.check('particle 0x2E ~ ~1 ~ resolves from sender ProbeA position',
                bool(sa) and pos_a is not None
                and _pt_close(sa[0], 0, 0, (pos_a[0], pos_a[1] + 1.0, pos_a[2]),
                              (0.0, 0.0, 0.0), 0.0, 3, 20, tol=0.05), (sa[:1], pos_a))
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('particle happy_villager ... normal ProbeB', a,
                 '/particle happy_villager 0 100 0 0 0 0 0 1 normal ProbeB',
                 'Displaying particle minecraft:happy_villager for 1 player(s)')
        sb = wait_until(lambda: _particles(b, st_b, 43), 2.0)
        time.sleep(0.2)
        p.check('particle 0x2E normal force=0 happy_villager id=43 to ProbeB only',
                bool(sb) and _pt_close(sb[0], 0, 0, (0.0, 100.0, 0.0), (0.0, 0.0, 0.0),
                                       0.0, 1, 43) and not _particles(a, st_a, 43), sb[:1])
        pos_a = a.pos
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('particle flame (short form: sender pos, delta 0, count 0)', a,
                 '/particle flame', 'Displaying particle minecraft:flame for 2 player(s)')
        sa = wait_until(lambda: _particles(a, st_a, 32), 2.0)
        sb = wait_until(lambda: _particles(b, st_b, 32), 2.0)
        p.check('particle 0x2E short form uses ProbeA position, delta=0, speed=0, count=0, force=0',
                bool(sa) and pos_a is not None
                and _pt_close(sa[0], 0, 0, (pos_a[0], pos_a[1], pos_a[2]),
                              (0.0, 0.0, 0.0), 0.0, 0, 32, tol=0.05), (sa[:1], pos_a))
        p.check('particle 0x2E short form broadcast to both bots', bool(sb), sb[:1])
        p.expect('particle.unknown name', a, '/particle not_a_particle',
                 'Unknown particle: not_a_particle')
        p.expect('particle.complex type rejected', a, '/particle dust 0 100 0 0 0 0 0 1',
                 "Particle 'dust' requires options; complex particle option encoding is not implemented")
        p.expect('particle.local coords rejected', a, '/particle flame ^ ^ ^',
                 'Local coordinates (^) are not supported by /particle')
        p.expect('particle.invalid speed', a, '/particle flame 0 100 0 0 0 0 -1 1',
                 'Invalid speed: -1')
        p.expect('particle.invalid count', a, '/particle flame 0 100 0 0 0 0 0 -1',
                 'Invalid count: -1')
        p.expect('particle.invalid mode', a, '/particle flame 0 100 0 0 0 0 0 1 maybe',
                 'Invalid particle mode: maybe')
        p.expect('particle.missing viewer', a, '/particle flame 0 100 0 0 0 0 0 1 normal Nobody',
                 'Player not found: Nobody')
        p.expect('nonop.particle', b, '/particle flame', 'do not have permission')
        cands = suggest(a, '/particle fla')
        p.check('tab.particle fla -> flame', cands == ['flame'], cands)
        cands = suggest(a, '/particle flame 0 100 0 0 0 0 0 1 f')
        p.check('tab.particle mode f -> force', cands == ['force'], cands)

        # ================= 6i-4. /ride（真实乘客侧车 + 0x69 Set Passengers） =================
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('ride ProbeA mount ProbeB', a, '/ride ProbeA mount ProbeB',
                 'Mounted ProbeA on ProbeB')
        pax = wait_until(lambda: [x for x in decode_passengers(b.packets, st_b)
                                  if x == (b.entity_id, [a.entity_id])], 2.0)
        p.check('ride 0x69 Set Passengers vehicle=ProbeB passengers=[ProbeA] delivered',
                bool(pax), decode_passengers(b.packets, st_b)[:3])
        st_a = len(a.packets)
        p.expect('ride ProbeA dismount', a, '/ride ProbeA dismount', 'Dismounted ProbeA')
        pax = wait_until(lambda: [x for x in decode_passengers(a.packets, st_a)
                                  if x[0] == b.entity_id and x[1] == []], 2.0)
        p.check('ride dismount 0x69 Set Passengers vehicle=ProbeB passengers=[] delivered',
                bool(pax), decode_passengers(a.packets, st_a)[:3])
        p.expect('ride dismount when not riding', a, '/ride ProbeA dismount',
                 'ProbeA is not riding anything')
        p.expect('ride mount self rejected', a, '/ride ProbeA mount ProbeA',
                 'A player cannot ride themselves')
        p.expect('ride mount missing vehicle', a, '/ride ProbeA mount Nobody',
                 'Player not found: Nobody')
        p.expect('nonop.ride', b, '/ride ProbeA mount ProbeB', 'do not have permission')

        # ================= 6j. /spreadplayers（真实 teleport + 0x46 同步，同队同点） =================
        old_a = a.pos
        old_b = b.pos
        st_a = len(a.packets)
        st_b = len(b.packets)
        joined, _ = p.run(a, '/spreadplayers 20 20 3 8 true @a', 'Spread 2 player(s)', 3.0)
        p.check('spreadplayers respects teams reply',
                'Spread 2 player(s) around 20, 20 (respecting teams)' in joined, joined[:240])
        def _moved(bot, old, timeout=3.0):
            end = time.monotonic() + timeout
            while time.monotonic() < end:
                if bot.pos is not None and bot.pos != old:
                    return bot.pos
                time.sleep(0.03)
            return bot.pos
        pos_a = _moved(a, old_a)
        pos_b = _moved(b, old_b)
        p.check('spreadplayers 0x46 teleported ProbeA', pos_a is not None and pos_a != old_a,
                f'{old_a} -> {pos_a}')
        p.check('spreadplayers 0x46 teleported ProbeB', pos_b is not None and pos_b != old_b,
                f'{old_b} -> {pos_b}')
        same = (pos_a is not None and pos_b is not None
                and abs(pos_a[0] - pos_b[0]) < 1e-6 and abs(pos_a[2] - pos_b[2]) < 1e-6)
        in_range = (pos_a is not None and abs(pos_a[0] - 20.0) <= 8.5
                    and abs(pos_a[2] - 20.0) <= 8.5 and -64.0 <= pos_a[1] <= 320.0)
        p.check('spreadplayers same-team members share destination', same, f'a={pos_a} b={pos_b}')
        p.check('spreadplayers destination within maxRange square + valid y', in_range, pos_a)
        p.check('spreadplayers both bots got 0x46',
                any(pkt[0] == 0x46 for pkt in a.packets[st_a:])
                and any(pkt[0] == 0x46 for pkt in b.packets[st_b:]))
        # round 143：/spreadplayers 的服务端位置同样持久（静态客户端不发移动包，旧实现
        # 被 itemdrop_net_sync_players 每 tick 用旧 PlaySlot::position 回滚）。
        sp_x = int(math.floor(pos_a[0]))
        sp_y = int(math.floor(pos_a[1])) + 1
        sp_z = int(math.floor(pos_a[2]))
        p.expect('spreadplayers.persist.setup_glass', a,
                 '/setblock %d %d %d minecraft:glass' % (sp_x, sp_y, sp_z),
                 'Changed the block at %d, %d, %d' % (sp_x, sp_y, sp_z))
        time.sleep(0.9)
        p.expect('spreadplayers.persist.server_pos', a,
                 '/execute as ProbeA at @s if block ~ ~1 ~ minecraft:glass'
                 ' run say r143-spread-persist',
                 'r143-spread-persist')
        p.expect('spreadplayers.persist.cleanup_glass', a,
                 '/setblock %d %d %d minecraft:air' % (sp_x, sp_y, sp_z),
                 'Changed the block at %d, %d, %d' % (sp_x, sp_y, sp_z))
        # round 143：/tp 服务端位置持久化（连续两次、跨多 tick 不回滚）。
        p.expect('tp.persist.setup_glass_6', a, '/setblock 6 -58 6 minecraft:glass',
                 'Changed the block at 6, -58, 6')
        p.expect('tp.persist.cmd_6', a, '/tp ProbeA 6 -59 6',
                 'Teleported ProbeA to 6, -59, 6')
        time.sleep(1.0)
        p.expect('tp.persist.server_pos_6', a,
                 '/execute as ProbeA at @s if block ~ ~1 ~ minecraft:glass'
                 ' run say r143-tp-persist',
                 'r143-tp-persist')
        p.expect('tp.persist.setup_glass_7', a, '/setblock 7 -58 7 minecraft:glass',
                 'Changed the block at 7, -58, 7')
        p.expect('tp.persist.cmd_7', a, '/tp ProbeA 7 -59 7',
                 'Teleported ProbeA to 7, -59, 7')
        time.sleep(1.0)
        p.expect('tp.persist.server_pos_7', a,
                 '/execute as ProbeA at @s if block ~ ~1 ~ minecraft:glass'
                 ' run say r143-tp-persist-2',
                 'r143-tp-persist-2')
        p.expect('tp.persist.cleanup_glass_6', a, '/setblock 6 -58 6 minecraft:air',
                 'Changed the block at 6, -58, 6')
        p.expect('tp.persist.cleanup_glass_7', a, '/setblock 7 -58 7 minecraft:air',
                 'Changed the block at 7, -58, 7')
        joined, _ = p.run(a, '/spreadplayers 20 20 0 5 false @a', 'Spread 2 player(s)', 3.0)
        p.check('spreadplayers respectTeams=false reply has no team suffix',
                'Spread 2 player(s) around 20, 20' in joined
                and 'respecting teams' not in joined, joined[:240])
        p.expect('spreadplayers.missing player', a, '/spreadplayers 0 0 1 5 true Nobody',
                 'Player not found: Nobody')
        p.expect('spreadplayers.invalid respectTeams', a,
                 '/spreadplayers 0 0 1 5 maybe Nobody', 'Invalid respectTeams value: maybe')
        p.expect('spreadplayers.spread > maxRange', a,
                 '/spreadplayers 0 0 5 1 true Nobody',
                 'Spread distance (5.0) must not be greater than max range (1.0)')
        p.expect('nonop.spreadplayers', b, '/spreadplayers 20 20 1 5 false ProbeA',
                 'do not have permission')

        # 队伍清理（放到 spreadplayers 之后，确保同队同点用例已执行）
        st_b = len(b.packets)
        p.expect('team.leave ProbeB', a, '/team leave probes ProbeB',
                 "Removed ProbeB from team 'probes'")
        tl = wait_until(lambda: packets_with(b, st_b, 0x6B, 'probes'), 2.0)
        p.check('team 0x6B leave packet delivered to ProbeB', bool(tl), pids_since(b, st_b))
        p.expect('team.join ProbeB again', a, '/team join probes ProbeB',
                 "Added ProbeB to team 'probes'")
        p.expect('team.empty', a, '/team empty probes', "Emptied team 'probes' (removed 2 member(s))")
        p.expect('team.remove', a, '/team remove probes', "Removed team 'probes'")
        p.expect('team.list empty', a, '/team list', 'There are no teams')

        # ================= 6k. /item（真实背包槽位读写 + 0x14 同步 + /cmdstate hand） =================
        st_a = len(a.packets)
        p.expect('item.replace mainhand with diamond_sword', a,
                 '/item replace entity ProbeA mainhand with diamond_sword',
                 'Replaced mainhand of ProbeA with 1 diamond_sword')
        val = p.state('item.hand ProbeA diamond_sword', a, '/cmdstate hand ProbeA', 'HAND ProbeA')
        p.check('item.replace mainhand -> diamond_sword count=1',
                'item=diamond_sword' in val and 'count=1' in val, val)
        inv = wait_until(lambda: [pkt for pkt in a.packets[st_a:] if pkt[0] == 0x14], 2.0)
        p.check('item.replace emitted 0x14 Set Container Slot to ProbeA', bool(inv),
                pids_since(a, st_a))
        p.expect('item.replace ProbeB mainhand with bread 3', a,
                 '/item replace entity ProbeB mainhand with bread 3',
                 'Replaced mainhand of ProbeB with 3 bread')
        val = p.state('item.hand ProbeB bread', a, '/cmdstate hand ProbeB', 'HAND ProbeB')
        p.check('item.replace ProbeB mainhand -> bread count=3',
                'item=bread' in val and 'count=3' in val, val)
        p.expect('item.replace from entity ProbeB mainhand', a,
                 '/item replace entity ProbeA mainhand from entity ProbeB mainhand',
                 'Replaced mainhand of ProbeA with mainhand of ProbeB')
        val = p.state('item.hand ProbeA copied bread', a, '/cmdstate hand ProbeA', 'HAND ProbeA')
        p.check('item.replace from copied bread count=3 to ProbeA',
                'item=bread' in val and 'count=3' in val, val)
        p.expect('item.give ProbeA bread 5', a, '/item give ProbeA bread 5',
                 'Gave 5 bread to ProbeA')
        p.expect('item.replace offhand with shield', a,
                 '/item replace entity ProbeA offhand with shield',
                 'Replaced offhand of ProbeA with 1 shield')
        p.expect('item.clear mainhand', a, '/item clear ProbeA mainhand',
                 'Cleared mainhand of ProbeA')
        val = p.state('item.hand ProbeA empty', a, '/cmdstate hand ProbeA', 'HAND ProbeA')
        p.check('item.clear mainhand -> hand empty', val.strip() == 'empty', val)
        p.expect('item.clear offhand', a, '/item clear ProbeA offhand',
                 'Cleared offhand of ProbeA')
        p.expect('item.clear ProbeB mainhand', a, '/item clear ProbeB mainhand',
                 'Cleared mainhand of ProbeB')
        p.expect('item.unknown slot', a, '/item replace entity ProbeA bogus with stone',
                 'Unknown item slot: bogus')
        p.expect('item.unknown item', a, '/item give ProbeA notaitem', 'Unknown item: notaitem')
        p.expect('item.missing player', a, '/item give Nobody stone', 'Player not found: Nobody')
        p.expect('nonop.item', b, '/item give ProbeA stone', 'do not have permission')

        # ================= 6k-2. /execute if items（真实背包槽位 + 物品标签） =================
        p.expect('items.if.setup mainhand oak_log', a,
                 '/item replace entity ProbeA mainhand with oak_log 2',
                 'Replaced mainhand of ProbeA with 2 oak_log')
        p.expect('execute.if.items.mainhand_exact', a,
                 '/execute if items entity ProbeA weapon.mainhand minecraft:oak_log'
                 ' run data get entity ProbeA Dimension',
                 'ProbeA has the following entity data: "minecraft:overworld"')
        p.expect('execute.if.items.mainhand_logs_tag', a,
                 '/execute if items entity ProbeA weapon.mainhand #minecraft:logs'
                 ' run data get entity ProbeA Dimension',
                 'ProbeA has the following entity data: "minecraft:overworld"')
        p.expect('execute.if.items.mainhand_any', a,
                 '/execute if items entity ProbeA weapon.mainhand *'
                 ' run data get entity ProbeA Dimension',
                 'ProbeA has the following entity data: "minecraft:overworld"')
        p.expect('execute.if.items.mainhand_wrong_item', a,
                 '/execute if items entity ProbeA weapon.mainhand minecraft:stone'
                 ' run data get entity ProbeA Dimension',
                 'Condition failed: if items entity ProbeA weapon.mainhand minecraft:stone')
        p.expect('execute.if.items.mainhand_wrong_tag', a,
                 '/execute if items entity ProbeA weapon.mainhand #minecraft:planks'
                 ' run data get entity ProbeA Dimension',
                 'Condition failed: if items entity ProbeA weapon.mainhand'
                 ' #minecraft:planks')
        p.expect('execute.if.items.multi_target_any', a,
                 '/execute if items entity @a weapon.mainhand minecraft:oak_log'
                 ' run data get entity ProbeA Dimension',
                 'ProbeA has the following entity data: "minecraft:overworld"')
        p.expect('items.if.setup offhand bread', a,
                 '/item replace entity ProbeA offhand with bread 3',
                 'Replaced offhand of ProbeA with 3 bread')
        p.expect('execute.if.items.offhand_hit', a,
                 '/execute if items entity ProbeA weapon.offhand minecraft:bread'
                 ' run data get entity ProbeA Dimension',
                 'ProbeA has the following entity data: "minecraft:overworld"')
        p.expect('items.if.clear mainhand', a, '/item clear ProbeA mainhand',
                 'Cleared mainhand of ProbeA')
        p.expect('execute.if.items.empty_any_false', a,
                 '/execute if items entity ProbeA weapon.mainhand * run tps',
                 'Condition failed: if items entity ProbeA weapon.mainhand *')
        p.expect('execute.unless.items.empty_any_true', a,
                 '/execute unless items entity ProbeA weapon.mainhand *'
                 ' run data get entity ProbeA Dimension',
                 'ProbeA has the following entity data: "minecraft:overworld"')
        p.expect('execute.if.items.no_target_false', a,
                 '/execute if items entity Nobody weapon.mainhand * run tps',
                 'Condition failed: if items entity Nobody weapon.mainhand *')
        p.expect('execute.if.items.unknown_slot', a,
                 '/execute if items entity ProbeA bogus minecraft:stone run tps',
                 'Unknown item slot: bogus')
        p.expect('execute.if.items.unknown_item', a,
                 '/execute if items entity ProbeA weapon.mainhand notaitem run tps',
                 'Unknown item: notaitem')
        p.expect('execute.if.items.components_unsupported', a,
                 '/execute if items entity ProbeA weapon.mainhand'
                 ' minecraft:bread[count=1] run tps',
                 'item predicate components/count are not supported')

        # ================= 7. kick（真实 Disconnect 0x20 + /list 更新 + 重连） =================
        st_b = len(b.packets)
        p.expect('kick ProbeB with reason', a, '/kick ProbeB probe-kick-reason',
                 'Kicked ProbeB: probe-kick-reason')
        time.sleep(0.8)
        disc = [p for p in b.packets[st_b:] if p[0] == 0x20]
        p.check('kick ProbeB received Disconnect 0x20',
                len(disc) == 1 and fp.body_has(disc[0][1], 'probe-kick-reason'),
                [p[0] for p in b.packets[st_b:]])
        for _ in range(60):
            if not b.is_alive():
                break
            time.sleep(0.05)
        p.check('kick ProbeB socket closed (bot closes on Disconnect 0x20)',
                (not b.is_alive()) and b.kicked)
        joined = p.wait_list(a, 'There are 1 of')
        p.check('kick ProbeB removed from /list (1 online)', 'There are 1 of' in joined, joined[:200])
        p.expect('kick offline player fails', a, '/kick ProbeB', 'Player not found: ProbeB')
        b = p.run_bot('ProbeB', 3)
        joined = p.wait_list(a, 'There are 2 of')
        p.check('kick ProbeB rejoin -> 2 online', 'There are 2 of' in joined, joined[:200])

        # ================= 8. whitelist（真实 whitelist.json + 登录拦截） =================
        p.expect('whitelist.list initial empty', a, '/whitelist list',
                 'There are no whitelisted players')
        p.expect('whitelist.add ProbeC', a, '/whitelist add ProbeC',
                 'Added ProbeC to the whitelist')
        p.expect('whitelist.add duplicate', a, '/whitelist add ProbeC',
                 'Player is already whitelisted')
        p.expect('whitelist.list has ProbeC', a, '/whitelist list',
                 'There are 1 whitelisted player(s): ProbeC')
        p.check('whitelist.persisted whitelist.json has ProbeC',
                (out / 'whitelist.json').is_file()
                and 'ProbeC' in (out / 'whitelist.json').read_text(encoding='utf8'))
        p.expect('whitelist.on', a, '/whitelist on', 'Whitelist is now turned on')
        p.expect('whitelist.on idempotent', a, '/whitelist on',
                 'Whitelist is already turned on')
        p.expect('whitelist.remove ProbeC', a, '/whitelist remove ProbeC',
                 'Removed ProbeC from the whitelist')
        p.expect('whitelist.remove missing', a, '/whitelist remove ProbeC',
                 'Player is not whitelisted')
        reached, err = p.try_login('ProbeC', 4)
        p.check('whitelist.login denied when on + not listed',
                not reached and err is not None and 'white-listed' in err, (reached, err))
        p.expect('whitelist.add ProbeC for login', a, '/whitelist add ProbeC',
                 'Added ProbeC to the whitelist')
        reached, err = p.try_login('ProbeC', 5)
        p.check('whitelist.login allowed when whitelisted', reached and err is None, (reached, err))
        p.wait_list(a, 'There are 2 of')
        p.expect('whitelist.reload', a, '/whitelist reload', 'Reloaded the whitelist')
        p.expect('whitelist.off', a, '/whitelist off', 'Whitelist is now turned off')
        p.expect('whitelist.off idempotent', a, '/whitelist off',
                 'Whitelist is already turned off')
        p.expect('whitelist.remove ProbeC cleanup', a, '/whitelist remove ProbeC',
                 'Removed ProbeC from the whitelist')

        # ================= 9. ban / banlist / pardon / ban-ip / pardon-ip =================
        p.expect('ban.ProbeC with reason', a, '/ban ProbeC griefing',
                 'Banned ProbeC: griefing')
        p.expect('ban.duplicate', a, '/ban ProbeC', 'Nothing changed. The player is already banned')
        p.check('ban.persisted banned-players.json has ProbeC',
                (out / 'banned-players.json').is_file()
                and 'ProbeC' in (out / 'banned-players.json').read_text(encoding='utf8'))
        joined, _ = p.run(a, '/banlist players', 'There are')
        p.check('banlist.players lists ProbeC with source/reason',
                'There are 1 ban(s):' in joined and 'ProbeC was banned by ProbeA: griefing' in joined,
                joined[:300])
        joined, _ = p.run(a, '/banlist', 'There are')
        p.check('banlist.all lists ProbeC', 'ProbeC was banned by ProbeA: griefing' in joined,
                joined[:300])
        reached, err = p.try_login('ProbeC', 6)
        p.check('ban.login denied by native bans (same snapshot)',
                not reached and err is not None and 'banned' in err.lower(), (reached, err))
        p.expect('pardon ProbeC', a, '/pardon ProbeC', 'Unbanned ProbeC')
        p.expect('pardon.again', a, '/pardon ProbeC', "Nothing changed. The player isn't banned")
        reached, err = p.try_login('ProbeC', 7)
        p.check('pardon.login allowed again', reached and err is None, (reached, err))
        p.wait_list(a, 'There are 2 of')
        joined, _ = p.run(a, '/banlist', 'There are')
        p.check('banlist empty after pardon', 'There are no bans' in joined, joined[:200])

        p.expect('ban-ip.add', a, '/ban-ip 203.0.113.7 spam', 'Banned IP 203.0.113.7: spam')
        p.expect('ban-ip.duplicate', a, '/ban-ip 203.0.113.7',
                 'Nothing changed. That IP is already banned')
        p.check('ban-ip.persisted banned-ips.json has ip',
                (out / 'banned-ips.json').is_file()
                and '203.0.113.7' in (out / 'banned-ips.json').read_text(encoding='utf8'))
        joined, _ = p.run(a, '/banlist ips', 'There are')
        p.check('banlist.ips lists 203.0.113.7',
                'There are 1 ban(s):' in joined
                and '203.0.113.7 was banned by ProbeA: spam' in joined, joined[:300])
        p.expect('pardon-ip.invalid', a, '/pardon-ip not-an-ip', 'Invalid IP address')
        p.expect('pardon-ip.remove', a, '/pardon-ip 203.0.113.7', 'Unbanned IP 203.0.113.7')
        p.expect('pardon-ip.again', a, '/pardon-ip 203.0.113.7',
                 "Nothing changed. That IP isn't banned")
        p.expect('ban-ip.player-name no ip mapping', a, '/ban-ip ProbeC',
                 'Invalid IP address or unknown player')

        # ban online ProbeB: persists + real Disconnect 0x20 + login denied until pardon
        st_b = len(b.packets)
        p.expect('ban.online ProbeB', a, '/ban ProbeB', 'Banned ProbeB: Banned by an operator.')
        time.sleep(0.8)
        disc = [q for q in b.packets[st_b:] if q[0] == 0x20]
        p.check('ban.online ProbeB received Disconnect 0x20 (banned text)',
                len(disc) == 1 and fp.body_has(disc[0][1], 'banned'),
                [q[0] for q in b.packets[st_b:]])
        for _ in range(60):
            if not b.is_alive():
                break
            time.sleep(0.05)
        p.check('ban.online ProbeB disconnected', (not b.is_alive()) and b.kicked)
        joined = p.wait_list(a, 'There are 1 of')
        p.check('ban.online ProbeB removed from /list', 'There are 1 of' in joined, joined[:200])
        reached, err = p.try_login('ProbeB', 8)
        p.check('ban.online relogin denied', not reached and err is not None
                and 'banned' in err.lower(), (reached, err))
        p.expect('pardon ProbeB', a, '/pardon ProbeB', 'Unbanned ProbeB')
        b = p.run_bot('ProbeB', 9)
        joined = p.wait_list(a, 'There are 2 of')
        p.check('ban.online ProbeB rejoin after pardon -> 2 online',
                'There are 2 of' in joined, joined[:200])

        # ================= 10. /reload（真实 PluginLoader.reload，状态检查之后） =================
        joined, _ = p.run(a, '/reload', 'Reload complete.', 8.0)
        p.check('reload real plugin/config reload',
                'Reloading!' in joined and 'Reload complete.' in joined, joined[:300])
        time.sleep(0.6)
        joined, _ = p.run(a, '/plugins', 'Server Plugins (')
        p.check('plugins still lists both after reload',
                'Server Plugins (2):' in joined and 'CommandStateProbe' in joined
                and 'DemoPlugin' in joined, joined[:300])
        p.expect('post-reload command still dispatched', a, '/cmdstate block 10 100 10', 'STATE 10 100 10')

        # ================= 11. save-all（真实 worldSave 写回） =================
        before = region_digest(world)
        joined, _ = p.run(a, '/save-all', 'Saved the game', 8.0)
        p.check('save-all replies saving + saved',
                'Saving the game (this may take a moment!)' in joined
                and 'Saved the game' in joined, joined[:300])
        time.sleep(0.5)
        after = region_digest(world)
        p.check('save-all changed region files on disk (dirty chunks written)',
                before != after, f'before={before} after={after}')
        joined, _ = p.run(a, '/save-all flush', 'Saved the game', 8.0)
        p.check('save-all flush replies saved', 'Saved the game' in joined, joined[:200])

        # ================= 12. stop（真实停机 + 优雅退出） =================
        joined, _ = p.run(a, '/stop', 'Stopping the server', 4.0)
        stopped = 'Stopping the server' in joined
        p.check('stop replies Stopping the server', stopped, joined[:200])
        try:
            rc = proc.wait(timeout=20)
        except subprocess.TimeoutExpired:
            rc = None
        p.check('stop host exited gracefully (rc=0)', rc == 0, rc)
        if rc is None:
            proc.kill()
        p.result['host_exit'] = rc
    except Exception as exc:  # noqa: BLE001
        import traceback
        traceback.print_exc()
        p.check('probe.completed', False, repr(exc))
    finally:
        for bot in (a, b):
            if bot is not None:
                try:
                    bot.close()
                except Exception:
                    pass
        if proc.poll() is None:
            if not stopped:
                try:
                    proc.kill()
                except Exception:
                    pass
            try:
                proc.wait(timeout=15)
            except subprocess.TimeoutExpired:
                pass
        logf.close()
        p.result['host_exit'] = proc.returncode

    # host log evidence (checked after exit so stdout is flushed)
    try:
        log_text = log_path.read_text(encoding='utf8', errors='replace')
    except Exception:
        log_text = ''
    worldsave_lines = [ln for ln in log_text.splitlines() if '[worldsave]' in ln]
    p.check('host log shows real worldSave write-back', bool(worldsave_lines),
            worldsave_lines[-3:])
    p.check('host log shows cmdstate state queries executed',
            '[cmdstate] STATE 10 100 10 = minecraft:stone' in log_text)
    p.result['worldsave_log'] = worldsave_lines[-5:]
    p.result['failed'] = p.failed
    p.result['pass'] = not p.failed
    p.result['checks_count'] = len(p.result['checks'])
    (out / 'result.json').write_text(json.dumps(p.result, ensure_ascii=False, indent=2),
                                     encoding='utf8')
    print(json.dumps({'pass': p.result['pass'], 'checks': len(p.result['checks']),
                      'failed': p.failed, 'host_exit': p.result.get('host_exit')},
                     ensure_ascii=False))
    return 0 if p.result['pass'] else 1


if __name__ == '__main__':
    sys.exit(main())
