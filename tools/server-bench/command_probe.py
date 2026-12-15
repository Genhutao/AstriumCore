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

    def _start_bot(self, name: str, index: int, timeout: float = 5.0):
        """Start a bot, retrying while the host reports 'server starting'."""
        bot = None
        ok = False
        last_err = None
        for _attempt in range(60):
            bot = fp.Bot(self.port, index, name, self.result)
            bot.start()
            end = time.monotonic() + timeout
            while time.monotonic() < end:
                if bot.ready.is_set() or bot.error is not None or not bot.is_alive():
                    break
                time.sleep(0.05)
            last_err = bot.error
            ok = (last_err is None and bot.state == 'play' and bot.entity_id is not None)
            if last_err and '正在启动' in last_err:
                try:
                    bot.close()
                except Exception:
                    pass
                time.sleep(0.15)
                continue
            break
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
        joined, _ = p.run(a, '/gamerule keepInventory', 'Gamerule keepInventory')
        p.check('gamerule.keepInventory query reads level.dat',
                'Gamerule keepInventory is currently set to: true' in joined
                or 'Gamerule keepInventory is currently set to: false' in joined, joined[:240])
        p.expect('gamerule.keepInventory set -> no live executor',
                 a, '/gamerule keepInventory true', 'No live executor for game rule keepInventory')
        p.expect('gamerule.unknown query', a, '/gamerule bogusRule',
                 'Unknown game rule: bogusRule')
        p.expect('gamerule.unknown set', a, '/gamerule bogusRule true',
                 'Unknown game rule: bogusRule')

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

        p.expect('help.op lists new commands', a, '/help', 'Available commands (')
        joined, _ = p.run(a, '/help', 'Available commands (')
        p.check('help.op contains setblock/fill/ban/effect/whitelist',
                all(name in joined for name in ('setblock', 'fill', 'ban', 'effect', 'whitelist')))
        p.expect('help.topic setblock', a, '/help setblock',
                 'Usage: /setblock <x> <y> <z> <block>[state] [replace|destroy|keep]')
        p.expect('help.topic fill', a, '/help fill', 'Usage: /fill <x1> <y1> <z1>')
        joined, _ = p.run(b, '/help', 'Available commands (')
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
