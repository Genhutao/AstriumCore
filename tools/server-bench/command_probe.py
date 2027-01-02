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
# A request already claimed by the tick thread may complete during CommandBridge's
# 3s admission + 6s completion grace. Keep one second for delivery and polling.
COMMAND_REPLY_SECONDS = 10.0


class Probe:
    def __init__(self, out: Path, port: int):
        self.out = out
        self.port = port
        self.capture = None
        self.result = {'checks': {}, 'commands': {}, 'details': {}}
        self.failed = []

    def check(self, name: str, ok: bool, detail=''):
        ok = bool(ok)
        self.result['checks'][name] = ok
        if not ok:
            self.failed.append(name)
            self.result['details'][name] = str(detail)[:500]
        print(('PASS ' if ok else 'FAIL ') + name + ('' if ok else ' :: ' + str(detail)[:240]))

    def run(self, bot, cmdline: str, expect=None, timeout: float | None = None):
        start = len(bot.packets)
        bot.command(cmdline)
        if expect is None:
            time.sleep(3.0 if timeout is None else timeout)
            return texts_since(bot, start), start
        end = time.monotonic() + (COMMAND_REPLY_SECONDS if timeout is None else timeout)
        while True:
            # Read once at the deadline too. Never resend a possibly executed command.
            joined = texts_since(bot, start)
            remaining = end - time.monotonic()
            if expect in joined or remaining <= 0:
                return joined, start
            time.sleep(min(0.03, remaining))

    def expect(self, label: str, bot, cmdline: str, text: str, timeout: float = COMMAND_REPLY_SECONDS):
        joined, start = self.run(bot, cmdline, text, timeout)
        ok = text in joined
        self.result['commands'][label] = {'cmd': cmdline, 'ok': ok, 'text': joined[:300]}
        self.check(label, ok, 'cmd=' + cmdline + ' got=' + joined[:240])
        return joined, start

    def state(self, label: str, bot, cmdline: str, prefix: str, timeout: float = COMMAND_REPLY_SECONDS):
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
            if self.capture is not None:
                bot.capture = self.capture(bot)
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

    def run_bot(self, name: str, index: int, timeout: float = 6.0, deadline_s: float = 45.0):
        bot, ok, err = self._start_bot(name, index, timeout, deadline_s)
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


def install_place_fixtures(world: Path) -> None:
    """Reuse the tiny generated templates exercised by the mod compatibility probe."""
    import gzip
    from heavy_join_probe import write_place_template_pack
    from template_fixture import write_container_templates, write_palette_templates
    write_place_template_pack(world)
    write_container_templates(world)
    write_palette_templates(world)
    root = world / 'datapacks' / 'r19place' / 'data' / 'r19place'
    templates = root / 'structure'
    valid = gzip.decompress((templates / 'place_test.nbt').read_bytes())
    legacy = root / 'structures'
    legacy.mkdir(exist_ok=True)
    (legacy / 'network.nbt').write_bytes(valid[:1] + valid[3:])
    (templates / 'truncated.nbt').write_bytes(gzip.compress(valid[:-1]))
    (templates / 'length.nbt').write_bytes(b'\x0a\x00\x00\x0c\x00\x01a\x7f\xff\xff\xff\x00')
    (templates / 'depth.nbt').write_bytes(b'\x0a\x00\x00' + b'\x0a\x00\x01x' * 65 + b'\x00' * 66)
    (templates / 'bomb.nbt').write_bytes(gzip.compress(b'\x00' * (4 * 1024 * 1024 + 1)))
    (templates / 'property.nbt').write_bytes(gzip.compress(valid.replace(b'facing', b'nosuch')))
    (root / 'worldgen' / 'template_pool' / 'cycle.json').write_text(json.dumps({
        'fallback': 'r19place:cycle', 'elements': []}), encoding='utf8')


def install_feature_fixtures(world: Path) -> None:
    """Exercise live pack loading in the probe's disposable world, including bad inputs."""
    pack = world / 'datapacks' / 'featureprobe'
    root = pack / 'data' / 'featprobe' / 'worldgen'
    cfg = root / 'configured_feature'
    placed = root / 'placed_feature'
    cfg.mkdir(parents=True)
    placed.mkdir()
    (pack / 'pack.mcmeta').write_text(json.dumps({'pack': {
        'pack_format': 94, 'description': 'configured feature command tests'}}), encoding='utf8')

    # Stairs make it possible to distinguish a source in another dimension
    # from a table evaluated without its real state and tool context.
    tables = pack / 'data' / 'minecraft' / 'loot_table' / 'blocks'
    tables.mkdir(parents=True)
    source = 'waxed_weathered_cut_copper_stairs'
    (tables / (source + '.json')).write_text(json.dumps({'type': 'minecraft:block', 'pools': [{
        'rolls': 1, 'entries': [{'type': 'minecraft:item', 'name': 'minecraft:amethyst_shard',
            'conditions': [
                {'condition': 'minecraft:block_state_property', 'block': 'minecraft:' + source,
                 'properties': {'facing': 'west'}},
                {'condition': 'minecraft:match_tool', 'predicate': {'items': 'minecraft:shears'}}],
            'functions': [{'function': 'minecraft:set_count', 'count': 3}]}]}]}), encoding='utf8')

    entity_tables = tables.parent / 'entities'
    entity_tables.mkdir()
    # Conditional pools eliminate RNG while distinguishing a player, looting and fire aspect.
    conditions = {
        'leather': {'condition': 'minecraft:killed_by_player'},
        'diamond': {'condition': 'minecraft:random_chance_with_enchanted_bonus',
                    'enchantment': 'minecraft:looting', 'unenchanted_chance': 0.0,
                    'enchanted_chance': {'type': 'minecraft:linear', 'base': 1.0, 'per_level_above_first': 0.0}},
        'cooked_beef': {'condition': 'minecraft:entity_properties', 'entity': 'direct_attacker',
                        'predicate': {'equipment': {'mainhand': {'predicates': {
                            'minecraft:enchantments': [
                                {'enchantments': '#minecraft:smelts_loot', 'levels': {'min': 1}}]}}}}},
    }
    def cow_item(name):
        result = {'type': 'minecraft:item', 'name': 'minecraft:' + name}
        if name == 'leather':
            result['functions'] = [{'function': 'minecraft:enchanted_count_increase',
                                    'enchantment': 'minecraft:looting', 'count': 1.25, 'limit': 3}]
        elif name == 'cooked_beef':
            result.update(name='minecraft:beef', functions=[{'function': 'minecraft:furnace_smelt'}])
        return result

    (entity_tables / 'cow.json').write_text(json.dumps({
        'type': 'minecraft:entity',
        'pools': [{'rolls': 1, 'conditions': [condition], 'entries': [cow_item(item)]}
                  for item, condition in conditions.items()]}), encoding='utf8')

    catches = pack / 'data' / 'featprobe' / 'loot_table'
    catches.mkdir()
    def entry(name, *functions):
        return {'type': 'minecraft:item', 'name': 'minecraft:' + name, 'functions': functions}

    def pool(item):
        return {'rolls': 1, 'entries': [item]}

    apples = entry('apple', {'function': 'minecraft:set_count', 'count': 4},
                   {'function': 'minecraft:set_custom_data', 'tag': {'catch': 19}})
    catch = [entry('fishing_rod', {'function': 'minecraft:set_damage', 'damage': 0.5}),
             entry('potion', {'function': 'minecraft:set_potion', 'id': 'minecraft:water'}),
             apples, entry('book', {'function': 'minecraft:set_enchantments', 'enchantments': {'mending': 2}})]
    disabled = {**entry('bedrock'), 'weight': 2147483647,
                'conditions': [{'condition': 'minecraft:random_chance', 'chance': 0.0}]}
    eligible = {'condition': 'minecraft:location_check', 'predicate': {
        'dimension': 'minecraft:overworld', 'position': {'x': {'min': 7.4, 'max': 7.6}},
        'block': {'blocks': 'minecraft:gold_block'}}}
    equipped = {'condition': 'minecraft:match_tool', 'predicate': {
        'items': 'minecraft:fishing_rod', 'predicates': {'minecraft:enchantments': [
            {'enchantments': 'minecraft:luck_of_the_sea', 'levels': {'min': 2}}]}}}
    enchantment_tags = pack / 'data' / 'featprobe' / 'tags' / 'enchantment'
    enchantment_tags.mkdir(parents=True)
    for key, values in {
        'book': ['#featprobe:allowed', {'id': 'missing:key', 'required': False}],
        'allowed': ['minecraft:mending'],
        'cycle': ['#featprobe:cycle'],
        'unknown': ['missing:enchantment'],
    }.items():
        (enchantment_tags / (key + '.json')).write_text(json.dumps({'values': values}), encoding='utf8')
    random_book = {'function': 'minecraft:enchant_randomly', 'options': '#featprobe:book'}
    level_rod = {'function': 'minecraft:enchant_with_levels', 'options': ['minecraft:unbreaking'],
                 'levels': {'type': 'minecraft:uniform', 'min': 30, 'max': 30}}
    paired = {'condition': 'minecraft:match_tool', 'predicate': {'predicates': {
        'minecraft:enchantments': [{'enchantments': ['minecraft:luck_of_the_sea', 'minecraft:fortune'],
                                    'levels': 2},
                                   {'enchantments': 'minecraft:lure', 'levels': {'min': 1}}]}}}
    enough = {'condition': 'minecraft:table_bonus', 'enchantment': 'minecraft:lure', 'chances': [0, 1]}
    plus = lambda count: {'function': 'minecraft:set_count', 'count': count, 'add': True}
    for name, pools in {
        'catch': [{**pool(item), 'conditions': [eligible, equipped]} for item in catch],
        'apple': [pool(apples)],
        'different': [pool(entry('apple', {'function': 'minecraft:set_custom_data', 'tag': {'catch': 22}}))],
        'enchants': [pool(entry('book', random_book)),
                     pool(entry('fishing_rod', {'function': 'minecraft:set_damage', 'damage': 0.5}, level_rod)),
                     pool(entry('stone', random_book)),
                     pool(entry('stone', {**random_book, 'only_compatible': False})),
                     pool(entry('book', {'function': 'minecraft:enchant_with_levels', 'levels': 30,
                                         'options': 'minecraft:silk_touch'}))],
        'bad_tag': [pool(apples), pool(entry('book', {**random_book, 'options': '#featprobe:unknown'}))],
        'cycle_tag': [pool(entry('book', {**random_book, 'options': '#featprobe:cycle'}))],
        'bad_level': [pool(entry('book', {**level_rod, 'levels': -1}))],
        'weighted': [{'rolls': 3, 'entries': [disabled, entry('flint')]}],
        'empty': [pool({'type': 'minecraft:alternatives',
                        'children': [{'type': 'minecraft:empty'}, entry('bedrock')]})],
        'invalid': [pool(apples), pool(entry('flint', {'function': 'minecraft:set_components',
                                                       'components': {'unknown:missing': 3}}))],
        'oversize': [pool(entry('diamond', {'function': 'minecraft:set_count', 'count': 2147483647}))],
        'many_rolls': [{'rolls': 2147483647, 'entries': [{'type': 'minecraft:empty'}]}],
        'many_checks': [{'rolls': 3000, 'entries': [{'type': 'minecraft:empty', 'conditions': [
            {'condition': 'minecraft:random_chance', 'chance': 1.0}] * 30}]}],
        'overflow': [pool(entry('stone', plus(2147483647)))],
        'trial_limit': [pool(entry('wheat', plus({'type': 'minecraft:binomial', 'n': 2147483647, 'p': 0.25})))],
        'bad_bounds': [pool(entry('stone', {'function': 'minecraft:limit_count', 'limit': {'min': 9, 'max': 1}}))],
        'both': [{**pool(entry('bone')), 'conditions': [paired, enough]}],
        'crop': [pool(entry('carrot', {'function': 'minecraft:apply_bonus', 'enchantment': 'minecraft:fortune',
                                        'formula': 'minecraft:binomial_with_bonus_count',
                                        'parameters': {'extra': 2, 'probability': 1.0}}))],
        'smelt': [pool(entry(raw, plus(3), {'function': 'minecraft:furnace_smelt'}))
                  for raw in ('cod', 'oak_log', 'bedrock')],
        'layers': [{'rolls': {'type': 'minecraft:binomial', 'n': 2, 'p': 1},
                    'entries': [{'type': 'minecraft:loot_table', 'value': 'featprobe:apple',
                                 'functions': [plus(1)]}], 'functions': [plus(3)]}],
    }.items():
        table = {'type': 'minecraft:fishing', 'pools': pools}
        if name == 'layers':
            table['functions'] = [{'function': 'minecraft:limit_count', 'limit': {'max': 7}}]
        (catches / (name + '.json')).write_text(json.dumps(table), encoding='utf8')

    functions = root.parent / 'function'
    functions.mkdir()
    for name, lines in {
        'context': ['setblock ~ ~ ~ barrel',
                    'item replace block ~ ~ ~ container.0 with bread 7',
                    'return run execute if dimension the_nether run function featprobe:context_child'],
        'context_child': ['execute positioned ~1 ~ ~ run setblock ^ ^ ^1 emerald_block',
                          'return run execute if items block ~ ~ ~ container.0 bread'],
        'context_macro': ['$return $(count)'],
        'context_condition': ['return run execute if dimension the_nether if block ~ ~ ~ barrel'],
        'context_forbidden': ['return run weather clear'],
        'context_eyes': ['return run execute run setblock ^ ^ ^1 glass'],
    }.items():
        (functions / (name + '.mcfunction')).write_text('\n'.join(lines) + '\n', encoding='utf8')

    def feature(name, kind, **config):
        (cfg / (name + '.json')).write_text(json.dumps({
            'type': 'minecraft:' + kind, 'config': config}), encoding='utf8')

    def state(block, **props):
        return {'Name': 'minecraft:' + block, **({'Properties': props} if props else {})}

    def simple(block, **props):
        return {'type': 'minecraft:simple_state_provider', 'state': state(block, **props)}

    feature('log', 'simple_block', to_place=simple('oak_log', axis='x'))
    feature('double', 'simple_block', to_place=simple('tall_grass', half='lower'))
    feature('weighted', 'simple_block', to_place={'type': 'minecraft:weighted_state_provider',
            'entries': [{'weight': 3, 'data': state('emerald_block')}]})
    feature('bad_weight', 'simple_block', to_place={'type': 'minecraft:weighted_state_provider',
            'entries': [{'weight': 1, 'data': state('emerald_block')},
                        {'weight': 0, 'data': state('gold_block')}]})
    feature('bad_state', 'simple_block', to_place=simple('oak_log', axis='nonsense'))
    feature('unsupported', 'unsupported_kind')
    feature('replace', 'replace_single_block', targets=[
        {'state': state('diamond_ore'),
         'target': {'predicate_type': 'minecraft:block_match', 'block': 'minecraft:stone'}}])
    feature('protected', 'replace_single_block', targets=[
        {'state': state('diamond_ore'),
         'target': {'predicate_type': 'minecraft:block_match', 'block': 'minecraft:chest'}}])
    feature('tree', 'tree', trunk_provider=simple('birch_log', axis='y'),
            foliage_provider=simple('birch_leaves'), dirt_provider=simple('dirt'), decorators=[],
            trunk_placer={'type': 'minecraft:straight_trunk_placer', 'base_height': 5,
                          'height_rand_a': 0, 'height_rand_b': 0},
            foliage_placer={'type': 'minecraft:blob_foliage_placer',
                            'height': 3, 'radius': 2, 'offset': 0},
            minimum_size={'type': 'minecraft:two_layers_feature_size'})
    (placed / 'filtered.json').write_text(json.dumps({'feature': 'featprobe:weighted', 'placement': [
        {'type': 'minecraft:block_predicate_filter',
         'predicate': {'type': 'minecraft:matching_blocks', 'blocks': 'minecraft:air'}}]}),
        encoding='utf8')
    feature('selector', 'simple_random_selector', features=['featprobe:filtered'])
    feature('boolean', 'random_boolean_selector',
            feature_true={'feature': 'featprobe:log', 'placement': []},
            feature_false={'feature': 'featprobe:log', 'placement': []})
    feature('patch', 'random_patch', tries=3, xz_spread=0, y_spread=0,
            feature={'feature': 'featprobe:selector', 'placement': []})
    feature('chain', 'random_selector', features=[{'chance': 0.0,
            'feature': {'feature': 'featprobe:log', 'placement': []}}],
            default={'feature': 'featprobe:patch', 'placement': []})
    feature('cycle', 'simple_random_selector', features=['featprobe:loop'])
    (placed / 'loop.json').write_text(json.dumps({'feature': 'featprobe:cycle',
                                                 'placement': []}), encoding='utf8')
    for index in range(8):
        feature('deep' + str(index), 'simple_random_selector', features=[{
                'feature': 'featprobe:deep' + str(index + 1), 'placement': []}])
    feature('huge_patch', 'random_patch', tries=1024, xz_spread=0, y_spread=0,
            feature={'feature': 'featprobe:patch', 'placement': []})
    feature('illegal_modifier', 'simple_random_selector', features=[{
            'feature': 'featprobe:log', 'placement': [{'type': 'minecraft:in_square'}]}])
    (cfg / 'malformed.json').write_text('{"type":', encoding='utf8')
    (cfg / 'oversize.json').write_text(' ' * 131073, encoding='utf8')
    (cfg / 'nested.json').write_text('[' * 66 + ']' * 66, encoding='utf8')
    override = pack / 'data' / 'minecraft' / 'worldgen' / 'configured_feature'
    override.mkdir(parents=True)
    (override / 'single_piece_of_grass.json').write_text(json.dumps({
            'type': 'minecraft:simple_block', 'config': {'to_place': simple('diamond_block')}}),
            encoding='utf8')

    mods = pack / 'data' / 'featprobe' / 'item_modifier'
    mods.mkdir()
    add = {'function': 'minecraft:set_count', 'count': {
        'type': 'minecraft:uniform', 'min': 4, 'max': 4}, 'add': True}
    gear = [{'function': 'minecraft:set_enchantments', 'add': True,
             'enchantments': {'minecraft:sharpness': 1, 'minecraft:unbreaking': 2}},
            {'function': 'minecraft:set_damage', 'damage': 0.5}]
    definitions = {
        'add': add,
        'roll_book': random_book,
        'roll_rod': level_rod,
        'roll_cycle': {**random_book, 'options': '#featprobe:cycle'},
        'cap': [{'function': 'minecraft:reference', 'name': 'featprobe:add'},
                {'function': 'minecraft:limit_count', 'limit': {'min': 1, 'max': 9}}],
        'bread': {'function': 'minecraft:set_item', 'item': 'minecraft:bread'},
        'zero': {'function': 'minecraft:set_count', 'count': 0},
        'rename': {'function': 'minecraft:set_name', 'name': 'Example'},
        'book': {'function': 'minecraft:set_enchantments', 'add': True,
                 'enchantments': {'minecraft:mending': 1}},
        'gear': {'function': 'minecraft:sequence', 'functions': [
            *gear, {'function': 'minecraft:set_custom_data', 'tag': {'rating': 42}},
            {'function': 'minecraft:set_components', 'components': {'minecraft:repair_cost': 3}},
            {'function': 'minecraft:set_lore', 'mode': 'replace_all', 'lore': ['Item test']}]},
        'guarded': {**add, 'conditions': [{'condition': 'minecraft:inverted',
                     'term': {'condition': 'minecraft:random_chance', 'chance': 1}}]},
        'cycle': {'function': 'minecraft:reference', 'name': 'featprobe:cycle'},
        'bad_condition': {**add, 'conditions': [{'condition': 'minecraft:unknown_condition'}]},
        'bad_function': [add, {'function': 'minecraft:unknown_action'}],
        'bad_payload': [add, {'function': 'minecraft:set_components',
                              'components': {'unknown:unsupported': True}}],
        'too_many': [add] * 150,
    }
    for key, definition in definitions.items():
        (mods / (key + '.json')).write_text(json.dumps(definition), encoding='utf8')


def probe_disconnect_save(p, a, b, world):
    # No pause or /list polling between disconnect and flush. The worker can
    # already own the final write while its player is still in the Java list.
    from persistence_probe import nbt_read

    p.expect('save.quit.prepare', a, '/item replace entity ProbeB hotbar.8 with amethyst_shard 37',
             'Replaced hotbar.8 of ProbeB with 37 amethyst_shard')
    b.close()
    joined, _ = p.run(a, '/save-all flush', 'Saved the game', 8.0)
    p.check('save.quit.flush', 'Saved the game' in joined and 'Player save failed' not in joined, joined[:300])
    joined = p.wait_list(a, 'There are 1 of')
    p.check('save.quit.left', 'There are 1 of' in joined, joined[:200])
    player_id = str(uuid.UUID(bytes=fp.offline_uuid('ProbeB')))
    profile = world / 'playerdata' / (player_id + '.dat')
    inventory = nbt_read(profile).get('Inventory', []) if profile.is_file() else []
    stacks = [(entry.get('id'), entry.get('count')) for entry in inventory if entry.get('Slot') == 8]
    p.check('save.quit.profile', stacks == [('minecraft:amethyst_shard', 37)], stacks)


def probe_team_options(p, a, b):
    """Modern team changes, transfer ordering and numeric command results."""
    def expect(label, cmd, reply, sender=None):
        p.expect('team.modern.' + label, sender or a, cmd, reply, timeout=6)

    def frames(start):
        return [body for pid, body, _ in b.packets[start:] if pid == 0x6B]

    def members(team, method, *names):
        return fp.vi(len(team)) + team.encode() + bytes([method]) + fp.vi(len(names)) + b''.join(
            fp.vi(len(s)) + s.encode() for s in names)

    def result(label, value):
        expect(label, '/scoreboard players get Out tcount', f"on 'tcount' is {value}")

    expect('setup', '/scoreboard objectives add tcount dummy', "Added objective 'tcount'")
    for name in ('tsrc', 'tdst'):
        expect('add.' + name, '/team add ' + name, "Added team '" + name + "'")
    expect('denied', '/team modify tsrc color red', 'do not have permission', b)
    expect('self', '/team join tsrc', "Added ProbeA to team 'tsrc'")
    by_id = str(uuid.UUID(bytes=fp.offline_uuid('ProbeB')))
    expect('uuid', '/team join tsrc ' + by_id, "Added ProbeB to team 'tsrc'")
    expect('uuid.score', f'/scoreboard players set {by_id} tcount 5', "Set ProbeB's score")
    expect('uuid.check', '/scoreboard players get ProbeB tcount', "on 'tcount' is 5")
    expect('fake', '/team join tsrc OfflineHolder', "Added OfflineHolder to team 'tsrc'")
    expect('list', '/execute store result score Out tcount run team list tsrc',
           'members=[ProbeA, ProbeB, OfflineHolder]')
    result('list.value', 3)
    expect('stage', '/team join tdst ProbeB @a[name=MissingTarget]', 'No entity was found matching')
    expect('unchanged', '/execute if entity @a[team=tsrc]', 'Test passed, count: 2')
    start = len(b.packets)
    expect('transfer', '/execute store result score Out tcount run team join tdst @a ProbeB',
           "Added ProbeB to team 'tdst'")
    result('transfer.value', 2)
    expected = [members('tsrc', 4, 'ProbeA', 'ProbeB'), members('tdst', 3, 'ProbeA', 'ProbeB')]
    wait_until(lambda: len(frames(start)) >= 2)
    actual = frames(start)
    p.check('team.modern.grouped_transfer', actual == expected,
            [x.hex() for x in actual])
    expect('former', '/team list tsrc', 'members=[OfflineHolder]')
    expect('legacy.guard', '/team leave tsrc ProbeB', "is not in team 'tsrc'")
    expect('title', '/team modify tdst displayName Team Inbox', "to 'Team Inbox'")
    expect('see', '/team modify tdst seeFriendlyInvisibles false', "to false")
    expect('friendly', '/team modify tdst friendlyFire false', "to false")
    expect('nametag', '/team modify tdst nametagVisibility hideForOtherTeams', "to hideforotherteams")
    expect('collision', '/team modify tdst collisionRule pushOwnTeam', "to pushownteam")
    expect('invalid', '/team modify tdst collisionRule hideForOwnTeam', "Unknown team option value")
    expect('death', '/scoreboard teams modify tdst deathMessageVisibility never', "to never")
    expect('color', '/team modify tdst color dark_red', "to dark_red")
    start = len(b.packets)
    expect('reset', '/team modify tdst color reset', "to reset")
    # Plain NBT string display, both flags off, visibility 2, collision 3, reset 21.
    expected = b'\x04tdst\x02\x08\x00\x0aTeam Inbox\x00\x02\x03\x15'
    wait_until(lambda: frames(start))
    actual = frames(start)
    p.check('team.modern.parameters', len(actual) == 1 and actual[0].startswith(expected),
            [x.hex() for x in actual])
    start = len(b.packets)
    expect('styled', '/team modify tdst prefix {"text":"Inbox","color":"gold"}', "to 'Inbox'")
    wait_until(lambda: frames(start))
    actual = frames(start)
    p.check('team.modern.prefix_wire', len(actual) == 1 and b'gold' in actual[0] and b'Inbox' in actual[0],
            [x.hex() for x in actual])
    expect('leave', '/execute store result score Out tcount run team leave @a[team=tdst]',
           "Removed ProbeB from team 'tdst'")
    result('leave.value', 2)
    expect('clear', '/team leave OfflineHolder', "Removed OfflineHolder from team 'tsrc'")
    for name in ('tsrc', 'tdst'):
        expect('remove.' + name, '/team remove ' + name, "Removed team '" + name + "'")
    expect('cleanup', '/scoreboard objectives remove tcount', "Removed objective 'tcount'")


def probe_score_operations(p, a, b):
    """Real packet delivery, exact results, multi-holder math and one-use triggers."""
    def expect(label, cmd, reply, sender=None):
        p.expect('score.math.' + label, sender or a, cmd, reply, timeout=6)

    def score(label, holder, obj, value):
        expect(label, f'/scoreboard players get {holder} {obj}', "on '" + obj + "' is " + str(value))

    for objective, criterion in (('sbc', 'dummy'), ('sbr', 'dummy'), ('sbt', 'trigger')):
        expect('add.' + objective, f'/scoreboard objectives add {objective} {criterion}',
               f"Added objective '{objective}'")
    expect('no_wildcard', '/scoreboard players set * sbc 10', 'No score holder matched *')
    expect('get_missing', '/scoreboard players get Missing sbc', 'is not set')
    expect('no_phantom', '/scoreboard players list', 'There are no tracked entries')
    expect('set', '/execute store result score Result sbr run scoreboard players set @a sbc 7',
           "Set ProbeB's score on 'sbc' to 7")
    score('set.total', 'Result', 'sbr', 14)
    expect('add', '/execute store result score Result sbr run scoreboard players add @a sbc 2',
           "Added 2 to ProbeB")
    score('add.total', 'Result', 'sbr', 18)
    expect('factor', '/scoreboard players set Factor sbr -3', 'to -3')
    start = len(b.packets)
    expect('multiply', '/execute store result score Result sbr run scoreboard players operation @a sbc *= Factor sbr',
           'Updated 2 scores')
    score('multiply.total', 'Result', 'sbr', -54)
    values = {('ProbeA', 'sbc', -27), ('ProbeB', 'sbc', -27), ('Result', 'sbr', -54)}
    p.check('score.math.broadcast_all_updates',
            wait_until(lambda: values <= set(decode_set_scores(b.packets, start)), 5),
            decode_set_scores(b.packets, start))
    score('holder.self', '@s', 'sbc', -27)
    score('holder.filtered', '@a[name=ProbeB]', 'sbc', -27)
    expect('get_multi_denied', '/scoreboard players get @a sbc', 'Only one score holder')
    expect('alias', '/scoreboard players operation Factor sbr += Factor sbr', 'to -6')
    expect('swap', '/scoreboard players operation ProbeA sbc >< Factor sbr', 'to -6')
    score('swap.source', 'Factor', 'sbr', -27)
    expect('aggregate', '/scoreboard players operation Total sbr += @a sbc', 'to -33')
    expect('divide', '/scoreboard players operation Total sbr /= ProbeA sbc', 'to 5')
    expect('floor', '/scoreboard players operation Total sbr /= ProbeA sbc', 'to -1')
    expect('modulus', '/scoreboard players operation Total sbr %= ProbeB sbc', 'to -1')
    expect('zero', '/scoreboard players set ProbeB sbc 0', 'to 0')
    expect('zero.late', '/scoreboard players operation Total sbr /= @a[sort=nearest] sbc',
           'Cannot divide by zero')
    score('zero.unchanged', 'Total', 'sbr', -1)
    expect('mod_zero', '/scoreboard players operation Total sbr %= ProbeB sbc', 'Cannot divide by zero')
    expect('bad_sign', '/scoreboard players operation Total sbr ^= ProbeB sbc', 'Invalid operation')
    expect('denied', '/scoreboard players operation @s sbc += ProbeA sbc', 'do not have permission', b)
    expect('wildcard', '/scoreboard players operation * sbc = Result sbr', 'Updated 5 scores')
    score('wildcard.first', 'ProbeB', 'sbc', -54)
    score('wildcard.fake', 'Factor', 'sbc', -54)
    expect('wildcard.store', '/execute store result score * sbc run scoreboard players get Factor sbr',
           "on 'sbr' is -27")
    score('wildcard.store.value', 'Result', 'sbc', -27)
    expect('trigger.wrong', '/scoreboard players enable ProbeA sbc', 'not a trigger objective')
    expect('trigger.command_wrong', '/trigger sbc', 'not a trigger objective', b)
    expect('trigger.disabled', '/trigger sbt', 'Trigger is not enabled', b)
    expect('trigger.denied', '/scoreboard players enable ProbeB sbt', 'do not have permission', b)
    expect('trigger.enabled', '/execute store result score Result sbr run scoreboard players enable @a sbt',
           "Enabled trigger 'sbt' for 2")
    score('trigger.count', 'Result', 'sbr', 2)
    expect('trigger.already', '/scoreboard players enable @a sbt', 'already enabled')
    expect('trigger.invalid', '/trigger sbt add bad', 'Invalid trigger value', b)
    expect('trigger.add', '/trigger sbt', 'for ProbeB: 0 -> 1', b)
    expect('trigger.spent', '/trigger sbt add 2', 'Trigger is not enabled', b)
    expect('trigger.partial', '/scoreboard players enable @a sbt', "Enabled trigger 'sbt' for 1")
    expect('trigger.set', '/trigger sbt set -4', 'for ProbeB: 1 -> -4', b)
    score('trigger.written', 'ProbeB', 'sbt', -4)
    expect('trigger.result', '/execute store result score Result sbr run trigger sbt add 8',
           'for ProbeA: 0 -> 8')
    score('trigger.return', 'Result', 'sbr', 8)
    expect('trigger.reset.prepare', '/scoreboard players enable ProbeB sbt', 'for 1')
    expect('trigger.reset', '/scoreboard players reset ProbeB sbt', 'Reset score')
    expect('trigger.reset.locked', '/trigger sbt', 'Trigger is not enabled', b)
    for name in ('sbc', 'sbr', 'sbt'):
        expect('remove.' + name, f'/scoreboard objectives remove {name}', f"Removed objective '{name}'")


def probe_placements(p, a, b, extended=False):
    """One write set per template or assembly. Check packets as well as authoritative state."""
    def expect(label, line, text):
        p.expect('place.batch.' + label, a, line, text, 5.0)

    def state(label, coords, block):
        expect(label, '/execute if block ' + coords + ' ' + block, 'Test passed, count: 1')

    p.expect('place.batch.denied', b, '/place template r19place:place_test 15 236 22',
             'do not have permission')
    expect('place', '/execute positioned 15 236 22 run place template r19place:place_test ~ ~ ~',
           'Loaded template "r19place:place_test" at 15, 236, 22')
    state('first', '15 236 22', 'stone')
    state('cross_chunk', '16 236 22', 'oak_stairs[facing=north]')
    state('last', '17 236 22', 'oak_log[axis=x]')
    expect('strict', '/place template r19place:property 20 236 22 none none 1.0 3 strict',
           'Failed to place template')
    state('strict.intact', '20 236 22', 'air')
    expect('legacy', '/place template r19place:network 20 236 22 clockwise_90',
           'Loaded template "r19place:network"')
    state('legacy.rotated', '21 236 24', 'oak_log[axis=z]')
    expect('directions', '/place template r19place:directions 11 248 30 clockwise_90 left_right',
           'Loaded template "r19place:directions"')
    state('directions.default', '11 249 30', 'oak_stairs[facing=west,shape=straight]')
    state('directions.rail', '11 249 31', 'rail[shape=south_west]')
    state('directions.fence', '11 249 32', 'oak_fence[west=true,north=false,south=false,east=false]')
    state('directions.corner', '11 249 33', 'oak_stairs[facing=west,shape=inner_right]')
    state('directions.axis', '11 249 34', 'oak_log[axis=z]')

    expect('outside', '/place template r19place:place_test 62 236 22', 'That position is not loaded')
    state('outside.intact', '62 236 22', 'air')
    expect('height', '/place template r19place:place_test 24 319 22', 'out of this world')
    state('height.intact', '24 319 22', 'air')
    expect('jigsaw', '/place jigsaw r19place:jig_start_pool r19place:start 1 31 236 31',
           'Generated jigsaw at 31, 236, 31')
    state('jigsaw.final', '31 236 31', 'gold_block')
    state('jigsaw.cross_chunk', '32 236 31', 'diamond_block')
    state('jigsaw.child', '31 236 29', 'emerald_block')
    expect('structure', '/place structure r19place:jig_struct 36 236 31',
           'Generated structure "r19place:jig_struct"')
    state('structure.child', '36 236 29', 'emerald_block')
    expect('items', '/place template r19place:items 15 240 25', 'Loaded template')
    expect('items.custom_data', '/execute if items block 16 240 25 container.1 apple[custom_data~{marker:52}]',
           'Test passed, count: 4')
    expect('items.opaque', '/execute if items block 16 240 25 container.3 stone', 'Test passed, count: 2')
    expect('items.changed', '/item replace block 16 240 25 container.1 with bread 3', 'Replaced container.1')
    expect('items.again', '/place template r19place:items_legacy 15 240 25', 'Loaded template')
    expect('items.replaced_same_state',
           '/execute if items block 16 240 25 container.1 apple[custom_data~{marker:52}]', 'Test passed, count: 4')
    expect('items.rotated', '/place template r19place:items 24 240 25 clockwise_90', 'Loaded template')
    expect('items.rotated.position', '/execute if items block 24 240 26 container.1 apple', 'Test passed, count: 4')
    expect('disable', '/datapack disable r19place', 'Disabled data pack r19place')
    expect('hidden.template', '/place template r19place:place_test 24 236 22', 'There is no template with id')
    expect('hidden.jigsaw', '/place jigsaw r19place:jig_start_pool r19place:start 1 24 236 22',
           'There is no template pool with type')
    expect('hidden.structure', '/place structure r19place:jig_struct 24 236 22', 'There is no structure with type')
    expect('enable', '/datapack enable r19place first', 'Enabled data pack r19place')
    expect('restored', '/place template r19place:place_test 24 236 22', 'Loaded template')
    if not extended:
        return
    for suffix, error in (('duplicate', 'Invalid or duplicate slot'), ('count', 'Invalid count in block Items'),
                          ('type', 'Template block entity id does not match'), ('id', 'Invalid item id'),
                          ('slot', 'Invalid or duplicate slot'), ('loot', 'unresolved loot table')):
        expect('items.reject.' + suffix, f'/place template r19place:items_{suffix} 25 236 31', error)
    state('items.reject.first', '25 236 31', 'air')
    state('items.reject.last', '26 236 31', 'air')
    for suffix, seed, block in (('first', 0, 'diamond_block'), ('second', 4096, 'stone'),
                                ('repeat', 0, 'diamond_block')):
        expect('palette.' + suffix, '/place template r19place:multi 25 236 34 none none 1 ' + str(seed),
               'Loaded template')
        state('palette.state.' + suffix, '25 236 34', block)
    expect('palette.width', '/place template r19place:multi_bad 25 236 34', 'palettes have different sizes')
    expect('palette.duplicate', '/place template r19place:multi_dup 25 236 34', 'duplicate template block')
    state('palette.intact', '25 236 34', 'diamond_block')
    expect('weights.overflow', '/place jigsaw r19place:weight_overflow r19place:start 0 29 236 39',
           'Invalid template pool weight')
    expect('weights.last', '/place jigsaw r19place:weights r19place:start 0 29 236 39', 'Generated jigsaw')
    state('weights.last.state', '29 236 39', 'gold_block')
    expect('shared_tags', '/place jigsaw r19place:over_budget r19place:start 0 25 236 31',
           'Failed to load template')
    state('shared_tags.intact', '25 236 31', 'air')
    for name in ('truncated', 'length', 'depth', 'bomb'):
        expect('reject.' + name, f'/place template r19place:{name} 25 236 31', 'Failed to load template')
    state('reject.intact', '25 236 31', 'air')
    expect('cycle', '/place jigsaw r19place:cycle minecraft:empty 2 25 236 31', 'Failed to generate jigsaw')
    expect('low', '/gamerule max_block_modifications 2', 'Gamerule max_block_modifications is now set to: 2')
    expect('limited', '/place template r19place:place_test 25 236 31',
           'Template exceeds block modification limit 2')
    state('limited.intact', '25 236 31', 'air')
    expect('normal', '/gamerule max_block_modifications 32768',
           'Gamerule max_block_modifications is now set to: 32768')
    # The second cell is vetoed by the real DemoPlugin. The first would erase a populated barrel.
    setup = len(a.packets), len(b.packets)
    expect('barrel', '/setblock 2 5 5 barrel', 'Changed the block')
    for label, player, first in zip(('issuer', 'observer'), (a, b), setup):
        visible = wait_until(lambda: decode_block_updates(player.packets, first).get((2, 5, 5)), 2.0)
        p.check('place.batch.prepared.' + label, bool(visible), visible)
    expect('contents', '/item replace block 2 5 5 container.0 with apple[custom_data={mark:42}] 3',
           'Replaced container.0')
    before = (len(a.packets), len(b.packets))
    expect('cancelled', '/place template r19place:place_test 2 5 5', 'placement cancelled at 3, 5, 5')
    expect('cancelled.items', '/place template r19place:items 2 5 5', 'placement cancelled at 3, 5, 5')
    expect('intact', '/execute if items block 2 5 5 container.0 apple[custom_data~{mark:42}]',
           'Test passed, count: 3')
    state('cancelled.last', '4 5 5', 'air')
    for label, player, first in zip(('issuer', 'observer'), (a, b), before):
        updates = decode_block_updates(player.packets, first)
        leaked = {pos: value for pos, value in updates.items()
                  if 2 <= pos[0] <= 4 and 5 <= pos[1] <= 6 and 5 <= pos[2] <= 6}
        p.check('place.batch.cancelled.packets.' + label, not leaked, leaked)
    expect('cleanup', '/setblock 2 5 5 air', 'Changed the block')
    # An attached child, rather than the starting piece, reaches the plugin's veto.
    expect('cancelled.child', '/place structure r19place:jig_struct 3 5 7', 'placement cancelled at 3, 5, 5')
    state('cancelled.parent', '3 5 7', 'air')
    state('cancelled.child.intact', '2 5 4', 'air')


def probe_dimension_block_events(p, a, b):
    """Two players in different stores. Include the real DemoPlugin veto and item drops."""
    def expect(label, line, wanted):
        p.expect('blocks.remote.' + label, a, line, wanted)

    def switch(label, target, pos):
        start = len(a.packets)
        args = ' '.join(str(n) for n in pos)
        p.expect('blocks.remote.' + label, a, f'/execute in {target} run tp @s {args}', 'Teleported', 5.0)
        p.check('blocks.remote.' + label + '.respawn',
                bool(wait_until(lambda: {0x46, 0x50, 0x2C}.issubset(pids_since(a, start)), 6.0)),
                pids_since(a, start))
        expect(label + '.arrived', '/execute if dimension ' + target, 'Test passed, count: 1')

    old_pos = tuple(a.pos[:3])
    switch('nether', 'the_nether', (0.5, 211, 0.5))
    # Listener cancellation requires a dimension-specific event and snapshot even
    # though Bukkit currently has one ordinary world handle.
    expect('cancelled', '/setblock 3 5 5 gold_block', 'placement cancelled at 3, 5, 5')
    before_a, before_b = len(a.packets), len(b.packets)
    expect('local', '/setblock 8 211 6 stone', 'Changed the block')
    expect('remote', '/execute in overworld run setblock 8 211 6 emerald_block', 'Changed the block')
    expect('local_check', '/execute if block 8 211 6 stone', 'Test passed')
    expect('remote_check', '/execute in overworld if block 8 211 6 emerald_block', 'Test passed')
    marker = (8, 211, 6)
    for label, bot, start, same in (('nether', a, before_a, True), ('overworld', b, before_b, False)):
        updates = wait_until(lambda: decode_block_updates(bot.packets, start).get(marker), 2.0)
        p.check('blocks.remote.peer_' + label, bool(updates) and (updates == 1) == same, updates)
    drop_a, drop_b = len(a.packets), len(b.packets)
    expect('destroy', '/execute in the_nether run setblock 8 211 6 air destroy', 'Changed the block')

    def drops(bot, start):
        return [eid for eid, et, x, y, z in decode_add_entities(bot.packets, start)
                if et == 71 and abs(x - 8.5) < 0.8 and abs(z - 6.5) < 0.8 and 209 < y < 213]

    seen = wait_until(lambda: drops(a, drop_a), 2.0)
    other = drops(b, drop_b)
    p.check('blocks.remote.destroy_visibility', bool(seen) and not other, (seen, other))
    expect('other_place', '/place structure missing 8 211 6', 'There is no structure with type')
    expect('local_place', '/place template r19place:place_test 14 211 6',
           'Loaded template "r19place:place_test" at 14, 211, 6')
    expect('local_placed', '/execute if block 16 211 6 oak_log[axis=x]', 'Test passed')
    expect('local_isolated', '/execute in overworld if block 16 211 6 air', 'Test passed')
    expect('remote_feature', '/execute in overworld positioned 16 211 6 run place feature featprobe:log ^ ^ ^',
           'Generated feature "featprobe:log" at 16, 211, 6')
    expect('other_feature', '/execute in overworld if block 16 211 6 oak_log[axis=x]', 'Test passed')
    expect('local_limit', '/place template r19place:place_test 17 255 6', 'out of this world')
    expect('other_structure', '/execute in overworld run place structure r19place:jig_struct 22 211 8',
           'Generated structure "r19place:jig_struct"')
    expect('child', '/execute in overworld if block 22 211 6 emerald_block', 'Test passed')
    expect('child_isolated', '/execute if block 22 211 6 air', 'Test passed')
    expect('prepare', '/fill 10 211 6 11 211 6 barrel', 'Successfully filled 2 block(s)')
    expect('main_prepare', '/execute in overworld run setblock 10 211 6 barrel', 'Changed the block')
    expect('main_item', '/execute in overworld run item replace block 10 211 6 container.1 with bread 7',
           'Replaced container.1')
    expect('item', '/item replace block 10 211 6 container.0 with apple[custom_data={v:2}] 5',
           'Replaced container.0')
    expect('edit', '/execute positioned 10 211 6 run data modify block ~ ~ ~ Items[0].count set value 11',
           'Modified block data')
    expect('copy', '/item replace block 11 211 6 container.1 from block 10 211 6 container.0',
           'Replaced container.1')
    expect('payload', '/execute if items block 11 211 6 container.1 apple[custom_data~{v:2}]',
           'Test passed, count: 11')
    expect('not_main', '/execute in overworld unless items block 10 211 6 container.* apple', 'Test passed')
    expect('binding', '/execute store result block 10 211 6 Items[0].count int 2 in overworld '
           'if items block 10 211 6 container.1 bread', 'Test passed, count: 7')
    expect('bound', '/execute if items block 10 211 6 container.0 apple[custom_data~{v:2}]', 'Test passed, count: 14')
    expect('loot', '/execute in the_nether run loot insert 10 211 6 loot minecraft:blocks/conduit',
           'Inserted 1 item stack(s)')
    expect('check_loot', '/execute if data block 10 211 6 Items[{Slot:1b,id:"minecraft:conduit"}]', 'Test passed')
    expect('replace', '/loot replace block 11 211 6 container.2 loot minecraft:carve/pumpkin', 'Replaced 1 slot(s)')
    expect('inspect', '/data get block 11 211 6 Items[1]', 'id:"minecraft:pumpkin_seeds",count:4')
    expect('reject_high', '/data get block 10 256 6 Items', 'out of this world')
    expect('unloaded', '/execute in the_nether run item replace block 32768 211 6 container.0 with stone',
           'That position is not loaded')
    expect('main_recheck', '/execute in overworld run data get block 10 211 6 Items',
           '[{Slot:1b,id:"minecraft:bread",count:7}]')
    spawn_a, spawn_b = len(a.packets), len(b.packets)
    expect('spawn_from_cursor', '/execute in overworld positioned 12 211 6 run loot spawn ~ ~ ~ '
           'loot minecraft:blocks/conduit', 'Dropped 1 item stack(s)')
    def remote_drops(bot, start):
        return [eid for eid, et, x, y, z in decode_add_entities(bot.packets, start)
                if et == 71 and abs(x - 12.5) < 0.8 and abs(z - 6.5) < 0.8 and 209 < y < 213]
    remote_seen = wait_until(lambda: remote_drops(b, spawn_b), 2.0)
    local_seen = remote_drops(a, spawn_a)
    p.check('blocks.remote.loot_visibility', bool(remote_seen) and not local_seen, (remote_seen, local_seen))
    expect('spread.floor', '/execute in overworld run fill 11 216 8 13 216 10 stone',
           'Successfully filled 9 block(s)')
    expect('spread.floor_isolated', '/execute if block 12 216 9 air', 'Test passed')
    spawn_start = len(a.packets)
    expect('spread.transfer', '/execute in overworld run spreadplayers 12.5 9.5 0 1 under 217 false @s',
           'Spread 1 player(s)')
    arrived = wait_until(lambda: a.pos and 11.5 <= a.pos[0] <= 13.5 and a.pos[1] == 217
                         and 8.5 <= a.pos[2] <= 10.5 and {0x46, 0x50, 0x2C}.issubset(
                             pids_since(a, spawn_start)), 6.0)
    p.check('blocks.remote.spread.transfer_packet', bool(arrived), a.pos)
    expect('spread.arrived', '/execute if dimension overworld if block ~ ~-1 ~ stone', 'Test passed')
    # Both stores are now mounted. A has returned to the overworld. Test the same coordinates in both mounted stores.
    origin = '/execute in the_nether positioned 12.5 225 12.5 rotated 0 0 '
    expect('context.score', '/scoreboard objectives add ctxout dummy', "Added objective 'ctxout'")
    expect('context.run', origin + 'store result score ProbeA ctxout run function featprobe:context',
           'Function featprobe:context returned 7')
    expect('context.result', '/scoreboard players get ProbeA ctxout', "Score for ProbeA on 'ctxout' is 7")
    expect('context.macro', origin + 'run function featprobe:context_macro with block ~ ~ ~ Items[0]',
           'Function featprobe:context_macro returned 7')
    expect('context.condition', origin + 'if function featprobe:context_condition run scoreboard players add ProbeA ctxout 5',
           '12')
    expect('context.result_again', '/scoreboard players get ProbeA ctxout', "Score for ProbeA on 'ctxout' is 12")
    expect('context.child', origin + 'if block 13 225 13 emerald_block', 'Test passed')
    expect('context.isolated', '/execute if block 12 225 12 air if block 13 225 13 air', 'Test passed')
    expect('context.anchored', origin + 'anchored eyes run function featprobe:context_eyes',
           'Function featprobe:context_eyes returned 1')
    expect('context.eye_height', origin + 'if block 12 226 13 glass if block 12 225 13 air', 'Test passed')
    expect('context.rejected', origin + 'store success score ProbeA ctxout run function featprobe:context_forbidden',
           'Function featprobe:context_forbidden returned fail')
    expect('context.rejected_result', '/scoreboard players get ProbeA ctxout', "Score for ProbeA on 'ctxout' is 0")
    expect('context.cleanup', '/scoreboard objectives remove ctxout', "Removed objective 'ctxout'")
    p.expect('blocks.remote.context.denied', b, origin + 'run function featprobe:context', 'do not have permission')

    expect('spread.cleanup', '/fill 11 216 8 13 216 10 air', 'Successfully filled 9 block(s)')
    switch('nether_again', 'the_nether', (0.5, 211, 0.5))
    switch('overworld', 'overworld', old_pos)
    expect('restored', '/execute if block 8 211 6 emerald_block', 'Test passed')
    expect('cleanup', '/setblock 8 211 6 air', 'Changed the block')


def probe_block_commands(p, a, b):
    """Exercise the native batch path, event cancellation and stateful overlapping moves."""
    def result(label, line, expected):
        p.expect('blocks.batch.' + label, a, line, expected)

    def match(label, pos, what):
        result(label, f'/execute if block {pos} {what}', 'Test passed, count: 1')

    p.expect('blocks.batch.nonop', b, '/execute in overworld run fill 14 188 6 16 188 6 stone',
             'do not have permission')
    match('denied_unchanged', '14 188 6', 'air')
    result('relative_fill', '/execute positioned 14 188 6 run fill ~ ~ ~ ~2 ~ ~ oak_log[axis=x]',
           'Successfully filled 3 block(s)')
    result('relative_set', '/execute positioned 15 188 6 run setblock ^ ^ ^ birch_log[axis=y]',
           'Changed the block at 15, 188, 6')
    match('tag_short', '14 188 6', '#logs[axis=x]')
    match('tag_full', '15 188 6', '#minecraft:logs[axis=y]')
    result('tag_mismatch', '/execute unless block 15 188 6 #logs[axis=x]', 'Test passed, count: 1')
    result('filter_subset', '/fill 16 188 6 14 188 6 glass replace #minecraft:logs[axis=x]',
           'Successfully filled 2 block(s)')
    match('filter_left', '14 188 6', 'glass')
    match('filter_other_state', '15 188 6', 'birch_log[axis=y]')
    match('filter_right', '16 188 6', 'glass')
    result('filter_unknown', '/fill 14 188 6 16 188 6 stone replace #missing:logs', 'Unknown block tag')
    result('filter_bad', '/fill 14 188 6 16 188 6 stone replace #logs[axis=x,axis=y]',
           'can only be set once')
    result('filtered_setup', '/fill 14 188 7 16 188 7 gold_block', 'Successfully filled 3 block(s)')
    result('filtered_clone', '/execute positioned 14 188 6 run clone ~ ~ ~ ~2 ~ ~ ~ ~ ~1 filtered #logs normal',
           'Successfully cloned 1 block(s)')
    match('filtered_skipped_a', '14 188 7', 'gold_block')
    match('filtered_selected', '15 188 7', 'birch_log[axis=y]')
    match('filtered_skipped_b', '16 188 7', 'gold_block')
    result('filtered_move', '/clone 14 188 7 16 188 7 16 188 8 filtered #logs[axis=y] move',
           'Successfully cloned 1 block(s)')
    match('filtered_move_unselected', '14 188 7', 'gold_block')
    match('filtered_move_cleared', '15 188 7', 'air')
    match('filtered_move_copied', '17 188 8', 'birch_log[axis=y]')
    result('overlap_denied', '/clone 14 188 6 16 188 6 15 188 6 replace normal', 'cannot overlap')
    result('overlap_forced', '/clone 14 188 6 16 188 6 15 188 6 replace force',
           'Successfully cloned 3 block(s)')
    match('overlap_original', '14 188 6', 'glass')
    match('overlap_first', '15 188 6', 'glass')
    match('overlap_middle', '16 188 6', 'birch_log[axis=y]')
    match('overlap_last', '17 188 6', 'glass')
    result('setup_containers', '/fill 15 188 10 16 188 10 barrel', 'Successfully filled 2 block(s)')
    for x in (15, 16):
        result('seed_' + str(x), f'/data merge block {x} 188 10 '
               + '{Items:[{Slot:2b,id:"minecraft:apple",count:' + str(x) + '}]}', 'Modified block data')
    result('destroy_nonempty', '/fill 14 188 10 16 188 10 stone destroy', 'Cannot destroy a non-empty container')
    match('destroy_nonempty_prefix', '14 188 10', 'air')
    result('copy_container', '/clone 15 188 10 16 188 10 15 188 11 masked', 'Successfully cloned 2 block(s)')
    result('copy_contents', '/execute if blocks 15 188 10 16 188 10 15 188 11 all', 'Test passed, count: 2')
    result('move_containers', '/clone 15 188 10 16 188 10 16 188 10 masked move',
           'Successfully cloned 2 block(s)')
    match('move_empty', '15 188 10', 'air')
    result('move_independent', '/execute if blocks 15 188 11 16 188 11 16 188 10 all', 'Test passed, count: 2')
    for x in (16, 17):
        result('move_contents_' + str(x), f'/data get block {x} 188 10 Items[0]', 'count:' + str(x - 1))
    result('change_one', '/data modify block 16 188 10 Items[0].count set value 3', 'Modified block data')
    result('copy_unaffected', '/data get block 15 188 11 Items[0]', 'count:15')
    result('move_changed', '/execute unless blocks 15 188 11 16 188 11 16 188 10 all', 'Test passed')
    for name, command, message in (
            ('overflow_axes', '/fill -2147483648 100 0 2147483647 100 0 glass', 'out of this world'),
            ('overflow_dest', '/clone 14 188 6 16 188 6 2147483647 188 7', 'out of this world'),
            ('overflow_extent', '/clone 14 188 6 16 188 6 29999999 188 7', 'out of this world'),
            ('above', '/clone 14 188 6 14 189 6 2 319 0', 'out of this world'),
            ('invalid_mode', '/clone 14 188 6 16 188 6 2 188 6 replace invalid', 'Unknown clone behavior'),
            ('mixed', '/setblock ^ ~ ~ glass', 'must be used for all three axes')):
        result(name, command, message)
    result('sign_place', '/setblock 15 188 9 oak_sign', 'Changed the block')
    result('sign_clone', '/clone 15 188 9 15 188 9 14 188 9', 'Cannot safely edit')
    match('unsupported_no_write', '14 188 9', 'air')
    result('sign_clear', '/setblock 15 188 9 air', 'Changed the block')

    # DemoPlugin vetoes (3,5,5). The earlier cells must not change or reach either client.
    for x in (2, 4):
        result('veto_control_' + str(x), f'/setblock {x} 5 5 air', 'Changed the block')
    start_a, start_b = len(a.packets), len(b.packets)
    result('veto_fill', '/fill 2 5 5 4 5 5 gold_block', 'placement cancelled at 3, 5, 5')
    result('veto_move', '/clone 15 188 11 16 188 11 2 5 5 replace move', 'placement cancelled at 3, 5, 5')
    match('veto_prefix', '2 5 5', 'air')
    match('veto_tail', '4 5 5', 'air')
    result('veto_source', '/data get block 15 188 11 Items[0]', 'count:15')
    for label, bot, start in (('a', a, start_a), ('b', b, start_b)):
        updates = decode_block_updates(bot.packets, start)
        p.check('blocks.batch.veto_no_packet_' + label,
                not any(updates.get((x, 5, 5), 0) for x in (2, 3, 4)), updates)


def probe_features(p, a, b, all_presets=False):
    """Read back both sides of a chunk boundary and check rejected plans leave no residue."""
    def result(label, cmd, expected):
        p.expect('place.feature.' + label, a, cmd, expected)

    def changed(label, pos, block):
        result(label, f'/setblock {pos} {block}', 'Changed the block')

    def readback(label, pos, state):
        result(label, f'/execute if block {pos} {state}', 'Test passed, count: 1')

    def generated(label, feature, pos):
        name = feature if ':' in feature else 'minecraft:' + feature
        result(label, f'/place feature {feature} {pos}',
               f'Generated feature "{name}" at ' + pos.replace(' ', ', '))

    p.expect('place.feature.denied', b, '/place feature featprobe:log 13 170 52',
             'do not have permission')
    readback('denied.unchanged', '13 170 52', 'air')
    generated('log', 'featprobe:log', '13 170 52')
    readback('log.axis', '13 170 52', 'oak_log[axis=x]')
    result('log.occupied', '/place feature featprobe:weighted 13 170 52', 'Failed to place feature')
    readback('log.original', '13 170 52', 'oak_log[axis=x]')
    generated('selector.patch', 'featprobe:chain', '14 170 52')
    readback('selector.patch.state', '14 170 52', 'emerald_block')
    changed('double.ground', '15 169 52', 'dirt')
    generated('double', 'featprobe:double', '15 170 52')
    readback('double.bottom', '15 170 52', 'tall_grass[half=lower]')
    readback('double.top', '15 171 52', 'tall_grass[half=upper]')
    changed('double.obstacle', '16 171 52', 'glass')
    changed('double.obstacle.ground', '16 169 52', 'dirt')
    result('double.obstructed', '/place feature featprobe:double 16 170 52', 'Failed to place feature')
    readback('double.obstructed.no_bottom', '16 170 52', 'air')
    readback('double.obstructed.top_intact', '16 171 52', 'glass')
    for key, expected in (
            ('missing', 'There is no feature with id'),
            ('cycle', 'Cyclic feature reference'),
            ('deep0', 'Feature reference limit exceeded'),
            ('unsupported', 'Unsupported configured feature type'),
            ('bad_state', "does not accept 'nonsense'"),
            ('bad_weight', 'Expected feature weight'),
            ('nested', 'Feature JSON nesting limit exceeded'),
            ('malformed', 'Malformed feature JSON'),
            ('oversize', 'Feature resource size limit exceeded'),
            ('illegal_modifier', 'Unsupported feature placement modifier'),
            ('huge_patch', 'Feature execution limit exceeded')):
        result('invalid.' + key, f'/place feature featprobe:{key} 17 170 52', expected)
    readback('invalid.no_residue', '17 170 52', 'air')

    generated('override', 'single_piece_of_grass', '18 170 52')
    readback('override.pack_wins', '18 170 52', 'diamond_block')
    result('pack.disable', '/datapack disable featureprobe', 'Disabled data pack featureprobe')
    result('pack.hidden', '/place feature featprobe:log 19 170 52', 'There is no feature with id')
    changed('builtin.grass.ground', '19 169 52', 'dirt')
    generated('builtin.grass', 'single_piece_of_grass', '19 170 52')
    readback('builtin.grass.state', '19 170 52', 'short_grass')
    result('pack.enable', '/datapack enable featureprobe first', 'Enabled data pack featureprobe')
    generated('pack.restored', 'featprobe:log', '20 170 52')
    readback('pack.restored.state', '20 170 52', 'oak_log[axis=x]')

    changed('oak.ground', '31 175 44', 'grass_block')
    generated('oak', 'minecraft:oak', '31 176 44')
    readback('oak.ground.changed', '31 175 44', 'dirt')
    readback('oak.trunk', '31 176 44', 'oak_log[axis=y]')
    readback('oak.next_chunk', '32 179 44', 'oak_leaves[distance=1,persistent=false]')
    changed('tree.ground', '39 175 44', 'dirt')
    generated('tree.custom', 'featprobe:tree', '39 176 44')
    readback('tree.custom.height', '39 180 44', 'birch_log')
    readback('tree.custom.cap', '39 181 44', 'birch_leaves[distance=1]')
    changed('tree.obstacle.ground', '46 175 44', 'grass_block')
    changed('tree.obstacle', '46 179 44', 'stone')
    result('tree.blocked', '/place feature oak 46 176 44', 'Failed to place feature')
    readback('tree.blocked.trunk', '46 176 44', 'air')
    readback('tree.blocked.ground', '46 175 44', 'grass_block')
    changed('edge.ground', '63 175 44', 'grass_block')
    result('edge.blocked', '/place feature oak 63 176 44', 'That position is not loaded')
    readback('edge.no_trunk', '63 176 44', 'air')
    readback('edge.ground.original', '63 175 44', 'grass_block')
    changed('height.ground', '48 315 37', 'grass_block')
    result('height.blocked', '/place feature oak 48 316 37', 'That position is out of this world!')
    readback('height.no_trunk', '48 316 37', 'air')
    readback('height.ground.original', '48 315 37', 'grass_block')
    changed('budget.ground', '52 175 44', 'grass_block')
    result('budget.low', '/gamerule max_block_modifications 2',
           'Gamerule max_block_modifications is now set to: 2')
    result('budget.blocked', '/place feature oak 52 176 44', 'Feature exceeds block modification limit 2')
    readback('budget.no_trunk', '52 176 44', 'air')
    readback('budget.ground.original', '52 175 44', 'grass_block')
    result('budget.restore', '/gamerule max_block_modifications 32768',
           'Gamerule max_block_modifications is now set to: 32768')
    changed('pile.support', '35 165 25', 'stone')
    generated('pile', 'pile_hay', '35 166 25')
    readback('pile.hay', '35 166 25', 'hay_block')
    changed('ore.stone', '35 168 25', 'stone')
    generated('ore', 'ore_iron', '35 168 25')
    readback('ore.state', '35 168 25', 'iron_ore')
    changed('ore.deepslate', '35 169 25', 'deepslate')
    generated('ore.deep', 'ore_copper_small', '35 169 25')
    readback('ore.deep.state', '35 169 25', 'deepslate_copper_ore')
    changed('ore.exposed', '35 170 25', 'stone')
    result('ore.exposure.discard', '/place feature ore_diamond_buried 35 170 25',
           'Failed to place feature')
    readback('ore.exposure.intact', '35 170 25', 'stone')
    generated('replace', 'featprobe:replace', '35 170 25')
    readback('replace.state', '35 170 25', 'diamond_ore')
    changed('protected.container', '35 171 25', 'chest')
    result('protected.contents',
           '/data merge block 35 171 25 {Items:[{Slot:0b,id:"minecraft:apple",count:3}]}',
           'Modified block data of 35, 171, 25')
    result('protected.refused', '/place feature featprobe:protected 35 171 25',
           'Unsupported feature replacement target')
    readback('protected.intact', '35 171 25', 'chest')
    result('protected.contents.intact', '/data get block 35 171 25 Items[0]',
           '{Slot:0b,id:"minecraft:apple",count:3}')

    if not all_presets:
        return

    # The packaged DemoPlugin cancels exactly (3, 5, 5). The deterministic 5-log trunk must
    # avoid publishing any trunk, soil or leaf changes, including packets to either client.
    ground_start = len(a.packets), len(b.packets)
    changed('rollback.ground', '3 2 5', 'grass_block')
    for label, player, first in zip(('issuer', 'observer'), (a, b), ground_start):
        visible = wait_until(lambda: decode_block_updates(player.packets, first).get((3, 2, 5)), 2.0)
        p.check('place.feature.rollback.prepared.' + label, bool(visible), visible)
    rollback_start = len(a.packets), len(b.packets)
    result('rollback.veto', '/place feature featprobe:tree 3 3 5',
           'placement cancelled at 3, 5, 5')
    readback('rollback.soil', '3 2 5', 'grass_block')
    for y in (3, 4, 5, 6):
        readback(f'rollback.trunk.{y}', f'3 {y} 5', 'air')
    readback('rollback.canopy', '3 8 5', 'air')
    for label, player, first in zip(('issuer', 'observer'), (a, b), rollback_start):
        updates = decode_block_updates(player.packets, first)
        leaked = {pos: value for pos, value in updates.items()
                  if 1 <= pos[0] <= 5 and 2 <= pos[1] <= 8 and 3 <= pos[2] <= 7}
        p.check('place.feature.rollback.packets.' + label, not leaked, leaked)
    generated('boolean', 'featprobe:boolean', '25 170 52')
    readback('boolean.state', '25 170 52', 'oak_log[axis=x]')

    # Keep one deterministic origin per ID. A buried vein always has six non-air neighbours
    # at its origin. The outer shape is random and intentionally not compared block by block.
    exercised = {'oak', 'single_piece_of_grass', 'pile_hay', 'ore_iron', 'ore_copper_small'}

    def block_choice(label, pos, valid):
        value = p.state('place.feature.' + label + '.block', a, '/cmdstate block ' + pos,
                        'STATE ' + pos)
        p.check('place.feature.' + label + '.material',
                value.strip().split('[', 1)[0] in {'minecraft:' + token for token in valid}, value)

    for x, name, log in ((12, 'birch', 'birch_log'), (25, 'spruce', 'spruce_log'),
                         (38, 'pine', 'spruce_log')):
        changed(name + '.ground', f'{x} 204 30', 'dirt')
        generated(name, name, f'{x} 205 30')
        readback(name + '.trunk', f'{x} 205 30', log + '[axis=y]')
        exercised.add(name)
    for x, name, choices in ((8, 'pile_snow', ('snow',)), (17, 'pile_melon', ('melon',)),
                             (26, 'pile_ice', ('packed_ice', 'blue_ice')),
                             (35, 'pile_pumpkin', ('pumpkin', 'jack_o_lantern'))):
        changed(name + '.support', f'{x} 203 18', 'stone')
        generated(name, name, f'{x} 204 18')
        block_choice(name, f'{x} 204 18', choices)
        exercised.add(name)
    changed('spore.ceiling', '44 206 24', 'stone')
    generated('spore', 'spore_blossom', '44 205 24')
    readback('spore.state', '44 205 24', 'spore_blossom')
    exercised.add('spore_blossom')
    for x, name, support, choices in (
            (45, 'moss_vegetation', 'moss_block',
             ('flowering_azalea', 'azalea', 'moss_carpet', 'short_grass', 'tall_grass')),
            (46, 'pale_moss_vegetation', 'pale_moss_block',
             ('pale_moss_carpet', 'short_grass', 'tall_grass'))):
        changed(name + '.ground', f'{x} 204 24', support)
        generated(name, name, f'{x} 205 24')
        block_choice(name, f'{x} 205 24', choices)
        exercised.add(name)
    for x, name, material in ((12, 'patch_grass', 'short_grass'),
                              (32, 'patch_tall_grass', 'tall_grass')):
        # Three levels match the +/-3 vertical patch spread. Split preparation so a slow
        # client can drain its block updates between rows in the same two chunks.
        for y in (200, 203, 206):
            for z in (43, 48, 53):
                result(f'{name}.soil.{y}.{z}', f'/fill {x-7} {y} {z} {x+7} {y} {z+4} dirt',
                       'Successfully filled 75 block(s)')
        generated(name, name, f'{x} 204 50')
        result(name + '.plants', f'/fill {x-7} 201 43 {x+7} 208 57 air replace {material}',
               'Successfully filled')
        exercised.add(name)
    changed('rock.ground', '54 204 26', 'stone')
    generated('rock', 'forest_rock', '54 205 26')
    readback('rock.state', '54 205 26', 'mossy_cobblestone')
    exercised.add('forest_rock')

    ores = {}
    for material, variants in (
            ('coal', ('coal', 'coal_buried')), ('copper', ('copper_large',)),
            ('iron', ('iron_small',)), ('gold', ('gold', 'gold_buried')),
            ('lapis', ('lapis', 'lapis_buried')), ('redstone', ('redstone',)),
            ('emerald', ('emerald',)),
            ('diamond', ('diamond_small', 'diamond_medium', 'diamond_large', 'diamond_buried'))):
        for suffix in variants:
            ores[suffix] = ('stone', material + '_ore')
    ores['infested'] = ('stone', 'infested_stone')
    for material in ('dirt', 'gravel', 'clay', 'granite', 'diorite', 'andesite', 'tuff'):
        ores[material] = ('stone', material)
    for suffix, material in (('nether_gold', 'nether_gold_ore'), ('quartz', 'nether_quartz_ore'),
                             ('magma', 'magma_block'), ('soul_sand', 'soul_sand'),
                             ('blackstone', 'blackstone'), ('gravel_nether', 'gravel')):
        ores[suffix] = ('netherrack', material)
    for index, (suffix, (host, expected)) in enumerate(ores.items()):
        name = 'ore_' + suffix
        x, z = 8 + 4 * (index % 10), 5 + 4 * (index // 10)
        if expected == 'gravel':
            # A full 3x3x3 vein can replace every support block and then fall before readback.
            result(name + '.foundation', f'/fill {x-1} 233 {z-1} {x+1} 233 {z+1} bedrock',
                   'Successfully filled 9 block(s)')
        result(name + '.substrate', f'/fill {x-1} 234 {z-1} {x+1} 236 {z+1} {host}',
               'Successfully filled 27 block(s)')
        generated(name, name, f'{x} 235 {z}')
        readback(name + '.origin', f'{x} 235 {z}', expected)
        exercised.add(name)
    p.check('place.feature.all_46_preset_ids_exercised', len(exercised) == 46, sorted(exercised))


def probe_filtered_players(p, a, b):
    """Filtered selectors and shared registration paths. Keep both players' positions intact."""
    def expect(label, line, fragment):
        return p.expect('selector.' + label, a, line, fragment)[0]

    for label, token, count in (
            ('named', '@a[name=ProbeA]', 1), ('exclude', '@a[name=!ProbeB]', 1),
            ('quoted', '@a[name="ProbeB"]', 1), ('live', '@e[type=minecraft:player]', 2),
            ('level', '@a[level=0..,gamemode=!spectator]', 2),
            ('pick', '@r[name=ProbeB]', 1), ('limit', '@a[limit=1]', 1),
            ('self', '@s[name=ProbeA,distance=..0.01]', 1)):
        expect(label, '/execute if entity ' + token, 'Test passed, count: ' + str(count))
    expect('cursor', '/execute positioned as ProbeB if entity @a[name=ProbeB,distance=..0.01]',
           'Test passed, count: 1')
    expect('cursor.actor', '/execute positioned 5 270 8 unless entity @s[distance=..8]', 'Test passed, count: 1')
    expect('cursor.at', '/execute positioned 5 270 8 at @s[name=ProbeA] if entity @s[distance=..0.01]',
           'Test passed, count: 1')
    expect('dimension', '/execute in the_nether unless entity @a[distance=..1000]', 'Test passed, count: 1')
    # The sender captures command replies, and positioned adds a second proxy. Only the real
    # player's connection should receive each non-chat packet.
    packet_a, packet_b = len(a.packets), len(b.packets)
    expect('self.sound', '/execute positioned 4 88 12 run playsound block.chest.open block @s ~ ~ ~ 16',
           "Played sound 'block.chest.open' (id=329, source=block) for 1 player(s)")
    expect('self.stop', '/stopsound @s block block.chest.open',
           "Stopped sound 'minecraft:block.chest.open' on source 'block' for 1 player(s)")
    expect('self.particle', '/particle flame 4 88 12 0 0 0 0 3 force @s', 'Displaying particle minecraft:flame for 1 player(s)')
    expect('self.title', '/execute positioned 4 88 12 run title @s title selector-title', 'Displayed title for 1 player(s)')
    expect('self.recipe.add', '/recipe give @s minecraft:melon', 'Unlocked 1 recipe(s) for ProbeA')
    expect('self.recipe.take', '/execute positioned 4 88 12 run recipe take @s minecraft:melon',
           'Took 1 recipe(s) from ProbeA')

    def packet_counts(bot, start):
        title = sum(pid == 0x70 and fp.body_has(body, 'selector-title') for pid, body, _ in bot.packets[start:])
        recipes = [sum(pid == packet and fp.read_vi(body, 0)[0] == 1 for pid, body, _ in bot.packets[start:])
                   for packet in (0x48, 0x49)]
        sounds = sum(rec[:5] == (330, 4, 32, 704, 96) for rec in decode_sound_events(bot.packets, start))
        stops = decode_stop_sounds(bot.packets, start).count((3, 4, 'minecraft:block.chest.open'))
        flames = sum(rec[2:5] == (4.0, 88.0, 12.0) and rec[9:] == (3, 32)
                     for rec in decode_level_particles(bot.packets, start))
        return [sounds, stops, flames, title, *recipes]

    wait_until(lambda: all(packet_counts(a, packet_a)), 2.0)
    for bot, start, label, count in ((a, packet_a, 'self', 1), (b, packet_b, 'peer', 0)):
        actual = packet_counts(bot, start)
        for kind, value in zip(('sound', 'stop', 'particle', 'title', 'add', 'take'), actual):
            p.check('selector.packets.' + label + '.' + kind, value == count, actual)
    expect('nearest', '/data get entity @p[name=ProbeB] Dimension', 'ProbeB has the following entity data:')
    expect('type.nearest', '/data get entity @n[type=player,name=ProbeA] Dimension',
           'ProbeA has the following entity data:')
    expect('furthest', '/data get entity @a[name=ProbeB,sort=furthest,limit=1] Dimension',
           'ProbeB has the following entity data:')
    expect('no_match', '/execute unless entity @a[name=Absent]', 'Test passed, count: 1')
    expect('self.camera.reject', '/execute positioned 4 90 8 run spectate ProbeA @s', 'Cannot spectate yourself')
    expect('self.camera.reverse', '/spectate @s ProbeA', 'Cannot spectate yourself')
    expect('self.camera.mode', '/gamemode spectator @s', 'Set own game mode to Spectator mode')
    before = len(a.packets)
    expect('self.camera.target', '/execute positioned 4 90 8 run spectate @a[name=ProbeB] @s',
           'Now spectating ProbeB')
    expect('self.camera.stop', '/spectate', 'No longer spectating')
    cameras = wait_until(lambda: [fp.read_vi(body, 0)[0] for pid, body, _ in a.packets[before:] if pid == 0x5B]
                         if sum(pid == 0x5B for pid, _, _ in a.packets[before:]) >= 2 else [], 2.0)
    p.check('selector.self.camera.packets', cameras == [b.entity_id, a.entity_id], cameras)
    expect('self.camera.restore', '/gamemode survival @a[name=ProbeA]', 'Set own game mode to Survival mode')
    expect('self.camera.not_spectator', '/spectate', 'is not in spectator mode')
    before = len(b.packets)
    expect('private', '/w @a[name=ProbeB] routed-whisper', 'You whisper to ProbeB: routed-whisper')
    packets = wait_until(lambda: packets_with(b, before, 0x77, 'ProbeA whispers to you: routed-whisper'), 2.0)
    p.check('selector.private.target_once', len(packets) == 1, len(packets))
    p.expect('selector.private.reject', b, '/msg @a cannot-bypass', 'permission to use entity selectors')
    expect('tag.add', '/tag @a[name=ProbeB] add spblue', "Added tag 'spblue' to ProbeB")
    expect('tag.select', '/execute if entity @a[tag=spblue]', 'Test passed, count: 1')
    expect('tag.exclude', '/execute if entity @a[tag=!spblue,name=ProbeA]', 'Test passed, count: 1')
    expect('team.add', '/team add spblue', "Added team 'spblue'")
    expect('team.join', '/team join spblue @a[tag=spblue]', "Added ProbeB to team 'spblue'")
    expect('team.select', '/data get entity @a[team=spblue] Dimension', 'ProbeB has the following entity data:')
    expect('team.none', '/data get entity @a[team=] Dimension', 'ProbeA has the following entity data:')
    expect('scores.obj', '/scoreboard objectives add sppoints dummy', "Added objective 'sppoints'")
    expect('scores.other', '/scoreboard objectives add spflag dummy', "Added objective 'spflag'")
    expect('mode.multi', '/execute store result score ProbeA spflag run gamemode survival @a[level=0..]',
           'Set game mode to Survival mode for 2 players')
    expect('mode.count', '/scoreboard players get ProbeA spflag', "Score for ProbeA on 'spflag' is 2")
    expect('scores.missing', '/execute unless entity @a[scores={sppoints=0}]', 'Test passed, count: 1')
    expect('scores.set', '/scoreboard players set @a[team=spblue] sppoints -4', 'to -4')
    expect('scores.nested', '/scoreboard players set @a[scores={sppoints=..-4}] spflag 1', 'to 1')
    expect('scores.set_a', '/scoreboard players set ProbeA sppoints 6', 'to 6')
    expect('scores.select', '/execute if entity @a[scores={sppoints=-4..6,spflag=1}]', 'Test passed, count: 1')
    expect('scores.range', '/execute if entity @a[scores={sppoints=-4..6}]', 'Test passed, count: 2')
    expect('scores.store', '/execute store result score @a[team=spblue] spflag if entity @a[scores={sppoints=-4..6}]',
           'Test passed, count: 2')
    expect('scores.read', '/scoreboard players get ProbeB spflag', "Score for ProbeB on 'spflag' is 2")
    expect('eq.clear_a', '/clear ProbeA', 'Cleared the inventory of ProbeA')
    expect('eq.clear_b', '/clear ProbeB', 'Cleared the inventory of ProbeB')
    expect('filter.give_multi', '/execute store result score ProbeA spflag run give @a[level=0..] '
           'apple[custom_name="Red apple", custom_data={v: 4}] 3', 'Gave 6 apple to 2 players')
    expect('filter.give_count', '/scoreboard players get ProbeA spflag', "Score for ProbeA on 'spflag' is 2")
    expect('filter.give_total', '/execute if items entity @a container.* apple', 'Test passed, count: 6')
    expect('pred.both', '/execute if items entity @a container.* '
           'apple[count=3,custom_name="Red apple",custom_data~{v:4}]', 'Test passed, count: 6')
    expect('pred.typed', '/execute unless items entity @a container.* apple[custom_data~{v:4b}]',
           'Test passed, count: 1')
    expect('pred.choice', '/execute if items entity @a container.* *[count=4|count~{min:3,max:3},!damage]',
           'Test passed, count: 6')
    expect('pred.query', '/execute store result score ProbeA spflag run clear @a apple[custom_data~{v:4}] 0',
           'Found 6 matching item(s) on 2 players')
    expect('pred.query_count', '/scoreboard players get ProbeA spflag', "Score for ProbeA on 'spflag' is 6")
    expect('pred.invalid', '/clear @a apple[count~{min:5,max:3}]', 'Invalid item predicate')
    expect('pred.reject', '/clear @a apple[missing_component]', 'unsupported component')
    expect('pred.unchanged', '/execute if items entity @a container.* apple[count=3]', 'Test passed, count: 6')
    expect('pred.partial', '/execute store result score ProbeA spflag run clear @a apple[custom_name="Red apple"] 1',
           'Cleared 2 item(s) from 2 players')
    expect('pred.partial_count', '/scoreboard players get ProbeA spflag', "Score for ProbeA on 'spflag' is 2")
    expect('pred.preserved', '/execute if items entity @a container.* '
           'apple[count=2,custom_name="Red apple",custom_data={v:4}]', 'Test passed, count: 4')
    expect('filter.give', '/item give @a[team=spblue] bread 4', 'Gave 4 bread to ProbeB')
    expect('filter.loot', '/loot give @a[tag=!spblue] loot minecraft:blocks/conduit', 'player(s) [ProbeA]')
    expect('filter.loot_count', '/execute if items entity @a container.* conduit', 'Test passed, count: 1')
    expect('filter.replace', '/item replace entity @a[scores={sppoints=..0}] offhand with '
           'diamond_sword[enchantments={"minecraft:sharpness":2}, custom_name="Blue Blade"]',
           'Replaced offhand of ProbeB with 1 diamond_sword')
    for label, token in (('all_entities', '@e[limit=1]'), ('unknown_type', '@e[type=zombie]'),
                         ('invalid_sort', '@a[sort=wrong]'), ('invalid_count', '@a[limit=0]'),
                         ('duplicate', '@a[name=ProbeA,name=ProbeB]'), ('broken', '@a[scores={sppoints=4..3}]'),
                         ('missing_arg', '@a[distance=..]'), ('unknown', '@a[unknown=1]')):
        expect('reject.' + label, f'/item clear {token} offhand', 'Invalid player selector')
    expect('reject.no_write', '/execute if items entity @a[team=spblue] offhand diamond_sword',
           'Test passed, count: 1')
    p.expect('selector.reject.permission', b, '/item clear @a[tag=spblue] offhand', 'do not have permission')
    expect('filter.clear', '/item clear @a[tag=spblue] offhand', 'Cleared offhand of ProbeB')
    expect('filter.cleared', '/execute unless items entity @a offhand *', 'Test passed, count: 1')
    expect('clean_a', '/clear ProbeA', 'Cleared the inventory of ProbeA')
    expect('clean_b', '/clear ProbeB', 'Cleared the inventory of ProbeB')
    expect('tag.remove', '/tag @a[tag=spblue] remove spblue', "Removed tag 'spblue' from ProbeB")
    expect('team.remove', '/team remove spblue', "Removed team 'spblue'")
    probe_positioned_teleport(p, a, b)
    expect('scores.cleanup', '/scoreboard objectives remove sppoints', "Removed objective 'sppoints'")
    expect('scores.other_cleanup', '/scoreboard objectives remove spflag', "Removed objective 'spflag'")


def probe_spread_plans(p, a, b):
    """Only two columns are safe beneath a magma ceiling. Both clients start on one team."""
    def expect(label, line, reply):
        p.expect('spread.plan.' + label, a, line, reply)

    expect('score', '/scoreboard objectives add spreadcnt dummy', "Added objective 'spreadcnt'")
    expect('support', '/fill 44 225 42 46 225 44 magma_block', 'Successfully filled 9 block(s)')
    expect('roof', '/fill 44 229 42 46 229 44 magma_block', 'Successfully filled 9 block(s)')
    expect('first', '/setblock 45 225 43 stone', 'Changed the block')
    before = (len(a.packets), len(b.packets))
    expect('hazard', '/spreadplayers 45.5 43.5 0 1 true @a', 'Could not spread players')
    expect('unloaded', '/spreadplayers 20000 20000 0 1 false @s', 'Could not spread players')
    expect('shortage', '/execute store success score ProbeA spreadcnt run spreadplayers '
           '45.5 43.5 1 1 under 226 false @a', 'Could not spread players')
    expect('failed_score', '/scoreboard players get ProbeA spreadcnt', "Score for ProbeA on 'spreadcnt' is 0")
    for label, bot, start in zip(('issuer', 'observer'), (a, b), before):
        p.check('spread.plan.no_partial.' + label, 0x46 not in pids_since(bot, start), pids_since(bot, start))
    expect('team', '/execute positioned 45.5 226 43.5 store result score ProbeA spreadcnt '
           'run spreadplayers ~ ~ 1 1 under 226 true @a ProbeA', 'Spread 2 player(s) around 45.5, 43.5')
    here = (45.5, 226, 43.5)
    for label, bot in (('issuer', a), ('observer', b)):
        seen = wait_until(lambda: bot.pos and tuple(bot.pos[:3]) == here, 2.0)
        p.check('spread.plan.under.' + label, bool(seen), bot.pos)
    expect('group_count', '/scoreboard players get ProbeA spreadcnt', "Score for ProbeA on 'spreadcnt' is 1")
    expect('second', '/setblock 46 225 43 stone', 'Changed the block')
    expect('individuals', '/execute store result score ProbeA spreadcnt run spreadplayers '
           '45.5 43.5 1 1 under 226 false @a', 'Spread 2 player(s)')
    expected = {here, (46.5, 226, 43.5)}
    both = wait_until(lambda: a.pos and b.pos and {tuple(a.pos[:3]), tuple(b.pos[:3])} == expected, 2.0)
    p.check('spread.plan.separation', bool(both), (a.pos, b.pos))
    expect('individual_count', '/scoreboard players get ProbeA spreadcnt',
           "Score for ProbeA on 'spreadcnt' is 2")
    expect('cleanup.score', '/scoreboard objectives remove spreadcnt', "Removed objective 'spreadcnt'")
    expect('cleanup.move', '/tp @a 8.5 -59 8.5', 'Teleported 2 player(s)')
    expect('cleanup.terrain', '/fill 44 225 42 46 229 44 air', 'Successfully filled 45 block(s)')


def probe_player_rides(p, a, b):
    """The sender may be wrapped by capture and a nested execute cursor."""
    def passengers(bot, start, ids):
        expected = (b.entity_id, ids)
        seen = wait_until(lambda: expected in decode_passengers(bot.packets, start), 3.0)
        p.check('ride.0x69.' + ('mount.' if ids else 'dismount.') + ('rider' if bot is a else 'carrier'),
                seen, decode_passengers(bot.packets, start)[:3])

    st_a, st_b = len(a.packets), len(b.packets)
    p.expect('ride ProbeA mount ProbeB', a, '/execute positioned ~ ~ ~ run ride @s mount ProbeB',
             'Mounted ProbeA on ProbeB')
    passengers(a, st_a, [a.entity_id])
    passengers(b, st_b, [a.entity_id])
    st_a, st_b = len(a.packets), len(b.packets)
    p.expect('ride.duplicate', a, '/ride @s mount ProbeB', 'ProbeA is already riding ProbeB')
    p.expect('ride.cycle', a, '/ride ProbeB mount @s', 'Unable to mount ProbeB on ProbeA')
    p.expect('ride.captured self', a, '/ride @s mount ProbeA', 'A player cannot ride themselves')
    p.expect('ride.captured vehicle self', a, '/ride ProbeA mount @s', 'A player cannot ride themselves')
    p.expect('ride.multiple', a, '/ride @a mount ProbeB', 'requires exactly one')
    p.expect('ride.vehicle', a, '/execute on vehicle if dimension overworld', 'Test passed, count: 1')
    p.expect('ride.passengers', a, '/execute on vehicle on passengers if entity @s[name=ProbeA]',
             'Test passed, count: 1')
    p.expect('ride.no passengers', a, '/execute on passengers run random value 1',
             'No online player for relation passengers')
    p.expect('ride.unsupported', a, '/execute on owner run random value 1', 'Expected on vehicle|passengers')
    p.check('ride.invalid operations keep original mount without duplicate packets',
            not decode_passengers(a.packets, st_a) and not decode_passengers(b.packets, st_b),
            (decode_passengers(a.packets, st_a), decode_passengers(b.packets, st_b)))
    st_a, st_b = len(a.packets), len(b.packets)
    p.expect('ride ProbeA dismount', a, '/ride @s dismount', 'Dismounted ProbeA')
    passengers(a, st_a, [])
    passengers(b, st_b, [])
    p.expect('ride.no vehicle', a, '/execute on vehicle run random value 1',
             'No online player for relation vehicle')
    p.expect('ride dismount when not riding', a, '/ride ProbeA dismount',
             'ProbeA is not riding anything')
    p.expect('ride mount self rejected', a, '/ride ProbeA mount ProbeA',
             'A player cannot ride themselves')
    p.expect('ride mount missing vehicle', a, '/ride ProbeA mount Nobody',
             'Player not found: Nobody')
    p.expect('nonop.ride', b, '/ride ProbeA mount ProbeB', 'do not have permission')


def probe_server_teleport_fall(p, a, b):
    """A server teleport between two solid surfaces must not charge the Y delta as a fall."""
    p.expect('teleport.fall.survival', a, '/gamemode survival ProbeB', 'Survival')
    p.expect('teleport.fall.before', a, '/execute if entity @e[type=player,name=ProbeB,gamemode=survival]',
             'Test passed, count: 1')
    p.expect('teleport.fall.platform', a, '/setblock 18 127 11 stone', 'Changed the block')
    old = tuple(b.pos[:3])
    for phase, y in (('up', 128), ('down', -59)):
        start = len(b.packets)
        p.expect('teleport.fall.' + phase, a, f'/tp ProbeB 18.5 {y} 11.5', 'Teleported ProbeB')
        arrived = wait_until(lambda: b.pos and tuple(b.pos[:3]) == (18.5, y, 11.5), 2.5)
        p.check('teleport.fall.packet_' + phase, arrived and 0x46 in pids_since(b, start), b.pos)
        time.sleep(0.25)
        damage = [pid for pid, body, _ in b.packets[start:]
                  if pid == 0x42 or (pid == 0x19 and fp.read_vi(body, 0)[0] == b.entity_id)]
        health = decode_set_health(b.packets, start)
        p.check('teleport.fall.no_damage_' + phase, not damage and all(v > 0 for v in health),
                (damage, health))
    p.expect('teleport.fall.after', a, '/execute if entity @e[type=player,name=ProbeB,gamemode=survival]',
             'Test passed, count: 1')
    p.expect('teleport.fall.restore', a, '/tp ProbeB ' + ' '.join(str(n) for n in old), 'Teleported ProbeB')
    p.expect('teleport.fall.cleanup', a, '/setblock 18 127 11 air', 'Changed the block')


def probe_positioned_teleport(p, a, b):
    """Validate the player's packet and server-side position/rotation, including the @s proxy."""
    def expect(label, line, text):
        p.expect('teleport.' + label, a, line, text)

    def sync(bot, start):
        for pid, body, _ in bot.packets[start:]:
            if pid == 0x46:
                _, off = fp.read_vi(body, 0)
                return (*struct.unpack_from('>ddd', body, off), *struct.unpack_from('>ff', body, off + 48))
        return None

    def check(label, bot, start, expected):
        actual = wait_until(lambda: sync(bot, start), 2.0)
        p.check('teleport.packet.' + label,
                actual is not None and all(abs(x - y) < 0.0001 for x, y in zip(actual, expected)), actual)

    old_a, old_b = tuple(a.pos[:3]), tuple(b.pos[:3])
    aa, bb = len(a.packets), len(b.packets)
    expect('cursor', '/execute positioned 8 -59 8 rotated 0 30 run teleport @s ^ ^2 ^2 ~120 ~20',
           'Teleported ProbeA to')
    y, z = -60 + 3 ** 0.5, 9 + 3 ** 0.5
    check('cursor', a, aa, (8, y, z, 120, 50))
    p.check('teleport.cursor.peer_unchanged', sync(b, bb) is None, sync(b, bb))
    expect('cursor.after', f'/execute positioned 8 {y} {z} if entity @s[distance=..0.01,y_rotation=120,x_rotation=50]',
           'Test passed, count: 1')
    aa = len(a.packets)
    expect('facing', '/execute positioned 3 -58 5 run tp @s ~2 ~-1 ~1 facing 6 -59 6',
           'Teleported ProbeA to 5, -59, 6')
    check('facing', a, aa, (5, -59, 6, -90, 0))
    bb = len(b.packets)
    expect('destination', '/tp @a[name=ProbeB] @s', 'Teleported ProbeB to ProbeA')
    check('destination', b, bb, (5, -59, 6, -90, 0))
    aa = len(a.packets)
    expect('entity', '/tp @s 5 -59 2 facing entity ProbeB feet', 'Teleported ProbeA to 5, -59, 2')
    check('entity', a, aa, (5, -59, 2, 0, 0))
    aa, bb = len(a.packets), len(b.packets)
    expect('both', '/execute store result score ProbeA spflag run tp @a[level=0..] 4 -59 4 390 -120',
           'Teleported 2 player(s) to 4, -59, 4')
    for name, bot, start in (('a', a, aa), ('b', b, bb)):
        check('both.' + name, bot, start, (4, -59, 4, 30, -90))
    expect('count', '/scoreboard players get ProbeA spflag', "Score for ProbeA on 'spflag' is 2")
    aa, bb = len(a.packets), len(b.packets)
    for label, args, failure in (('targets', '@a @a', 'Only one destination player'),
                                 ('bounds', '@a 30000000 80 3', 'Invalid position for teleport'),
                                 ('mixed', '@s ^1 ~ ^', 'Local coordinates'),
                                 ('angle', '@s 0 71 0 nan 30', 'Invalid rotation'),
                                 ('bad_anchor', '@a 3 71 4 facing entity @s wrong', 'Unknown anchor'),
                                 ('bad_face', '@a 3 71 4 facing entity @a feet', 'Only one destination')):
        expect('reject.' + label, '/tp ' + args, failure)
    p.expect('teleport.nonop', b, '/tp @a 3 71 4', 'do not have permission')
    p.check('teleport.reject.no_packets', sync(a, aa) is None and sync(b, bb) is None,
            (sync(a, aa), sync(b, bb)))
    for name, pos in (('ProbeA', old_a), ('ProbeB', old_b)):
        expect('restore.' + name, '/tp ' + name + ' ' + ' '.join(map(str, pos)) + ' 0 0',
               'Teleported ' + name + ' to')


def probe_owned_give(p, a, b):
    """Both clients share the initial spawn point. Only the second client owns the spills."""
    def expect(label, line, fragment):
        return p.expect('give.owner.' + label, a, line, fragment, 6.0)[0]

    expect('nearby', '/execute if entity @a[distance=..1]', 'Test passed, count: 2')
    expect('empty_a', '/clear ProbeA', 'Cleared the inventory of ProbeA')
    expect('empty_b', '/clear ProbeB', 'Cleared the inventory of ProbeB')
    expect('fill', '/give ProbeB stone 2304', 'Gave 2304 stone to ProbeB')
    expect('full', '/execute if items entity ProbeB container.* stone', 'Test passed, count: 2304')
    expect('bad_count', '/give ProbeB diamond_sword 101', 'Invalid amount: 101')
    start = len(a.packets)
    expect('sword', '/execute positioned 22 200 22 run give ProbeB '
           'diamond_sword[enchantments={"minecraft:sharpness":2}, custom_name="Owned Sword"]',
           'Gave 1 diamond_sword to ProbeB (1 dropped for owner)')
    expect('split', '/item give ProbeB apple 66', 'Gave 66 apple to ProbeB (66 dropped for owner)')
    expect('loot', '/loot give ProbeB loot minecraft:blocks/conduit', '[ProbeB] (1 dropped for owner)')
    time.sleep(1.1)
    entities = [ent for ent in decode_add_entities(a.packets, start) if ent[1] == 71]
    p.check('give.owner.four_entities', len(entities) == 4, entities)
    if b.pos is not None:
        p.check('give.owner.actual_origin', len(entities) == 4 and all(
            sum((ent[2 + i] - b.pos[i]) ** 2 for i in range(3)) < 4 for ent in entities),
            (b.pos, entities))
    expect('observer_empty', '/execute unless items entity ProbeA container.* *', 'Test passed, count: 1')
    expect('still_full', '/execute if items entity ProbeB container.* stone', 'Test passed, count: 2304')
    expect('no_armor', '/execute unless items entity ProbeB armor.* *', 'Test passed, count: 1')
    expect('no_offhand', '/execute unless items entity ProbeB offhand *', 'Test passed, count: 1')
    expect('make_room', '/clear ProbeB', 'Cleared the inventory of ProbeB')
    time.sleep(1.2)
    for name, expected in [('apple', 66), ('conduit', 1), ('diamond_sword', 1), ('*', 68)]:
        expect('retrieved.' + name, f'/execute if items entity ProbeB container.* {name}',
               'Test passed, count: ' + str(expected))
    expect('other_untouched', '/execute unless items entity ProbeA container.* *', 'Test passed, count: 1')
    reply = expect('sword.find', '/data get entity ProbeB Inventory[{id:"minecraft:diamond_sword"}].Slot',
                   'following entity data:')
    match = re.search(r'following entity data: (\d+)b', reply)
    if match:
        expect('sword.move', '/item replace entity ProbeB mainhand from entity ProbeB container.' + match.group(1),
               'Replaced mainhand of ProbeB')
        state = p.state('give.owner.hand', a, '/cmdstate hand ProbeB', 'HAND ProbeB')
        p.check('give.owner.enchantment_retained', 'item=diamond_sword' in state and 'sharpness:2' in state, state)
    else:
        p.check('give.owner.enchantment_retained', False, reply)
    expect('cleanup', '/clear ProbeB', 'Cleared the inventory of ProbeB')


def probe_stored_enchantments(p, a, barrel):
    def expect(label, cmd, reply):
        p.expect('item.books.' + label, a, cmd, reply)

    copied = f'/execute if items block {barrel} container.20 '
    book = 'enchanted_book[stored_enchantments={"minecraft:mending":2},custom_data={edition:3}]'
    expect('clear', '/clear ProbeB', 'Cleared the inventory of ProbeB')
    expect('give', '/give ProbeB ' + book, 'Gave 1 enchanted_book to ProbeB')
    expect('given', '/execute if items entity ProbeB hotbar.0 ' + book, 'Test passed, count: 1')
    expect('query', '/clear ProbeB enchanted_book[stored_enchantments~'
           '[{enchantments:mending,levels:{min:2,max:2}}]] 0', 'Found 1 matching item(s) on ProbeB')
    expect('inactive', '/execute unless items entity ProbeB container.* '
           'enchanted_book[enchantments~[{enchantments:mending}]]', 'Test passed')
    expect('copy', f'/item replace block {barrel} container.20 from entity ProbeB hotbar.0',
           'Replaced container.20')
    expect('copied', copied + book, 'Test passed, count: 1')
    expect('modify', f'/item modify block {barrel} container.20 featprobe:book', 'Modified 1 item(s)')
    expect('stored', copied + 'enchanted_book[stored_enchantments={mending:3},custom_data~{edition:3}]',
           'Test passed, count: 1')
    expect('source', '/execute if items entity ProbeB hotbar.0 ' + book, 'Test passed, count: 1')
    expect('remove', '/clear ProbeB enchanted_book[stored_enchantments={mending:2}]',
           'Cleared 1 item(s) from ProbeB')
    expect('legacy', f'/item replace block {barrel} container.20 with '
           'enchanted_book[enchantments={"minecraft:mending":1}]', 'Replaced container.20')
    expect('compat', copied + 'enchanted_book[stored_enchantments={mending:1}]', 'Test passed, count: 1')
    expect('upgrade', f'/item modify block {barrel} container.20 featprobe:book', 'Modified 1 item(s)')
    expect('upgraded', copied + 'enchanted_book[stored_enchantments={mending:2},'
           '!enchantments~[{enchantments:mending}]]', 'Test passed')
    expect('stack', f'/item replace block {barrel} container.20 with book 2', 'Replaced container.20')
    expect('stack_guard', f'/item modify block {barrel} container.20 featprobe:book', 'requires a single book')
    expect('intact', copied + 'book[count=2]', 'Test passed, count: 2')
    expect('cleanup', f'/item replace block {barrel} container.20 with air', 'Replaced container.20')


def probe_loot_sources(p, a, b):
    """A read-only mining source must use the sender's dimension, tools and block state."""
    def expect(label, cmd, text):
        return p.expect('loot.mine.' + label, a, cmd, text, 5)

    raw = '18 145 20'
    target = '19 145 20'
    stairs = 'waxed_weathered_cut_copper_stairs'
    for pos, material in [(raw, 'stone'), (target, 'barrel')]:
        expect('setup.' + material, f'/setblock {pos} {material}', 'Changed the block')
    p.expect('loot.mine.nonop', b, f'/loot give ProbeB mine {raw}', 'do not have permission')
    expect('plain', f'/loot insert {target} mine {raw}', 'Inserted 1 item stack(s) (1 item(s))')
    expect('cobble', f'/execute if items block {target} container.0 cobblestone', 'Test passed, count: 1')
    pick = 'diamond_pickaxe[enchantments={"minecraft:silk_touch":1}]'
    expect('silk', f'/loot replace block {target} container.1 mine {raw} {pick}', 'Replaced 1 slot(s)')
    expect('stone', f'/execute if items block {target} container.1 stone', 'Test passed, count: 1')
    expect('hand.setup', f'/item replace entity ProbeA weapon.offhand with {pick}', 'Replaced')
    expect('hand', f'/loot replace entity ProbeA weapon.mainhand mine {raw} offhand', 'Replaced 1 slot(s)')
    expect('hand.drop', '/execute if items entity ProbeA weapon.mainhand stone', 'Test passed, count: 1')
    expect('hand.intact', '/execute if items entity ProbeA weapon.offhand diamond_pickaxe[enchantments]',
           'Test passed, count: 1')
    expect('slab.setup', f'/setblock {raw} oak_slab[type=double]', 'Changed the block')
    expect('slab', f'/execute positioned {raw} run loot replace block ~1 ~ ~ container.2 mine ~ ~ ~',
           'Replaced 1 slot(s)')
    expect('slab.double', f'/execute if items block {target} container.2 oak_slab', 'Test passed, count: 2')
    expect('slab.intact', f'/execute if block {raw} oak_slab[type=double]', 'Test passed')
    expect('source.setup', f'/setblock {raw} {stairs}[facing=west]', 'Changed the block')
    expect('missing-tool', f'/loot give ProbeA mine {raw}', 'produced no items')
    expect('my-hand', '/item replace entity ProbeA weapon.mainhand with shears', 'Replaced')
    expect('my-hand.give', f'/loot give ProbeB mine {raw} mainhand', 'Gave 1 item stack(s) (3 item(s))')
    expect('my-hand.intact', '/execute if items entity ProbeA weapon.mainhand shears', 'Test passed, count: 1')
    expect('give.cleanup', '/clear ProbeB amethyst_shard 3', 'Cleared 3')
    expect('nether.load', '/execute in the_nether run forceload add 1 1', 'Force-loaded chunk')
    expect('nether.setup', f'/execute in the_nether run setblock {raw} {stairs}[facing=east]', 'Changed the block')
    expect('nether.wrong-facing', f'/execute in the_nether run loot give ProbeA mine {raw} shears',
           'produced no items')
    expect('nether.stone', f'/execute in the_nether run setblock {raw} stone', 'Changed the block')
    expect('nether.barrel', f'/execute in the_nether run setblock {target} barrel', 'Changed the block')
    expect('nether.local', f'/execute in the_nether positioned {raw} rotated 0 0 run loot insert ~1 ~ ~ mine ^ ^ ^',
           'Inserted 1 item stack(s)')
    expect('nether.drop', f'/execute in the_nether if items block {target} container.0 cobblestone',
           'Test passed, count: 1')
    expect('nether.release', '/execute in the_nether run forceload remove 1 1', 'Removed force-load')
    expect('root.source', f'/execute if block {raw} {stairs}[facing=west]', 'Test passed')
    expect('root.spawn', f'/loot spawn 4 120 4 mine {raw} shears', 'Dropped 1 item stack(s)')
    expect('cold', f'/loot replace block {target} container.0 mine 1000000 120 1000000 shears', 'not loaded')
    expect('cold.remains', '/execute unless loaded 1000000 120 1000000', 'Test passed')
    expect('unknown-tool', f'/loot replace block {target} container.0 mine {raw} no_such_tool', 'Unknown item')
    expect('extra', f'/loot insert {target} mine {raw} shears 2', 'Expected one mining tool')
    expect('invalid-hand', f'/loot insert {target} mine {raw} offhand junk', 'Only one mining tool')
    expect('unchanged', f'/execute if items block {target} container.0 cobblestone', 'Test passed, count: 1')
    expect('empty', '/loot give ProbeA mine 18 148 20', 'produced no items')
    expect('clear.main', '/item clear ProbeA mainhand', 'Cleared mainhand')
    expect('clear.off', '/item clear ProbeA offhand', 'Cleared offhand')
    probe_loot_insertion(p, a)


def probe_loot_insertion(p, a):
    """Preserve custom data, split one source stack, and drop only the excess."""
    def expect(label, cmd, text):
        return p.expect('loot.stack.' + label, a, cmd, text, 5)

    target = '20 145 20'
    expect('setup', f'/setblock {target} dispenser', 'Changed the block')
    def put(i, item):
        expect('put.' + str(i), f'/item replace block {target} container.{i} with {item}',
               'Replaced container.' + str(i))

    def check(label, slot, item, amount):
        expect(label, f'/execute if items block {target} container.{slot} {item}',
               'Test passed, count: ' + str(amount))

    put(0, 'pumpkin_seeds[custom_data={mark:7}] 11')
    put(1, 'pumpkin_seeds 62')
    insert = f'/loot insert {target} minecraft:carve/pumpkin'
    expect('insert', insert, 'Inserted 1 item stack(s) (4 item(s))')
    check('no-merge-tagged', 0, 'pumpkin_seeds[custom_data~{mark:7}]', 11)
    check('full', 1, 'pumpkin_seeds', 64)
    check('partial', 2, 'pumpkin_seeds', 2)
    expect('again', insert, 'Inserted 1 item stack(s) (4 item(s))')
    check('merged', 2, 'pumpkin_seeds', 6)
    for i in range(3, 9):
        put(i, 'stone 64')
    expect('near-full', f'/item replace block {target} container.2 with pumpkin_seeds 63',
           'Replaced container.2')
    before = len(a.packets)
    expect('overflow', insert, 'dropped 1 overflow stack(s) (3 item(s))')

    def overflow_packets():
        ids = {eid for eid, kind, x, y, z in decode_add_entities(a.packets, before)
               if kind == 71 and abs(x - 20.5) < 1 and abs(z - 20.5) < 1 and 143 < y < 147}
        drops = []
        for packet, body, _ in a.packets[before:]:
            if packet != 0x61:
                continue
            eid, off = fp.read_vi(body)
            if eid not in ids or body[off] != 8:
                continue
            _, off = fp.read_vi(body, off + 1)
            amount, off = fp.read_vi(body, off)
            item, _ = fp.read_vi(body, off)
            drops.append((item, amount))
        return drops

    spilled = wait_until(overflow_packets, 3.0)
    p.check('loot.stack.overflow-wire', spilled == [(fp.item_id('PUMPKIN_SEEDS'), 3)], spilled)
    check('overflow-full', 2, 'pumpkin_seeds', 64)
    check('overflow-tagged', 0, 'pumpkin_seeds[custom_data~{mark:7}]', 11)
    expect('overflow-all', insert, 'dropped 1 overflow stack(s) (4 item(s))')
    check('overflow-total', '*', 'pumpkin_seeds', 139)


def probe_ender_slots(p, a, b):
    """Personal slots use player storage across dimensions, including component predicates and NBT."""
    def expect(label, cmd, text):
        return p.expect('ender.slots.' + label, a, cmd, text, 5)

    def apples(label, who, count):
        expect(label, '/execute if items entity ' + who + ' enderchest.* apple[custom_data~{v:7}]',
               'Test passed, count: ' + str(count))

    p.expect('ender.slots.nonop', b, '/item clear ProbeA enderchest.0', 'do not have permission')
    expect('put', '/item replace entity ProbeA enderchest.0 with apple[custom_data={v:7}] 3',
           'Replaced enderchest.0')
    apples('owner', 'ProbeA', 3)
    expect('private', '/execute unless items entity ProbeB enderchest.* apple', 'Test passed')
    expect('separate', '/execute unless items entity ProbeA container.* apple[custom_data~{v:7}]', 'Test passed')
    expect('copy', '/item replace entity ProbeB enderchest.26 from entity ProbeA enderchest.0',
           'Replaced enderchest.26')
    expect('modifier', '/item modify entity ProbeB enderchest.26 featprobe:add', 'Modified 1 item(s)')
    apples('copy-after', 'ProbeB', 7)
    apples('original-after', 'ProbeA', 3)
    apples('sum', '@a', 10)
    expect('remote', '/execute in the_end positioned 2 80 2 if items entity @s enderchest.0 apple',
           'Test passed, count: 3')
    expect('read', '/data get entity ProbeB EnderItems[{Slot:26b}].count', 'following entity data: 7')
    expect('read-component', '/data get entity ProbeB EnderItems[0].components."minecraft:custom_data".v',
           'following entity data: 7')
    expect('match', '/execute if data entity ProbeB EnderItems[{Slot:26b,id:"minecraft:apple",count:7}]',
           'Test passed, count: 1')
    expect('extract', '/data modify storage featprobe:ender items set from entity ProbeA EnderItems',
           'Modified storage featprobe:ender')
    expect('read-only', '/data remove entity ProbeA EnderItems[0]', 'Unable to modify player data')
    expect('raw-number', '/item clear ProbeA 200', 'Unknown item slot')
    expect('invalid', '/item clear ProbeB enderchest.27', 'Unknown item slot')
    expect('overflow', '/loot replace entity ProbeB enderchest.26 2 loot minecraft:carve/pumpkin',
           'Slot range out of bounds')
    apples('overflow-unchanged', 'ProbeB', 7)
    expect('loot', '/loot replace entity ProbeB enderchest.25 2 loot minecraft:carve/pumpkin',
           'Replaced 2 slot(s)')
    expect('loot-count', '/execute if items entity ProbeB enderchest.25 pumpkin_seeds', 'Test passed, count: 4')
    expect('loot-tail', '/execute unless items entity ProbeB enderchest.26 *', 'Test passed')
    expect('block', '/item replace block 19 145 20 container.9 from entity ProbeA enderchest.0',
           'Replaced container.9')
    expect('from-block', '/item replace entity ProbeB enderchest.3 from block 19 145 20 container.9',
           'Replaced enderchest.3')
    apples('round-trip', 'ProbeB', 3)
    expect('cleanup.a', '/item clear ProbeA enderchest.0', 'Cleared enderchest.0')
    expect('cleanup.b', '/item clear ProbeB enderchest.3', 'Cleared enderchest.3')
    expect('cleanup.loot', '/item clear ProbeB enderchest.25', 'Cleared enderchest.25')
    expect('clean', '/execute unless items entity @a enderchest.* *', 'Test passed')
    expect('independent', '/data get storage featprobe:ender items[0].count', 'following contents: 3')
    expect('cleanup.storage', '/data remove storage featprobe:ender items', 'Modified storage featprobe:ender')


def probe_live_entities(p, a, b):
    """Read the same living entities and dropped items exposed by the loaded-world API."""
    def expect(label, cmd, text):
        return p.expect('query.entity.' + label, a, cmd, text, 4)

    def wire_id(start, eid):
        for pid, body, _ in a.packets[start:]:
            if pid == 0x01:
                entity, offset = fp.read_vi(body)
                if entity == eid:
                    return str(uuid.UUID(bytes=body[offset:offset + 16]))
        return None

    cow = '@e[type=cow,x=9.5,y=150,z=24.5,distance=..2]'
    near = '@n[type=minecraft:cow,x=9.5,y=150,z=24.5]'
    remote = '/execute in the_nether run '
    p.expect('query.entity.acl', b, '/data get entity @n[type=cow] Health', 'do not have permission')
    expect('load', remote + 'forceload add 0 1', 'Force-loaded chunk')
    for scope, prefix in [('world', '/'), ('nether', remote)]:
        expect(scope + '.cage', prefix + 'fill 8 149 23 10 152 25 glass hollow', 'Successfully filled')
        line, start = expect(scope + '.summon', prefix + 'summon cow 9.5 150 24.5', 'Summoned new')
        if scope == 'world':
            marker = re.search(r'network entity id (\d+)', line)
            visible = wait_until(lambda: wire_id(start, int(marker[1])), 4) if marker else None
            p.check('query.entity.wire', bool(visible), (line, visible))
            if visible:
                expect('uuid', '/data get entity ' + visible + ' id', '"minecraft:cow"')
    expect('world', f'/execute if entity {cow}', 'Test passed, count: 1')
    expect('nether', f'/execute in the_nether if entity {cow}', 'Test passed, count: 1')
    expect('end', f'/execute in the_end unless entity {cow}', 'Test passed')
    expect('nether.dim', remote + f'data get entity {near} Dimension', '"minecraft:the_nether"')
    expect('world.dim', f'/data get entity {near} Dimension', '"minecraft:overworld"')
    expect('health', f'/data get entity {cow} Health 2', 'after scale factor of 2.00 is 20')
    expect('motion', f'/execute if data entity {cow} Motion[]', 'Test passed, count: 3')
    expect('rotation', f'/execute if data entity {cow} Rotation[]', 'Test passed, count: 2')
    expect('closest', '/execute positioned 9.5 150 24.5 if data entity @n id', 'Test passed, count: 1')
    expect('box', '/execute if entity @e[type=cow,x=9,y=150,z=24,dx=0,dy=0,dz=0]', 'Test passed, count: 1')
    expect('negated', '/execute positioned 9.5 150 24.5 if entity @e[type=!player,type=!item,distance=..1]',
           'Test passed, count: 1')
    expect('copy', f'/data modify storage featprobe:live pos set from entity {cow} Pos',
           'Modified storage featprobe:live')
    expect('pos', '/execute if data storage featprobe:live pos[]', 'Test passed, count: 3')
    expect('protected', f'/data remove entity {cow} Health', 'Unable to modify entity data')
    expect('unchanged', f'/execute if data entity {cow} Health', 'Test passed, count: 1')
    expect('invalid', '/execute if entity @e[type=non_existing_entity]', 'Unknown entity type')
    expect('duplicate', '/execute if entity @e[type=cow,type=player]', 'duplicate type')
    expect('player-only', f'/item clear {cow} offhand', 'Invalid player selector')
    expect('fork-isolation', '/execute if entity @e[limit=1] run item clear @e[limit=1] mainhand',
           'Invalid player selector')
    expect('cleanup', '/data remove storage featprobe:live pos', 'Modified storage featprobe:live')
    expect('loot.container', '/setblock 9 150 27 barrel', 'Changed the block')
    expect('loot.no-tool', f'/loot replace block 9 150 27 container.0 kill {cow}', 'Replaced 1 slot(s)')
    expect('loot.player', '/execute if items block 9 150 27 container.0 leather', 'Test passed, count: 1')
    sword = 'diamond_sword[enchantments={"minecraft:looting":2,"minecraft:fire_aspect":1}]'
    expect('loot.equip', '/item replace entity ProbeA weapon.mainhand with ' + sword, 'Replaced weapon.mainhand')
    expect('loot.enchanted', f'/loot replace block 9 150 27 container.1 kill {cow}', 'Replaced 3 slot(s)')
    expect('loot.multiplier', '/execute if items block 9 150 27 container.1 leather', 'Test passed, count: 3')
    expect('loot.looting', '/execute if items block 9 150 27 container.2 diamond', 'Test passed, count: 1')
    expect('loot.smelts', '/execute if items block 9 150 27 container.3 cooked_beef', 'Test passed, count: 1')
    expect('loot.remote', remote + f'loot give ProbeB kill {near}', 'Gave 3 item stack(s) (5 item(s))')
    expect('loot.not-dead', f'/data get entity {cow} Health 2', 'after scale factor of 2.00 is 20')
    expect('loot.intact', '/execute if items entity @s weapon.mainhand ' + sword, 'Test passed, count: 1')
    expect('loot.duplicate', '/loot give ProbeA kill @e[type=cow]', 'requires exactly one target')
    expect('loot.unsupported', '/loot give ProbeA kill ProbeB', 'Entity has no kill loot table')
    expect('loot.unknown', '/loot give ProbeA kill Nobody', 'No entity was found')
    expect('loot.cleanup', '/item clear ProbeA mainhand', 'Cleared mainhand')
    for material, count in (('leather', 3), ('diamond', 1), ('cooked_beef', 1)):
        expect('loot.cleanup.' + material, f'/clear ProbeB {material} {count}', f'Cleared {count}')
    expect('release', remote + 'forceload remove 0 1', 'Removed force-load')
    expect('drop.cage', '/fill 12 149 23 14 152 25 glass hollow', 'Successfully filled')
    expect('drop', '/loot spawn 13 150 24 loot minecraft:carve/pumpkin', 'Dropped 1 item stack(s)')
    item = '@e[type=item,x=13.5,y=150,z=24.5,distance=..2]'
    expect('drop.find', '/execute if entity ' + item, 'Test passed, count: 1')
    expect('drop.key', '/data get entity ' + item + ' Item.id', '"minecraft:pumpkin_seeds"')
    expect('drop.count', '/data get entity ' + item + ' Item.count', 'following entity data: 4')
    expect('drop.age', '/execute if data entity ' + item + ' Age', 'Test passed, count: 1')
    expect('drop.other', '/execute in the_nether unless entity ' + item, 'Test passed')
    expect('drop.kill', '/loot give ProbeB kill ' + item, 'Entity has no kill loot table')


def probe_fishing_loot(p, a, b):
    def expect(label, cmd, text):
        return p.expect('loot.fish.' + label, a, cmd, text, 4)

    source = '7 145 20'
    target = '8 145 20'
    fish = f'fish featprobe:catch {source}'
    rod = 'fishing_rod[enchantments={"minecraft:luck_of_the_sea":2}]'
    slot = f'/execute if items block {target} container.'
    expect('setup', f'/setblock {source} gold_block', 'Changed the block')
    expect('barrel', f'/setblock {target} barrel', 'Changed the block')
    p.expect('loot.fish.nonop', b, f'/loot insert {target} {fish} {rod}', 'do not have permission')
    expect('no-tool', f'/loot insert {target} {fish}', 'produced no items')
    expect('unenchanted', f'/loot insert {target} {fish} fishing_rod', 'produced no items')
    expect('wrong-block', f'/loot insert {target} fish featprobe:catch {target} {rod}', 'produced no items')
    expect('put-rod', f'/item replace entity ProbeA offhand with {rod}', 'Replaced offhand')
    expect('insert', f'/execute positioned {source} run loot insert ~1 ~ ~ fish featprobe:catch ~ ~ ~ offhand',
           'Inserted 4 item stack(s) (7 item(s))')
    expect('damage', slot + '0 fishing_rod[damage=32]', 'Test passed, count: 1')
    expect('potion', slot + '1 potion[potion_contents={potion:"minecraft:water"}]', 'Test passed, count: 1')
    expect('custom', slot + '2 apple[custom_data~{catch:19}]', 'Test passed, count: 4')
    expect('stored', slot + '3 enchanted_book[stored_enchantments={mending:2}]', 'Test passed, count: 1')
    expect('tool', '/execute if items entity ProbeA offhand ' + rod, 'Test passed, count: 1')
    expect('merge', f'/loot insert {target} loot featprobe:apple', 'Inserted 1 item stack(s) (4 item(s))')
    expect('merged', slot + '2 apple[custom_data~{catch:19}]', 'Test passed, count: 8')
    expect('separate', f'/loot insert {target} loot featprobe:different', 'Inserted 1 item stack(s) (1 item(s))')
    expect('different', slot + '4 apple[custom_data~{catch:22}]', 'Test passed, count: 1')
    expect('replace', f'/loot replace block {target} container.5 {fish} {rod}', 'Replaced 4 slot(s)')
    expect('copied', slot + '6 potion[potion_contents={potion:"minecraft:water"}]', 'Test passed, count: 1')
    expect('give', f'/loot give ProbeB {fish} offhand', 'Gave 4 item stack(s) (7 item(s))')
    expect('give.apple', '/execute if items entity ProbeB container.* apple[custom_data~{catch:19}]',
           'Test passed, count: 4')
    expect('give.book', '/execute if items entity ProbeB container.* enchanted_book[stored_enchantments={mending:2}]',
           'Test passed, count: 1')
    expect('give.clear', '/clear ProbeB', 'Cleared the inventory')
    expect('bad', f'/loot replace block {target} container.1 loot featprobe:invalid',
           'Invalid or unsupported item components')
    expect('oversize', f'/loot replace block {target} container.1 loot featprobe:oversize', 'more than 512')
    expect('roll-limit', f'/loot replace block {target} container.1 loot featprobe:many_rolls', 'work limit exceeded')
    expect('intact', slot + '1 potion[potion_contents={potion:"minecraft:water"}]', 'Test passed, count: 1')
    expect('empty', f'/loot insert {target} loot featprobe:empty', 'produced no items')
    expect('filter', f'/loot insert {target} loot featprobe:weighted', 'Inserted 3 item stack(s) (3 item(s))')
    expect('filter.result', slot + '9 flint', 'Test passed, count: 3')
    expect('unloaded', f'/loot insert {target} fish featprobe:apple 1000000 80 1000000', 'not loaded')
    expect('unloaded.still', '/execute unless loaded 1000000 80 1000000', 'Test passed')
    for i, table in enumerate(('gameplay/fishing', 'gameplay/fishing/fish', 'gameplay/fishing/junk')):
        expect('preset.' + str(i), f'/loot replace block {target} container.{10 + i} fish minecraft:{table} '
               + source + ' offhand', 'Replaced 1 slot(s)')
    write = f'/loot replace block {target} container.'
    for table, reason in (('overflow', 'count out of range'), ('many_checks', 'work limit exceeded'),
                          ('trial_limit', 'work limit exceeded'), ('bad_bounds', 'max < min')):
        expect('reject.' + table, write + '1 loot featprobe:' + table, reason)
    expect('atomic', slot + '1 potion[potion_contents={potion:"minecraft:water"}]', 'Test passed, count: 1')
    full = 'fishing_rod[enchantments={luck_of_the_sea:2,lure:1}]'
    for name, tool in (('first', rod), ('second', 'fishing_rod[enchantments={lure:1}]'),
                       ('level', 'fishing_rod[enchantments={luck_of_the_sea:3,lure:1}]')):
        expect('needs-both.' + name, f'/loot insert {target} fish featprobe:both {source} {tool}', 'produced no items')
    expect('both', write + f'13 fish featprobe:both {source} {full}', 'Replaced 1 slot(s)')
    expect('both.bone', slot + '13 bone', 'Test passed, count: 1')
    expect('crop', write + f'14 fish featprobe:crop {source} diamond_hoe[enchantments={{fortune:3}}]',
           'Replaced 1 slot(s)')
    expect('crop.amount', slot + '14 carrot', 'Test passed, count: 6')
    expect('cooked', write + '15 loot featprobe:smelt', 'Replaced 3 slot(s)')
    for i, item in enumerate(('cooked_cod', 'charcoal', 'bedrock')):
        expect('cooked.' + item, slot + f'{15 + i} {item}', 'Test passed, count: 4')
    expect('layer', write + '18 loot featprobe:layers', 'Replaced 2 slot(s)')
    for i in (18, 19):
        expect('layer.' + str(i), slot + f'{i} apple[custom_data~{{catch:19}}]', 'Test passed, count: 7')
    expect('enchants', write + '20 loot featprobe:enchants', 'Replaced 5 slot(s)')
    samples = ('enchanted_book[stored_enchantments={mending:1}]',
               'fishing_rod[damage=32,enchantments={unbreaking:3}]',
               'stone[enchantments={}]', 'stone[enchantments={mending:1}]',
               'enchanted_book[stored_enchantments={silk_touch:1}]')
    for i, sample in enumerate(samples):
        expect('enchant.' + str(i), slot + f'{20 + i} {sample}', 'Test passed, count: 1')
    for table, reason in (('cycle_tag', 'Cyclic enchantment tag'), ('bad_tag', 'Unknown enchantment'),
                          ('bad_level', 'Invalid enchantment level')):
        expect('reject.' + table, write + '20 loot featprobe:' + table, reason)
    expect('enchant.intact', slot + '20 ' + samples[0], 'Test passed, count: 1')
    for i, (base, modifier, expected) in enumerate((
            ('book', 'roll_book', samples[0]), ('fishing_rod[damage=32]', 'roll_rod', samples[1]))):
        place = f'block {target} container.{25 + i}'
        expect('enchant.prepare.' + str(i), f'/item replace {place} with {base}', 'Replaced')
        expect('enchant.modify.' + str(i), f'/item modify {place} featprobe:{modifier}', 'Modified 1 item(s)')
        expect('enchant.read.' + str(i), slot + f'{25 + i} {expected}', 'Test passed, count: 1')
    expect('enchant.loop', f'/item modify block {target} container.25 featprobe:roll_cycle', 'Cyclic enchantment tag')
    expect('enchant.no-write', slot + '25 ' + samples[0], 'Test passed, count: 1')
    for i in range(4):
        expect('treasure.' + str(i), write + f'26 fish minecraft:gameplay/fishing/treasure {source} offhand',
               'Replaced 1 slot(s)')
    expect('hand-error', f'/loot insert {target} {fish} offhand junk', 'Only one fishing tool is allowed')
    expect('clear', '/item clear ProbeA offhand', 'Cleared offhand')
    expect('spawn.cage', '/fill 2 145 20 6 149 24 glass hollow', 'Successfully filled')
    area = '@e[type=item,x=4,y=146,z=22,distance=..3]'

    def check_drop(label, command, expected):
        starts = [len(bot.packets) for bot in (a, b)]
        expect('spawn.' + label, command, 'Dropped 1 item stack(s)')
        for name, bot, start in zip(('source', 'observer'), (a, b), starts):
            def additions():
                return [(x, y, z) for _, et, x, y, z in decode_add_entities(bot.packets, start)
                        if et == 71 and 2 < x < 6 and 145 <= y < 149 and 20 < z < 24]
            actual = wait_until(additions, 2.0) or []
            # AddEntity can first reach a viewer immediately after the physics step.
            # Gravity moves a fresh stack by 0.04 before drag scales its next velocity.
            x, y, z = expected
            p.check(f'loot.fish.spawn.{label}.{name}', len(actual) == 1 and
                    abs(actual[0][0] - x) < 1e-5 and abs(actual[0][2] - z) < 1e-5 and
                    any(abs(actual[0][1] - y + dy) < 1e-5 for dy in (0, 0.04)), (actual, expected))

    check_drop('decimal', '/loot spawn 3.75 146.25 22.2 loot featprobe:apple', (3.75, 146.25, 22.2))
    expect('spawn.components', f'/data get entity {area} Item.components."minecraft:custom_data".catch',
           'following entity data: 19')
    expect('spawn.count', f'/data get entity {area} Item.count', 'following entity data: 4')
    check_drop('local', '/execute positioned 4.25 147.5 22.75 rotated 0 0 run loot spawn '
               '^0.25 ^0.1 ^0.1 loot minecraft:blocks/conduit', (4.5, 147.6, 22.85))
    check_drop('relative', '/execute positioned 4.125 147 22.375 run loot spawn '
               '~1 ~0.25 ~-0.5 loot minecraft:carve/pumpkin', (5.125, 147.25, 21.875))
    check_drop('integer', '/loot spawn 3 147 21 loot featprobe:different', (3.5, 147, 21.5))
    for i, (pos, reason) in enumerate((('NaN 146 22', 'Invalid coordinates'),
                                       ('3 146 -Infinity', 'Invalid coordinates'),
                                       ('1e100 146 22', 'out of this world'),
                                       ('^ ~ ~', 'Local coordinates'))):
        expect('spawn.refuse.' + str(i), f'/loot spawn {pos} loot featprobe:apple', reason)
    expect('spawn.no-extra', f'/execute if entity {area}', 'Test passed, count: 4')
    expect('trident.put', '/item replace entity ProbeB mainhand with trident', 'Replaced mainhand')
    expect('trident.loyalty', '/enchant ProbeB loyalty 3', 'Applied enchantment')
    expect('trident.channeling', '/enchant ProbeB channeling', 'Applied enchantment')
    expect('trident.block', '/enchant ProbeB riptide', 'cannot support that enchantment')
    expect('trident.verify', '/execute if items entity ProbeB mainhand '
           'trident[enchantments={loyalty:3,channeling:1}]', 'Test passed, count: 1')
    expect('trident.fresh', '/item replace entity ProbeB mainhand with trident[enchantments={riptide:2}]',
           'Replaced mainhand')
    for other in ('loyalty', 'channeling'):
        expect('trident.conflict.' + other, '/enchant ProbeB ' + other, 'cannot support that enchantment')
    expect('trident.clean', '/item clear ProbeB mainhand', 'Cleared mainhand')


def probe_item_transfers(p, a, b):
    """Copy both plain and enchanted stacks across live inventories, including native vetoes."""
    def result(label, cmd, expected):
        p.expect('item.transfer.' + label, a, cmd, expected)

    def read_slot(label, pos, index, item, amount):
        result(label, f'/data get block {pos} Items[{{Slot:{index}b}}]',
               f'{{Slot:{index}b,id:"minecraft:{item}",count:{amount}}}')

    def empty(label, pos, slot):
        result(label, f'/execute unless items block {pos} container.{slot} *', 'Test passed, count: 1')

    def hand(label, name, expected):
        value = p.state('item.transfer.' + label, a, '/cmdstate hand ' + name, 'HAND ' + name)
        p.check('item.transfer.' + label + '.content', all(text in value for text in expected), value)

    chest, barrel, brewing = '24 143 52', '26 143 52', '28 143 52'
    for block, pos in (('chest', chest), ('barrel', barrel), ('brewing_stand', brewing)):
        result(block + '.place', f'/setblock {pos} {block}', 'Changed the block')
    p.expect('item.transfer.nonop', b, f'/item replace block {chest} container.0 with stone 6',
             'do not have permission')
    empty('nonop.no_write', chest, 0)
    pair = '30 143 52'
    result('compare.setup', f'/setblock {pair} barrel', 'Changed the block')
    same = f'/execute if blocks {pair} {pair} {barrel} all'
    result('compare.same', same, 'Test passed, count: 1')
    result('compare.put', f'/item replace block {pair} container.0 with apple[custom_data={{v:2}}]',
           'Replaced container.0')
    result('compare.different', same, 'Condition failed: if blocks')
    result('compare.other', f'/item replace block {barrel} container.0 with apple[custom_data={{v:2b}}]',
           'Replaced container.0')
    result('compare.typed', same, 'Condition failed: if blocks')
    result('compare.copy', f'/item replace block {barrel} container.0 from block {pair} container.0',
           'Replaced container.0')
    result('compare.matched_copy', same, 'Test passed, count: 1')
    result('compare.bounds', '/execute if blocks 0 143 0 17 145 2 2147483647 143 0',
           'position is out of this world')
    result('compare.max', '/execute if blocks 0 256 0 31 287 31 0 288 0 all', 'Test passed, count: 32768')
    result('compare.too_large', '/execute if blocks 0 256 0 31 288 31 0 288 0 all', 'area too large')
    result('compare.clean', f'/item replace block {barrel} container.0 with air', 'Replaced container.0')
    result('with', f'/item replace block {chest} container.0 with apple 13',
           'Replaced container.0 of block 24, 143, 52 with 13 apple')
    read_slot('with.state', chest, 0, 'apple', 13)
    result('positioned', '/execute positioned 24 143 52 run item replace block ~ ~ ~ container.26'
           ' with minecraft:bread 4', 'Replaced container.26 of block 24, 143, 52 with 4 bread')
    read_slot('positioned.last', chest, 26, 'bread', 4)
    result('same_container', f'/item replace block {chest} container.1 from block {chest} container.0',
           'Replaced container.1 of block 24, 143, 52 with container.0 of block 24, 143, 52')
    read_slot('same_container.source', chest, 0, 'apple', 13)
    read_slot('same_container.dest', chest, 1, 'apple', 13)
    result('copy.cross', f'/item replace block {barrel} container.4 from block {chest} container.26',
           'Replaced container.4 of block 26, 143, 52 with container.26 of block 24, 143, 52')
    read_slot('copy.cross.state', barrel, 4, 'bread', 4)
    result('clear.air', f'/item replace block {chest} container.26 with minecraft:air',
           'Replaced container.26 of block 24, 143, 52 with air')
    empty('clear.air.state', chest, 26)
    result('copy.empty', f'/item replace block {barrel} container.4 from block {chest} container.26',
           'Replaced container.4 of block 26, 143, 52')
    empty('copy.empty.state', barrel, 4)
    for label, suffix, message in (
            ('unknown', 'with no_such_item_xyz', 'Unknown item: no_such_item_xyz'),
            ('non_item', 'with water', 'Unknown item: water'),
            ('over_stack', 'with diamond_sword 2', 'Invalid amount: 2'),
            ('under_stack', 'with apple 0', 'Invalid amount: 0'),
            ('bad_amount', 'with apple NaN', 'Invalid amount: NaN'),
            ('multi_source', 'from entity @a mainhand', 'Only one source player is allowed'),
            ('bad_slot', f'from block {barrel} container.27', 'Invalid container slot: 27'),
            ('no_source', 'from entity Nobody mainhand', 'Player not found: Nobody'),
            ('missing', 'from block 29 143 52 container.0', 'The target block is not a block entity'),
            ('unloaded', 'from block 8192 143 52 container.0', 'That position is not loaded'),
            ('height', 'from block 22 320 52 container.0', 'That position is out of this world!'),
            ('extra', 'with apple 3 leftovers', 'Usage: /item')):
        result('reject.' + label, f'/item replace block {chest} container.0 {suffix}', message)
    read_slot('reject.original', chest, 0, 'apple', 13)
    result('reject.target_slot', f'/item replace block {barrel} container.27 with apple',
           'Invalid container slot: 27')
    result('reject.fuel', f'/item replace block {brewing} container.4 from block {chest} container.0',
           'Container rejected slot update')
    empty('reject.fuel.empty', brewing, 4)
    result('fuel', f'/item replace block {brewing} container.4 with blaze_powder 3',
           'Replaced container.4 of block 28, 143, 52 with 3 blaze_powder')
    # A brewing stand consumes one powder on its next tick to charge 20 uses.
    result('fuel.charged', f'/data get block {brewing} Fuel', 'has the following block data: 20')
    read_slot('fuel.state', brewing, 4, 'blaze_powder', 2)
    result('multi.score', '/scoreboard objectives add itemxfer dummy', "Added objective 'itemxfer'")
    result('multi.copy', '/execute store result score ProbeA itemxfer run item replace entity @a'
           f' offhand from block {chest} container.0', 'Replaced offhand of 2 players')
    result('multi.result', '/scoreboard players get ProbeA itemxfer', "Score for ProbeA on 'itemxfer' is 2")
    for name in ('ProbeA', 'ProbeB'):
        result('multi.offhand.' + name, f'/execute if items entity {name} weapon.offhand apple',
               'Test passed, count: 13')
        result('multi.cleanup.' + name, f'/item clear {name} offhand', f'Cleared offhand of {name}')
    result('multi.score_cleanup', '/scoreboard objectives remove itemxfer',
           "Removed objective 'itemxfer'")

    result('sword', '/item replace entity @s mainhand with diamond_sword',
           'Replaced mainhand of ProbeA with 1 diamond_sword')
    result('enchant', '/enchant ProbeA sharpness 2', "Applied enchantment sharpness II to ProbeA's item")
    result('player_to_block', f'/item replace block {chest} container.5 from entity ProbeA weapon.mainhand',
           'Replaced container.5 of block 24, 143, 52 with weapon.mainhand of ProbeA')
    result('block_to_block', f'/item replace block {barrel} container.9 from block {chest} container.5',
           'Replaced container.9 of block 26, 143, 52 with container.5 of block 24, 143, 52')
    result('source_clear', '/item clear ProbeA mainhand', 'Cleared mainhand of ProbeA')
    result('block_to_player', f'/item replace entity ProbeB mainhand from block {barrel} container.9',
           'Replaced mainhand of ProbeB with container.9 of block 26, 143, 52')
    hand('round_trip', 'ProbeB', ('item=diamond_sword', 'count=1', 'sharpness:2'))
    result('copy_enchant', '/enchant ProbeB unbreaking 2', "Applied enchantment unbreaking II to ProbeB's item")
    result('original', f'/item replace entity ProbeA mainhand from block {chest} container.5',
           'Replaced mainhand of ProbeA with container.5 of block 24, 143, 52')
    original = p.state('item.transfer.original.hand', a, '/cmdstate hand ProbeA', 'HAND ProbeA')
    p.check('item.transfer.no_alias', 'sharpness:2' in original and 'unbreaking' not in original, original)
    result('clear_empty_player', f'/item replace block {barrel} container.9 from entity @s offhand',
           'Replaced container.9 of block 26, 143, 52 with offhand of ProbeA')
    empty('clear_empty_player.state', barrel, 9)
    result('clear_empty_block', f'/item replace entity ProbeB mainhand from block {barrel} container.9',
           'Replaced mainhand of ProbeB with container.9 of block 26, 143, 52')
    hand('clear_empty_block.state', 'ProbeB', ('empty',))
    result('clear_source', '/item clear ProbeA mainhand', 'Cleared mainhand of ProbeA')

    probe_stored_enchantments(p, a, barrel)
    result('modify.ready', f'/item replace block {barrel} container.12 with apple 7',
           'Replaced container.12 of block 26, 143, 52 with 7 apple')
    result('modify.sequence', f'/item modify block {barrel} container.12 featprobe:cap',
           'Modified 1 item(s) in container.12 of block 26, 143, 52 using featprobe:cap')
    read_slot('modify.sequence.bounded', barrel, 12, 'apple', 9)
    for name, expected in (
            ('cap', 'No items were modified'),
            ('guarded', 'No items were modified'),
            ('unknown', 'Unknown item modifier'),
            ('cycle', 'Cyclic item modifier reference'),
            ('bad_condition', 'Unsupported item modifier condition'),
            ('bad_function', 'Unsupported item modifier function'),
            ('bad_payload', 'Invalid or unsupported item components'),
            ('too_many', 'Item modifier expansion limit exceeded')):
        result('modify.reject.' + name, f'/item modify block {barrel} container.12 featprobe:{name}', expected)
    read_slot('modify.reject.intact', barrel, 12, 'apple', 9)
    result('modify.copy', f'/item replace block {chest} container.8 from block {barrel}'
           ' container.12 featprobe:add', 'Replaced container.8 of block 24, 143, 52')
    read_slot('modify.copy.new_count', chest, 8, 'apple', 13)
    read_slot('modify.copy.source', barrel, 12, 'apple', 9)
    result('modify.set_item', f'/item modify block {chest} container.8 featprobe:bread',
           'Modified 1 item(s)')
    read_slot('modify.set_item.result', chest, 8, 'bread', 13)
    result('modify.clear', f'/item modify block {chest} container.8 featprobe:zero', 'Modified 1 item(s)')
    empty('modify.clear.state', chest, 8)
    result('modify.empty', f'/item modify block {chest} container.8 featprobe:add', 'No items were modified')

    result('component.sword', '/item replace entity ProbeA mainhand with '
           'diamond_sword[enchantments={"minecraft:sharpness":1},damage=4]',
           'Replaced mainhand of ProbeA with 1 diamond_sword')
    hand('component.sword.state', 'ProbeA', ('item=diamond_sword', 'sharpness:1'))
    result('component.invalid', '/item replace entity ProbeA mainhand with '
           'diamond_sword[unsupported_component=1]', 'Invalid or unsupported item components')
    result('component.duplicate', '/item replace entity ProbeA mainhand with '
           'stone[custom_name="x",minecraft:custom_name="y"]', 'Duplicate item component')
    result('component.unsuitable_target', '/item replace entity ProbeB mainhand with stone',
           'Replaced mainhand of ProbeB with 1 stone')
    result('modify.multi.preflight', '/item modify entity @a mainhand featprobe:gear',
           'Item does not have durability')
    hand('modify.multi.original', 'ProbeA', ('item=diamond_sword', 'sharpness:1'))
    hand('modify.multi.other', 'ProbeB', ('item=stone', 'count=1'))
    result('modify.copy_to_block', f'/item replace block {barrel} container.16 from entity @s mainhand'
           ' featprobe:gear', 'Replaced container.16 of block 26, 143, 52')
    hand('modify.copy_to_block.source', 'ProbeA', ('item=diamond_sword', 'sharpness:1'))
    result('modify.rename_block', f'/item modify block {barrel} container.16 featprobe:rename',
           'Modified 1 item(s)')
    result('modify.copy_to_player', f'/item replace entity ProbeB mainhand from block {barrel}'
           ' container.16 featprobe:gear', 'Replaced mainhand of ProbeB with container.16')
    hand('modify.copy_to_player.result', 'ProbeB', ('item=diamond_sword', 'sharpness:3', 'unbreaking:4'))
    result('modify.entity', '/item modify entity ProbeA mainhand featprobe:gear', 'Modified 1 item(s)')
    hand('modify.entity.result', 'ProbeA', ('item=diamond_sword', 'sharpness:2', 'unbreaking:2'))
    result('predicate.player', '/execute if items entity @s mainhand '
           'diamond_sword[enchantments~[{enchantments:"minecraft:sharpness",levels:{min:2}}],'
           'custom_data~{rating:42},repair_cost=3]', 'Test passed, count: 1')
    result('predicate.player.other', '/execute unless items entity @s mainhand '
           '*[enchantments~[{enchantments:"minecraft:sharpness",levels:{min:3}}]]', 'Test passed, count: 1')
    result('predicate.block', f'/execute if items block {barrel} container.16 '
           'diamond_sword[count=1,custom_name="Example",custom_data~{rating:42},'
           'enchantments={unbreaking:2,sharpness:2}]', 'Test passed, count: 1')
    result('predicate.block.damage', f'/execute if items block {barrel} container.16 '
           '*[damage~{damage:{min:1},durability:{min:1}}]', 'Test passed, count: 1')
    result('predicate.block.reject', f'/execute unless items block {barrel} container.16 '
           'diamond_sword[custom_data~{rating:42b}]', 'Test passed, count: 1')
    result('component.give', '/give ProbeA stone[custom_name="Probe",custom_data={v:2}] 2',
           'Gave 2 stone to ProbeA')
    result('component.clean_a', '/clear ProbeA', 'Cleared the inventory of ProbeA')
    result('component.clean_b', '/item clear ProbeB mainhand', 'Cleared mainhand of ProbeB')



def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--world-dir', type=Path, required=True)
    ap.add_argument('--classes', help='Absolute JVM classpath for isolated builds')
    ap.add_argument('--plugins', type=Path)
    ap.add_argument('--give-overflow', action='store_true',
                    help='Verify owned overflow drops and component-preserving pickup with both clients')
    ap.add_argument('--all-feature-presets', action='store_true',
                    help='Exercise all feature presets, template budgets and atomic plugin cancellation')
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--seconds', type=int, default=60)
    ap.add_argument('--startup-timeout', type=int, default=45,
                    help='Seconds allowed for listener, each main login and initial inventory/player-list sync')
    args = ap.parse_args()

    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    root = Path(__file__).resolve().parents[2]
    classes = args.classes or f'{root}/java/rt/build/classes;{root}/java/demo/build/classes'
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

    install_feature_fixtures(world)
    install_place_fixtures(world)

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
        listening_by = time.monotonic() + max(1, args.startup_timeout)
        while proc.poll() is None and time.monotonic() < listening_by:
            try:
                st = fp.status_query(port)
                break
            except OSError:
                time.sleep(0.05)
        if st is None:
            raise RuntimeError('host listener did not start')
        p.check('status.protocol_774', st.get('version', {}).get('protocol') == 774)

        # Position synchronization can precede Java player registration and the first
        # inventory snapshot on a cold host. Check each client against its own ID.
        def main_player(name, index):
            limit = max(1, args.startup_timeout)
            bot = p.run_bot(name, index, timeout=limit, deadline_s=limit)
            try:
                fp.wait_initial_sync(bot, timeout=limit)
            except Exception:
                bot.close()
                raise
            return bot

        a = main_player('ProbeA', 1)
        b = main_player('ProbeB', 2)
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

        if args.give_overflow:
            probe_owned_give(p, a, b)
        probe_features(p, a, b, all_presets=args.all_feature_presets)
        probe_placements(p, a, b, extended=args.all_feature_presets)
        probe_block_commands(p, a, b)
        if args.all_feature_presets:
            probe_dimension_block_events(p, a, b)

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
        p.expect('fill.filter registered tag with no matching states', a,
                 '/fill 12 100 10 14 100 12 stone replace #minecraft:logs',
                 'No blocks were filled')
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
        p.expect('effect.instant default duration', a, '/effect give ProbeB instant_health',
                 'Applied effect instant_health to ProbeB')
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

        probe_score_operations(p, a, b)
        probe_team_options(p, a, b)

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
        # World PvP is on and the main team explicitly disables friendly fire.
        st_a = len(a.packets)
        b.send(0x19, fp.vi(a.entity_id) + fp.vi(1) + b'\x00')
        p.expect('pvp.team.attacker barrier', b, '/teammsg pvp-team-barrier',
                 'You whisper to your team', timeout=6.0)
        time.sleep(0.9)
        blocked_team = pids_since(a, st_a)
        p.check('pvp.team blocks damage, animation and knockback',
                not ({0x19, 0x29, 0x66, 0x63} & set(blocked_team)), blocked_team[:40])
        p.expect('pvp.team.allows', a, '/team friendlyfire probes true',
                 "Set friendlyfire of team 'probes' to true")
        p.expect('pvp.off', a, '/gamerule pvp false',
                 'Gamerule pvp is now set to: false')
        p.expect('pvp.off.query', a, '/gamerule pvp',
                 'Gamerule pvp is currently set to: false')
        st_a = len(a.packets)
        st_b = len(b.packets)
        b.send(0x19, fp.vi(a.entity_id) + fp.vi(1) + b'\x00')
        # A reply on the attacking connection proves its preceding attack has
        # reached the server before switching the rule back. Check rejection
        # in the flushed host log as well, so a dropped attack cannot pass.
        p.expect('pvp.off.attacker barrier', b, '/teammsg pvp-off-barrier',
                 'You whisper to your team', timeout=6.0)
        time.sleep(0.9)
        blocked_a = pids_since(a, st_a)
        blocked_b = pids_since(b, st_b)
        p.check('pvp=false: player attack rejected on ProbeA (no 0x19/0x29/0x66/0x61/0x42)',
                not ({0x19, 0x29, 0x66, 0x61, 0x42} & set(blocked_a)),
                {'a': blocked_a[:40], 'b': blocked_b[:40]})
        # Keep all three exact health transitions reproducible even if a
        # saturated regeneration tick occurs between two command replies.
        p.expect('damage.regen.initial', a, '/gamerule naturalRegeneration',
                 'naturalRegeneration is currently set to: true')
        p.expect('damage.regen.off', a, '/gamerule naturalRegeneration false',
                 'naturalRegeneration is now set to: false')
        p.expect('pvp.on', a, '/gamerule pvp true',
                 'Gamerule pvp is now set to: true')
        p.expect('pvp.on.query', a, '/gamerule pvp',
                 'Gamerule pvp is currently set to: true')
        st_a = len(a.packets)
        b.send(0x19, fp.vi(a.entity_id) + fp.vi(1) + b'\x00')
        # Combat settlement and the victim-only health sync can be separate
        # writes. A slow tick must not turn a later real hit into a false failure.
        wait_until(lambda: {0x19, 0x29, 0x66}.issubset(pids_since(a, st_a))
                   and any(h < 20.0 for h in decode_set_health(a.packets, st_a)), 6.0)
        hit_a = pids_since(a, st_a)
        hit_health = decode_set_health(a.packets, st_a)
        p.check('pvp=true: player attack hits ProbeA (0x19 + 0x29 + 0x66 health drop)',
                {0x19, 0x29, 0x66}.issubset(set(hit_a))
                and any(h < 20.0 for h in hit_health),
                {'pids': hit_a[:50], 'set_health': hit_health[:6]})

        # ================= 6e. /damage（真实 entityDamage 池结算 + 0x66 Set Health） =================
        damage_start = len(b.packets)
        observer_start = len(a.packets)
        p.expect('damage ProbeB 4', a, '/damage ProbeB 4',
                 'Damaged ProbeB for 4.0 (health 20.0 -> 16.0)')
        p.expect('damage ProbeB 2 magic (health persists in pool)', a,
                 '/damage ProbeB 2 magic',
                 'Damaged ProbeB for 2.0 (health 16.0 -> 14.0) [cause=magic]')
        p.expect('damage ProbeB 1 generic', a, '/damage ProbeB 1 generic',
                 'Damaged ProbeB for 1.0 (health 14.0 -> 13.0) [cause=generic]')
        wait_until(lambda: 13.0 in decode_set_health(b.packets, damage_start), 6.0)
        victim_values = decode_set_health(b.packets, damage_start)
        observer_values = decode_set_health(a.packets, observer_start)
        transitions = (16.0, 14.0, 13.0)
        p.check('damage.health updates reach ProbeB in order',
                tuple(dict.fromkeys(h for h in victim_values if h in transitions)) == transitions, victim_values)
        p.check('damage.health updates are private to ProbeB',
                not any(h in transitions for h in observer_values), observer_values)
        self_start = len(a.packets)
        p.expect('damage.self via positioned @s', a, '/execute as ProbeA at ProbeB run damage @s 1 generic',
                 'Damaged ProbeA for 1.0')
        victim_after = hit_health[-1] - 1.0 if hit_health else None
        p.check('damage.self syncs the live player behind @s',
                wait_until(lambda: victim_after in decode_set_health(a.packets, self_start), 6.0),
                decode_set_health(a.packets, self_start))
        p.expect('damage.regen.restore', a, '/gamerule naturalRegeneration true',
                 'naturalRegeneration is now set to: true')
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
                 'TPS')
        p.expect('execute.if.data.path.count', a,
                 '/execute if data storage exec:cond b[]', 'Test passed, count: 2')
        p.expect('execute.if.loaded.terminal', a,
                 '/execute if loaded ~ ~ ~', 'Test passed, count: 1')
        p.expect('execute.if.entity.terminal.both', a,
                 '/execute if entity @a', 'Test passed, count: 2')
        p.expect('execute.unless.entity.terminal.none', a,
                 '/execute unless entity Nobody', 'Test passed, count: 1')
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
        p.expect('loot.insert.hopper.merged', a, '/data get block 20 100 25 Items',
                 '[{Slot:0b,id:"minecraft:conduit",count:5}]')
        # Overflow uses a dispenser (9 slots, no item-entity pickup; a full hopper would
        # really suck the dropped overflow entity back up and merge it, see audit).
        p.expect('loot.insert.place dispenser', a, '/setblock 20 100 29 dispenser',
                 'Changed the block at 20, 100, 29')
        for _i in range(9):
            p.expect('loot.insert.dispenser.fill_%d' % _i, a,
                     f'/item replace block 20 100 29 container.{_i} with conduit 64',
                     f'Replaced container.{_i}')
        p.expect('loot.insert.dispenser.overflow', a,
                 '/loot insert 20 100 29 minecraft:blocks/conduit',
                 'Inserted 0 item stack(s) (0 item(s)) from loot table minecraft:blocks/conduit'
                 ' into 20, 100, 29; dropped 1 overflow stack(s) (1 item(s)) at container position')
        joined, _ = p.run(a, '/data get block 20 100 29 Items',
                          'Slot:8b,id:"minecraft:conduit",count:64}]', 2.5)
        dispenser_text = joined.split(' | ')[0]
        p.check('loot.insert.dispenser.full_9_slots',
                'Slot:8b' in dispenser_text and 'Slot:9b' not in dispenser_text
                and dispenser_text.count('id:"minecraft:conduit"') == 9
                and dispenser_text.count('count:64') == 9,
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
                 'execute store requires a final run <command> or if/unless <condition>')
        p.expect('execute.store.block.requires_numeric_path', a,
                 '/execute store result block 20 100 24 Items int 1 run random value 1',
                 'store block requires Items[index].count or Items[index].Slot')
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
        # Terminal condition outputs and resource-bound transactions.
        p.expect('execute.store.if.count', a,
                 '/execute store result score ProbeA storeres store success score ProbeB storeres'
                 ' if data storage exec:cond b[]', 'Test passed, count: 2')
        p.expect('execute.store.if.count.read', a, '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is 2")
        p.expect('execute.store.if.success.read', a, '/scoreboard players get ProbeB storeres',
                 "Score for ProbeB on 'storeres' is 1")
        p.expect('execute.if.score.compare', a,
                 '/execute if score ProbeA storeres > ProbeB storeres', 'Test passed, count: 1')
        p.expect('execute.if.score.no_zero_default', a,
                 '/execute if score NeverSet storeres matches 0', 'Condition failed')
        p.expect('execute.if.score.open_range', a,
                 '/execute if score ProbeA storeres matches 2..', 'Test passed, count: 1')
        p.expect('execute.store.unless.failed', a,
                 '/execute store result score ProbeA storeres store success score ProbeB storeres'
                 ' unless entity @a', 'Condition failed: unless entity @a')
        for name in ('ProbeA', 'ProbeB'):
            p.expect('execute.store.unless.zero.' + name, a, '/scoreboard players get ' + name + ' storeres',
                     "Score for " + name + " on 'storeres' is 0")
        p.expect('execute.store.capture.subject', a,
                 '/execute store result score @s storeres as ProbeB if dimension overworld',
                 'Test passed, count: 1')
        p.expect('execute.store.capture.before_as', a, '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is 1")
        p.expect('execute.store.capture.other_unchanged', a, '/scoreboard players get ProbeB storeres',
                 "Score for ProbeB on 'storeres' is 0")
        st_b = len(b.packets)
        p.run(a, '/execute store success score ProbeA storeres as ProbeB run seed', None, 0.5)
        p.check('execute.store.permission.inner_denied', b.wait_text('do not have permission', 2.0, st_b)
                is not None, texts_since(b, st_b)[:200])
        p.expect('execute.store.permission.zero', a, '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is 0")
        p.expect('execute.store.masked.empty', a,
                 '/execute store result score ProbeA storeres store success score ProbeB storeres'
                 ' if blocks 20 100 23 20 100 23 20 100 28 masked', 'Test passed, count: 0')
        p.expect('execute.store.masked.zero_result', a, '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is 0")
        p.expect('execute.store.masked.empty_success', a, '/scoreboard players get ProbeB storeres',
                 "Score for ProbeB on 'storeres' is 1")
        p.expect('execute.if.block.setup.variant', a,
                 '/setblock 21 100 32 oak_stairs[facing=east,half=top]', 'Changed the block')
        p.expect('execute.if.block.variant', a, '/execute if block 21 100 32 oak_stairs',
                 'Test passed, count: 1')
        p.expect('execute.if.block.partial', a, '/execute if block 21 100 32 oak_stairs[facing=east]',
                 'Test passed, count: 1')
        p.expect('execute.if.block.partial.mismatch', a,
                 '/execute unless block 21 100 32 oak_stairs[half=bottom]', 'Test passed, count: 1')
        p.expect('execute.store.signed.setup', a,
                 '/data modify storage exec:cond neg set value -0.25d', 'Modified storage exec:cond')
        p.expect('execute.store.signed.nested', a,
                 '/execute store result score ProbeA storeres run execute run data get storage exec:cond neg',
                 'contents: -0.25d')
        p.expect('execute.store.signed.read', a, '/scoreboard players get ProbeA storeres',
                 "Score for ProbeA on 'storeres' is -1")
        p.expect('execute.if.blocks.count', a,
                 '/execute if blocks 20 100 33 20 100 34 20 100 33 all', 'Test passed, count: 2')
        p.expect('execute.if.items.block.stack_counts', a,
                 '/execute if items block 20 100 24 container.* *', 'Test passed, count: 5')
        p.expect('execute.store.block.place', a, '/setblock 21 100 30 chest',
                 'Changed the block at 21, 100, 30')
        p.expect('loot.replace.block.canonical', a,
                 '/loot replace block 21 100 30 container.2 loot minecraft:carve/pumpkin',
                 'Replaced 1 slot(s)')
        p.expect('loot.replace.block.readback', a, '/data get block 21 100 30 Items[0]',
                 '{Slot:2b,id:"minecraft:pumpkin_seeds",count:4}')
        p.expect('execute.store.block.relative.before_positioned', a,
                 '/execute positioned 21 100 30 store result block ~ ~ ~ Items[0].count int 3'
                 ' positioned 20 100 24 if entity @a', 'Test passed, count: 2')
        p.expect('execute.store.block.relative.readback', a, '/data get block 21 100 30 Items[0]',
                 '{Slot:2b,id:"minecraft:pumpkin_seeds",count:6}')
        p.expect('execute.store.block.other_unchanged', a, '/data get block 20 100 24 Items[0]',
                 '{Slot:0b,id:"minecraft:conduit",count:1}')
        p.expect('execute.store.block.slot.move', a,
                 '/execute store result block 21 100 30 Items[0].Slot byte 2 run data get block'
                 ' 21 100 30 Items[0].count', 'has the following block data: 6')
        p.expect('execute.store.block.move.readback', a, '/data get block 21 100 30 Items[0]',
                 '{Slot:12b,id:"minecraft:pumpkin_seeds",count:6}')
        p.expect('execute.store.block.success', a,
                 '/execute store success block 21 100 30 Items[0].count short 9 if data'
                 ' storage exec:cond b[]', 'Test passed, count: 2')
        p.expect('execute.store.block.success.readback', a,
                 '/execute if items block 21 100 30 container.12 minecraft:pumpkin_seeds',
                 'Test passed, count: 9')
        p.expect('execute.store.block.invalid_count', a,
                 '/execute store result block 21 100 30 Items[0].count int 40 if entity @a',
                 'Invalid count in block Items: 80')
        p.expect('execute.store.block.invalid_type', a,
                 '/execute store result block 21 100 30 Items[0].Slot double 1 if entity @a',
                 'store block Items requires an integral type')
        p.expect('execute.store.block.unknown_item', a,
                 '/data modify block 21 100 30 Items[0].id set value "minecraft:invalid_probe_item"',
                 'Invalid item id in block Items')
        p.expect('loot.replace.block.overflow', a,
                 '/loot replace block 21 100 30 container.26 2 loot minecraft:blocks/conduit',
                 'Slot range out of bounds')
        p.expect('execute.store.block.rollback', a, '/data get block 21 100 30 Items',
                 '[{Slot:12b,id:"minecraft:pumpkin_seeds",count:9}]')
        p.expect('loot.replace.block.clears_tail', a,
                 '/loot replace block 21 100 30 container.11 2 loot minecraft:blocks/conduit',
                 'Replaced 2 slot(s)')
        p.expect('loot.replace.block.cleared', a, '/data get block 21 100 30 Items',
                 '[{Slot:11b,id:"minecraft:conduit",count:1}]')
        p.expect('loot.insert.canonical', a,
                 '/loot insert 21 100 30 loot minecraft:carve/pumpkin', 'Inserted 1 item stack(s)')
        p.expect('execute.store.block.duplicate.reject', a,
                 '/execute store result block 21 100 30 Items[0].Slot byte 11 if dimension overworld',
                 'Duplicate slot in block Items: 11')
        p.expect('execute.store.block.duplicate.unchanged', a, '/data get block 21 100 30 Items',
                 '[{Slot:0b,id:"minecraft:pumpkin_seeds",count:4},'
                 '{Slot:11b,id:"minecraft:conduit",count:1}]')
        p.expect('execute.store.block.by_slot', a,
                 '/execute store result block 21 100 30 Items[{Slot:11b}].count int 5 if entity @a',
                 'Test passed, count: 2')
        p.expect('execute.store.block.by_slot.read', a, '/data get block 21 100 30 Items[-1]',
                 '{Slot:11b,id:"minecraft:conduit",count:10}')
        p.expect('execute.if.data.filter.by_id', a,
                 '/execute if data block 21 100 30 Items[{id:"minecraft:conduit"}].count',
                 'Test passed, count: 1')
        p.expect('execute.store.block.all', a,
                 '/execute store result block 21 100 30 Items[].count int 4 if entity @a',
                 'Test passed, count: 2')
        p.expect('execute.store.block.all.read', a, '/execute if items block 21 100 30 container.* *',
                 'Test passed, count: 16')
        p.expect('execute.store.block.all.duplicate', a,
                 '/execute store result block 21 100 30 Items[].Slot int 1 if entity @a',
                 'Duplicate slot in block Items: 2')
        p.expect('execute.store.block.all.rollback', a, '/data get block 21 100 30 Items',
                 '[{Slot:0b,id:"minecraft:pumpkin_seeds",count:8},'
                 '{Slot:11b,id:"minecraft:conduit",count:8}]')
        p.expect('data.block.remove.by_slot', a, '/data remove block 21 100 30 Items[{Slot:11b}]',
                 'Modified block data of 21, 100, 30')
        p.expect('data.block.remove.by_slot.read', a, '/data get block 21 100 30 Items',
                 '[{Slot:0b,id:"minecraft:pumpkin_seeds",count:8}]')
        p.expect('data.positioned.relative', a,
                 '/execute positioned 21 100 30 run data get block ~ ~ ~ Items[0].count',
                 'has the following block data: 8')
        p.expect('data.positioned.entity_self', a,
                 '/execute positioned 21 100 30 run data get entity @s Dimension',
                 'ProbeA has the following entity data: "minecraft:overworld"')
        p.expect('data.string.source.block', a,
                 '/data modify storage exec:cond id set string block 21 100 30 Items[0].id 10',
                 'Modified storage exec:cond')
        p.expect('data.string.source.block.read', a, '/data get storage exec:cond id',
                 'contents: pumpkin_seeds')
        p.expect('loot.replace.block.relative', a,
                 '/execute positioned 21 100 30 run loot replace block ~ ~ ~ container.6'
                 ' loot minecraft:blocks/conduit', 'Replaced 1 slot(s)')
        p.expect('loot.replace.block.relative.read', a, '/data get block 21 100 30 Items[{Slot:6b}].id',
                 'has the following block data: "minecraft:conduit"')
        p.expect('data.atomic.brewing.place', a, '/setblock 21 100 31 brewing_stand',
                 'Changed the block at 21, 100, 31')
        p.expect('data.atomic.brewing.invalid_fuel', a,
                 '/data merge block 21 100 31 {Items:[{Slot:0b,id:"minecraft:potion",count:1},'
                 '{Slot:4b,id:"minecraft:stone",count:1}]}', 'Container rejected slot update')
        p.expect('data.atomic.brewing.rollback', a, '/data get block 21 100 31 Items',
                 'has the following block data: []')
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
        # Unlike the shared manual-respawn pickup above, these drops must stay uncollected.
        # Keep both sites beyond the eight-block XP attraction range, allowing for drift.
        p.expect('imm.off.tp_away', a, '/tp ProbeA 13 -59 22',
                 'Teleported ProbeA to 13, -59, 22')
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
        p.expect('imm.repeat.tp_away', a, '/tp ProbeA 22 -59 13',
                 'Teleported ProbeA to 22, -59, 13')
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
        p.expect('imm.on.xp_before', a, '/xp query ProbeA levels',
                 'ProbeA has 7 experience levels')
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
        p.expect('locate.structure known unindexed', a, '/locate structure minecraft:mineshaft_mesa',
                 'Structure minecraft:mineshaft_mesa is known but not indexed')
        p.expect('locate.structure unknown tag', a, '/locate structure #badtag',
                 'Unknown structure tag')
        p.expect('locate.structure mineshaft tag flat', a, '/locate structure #mineshaft',
                 'worldgen disabled for flat world')
        p.expect('locate.structure deep flat', a, '/locate structure trial_chambers',
                 'worldgen disabled for flat world')
        p.expect('locate.structure fortress dimension mismatch before flat', a,
                 '/locate structure minecraft:fortress',
                 'current: minecraft:overworld, expected: minecraft:the_nether')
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
        p.expect('execute.if biome overworld tag at origin', a,
                 '/execute in overworld if biome %d %d %d #minecraft:is_overworld'
                 % (origin_x, origin_y, origin_z), 'Test passed, count: 1')
        p.expect('execute.if biome unknown tag', a,
                 '/execute if biome 0 100 0 #minecraft:invalid_biome_tag',
                 'Unknown biome: #minecraft:invalid_biome_tag')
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
        p.expect('playsound block.chest.open @a at 10 -59 10 0.8 1.2', a,
                 '/playsound block.chest.open block @a 10 -59 10 0.8 1.2',
                 "Played sound 'block.chest.open' (id=329, source=block) for 2 player(s)")
        sa = wait_until(lambda: [s for s in decode_sound_events(a.packets, st_a)
                                 if s[0] == 330 and s[1] == 4], 2.0)
        sb = wait_until(lambda: [s for s in decode_sound_events(b.packets, st_b)
                                 if s[0] == 330 and s[1] == 4], 2.0)
        p.check('playsound 0x73 to ProbeA: holder=330(329+1) source=4 BLOCK pos=(80,-472,80) vol=.8 pitch=1.2',
                bool(sa) and (sa[0][2], sa[0][3], sa[0][4]) == (80, -472, 80)
                and abs(sa[0][5] - 0.8) < 0.01 and abs(sa[0][6] - 1.2) < 0.01,
                sa[:2])
        p.check('playsound 0x73 to ProbeB: same holder/source/pos/vol/pitch',
                bool(sb) and (sb[0][2], sb[0][3], sb[0][4]) == (80, -472, 80)
                and abs(sb[0][5] - 0.8) < 0.01 and abs(sb[0][6] - 1.2) < 0.01,
                sb[:2])
        st_b = len(b.packets)
        p.expect('playsound block.chest.close ProbeB at source position', a,
                 '/playsound block.chest.close block ProbeB',
                 "Played sound 'block.chest.close' (id=327, source=block) for 1 player(s)")
        sb = wait_until(lambda: [s for s in decode_sound_events(b.packets, st_b)
                                 if s[0] == 328 and s[1] == 4], 2.0)
        near = bool(sb and a.pos) and all(abs(sb[0][i + 2] - int(a.pos[i] * 8)) <= 1 for i in range(3))
        p.check('playsound 0x73 no-pos uses command source (fixed-point x8)', near,
                (sb[:1], a.pos, b.pos))
        p.expect('playsound.invalid identifier', a, '/playsound BadName block ProbeA',
                 'Invalid sound identifier: BadName')
        p.expect('playsound.inline resource pack', a, '/playsound probe:effects.bell block ProbeA',
                 "Played sound 'probe:effects.bell' (inline, source=block) for 1 player(s)")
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
        p.expect('particle flame 10 -59 10 0 0 0 0 1', a,
                 '/particle flame 10 -59 10 0 0 0 0 1',
                 'Displaying particle minecraft:flame for 2 player(s)')
        sa = wait_until(lambda: _particles(a, st_a, 32), 2.0)
        sb = wait_until(lambda: _particles(b, st_b, 32), 2.0)
        p.check('particle 0x2E to ProbeA: flame id=32 force=0 always=0 pos=(10,-59,10) delta=0 speed=0 count=1',
                bool(sa) and _pt_close(sa[0], 0, 0, (10.0, -59.0, 10.0), (0.0, 0.0, 0.0),
                                       0.0, 1, 32), sa[:1])
        p.check('particle 0x2E to ProbeB: same payload (default viewers=all online)',
                bool(sb) and bool(sa) and sb[0] == sa[0], (sa[:1], sb[:1]))
        st_a = len(a.packets)
        st_b = len(b.packets)
        p.expect('particle smoke ... force ProbeB', a,
                 '/particle smoke 10 -59 10 0.5 0.25 0.5 0.1 20 force ProbeB',
                 'Displaying particle minecraft:smoke for 1 player(s)')
        sb = wait_until(lambda: _particles(b, st_b, 60), 2.0)
        time.sleep(0.2)
        p.check('particle 0x2E force=1 always=0 smoke id=60 delta=(0.5,0.25,0.5) speed~0.1 count=20 to ProbeB',
                bool(sb) and _pt_close(sb[0], 1, 0, (10.0, -59.0, 10.0),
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
                 '/particle happy_villager 0 -59 0 0 0 0 0 1 normal ProbeB',
                 'Displaying particle minecraft:happy_villager for 1 player(s)')
        sb = wait_until(lambda: _particles(b, st_b, 43), 2.0)
        time.sleep(0.2)
        p.check('particle 0x2E normal force=0 happy_villager id=43 to ProbeB only',
                bool(sb) and _pt_close(sb[0], 0, 0, (0.0, -59.0, 0.0), (0.0, 0.0, 0.0),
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
        p.expect('particle.missing dust options', a, '/particle dust 0 -59 0 0 0 0 0 1',
                 "Particle 'dust' requires options")
        st_a = len(a.packets)
        p.expect('particle.local', a,
                 '/execute positioned 6 -59 6 rotated 0 0 run particle flame ^1 ^2 ^3 0 0 0 0 4 normal @s',
                 'Displaying particle minecraft:flame for 1 player(s)')
        local = wait_until(lambda: _particles(a, st_a, 32), 2.0)
        p.check('particle.local.decoded', bool(local) and local[0][2:5] == (7, -57, 9), local[:1])
        p.expect('particle.mixed', a, '/particle flame ^ ~ ^',
                 'Local coordinates (^) must be used for all three axes')
        p.expect('particle.invalid speed', a, '/particle flame 0 -59 0 0 0 0 -1 1',
                 'Invalid speed: -1')
        p.expect('particle.invalid count', a, '/particle flame 0 -59 0 0 0 0 0 -1',
                 'Invalid count: -1')
        p.expect('particle.invalid mode', a, '/particle flame 0 -59 0 0 0 0 0 1 maybe',
                 'Invalid particle mode: maybe')
        p.expect('particle.missing viewer', a, '/particle flame 0 -59 0 0 0 0 0 1 normal Nobody',
                 'Player not found: Nobody')
        p.expect('nonop.particle', b, '/particle flame', 'do not have permission')
        cands = suggest(a, '/particle fla')
        p.check('tab.particle fla -> flame, flash', cands == ['flame', 'flash'], cands)
        cands = suggest(a, '/particle flame 0 -59 0 0 0 0 0 1 f')
        p.check('tab.particle mode f -> force', cands == ['force'], cands)

        # /ride uses reciprocal player relationships, visible over 0x69.
        probe_player_rides(p, a, b)
        probe_server_teleport_fall(p, a, b)
        probe_spread_plans(p, a, b)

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
        probe_loot_sources(p, a, b)
        probe_ender_slots(p, a, b)
        probe_live_entities(p, a, b)
        probe_fishing_loot(p, a, b)
        probe_item_transfers(p, a, b)
        probe_filtered_players(p, a, b)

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
        p.expect('data.inventory.selected', a, '/data get entity @s SelectedItem',
                 '{id:"minecraft:oak_log",count:2}')
        p.expect('data.inventory.offhand', a,
                 '/data get entity @s Inventory[{Slot:-106b}].count', 'following entity data: 3')
        p.expect('execute.if.data.inventory.filter', a,
                 '/execute if data entity @s Inventory[{Slot:-106b,id:"minecraft:bread"}]',
                 'Test passed, count: 1')
        p.expect('execute.if.data.inventory.wrong_item', a,
                 '/execute unless data entity @s Inventory[{Slot:-106b,id:"minecraft:stone"}]',
                 'Test passed, count: 1')
        p.expect('execute.store.inventory.amount', a,
                 '/execute store result storage exec:cond amount int 2 run data get entity @s SelectedItem.count',
                 'following entity data: 2')
        p.expect('execute.store.inventory.amount.read', a, '/data get storage exec:cond amount',
                 'contents: 4')
        p.expect('data.inventory.player_remains_readonly', a,
                 '/data modify entity @s SelectedItem.count set value 99', 'Unable to modify player data')
        p.expect('execute.if.items.weapon.wildcard', a,
                 '/execute if items entity ProbeA weapon.* *', 'Test passed, count: 5')
        p.expect('loot.replace.entity.canonical', a,
                 '/loot replace entity ProbeA weapon.mainhand loot minecraft:carve/pumpkin',
                 'Replaced 1 slot(s)')
        p.expect('loot.replace.entity.readback', a,
                 '/execute if items entity ProbeA weapon.mainhand minecraft:pumpkin_seeds',
                 'Test passed, count: 4')
        p.expect('loot.replace.entity.bad_range', a,
                 '/loot replace entity ProbeA weapon.offhand 2 loot minecraft:carve/pumpkin',
                 'Slot range out of bounds')
        p.expect('loot.replace.entity.no_partial_mutation', a,
                 '/execute if items entity ProbeA weapon.offhand minecraft:bread',
                 'Test passed, count: 3')
        p.expect('item.replace.from.invalid_slot', a,
                 '/item replace entity ProbeA mainhand from entity ProbeB bogus',
                 'Unknown item slot: bogus')
        p.expect('items.if.clear mainhand', a, '/item clear ProbeA mainhand',
                 'Cleared mainhand of ProbeA')
        p.expect('data.inventory.no_selection_when_empty', a,
                 '/execute unless data entity @s SelectedItem', 'Test passed, count: 1')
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
        p.expect('execute.if.items.count_match', a,
                 '/execute if items entity ProbeA weapon.offhand minecraft:bread[count=3]',
                 'Test passed, count: 3')
        p.expect('execute.if.items.count_rejected', a,
                 '/execute if items entity ProbeA weapon.offhand minecraft:bread[count=1]',
                 'Condition failed: if items entity ProbeA weapon.offhand')

        # ================= 7. kick（真实 Disconnect 0x20 + /list 更新 + 重连） =================
        # Empty equipment deliberately omits 0x64. Rejoin must still have a positive
        # initial-sync signal: our 0x44 ADD_PLAYER entry and the 0x12 inventory.
        p.expect('kick.empty.prepare', a, '/item replace entity ProbeB mainhand with stone',
                 'Replaced mainhand of ProbeB with 1 stone')
        p.expect('kick.empty.clear', a, '/clear ProbeB', 'Cleared the inventory of ProbeB')
        for slot in ('container.*', 'armor.*', 'offhand'):
            p.expect('kick.empty.' + slot, a, '/execute unless items entity ProbeB ' + slot + ' *',
                     'Test passed')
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
        b = main_player('ProbeB', 3)
        joined = p.wait_list(a, 'There are 2 of')
        p.check('kick ProbeB rejoin -> 2 online', 'There are 2 of' in joined, joined[:200])
        p.expect('kick.empty.rejoined', a, '/execute unless items entity ProbeB container.* *',
                 'Test passed')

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
        joined, _ = p.run(a, '/banlist players', 'ProbeC was banned by ProbeA: griefing')
        p.check('banlist.players lists ProbeC with source/reason',
                'There are 1 ban(s):' in joined and 'ProbeC was banned by ProbeA: griefing' in joined,
                joined[:300])
        joined, _ = p.run(a, '/banlist', 'ProbeC was banned by ProbeA: griefing')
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
        joined, _ = p.run(a, '/banlist ips', '203.0.113.7 was banned by ProbeA: spam')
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
        b = main_player('ProbeB', 9)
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
        probe_disconnect_save(p, a, b, world)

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
    blocked_at = log_text.find('pvp is disabled (gamerule pvp=false)')
    p.check('host log confirms PvP rejection before hit',
            blocked_at >= 0 and 'result=HIT | EntityDamageByEntityEvent accepted' in log_text[blocked_at:])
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
