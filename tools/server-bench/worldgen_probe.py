#!/usr/bin/env python3
"""Worldgen P0 probe: deterministic procedural overworld terrain via the native bridge.

Covered evidence (all on disposable temp world copies; the fixture is never written):

  A. flat fixture world (world-20261209, superflat) -> worldgen never runs:
     missing chunks stay MISSING (also with MCCHAJIAN_WORLDGEN=1), saved chunks are
     unchanged, and the existing flat completion path (features=false) still fills
     missing/precursor chunks exactly as before.
  B. non-flat disposable world (only level.dat overworld generator type changed
     `minecraft:flat` -> `minecraft:noise`; region bytes copied verbatim):
       * default-on generation of missing chunks (MCCHAJIAN_WORLDGEN unset),
         MCCHAJIAN_WORLDGEN=0 disables, MCCHAJIAN_WORLDGEN_SEED overrides seed;
       * seed comes from level.dat WorldGenSettings.seed;
       * determinism (same seed/coords -> identical raw sections across stores and
         load orders), coordinate/seed differences;
       * height / sea level / bedrock / surface / subsurface / water assertions for
         every column of generated land, beach and ocean chunks;
       * biomes ocean/deep_ocean/beach/plains/forest/hills via worldgen API and
         via real 0x2C biome palette decoding;
       * optional features: caves, ore clusters, oak trees;
       * saved fixture chunks unchanged (raw sections + 0x2C bytes) while worldgen
         is active; fixture region files unchanged on disk;
       * chunk 0x2C encode (old and real-light paths): heightmaps match store,
         block states round-trip, biome cells match worldgen, light arrays carry
         real sky light (15 at open surface, 0 deep underground);
       * generated chunks do not mark dirty chunks (no implicit persistence).
  C. protocol bot join (real host process + functional_probe.Bot): the disposable
     world keeps only r.0.0.mca (byte-identical, chunks 0..14) with a noise
     level.dat; spawn is (0,-59,0) so the 7x7 spawn view (chunks -3..3) mixes 16
     saved flat chunks (0..3) with 33 generated chunks.  Captured 0x2C packets are
     decoded: saved chunks stay flat/plains; generated chunks carry terrain
     heightmaps and real biomes (beach/forest/ocean/hills in this subset; all five
     main biomes are proven on the generated wire in the direct store test),
     proving end-to-end delivery.

Usage (from the repository root, after building the DLL):
    python tools/server-bench/worldgen_probe.py [--dll PATH] [--region WORLD_DIR]
                                                [--out DIR] [--no-bot]

This is a deterministic P0 procedural generator, NOT a vanilla-per-seed clone.
"""

import argparse
import collections
import ctypes as ct
import gzip
import hashlib
import json
import math
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import uuid
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DLL = ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_bridge.dll'
FIXTURE_CANDIDATES = [
    Path('J:/MC-chajian/fixtures/world-20261209'),
    ROOT / 'fixtures' / 'world-20261209',
    ROOT.parents[2] / 'fixtures' / 'world-20261209',
]

PROTOCOL = 774
BOT_NAME = 'WGProbe'
BIOME_NAMES = {
    0: 'badlands', 3: 'beach', 13: 'deep_ocean', 21: 'forest', 35: 'ocean',
    40: 'plains', 62: 'windswept_hills',
}
# 第 115 轮：plains 现受温度/湿度影响（部分被 savanna/jungle/desert 取代），主集合断言
# 改为 beach/forest/ocean/windswept_hills；plains 仍由 biomes.all_six_present 全局验证。
MAIN_BIOMES = {3, 21, 35, 62}  # beach, forest, ocean, windswept_hills
# 第 114 轮：新群系（desert/taiga/snowy_plains/swamp）——bridge 初始化后按真实注册表回填 id。
NEW_BIOME_KEYS = {
    'desert': 'minecraft:desert',
    'taiga': 'minecraft:taiga',
    'snowy_plains': 'minecraft:snowy_plains',
    'swamp': 'minecraft:swamp',
    'jungle': 'minecraft:jungle',
    'savanna': 'minecraft:savanna',
    'badlands': 'minecraft:badlands',
}
NEW_BIOMES = set()
SAND_SUBSURFACE = {3}
RED_SAND_SUBSURFACE = set()
# 第 116 轮：可含水塘的陆生群系（plains/forest + swamp/savanna/jungle，后三者 bridge 后回填）。
POND_BIOMES = {40, 21}


# ---------------------------------------------------------------------------
#  Check collector
# ---------------------------------------------------------------------------
class Checks:
    def __init__(self):
        self.rows = []
        self.failures = 0

    def check(self, name, ok, detail=''):
        ok = bool(ok)
        if not ok:
            self.failures += 1
        self.rows.append({'name': name, 'ok': ok, 'detail': str(detail)[:400]})
        print(f'[worldgen-probe] {name:44s} {"PASS" if ok else "FAIL"}  {detail}', flush=True)
        return ok


# ---------------------------------------------------------------------------
#  Minimal NBT reader / level.dat helpers (independent of C++ parsers)
# ---------------------------------------------------------------------------
def nbt_decode(raw, *, network=False):
    import io
    stream = io.BytesIO(raw)

    def number(fmt):
        return struct.unpack('>' + fmt, stream.read(struct.calcsize(fmt)))[0]

    def string():
        return stream.read(number('H')).decode('utf-8', errors='replace')

    def tag(kind):
        if 1 <= kind <= 6:
            return number('bhiqfd'[kind - 1])
        if kind == 7:
            return stream.read(number('i'))
        if kind == 8:
            return string()
        if kind == 9:
            child = number('B')
            return [tag(child) for _ in range(number('i'))]
        if kind == 10:
            fields = {}
            while (child := number('B')) != 0:
                name = string()
                fields[name] = tag(child)
            return fields
        if kind in (11, 12):
            return [number('i' if kind == 11 else 'q') for _ in range(number('i'))]
        raise ValueError(f'unexpected NBT tag {kind}')

    assert number('B') == 10
    if network:
        return tag(10), stream.tell()
    string()
    return tag(10)


def leveldat_raw(world):
    return gzip.decompress((Path(world) / 'level.dat').read_bytes())


def leveldat_seed(world):
    data = nbt_decode(leveldat_raw(world))['Data']
    gen = data.get('WorldGenSettings') or data.get('world_gen_settings') or {}
    return int(gen['seed'])


def leveldat_spawn(world):
    data = nbt_decode(leveldat_raw(world))['Data']
    if isinstance(data.get('spawn'), dict) and 'pos' in data['spawn']:
        return tuple(data['spawn']['pos'])
    return (data.get('SpawnX', 0), data.get('SpawnY', 0), data.get('SpawnZ', 0))


def patch_leveldat(world, *, noise=False, no_features=False, spawn=None):
    """Patch only the disposable copy's level.dat (never the fixture)."""
    raw = leveldat_raw(world)
    if noise:
        old = b'\x00\x0eminecraft:flat'
        new = b'\x00\x0fminecraft:noise'
        assert raw.count(old) == 1, raw.count(old)
        raw = raw.replace(old, new)
    if no_features:
        flag = b'\x00\x11generate_features\x01'
        assert raw.count(flag) == 1, raw.count(flag)
        raw = raw.replace(flag, flag[:-1] + b'\x00')
    if spawn is not None:
        pat = b'\x0b\x00\x03pos\x00\x00\x00\x03'
        assert raw.count(pat) == 1, raw.count(pat)
        off = raw.index(pat) + len(pat)
        raw = raw[:off] + struct.pack('>iii', *spawn) + raw[off + 12:]
    (Path(world) / 'level.dat').write_bytes(gzip.compress(raw))


def stage_world(dst, fixture, *, region_files=None, patch_noise=False,
                no_features=False, spawn=None):
    """Create a disposable world copy at dst. Region files are copied verbatim."""
    dst = Path(dst)
    if dst.exists():
        shutil.rmtree(dst)
    (dst / 'region').mkdir(parents=True)
    files = sorted((fixture / 'region').glob('r.*.mca'))
    if region_files is not None:
        files = [f for f in files if f.name in region_files]
    for mca in files:
        shutil.copy2(mca, dst / 'region' / mca.name)
    data = fixture / 'data'
    if data.is_dir():
        shutil.copytree(data, dst / 'data')
    for name in ('level.dat',):
        src = fixture / name
        if src.exists():
            shutil.copy2(src, dst / name)
    if patch_noise or no_features or spawn is not None:
        patch_leveldat(dst, noise=patch_noise, no_features=no_features, spawn=spawn)
    return dst


def file_hashes(directory):
    out = {}
    for p in sorted(Path(directory).glob('r.*.mca')):
        out[p.name] = hashlib.md5(p.read_bytes()).hexdigest()
    return out


# ---------------------------------------------------------------------------
#  ctypes bridge wrapper
# ---------------------------------------------------------------------------
class Bridge:
    def __init__(self, dll_path):
        self.lib = ct.CDLL(str(Path(dll_path).resolve()))
        P, I, S, U, U64, I64 = (ct.c_void_p, ct.c_int, ct.c_char_p, ct.c_uint32,
                                ct.c_uint64, ct.c_int64)
        sig = {
            'mc_store_create': (P, []),
            'mc_store_destroy': (None, [P]),
            'mc_store_load_region': (I, [P, S, I, I, I, I, P]),
            'mc_store_load_chunk': (I, [P, I, I, P, ct.c_size_t]),
            'mc_store_get': (U, [P, I, I, I]),
            'mc_store_has_chunk': (I, [P, I, I]),
            'mc_store_chunk_section_mask': (U, [P, I, I]),
            'mc_store_section_ptr': (ct.POINTER(ct.c_uint16), [P, I, I, I]),
            'mc_reg_find_block': (ct.c_int32, [S]),
            'mc_reg_block_default_state': (U, [U]),
            'mc_reg_block_of_state': (U, [U]),
            'mc_reg_block_name': (S, [U]),
            'mc_reg_state_string': (I, [U, S, ct.c_size_t]),
            'mc_worldgen_env_enabled': (I, []),
            'mc_worldgen_default_seed': (I64, []),
            'mc_worldgen_height': (I, [I64, I, I]),
            'mc_worldgen_river_at': (I, [I64, I, I]),
            'mc_worldgen_lake_at': (I, [I64, I, I]),
            'mc_worldgen_biome': (I, [I64, I, I]),
            'mc_worldgen_biome_by_key': (I, [S]),
            'mc_worldgen_chunk_biomes': (I, [I64, I, I, P]),
            'mc_worldgen_chunk_biomes_dim': (I, [I64, I, I, I, P]),
            'mc_worldgen_locate_biome': (I, [I64, I, I, I, I, I, ct.POINTER(I), ct.POINTER(I)]),
            'mc_worldgen_locate_structure': (I, [I64, I, I, I, I, I, ct.POINTER(I), ct.POINTER(I)]),
            'mc_attrs_load': (I, [P, S, P]),
            'mc_attrs_has_biomes': (I, [P, I, I]),
            'mc_attrs_biome': (U, [P, I, I, I]),
            'mc_attrs_biome_name': (S, [U]),
            'mc_worldgen_store_chunk_biomes': (I, [P, I, I, P]),
            'mc_worldgen_biome_wire_id': (I, [S]),
            'mc_store_set_dimension': (None, [P, I]),
            'mc_net_encode_chunk_data': (I, [P, I, I, P, ct.c_size_t, ct.POINTER(ct.c_size_t)]),
            'mc_net_encode_chunk_data_light': (I, [P, P, I, I, P, ct.c_size_t, ct.POINTER(ct.c_size_t)]),
            'mc_light_create': (P, []),
            'mc_light_destroy': (None, [P]),
            'mc_light_compute': (I, [P, P, I, I]),
            'mc_light_has_data': (I, [P]),
            'mc_light_sky_mask': (U, [P]),
            'mc_light_block_mask': (U, [P]),
            'mc_light_sky_at': (I, [P, I, I, I]),
            'mc_light_block_at': (I, [P, I, I, I]),
            'mc_light_get_sky': (I, [P, I, I, I, I]),
            'mc_world_dirty_clear': (None, []),
            'mc_world_dirty_count': (U64, []),
        }
        for name, (restype, argtypes) in sig.items():
            fn = getattr(self.lib, name)
            fn.restype, fn.argtypes = restype, argtypes
        self._names = {}
        self._states = {}
        self._buf = (ct.c_uint8 * 393216)()
        self._n = ct.c_size_t(0)
        self._regions = []
        for n in ('air', 'bedrock', 'stone', 'dirt', 'grass_block', 'sand', 'gravel',
                  'water', 'coal_ore', 'iron_ore', 'copper_ore', 'oak_log', 'oak_leaves'):
            idx = self.lib.mc_reg_find_block(n.encode())
            self._states[n] = self.lib.mc_reg_block_default_state(idx) if idx >= 0 else 0

    # -- registry helpers ---------------------------------------------------
    def state(self, name):
        return self._states.get(name, 0)

    def block_name(self, state):
        if state in self._names:
            return self._names[state]
        if state == 0:
            name = 'air'
        else:
            idx = self.lib.mc_reg_block_of_state(state)
            name = self.lib.mc_reg_block_name(idx).decode('utf-8', errors='replace')
        self._names[state] = name
        return name

    def is_block(self, state, name):
        return self.block_name(state) == name

    def state_string(self, state):
        """完整状态串（如 `minecraft:end_portal_frame[eye=true,facing=north]`）。"""
        buf = ct.create_string_buffer(256)
        self.lib.mc_reg_state_string(state, buf, 256)
        return buf.value.decode('utf-8', errors='replace')

    # -- store helpers ------------------------------------------------------
    def new_store(self, region, cx0=0, cz0=0, cx1=2, cz1=2, *, dimension=0):
        store = self.lib.mc_store_create()
        if not store:
            raise RuntimeError('mc_store_create failed')
        self.lib.mc_store_set_dimension(store, dimension)
        rc = self.lib.mc_store_load_region(store, os.fsencode(str(region)),
                                           cx0, cz0, cx1, cz1, None)
        self._regions.append(store)
        if rc != 0:
            raise RuntimeError(f'mc_store_load_region rc={rc}')
        return store

    def close_stores(self):
        for store in self._regions:
            self.lib.mc_store_destroy(store)
        self._regions = []

    def load_chunk(self, store, cx, cz):
        err = ct.create_string_buffer(256)
        rc = self.lib.mc_store_load_chunk(store, cx, cz, err, 256)
        return rc, err.value.decode('utf-8', errors='replace')

    def get(self, store, x, y, z):
        return self.lib.mc_store_get(store, x, y, z)

    def digest(self, store, cx, cz):
        """SHA-256 over all 24 raw sections (exact block content, including air)."""
        h = hashlib.sha256()
        for si in range(24):
            ptr = self.lib.mc_store_section_ptr(store, cx, cz, si)
            if not ptr:
                h.update(b'\x00' * 8)
            else:
                h.update(ct.string_at(ptr, 8192))
        return h.hexdigest()

    def encode(self, store, cx, cz, *, light=None):
        buf, n = self._buf, self._n
        if light is None:
            rc = self.lib.mc_net_encode_chunk_data(store, cx, cz, buf, len(buf), ct.byref(n))
        else:
            rc = self.lib.mc_net_encode_chunk_data_light(
                store, light, cx, cz, buf, len(buf), ct.byref(n))
        if rc != 0:
            return rc, b''
        return rc, bytes(buf[:n.value])

    def biome_cells(self, seed, cx, cz):
        cells = (ct.c_uint8 * (24 * 64))()
        rc = self.lib.mc_worldgen_chunk_biomes(seed, cx, cz, cells)
        if rc != 0:
            return None
        return bytes(cells)

    def store_biome_cells(self, store, cx, cz):
        cells = (ct.c_uint8 * (24 * 64))()
        rc = self.lib.mc_worldgen_store_chunk_biomes(store, cx, cz, cells)
        return bytes(cells) if rc else None


# ---------------------------------------------------------------------------
#  Chunk Data (0x2C) payload decoder (protocol 774, server payload w/o packet id)
# ---------------------------------------------------------------------------
def read_vi(buf, off):
    val = 0
    for shift in range(0, 35, 7):
        b = buf[off]
        off += 1
        val |= (b & 0x7F) << shift
        if b < 0x80:
            return val, off
    raise ValueError('bad varint')


def decode_indices(longs, bits, per, count, palette):
    mask = (1 << bits) - 1
    out = []
    for idx in range(count):
        w = longs[idx // per]
        v = (w >> ((idx % per) * bits)) & mask
        out.append(palette[v] if palette is not None else v)
    return out


def hm_value(longs, col):
    return (longs[col // 7] >> ((col % 7) * 9)) & 0x1FF


def parse_chunk_payload(data, decode_blocks=True, section_count=24, *, known_entities=None):
    """Decode the 0x2C payload. decode_blocks=False skips block-state expansion
    (still decodes heightmaps / block counts / biomes / light) for fast scans.
    section_count: overworld 24 (y -64..319)；nether/end 16 (y 0..255, store 段 4..19)。"""
    off = 0
    cx, cz = struct.unpack_from('>ii', data, 0)
    off = 8
    hm_count, off = read_vi(data, off)
    heightmaps = {}
    for _ in range(hm_count):
        tid, off = read_vi(data, off)
        nlongs, off = read_vi(data, off)
        longs = struct.unpack_from('>%dQ' % nlongs, data, off)
        off += nlongs * 8
        heightmaps[tid] = longs
    data_len, off = read_vi(data, off)
    data_end = off + data_len
    sections = []
    for _si in range(section_count):
        block_count = struct.unpack_from('>h', data, off)[0]
        off += 2
        bits = data[off]
        off += 1
        if bits == 0:
            state, off = read_vi(data, off)
            states, palette, uniform = None, [state], state
        elif bits <= 8:
            plen, off = read_vi(data, off)
            palette = []
            for _ in range(plen):
                v, off = read_vi(data, off)
                palette.append(v)
            per = 64 // bits
            nlongs = (4096 + per - 1) // per
            longs = struct.unpack_from('>%dQ' % nlongs, data, off)
            off += nlongs * 8
            states = decode_indices(longs, bits, per, 4096, palette) if decode_blocks else None
            uniform = None
        elif bits == 15:
            per = 64 // 15
            nlongs = (4096 + per - 1) // per
            longs = struct.unpack_from('>%dQ' % nlongs, data, off)
            off += nlongs * 8
            states = decode_indices(longs, 15, per, 4096, None) if decode_blocks else None
            palette, uniform = None, None
        else:
            raise ValueError(f'section bits {bits}')
        bbits = data[off]
        off += 1
        if bbits == 0:
            bid, off = read_vi(data, off)
            bcells, bpalette = [bid] * 64, [bid]
        elif bbits in (1, 2, 3):
            plen, off = read_vi(data, off)
            bpalette = []
            for _ in range(plen):
                v, off = read_vi(data, off)
                bpalette.append(v)
            per = 64 // bbits
            nlongs = (64 + per - 1) // per
            longs = struct.unpack_from('>%dQ' % nlongs, data, off)
            off += nlongs * 8
            bcells = decode_indices(longs, bbits, per, 64, bpalette)
        elif bbits == 7:
            per = 64 // 7
            nlongs = (64 + per - 1) // per
            longs = struct.unpack_from('>%dQ' % nlongs, data, off)
            off += nlongs * 8
            bcells = decode_indices(longs, 7, per, 64, None)
            bpalette = None
        else:
            raise ValueError(f'biome bits {bbits}')
        sections.append({
            'block_count': block_count, 'bits': bits, 'palette': palette,
            'states': states, 'uniform': uniform,
            'biomes': bcells, 'biome_palette': bpalette,
        })
    assert off == data_end, (off, data_end)
    nbe, off = read_vi(data, off)
    spawners = {}
    seen_entities = set()
    for _ in range(nbe):
        xz, y = struct.unpack_from('>Bh', data, off)
        kind, off = read_vi(data, off + 3)
        pos = cx * 16 + (xz >> 4), y, cz * 16 + (xz & 15)
        if kind != 9 and (known_entities is None or known_entities.get(pos) != kind):
            raise ValueError(f'unexpected generated block entity type: {kind} at {pos}')
        if pos in seen_entities:
            raise ValueError(f'duplicate block entity at {pos}')
        seen_entities.add(pos)
        value, size = nbt_decode(data[off:], network=True)
        off += size
        if kind == 9:
            spawners[pos] = value
    block_entities_end = off
    masks = []
    for _ in range(4):
        n, off = read_vi(data, off)
        if n == 0:
            masks.append(0)
            continue
        words = struct.unpack_from('>%dQ' % n, data, off)
        off += n * 8
        masks.append(words[0] & 0x3FFFFFF if words else 0)
    sky_mask, block_mask, sky_empty, block_empty = masks

    def read_arrays(mask):
        nonlocal off
        n, off = read_vi(data, off)
        bits = [i for i in range(26) if (mask >> i) & 1]
        out = {}
        for i in range(n):
            ln, off = read_vi(data, off)
            if ln != 2048:
                raise ValueError(f'light array len {ln}')
            out[bits[i]] = data[off:off + 2048]
            off += 2048
        return out

    sky_arrays = read_arrays(sky_mask)
    block_arrays = read_arrays(block_mask)
    assert off == len(data), (off, len(data))
    return {
        'cx': cx, 'cz': cz, 'heightmaps': heightmaps, 'sections': sections,
        'block_entities_end': block_entities_end, 'spawners': spawners,
        'sky_mask': sky_mask, 'block_mask': block_mask,
        'sky_empty': sky_empty, 'block_empty': block_empty,
        'sky_arrays': sky_arrays, 'block_arrays': block_arrays,
    }


def section_state(parsed, si, ly, lz, lx):
    sec = parsed['sections'][si]
    if sec['uniform'] is not None:
        return sec['uniform']
    return sec['states'][(ly * 16 + lz) * 16 + lx]


def packet_state(parsed, x, y, z):
    si = (y + 64) >> 4
    ly = (y + 64) & 15
    return section_state(parsed, si, ly, z & 15, x & 15)


def nibble_get(arr, lx, ly, lz):
    idx = (ly * 16 + lz) * 16 + lx
    return (arr[idx >> 1] >> ((idx & 1) * 4)) & 0x0F


def packet_light_at(arrays, data_mask, empty_mask, x, y, z):
    """Read a light nibble from a 0x2C payload.  Data-mask sections carry an array;
    empty-mask sections are explicitly all zero; anything else is absent (-1)."""
    if y < -64 or y > 319:
        return -1
    si = ((y + 64) >> 4) + 1
    bit = 1 << si
    if data_mask & bit:
        arr = arrays.get(si)
        if arr is None:
            return -1
        return nibble_get(arr, x & 15, y & 15, z & 15)
    if empty_mask & bit:
        return 0
    return -1


# ---------------------------------------------------------------------------
#  Worldgen section checks
# ---------------------------------------------------------------------------
SURFACE_FOR_BIOME = {
    35: ('sand', 'gravel', 'clay'), 13: ('sand', 'gravel', 'clay'), 3: ('sand',),
    40: ('grass_block',), 21: ('grass_block',), 62: ('grass_block',),
}
# 第 114 轮：新群系在 main 中完成 bridge 初始化后追加到 SURFACE_FOR_BIOME/BIOME_NAMES。
WATER_BIOMES = {35, 13}
# 第 122 轮：废弃传送门方块（overworld 自然群系不会出现；用于地形/特征识别）。
PORTAL_BLOCKS = ('netherrack', 'obsidian', 'crying_obsidian', 'gold_block')


def generated_chunk_list():
    view = [(cx, cz) for cz in range(-3, 4) for cx in range(13, 20)
            if not (-11 <= cx <= 14 and -11 <= cz <= 14)]
    far = [(-12, 0), (-12, -12), (0, -12), (0, 15), (15, 0), (15, 15),
           (20, 20), (40, 40), (-20, -20), (-20, 20), (20, -20),
           (40, 0), (0, 40), (-40, 0), (0, -40), (17, -14), (-15, 31),
           (31, -8),   # 第 155 轮：全雪原足迹 7×7 的雪屋站点（(0,15) 足迹含 taiga 且与传送门重叠）
           (-4, -40),  # 第 159 轮：全森林足迹 13×13 的林地府邸站点
           (22, 8),    # 第 164 轮：全针叶林足迹 9×9 的古迹废墟站点
           (-17, -27)] # 第 166 轮：全海洋足迹 15×15 的海底神殿站点
    return view + far


VILLAGE_CRAFTS = frozenset((
    'blast_furnace', 'smoker', 'cartography_table', 'brewing_stand', 'barrel',
    'fletching_table', 'cauldron', 'lectern', 'stonecutter', 'loom', 'smithing_table', 'grindstone',
))
FURNITURE = VILLAGE_CRAFTS | {'composter', 'red_bed'}


def village_side(b, store, x, y, z, side):
    """Verify one complete bed and workstation relative to the interior torch."""
    for dz, part in ((-1, 'head'), (0, 'foot')):
        state = b.get(store, x + side, y, z + dz)
        if not b.is_block(state, 'red_bed'):
            return False
        props = b.state_string(state).partition('[')[2].rstrip(']').split(',')
        if set(props) != {'facing=north', 'occupied=false', 'part=' + part}:
            return False
    job = b.block_name(b.get(store, x + side, y, z + 1))
    return job == 'composter' if side < 0 else job in VILLAGE_CRAFTS


def village_furniture(b, store, x, y, z, name):
    # The surface probe samples h+1 at different heights, not a single
    # floor. Do not allow an isolated workstation or an orphan bed half.
    if name not in FURNITURE:
        return False
    for dz in ((-1, 0) if name == 'red_bed' else (1,)):
        for side in (-1, 1):
            tx, tz = x - side, z - dz
            if (b.is_block(b.get(store, tx, y, tz), 'torch') and
                    b.is_block(b.get(store, tx, y - 1, tz), 'oak_planks') and
                    village_side(b, store, tx, y, tz, side)):
                return True
    return False


def check_generated_terrain(b, store, seed, chunks, checks):
    """Per-column surface/sea/bedrock/biome checks on generated chunks."""
    bad = []
    biome_count = collections.Counter()
    ocean_cols = land_cols = 0
    for (cx, cz) in chunks:
        # 第 121 轮：本区块是否存在沙漠水井（中心本地 8,8；井顶 h+5 砂岩 + 中心水）。
        wcx0, wcz0 = cx * 16 + 8, cz * 16 + 8
        w_h = b.lib.mc_worldgen_height(seed, wcx0, wcz0)
        well_here = (b.block_name(b.get(store, wcx0, w_h + 5, wcz0)) == 'sandstone'
                     and b.block_name(b.get(store, wcx0, w_h + 1, wcz0)) == 'water')
        # 第 122 轮：本区块是否含废弃传送门（任一下界岩/黑曜石/哭黑曜石/金块）。
        portal_here = False
        for plz in range(16):
            if portal_here:
                break
            for plx in range(16):
                pw = cx * 16 + plx
                pz = cz * 16 + plz
                phh = b.lib.mc_worldgen_height(seed, pw, pz)
                for py in range(max(phh, 60), min(phh + 6, 100) + 1):
                    if b.block_name(b.get(store, pw, py, pz)) in PORTAL_BLOCKS:
                        portal_here = True
                        break
                if portal_here:
                    break
        # 第 126 轮：本区块是否含村庄（室内火把 torch 在 h+1..h+9 范围）。
        village_here = False
        for plz in range(16):
            if village_here:
                break
            for plx in range(16):
                pw = cx * 16 + plx
                pz = cz * 16 + plz
                phh = b.lib.mc_worldgen_height(seed, pw, pz)
                for py in range(max(phh, 60), 104):
                    if b.block_name(b.get(store, pw, py, pz)) == 'torch':
                        village_here = True
                        break
                if village_here:
                    break
        # 第 129 轮：本区块是否含沙漠金字塔（橙色陶瓦角饰在 y 60..95）。
        pyramid_here = False
        for plz in range(16):
            if pyramid_here:
                break
            for plx in range(16):
                pw, pz = cx * 16 + plx, cz * 16 + plz
                for py in range(60, 96):
                    if b.block_name(b.get(store, pw, py, pz)) == 'orange_terracotta':
                        pyramid_here = True
                        break
                if pyramid_here:
                    break
        # 第 143 轮：本区块是否含沼泽女巫小屋（炼药锅在 y 70..100；7×7 足迹 x1..7,z5..11）。
        hut_here = False
        for plz in range(5, 12):
            if hut_here:
                break
            for plx in range(1, 8):
                pw, pz = cx * 16 + plx, cz * 16 + plz
                for py in range(70, 101):
                    if b.block_name(b.get(store, pw, py, pz)) == 'cauldron':
                        hut_here = True
                        break
                if hut_here:
                    break
        # 第 149 轮：本区块是否含丛林神庙（雕纹石砖在 y 60..105；要塞雕纹在 y<0 不计）。
        temple_here = False
        for plz in range(4, 13):
            if temple_here:
                break
            for plx in range(4, 13):
                pw, pz = cx * 16 + plx, cz * 16 + plz
                for py in range(60, 106):
                    if b.block_name(b.get(store, pw, py, pz)) == 'chiseled_stone_bricks':
                        temple_here = True
                        break
                if temple_here:
                    break
        # 第 151 轮：本区块是否含掠夺者前哨（中心 savanna；白羊毛帐篷顶在 y 60..110）。
        outpost_here = False
        if b.lib.mc_worldgen_biome_wire_id(b'minecraft:savanna') == b.lib.mc_worldgen_biome(
                seed, cx * 16 + 8, cz * 16 + 8):
            for plz in range(1, 12):
                if outpost_here:
                    break
                for plx in range(1, 11):
                    pw, pz = cx * 16 + plx, cz * 16 + plz
                    for py in range(60, 111):
                        if b.block_name(b.get(store, pw, py, pz)) == 'white_wool':
                            outpost_here = True
                            break
                    if outpost_here:
                        break
        # 第 153 轮：本区块是否含船难（中心 beach；白羊毛帆在 x7..15,z7..15 的 y 60..110）。
        ship_here = False
        if b.lib.mc_worldgen_biome_wire_id(b'minecraft:beach') == b.lib.mc_worldgen_biome(
                seed, cx * 16 + 8, cz * 16 + 8):
            for slz in range(7, 16):
                if ship_here:
                    break
                for slx in range(7, 16):
                    swx, swz = cx * 16 + slx, cz * 16 + slz
                    for sy in range(60, 111):
                        if b.block_name(b.get(store, swx, sy, swz)) == 'white_wool':
                            ship_here = True
                            break
                    if ship_here:
                        break
        # 第 155 轮：本区块是否含雪屋（x4..10,z4..10 的 snow_block，y 60..110）。
        igloo_here = False
        for ilz in range(4, 11):
            if igloo_here:
                break
            for ilx in range(4, 11):
                iwx, iwz = cx * 16 + ilx, cz * 16 + ilz
                for iy in range(60, 111):
                    if b.block_name(b.get(store, iwx, iy, iwz)) == 'snow_block':
                        igloo_here = True
                        break
                if igloo_here:
                    break
        # 第 159 轮：本区块是否含林地府邸（x0..12,z0..12 的 bookshelf，y 60..120）。
        mansion_here = False
        for mlz in range(0, 13):
            if mansion_here:
                break
            for mlx in range(0, 13):
                mwx, mwz = cx * 16 + mlx, cz * 16 + mlz
                for my in range(60, 121):
                    if b.block_name(b.get(store, mwx, my, mwz)) == 'bookshelf':
                        mansion_here = True
                        break
                if mansion_here:
                    break
        # 第 164 轮：本区块是否含古迹废墟（x0..8,z0..8 的 mud_bricks，y 60..95）。
        trail_here = False
        for tlz in range(0, 9):
            if trail_here:
                break
            for tlx in range(0, 9):
                twx, twz = cx * 16 + tlx, cz * 16 + tlz
                for ty in range(60, 96):
                    if b.block_name(b.get(store, twx, ty, twz)) == 'mud_bricks':
                        trail_here = True
                        break
                if trail_here:
                    break
        # 第 166 轮：本区块是否含海底神殿（x1..15,z1..15 的 sea_lantern，y 50..62）。
        monument_here = False
        for mlz in range(1, 16):
            if monument_here:
                break
            for mlx in range(1, 16):
                mwx, mwz = cx * 16 + mlx, cz * 16 + mlz
                for my in range(50, 63):
                    if b.block_name(b.get(store, mwx, my, mwz)) == 'sea_lantern':
                        monument_here = True
                        break
                if monument_here:
                    break
        # 第 173 轮：本区块是否含海底废墟（x9..15,z0..6 的 mossy_stone_bricks，y 60..75）。
        oceanruin_here = False
        for rlz in range(0, 7):
            if oceanruin_here:
                break
            for rlx in range(9, 16):
                rwx, rwz = cx * 16 + rlx, cz * 16 + rlz
                for ry in range(60, 76):
                    if b.block_name(b.get(store, rwx, ry, rwz)) == 'mossy_stone_bricks':
                        oceanruin_here = True
                        break
                if oceanruin_here:
                    break
        for lz in range(16):
            for lx in range(16):
                wx, wz = cx * 16 + lx, cz * 16 + lz
                h = b.lib.mc_worldgen_height(seed, wx, wz)
                biome = b.lib.mc_worldgen_biome(seed, wx, wz)
                biome_count[biome] += 1
                if b.block_name(b.get(store, wx, -64, wz)) != 'bedrock':
                    bad.append(f'bedrock({wx},{wz})')
                top = b.get(store, wx, h, wz)
                top_name = b.block_name(top)
                # 第 121 轮：沙漠水井 5x5 范围（中心 ±2）内顶层可为井水/井台砂岩。
                in_well = well_here and abs(lx - 8) <= 2 and abs(lz - 8) <= 2
                if (top_name not in SURFACE_FOR_BIOME.get(biome, ())
                        and not (top_name == 'water' and biome in POND_BIOMES)
                        and not (in_well and top_name in ('water', 'sandstone', 'sand'))
                        and not (portal_here and top_name in PORTAL_BLOCKS)
                        and not (village_here and top_name in ('oak_planks', 'gravel',
                                                               'cobblestone', 'wheat',
                                                               'carrots', 'potatoes',
                                                               'beetroots',
                                                               'farmland', 'water'))
                        and not (pyramid_here and top_name in ('sandstone',
                                                               'orange_terracotta'))
                        and not (hut_here and 1 <= lx <= 7 and 5 <= lz <= 11
                                 and top_name in ('spruce_planks', 'cobblestone'))
                        and not (temple_here and 4 <= lx <= 12 and 4 <= lz <= 12
                                 and top_name in ('mossy_cobblestone', 'cobblestone',
                                                  'stone_bricks', 'chiseled_stone_bricks'))
                        and not (outpost_here and 1 <= lx <= 10 and 1 <= lz <= 11
                                 and top_name in ('cobblestone', 'dark_oak_planks',
                                                  'dark_oak_log', 'white_wool'))
                        and not (ship_here and 7 <= lx <= 15 and 7 <= lz <= 15
                                 and top_name in ('oak_planks', 'spruce_planks',
                                                  'spruce_log', 'white_wool'))
                        and not (igloo_here and 4 <= lx <= 10 and 4 <= lz <= 10
                                 and top_name in ('snow_block', 'packed_ice'))
                        and not (igloo_here and lx == 8 and lz == 6
                                 and top_name == 'ladder')
                        and not (mansion_here and 0 <= lx <= 12 and 0 <= lz <= 12
                                 and top_name in ('cobblestone', 'dark_oak_planks'))
                        and not (trail_here and 0 <= lx <= 8 and 0 <= lz <= 8
                                 and top_name in ('coarse_dirt', 'gravel', 'mud_bricks',
                                                  'packed_mud', 'mossy_cobblestone',
                                                  'cobblestone'))
                        and not (oceanruin_here and 9 <= lx <= 15 and 0 <= lz <= 6
                                 and top_name in ('sand', 'mossy_stone_bricks',
                                                  'stone_bricks', 'chiseled_stone_bricks',
                                                  'sandstone', 'chiseled_sandstone',
                                                  'cut_sandstone'))):
                    bad.append(f'surface({wx},{h},{wz})={top_name} biome={biome}')
                if len(bad) > 12:
                    break
                if biome in WATER_BIOMES:
                    ocean_cols += 1
                    # h < 63; water fills h+1..63 and y=64 is air.
                    # 第 166 轮：海底神殿足迹 x1..15,z1..15（by=54..62 结构，水面 63 保留）——
                    # 该足迹的水柱由 features.ocean_monument_layout 逐格校验（填基/海晶石/空气）。
                    in_monument = (monument_here and 1 <= lx <= 15 and 1 <= lz <= 15)
                    if not in_monument:
                        for y in range(h + 1, 64):
                            if b.block_name(b.get(store, wx, y, wz)) != 'water':
                                bad.append(f'water({wx},{y},{wz})')
                                break
                    if b.block_name(b.get(store, wx, 64, wz)) != 'air':
                        bad.append(f'above-water({wx},64,{wz})')
                    if top_name not in ('sand', 'gravel', 'clay'):
                        bad.append(f'ocean-floor({wx},{h},{wz})={top_name}')
                else:
                    land_cols += 1
                    # Beach: sand; land: grass + 3 dirt below; no water above.
                    sub = ('red_sand' if biome in RED_SAND_SUBSURFACE
                           else ('sand' if biome in SAND_SUBSURFACE else 'dirt'))
                    for y in (h - 1, h - 2, h - 3):
                        nm_sub = b.block_name(b.get(store, wx, y, wz))
                        if nm_sub != sub and not (igloo_here and lx == 8 and lz == 6
                                                  and nm_sub == 'ladder'):
                            bad.append(f'subsurface({wx},{y},{wz})={nm_sub} want {sub} biome={biome}')
                            break
                    # 第 112 轮：树冠/树干/短草/花可出现在地表上方 h+1。
                    above_ok = ('air', 'oak_log', 'oak_leaves', 'birch_log', 'birch_leaves',
                                'spruce_log', 'spruce_leaves',
                                'acacia_log', 'acacia_leaves', 'short_grass',
                                'dandelion', 'poppy', 'cornflower',
                                'cactus', 'dead_bush', 'snow', 'blue_orchid', 'melon',
                                'pumpkin', 'water', 'sandstone',
                                'netherrack', 'obsidian', 'crying_obsidian', 'gold_block',
                                'oak_planks', 'cobblestone', 'oak_log', 'glass', 'torch',
                                'gravel', 'orange_terracotta', 'wheat', 'carrots',
                                'potatoes', 'beetroots', 'farmland',
                                'spruce_planks', 'spruce_log', 'cauldron',
                                'crafting_table', 'mossy_cobblestone',
                                'stone_bricks', 'chiseled_stone_bricks',
                                'dark_oak_log', 'dark_oak_planks', 'white_wool',
                                'oak_fence', 'iron_bars',
                                'snow_block', 'packed_ice', 'ice', 'white_carpet',
                                'furnace', 'bookshelf',
                                'coarse_dirt', 'mud_bricks', 'packed_mud',
                                'terracotta', 'white_terracotta', 'yellow_terracotta',
                                'brown_terracotta', 'light_blue_terracotta',
                                'sand', 'mossy_stone_bricks', 'cracked_stone_bricks',
                                'chiseled_sandstone', 'cut_sandstone', 'ladder')
                    above = b.block_name(b.get(store, wx, h + 1, wz))
                    if above not in above_ok and not (village_here and
                            village_furniture(b, store, wx, h + 1, wz, above)):
                        bad.append(f'land-above({wx},{h + 1},{wz})={above}')
                    # Bedrock gradient protects bottom: -60..-57 never air/cave.
                    for y in (-60, -59, -58, -57):
                        if b.block_name(b.get(store, wx, y, wz)) == 'air':
                            bad.append(f'bottom-hole({wx},{y},{wz})')
                            break
                if len(bad) > 12:
                    break
            if len(bad) > 12:
                break
        if len(bad) > 12:
            break
    checks.check('terrain.surface_bedrock_water_columns', not bad,
                 f'chunks={len(chunks)} ocean_cols={ocean_cols} land_cols={land_cols} bad={bad[:4]}')
    checks.check('biomes.all_six_present', all(biome_count[k] > 0 for k in (3, 13, 21, 35, 40, 62)),
                 {BIOME_NAMES.get(k, k): v for k, v in sorted(biome_count.items())})
    checks.check('biomes.expanded_present',
                 bool(NEW_BIOMES) and all(biome_count[k] > 0 for k in NEW_BIOMES),
                 {BIOME_NAMES.get(k, k): biome_count[k] for k in sorted(NEW_BIOMES)})
    return biome_count


ORE_NAMES = ('coal_ore', 'iron_ore', 'copper_ore', 'gold_ore', 'redstone_ore',
             'diamond_ore', 'lapis_ore', 'emerald_ore',
             'deepslate_coal_ore', 'deepslate_iron_ore', 'deepslate_copper_ore',
             'deepslate_gold_ore', 'deepslate_redstone_ore', 'deepslate_diamond_ore',
             'deepslate_lapis_ore')
DEEPSLATE_ORE_NAMES = tuple(n for n in ORE_NAMES if n.startswith('deepslate_'))
LOG_NAMES = ('oak_log', 'birch_log', 'spruce_log', 'acacia_log')
LEAF_NAMES = ('oak_leaves', 'birch_leaves', 'spruce_leaves', 'acacia_leaves')
VEG_NAMES = ('short_grass', 'dandelion', 'poppy', 'cornflower')
NEW_BIOME_FEATURES = ('cactus', 'dead_bush', 'snow', 'blue_orchid', 'melon', 'pumpkin')
TERRACOTTA_NAMES = ('terracotta', 'orange_terracotta', 'yellow_terracotta',
                    'white_terracotta', 'brown_terracotta', 'light_gray_terracotta',
                    'red_terracotta')


def scan_features(b, store, seed, chunks):
    """Count caves / ores / trees / vegetation in generated chunks."""
    counts = collections.Counter()
    cave_chunks = 0
    tree_chunks = 0
    ore_above_surface = 0
    tree_bad = 0
    for (cx, cz) in chunks:
        cave = 0
        logs = leaves = 0
        for lz in range(16):
            for lx in range(16):
                wx, wz = cx * 16 + lx, cz * 16 + lz
                h = b.lib.mc_worldgen_height(seed, wx, wz)
                top_name = b.block_name(b.get(store, wx, h, wz))
                if top_name == 'water' and b.lib.mc_worldgen_biome(seed, wx, wz) not in WATER_BIOMES:
                    counts['ponds'] += 1
                elif top_name == 'clay':
                    counts['clay'] += 1
                # Caves: air strictly below the protected top 8 layers, y>=-56.
                if h - 8 >= -56:
                    for y in range(-56, h - 7):
                        st = b.get(store, wx, y, wz)
                        if st == 0:
                            cave += 1
                        elif b.block_name(st) == 'lava':
                            counts['lava'] += 1
                        elif b.block_name(st) == 'water':
                            counts['cave_water'] += 1
                # Ores: scan the stone body (below top 8 layers down to -57).
                y_lo = max(-57, -64)
                y_hi = h - 8
                for y in range(y_lo, y_hi + 1):
                    name = b.block_name(b.get(store, wx, y, wz))
                    if name == 'deepslate':
                        counts['deepslate'] += 1
                    elif name in ORE_NAMES:
                        counts[name] += 1
                    elif name in TERRACOTTA_NAMES:
                        counts['terracotta'] += 1
                # protected top: y in [h-7, h] must be solid (no cave / no air).
                for y in range(h - 7, h + 1):
                    if b.get(store, wx, y, wz) == 0:
                        tree_bad += 1  # reuse counter: protected-top hole
                        break
                # Trees/vegetation above surface (bounded to h+10).
                top_y = min(h + 10, 319)
                for y in range(h + 1, top_y + 1):
                    name = b.block_name(b.get(store, wx, y, wz))
                    if name in LOG_NAMES:
                        logs += 1
                        counts[name] += 1
                        # trunk base must sit on grass surface；金合欢斜枝可出现在
                        # 邻列 h 之上（y>h+1），只校验树干底（y==h+1）。
                        if (y == h + 1
                                and b.block_name(b.get(store, wx, h, wz))
                                not in ('grass_block', 'oak_planks', 'cobblestone')):
                            tree_bad += 1
                    elif name in LEAF_NAMES:
                        leaves += 1
                        counts[name] += 1
                    elif name in VEG_NAMES or name in NEW_BIOME_FEATURES:
                        counts[name] += 1
        # ores must never sit in the protected surface layers
        for lz in range(0, 16, 4):
            for lx in range(0, 16, 4):
                wx, wz = cx * 16 + lx, cz * 16 + lz
                h = b.lib.mc_worldgen_height(seed, wx, wz)
                for y in range(h - 2, min(h + 2, 319)):
                    if b.block_name(b.get(store, wx, y, wz)) in ORE_NAMES:
                        ore_above_surface += 1
        if cave > 0:
            cave_chunks += 1
        if logs > 0:
            tree_chunks += 1
    return counts, cave_chunks, tree_chunks, ore_above_surface, tree_bad


# ---------------------------------------------------------------------------
#  Round 128: pure-worldgen /locate biome brute-force checks (C ABI).
# ---------------------------------------------------------------------------
def locate_bruteforce(bridge, seed, dim, origin_x, origin_z, radius, targets):
    """Independent Python brute force over 4x4 cells: representative = origin clamped into
    cell; key (d2, x, z); radius in blocks. targets: iterable of wire ids."""
    cx0 = origin_x >> 4
    cz0 = origin_z >> 4
    max_ring = (radius + 15) // 16 + 2
    r2 = radius * radius
    cells = (ct.c_uint8 * (24 * 64))()
    best = {t: None for t in targets}
    spec = {'badlands': 0}
    for cx in range(cx0 - max_ring, cx0 + max_ring + 1):
        for cz in range(cz0 - max_ring, cz0 + max_ring + 1):
            x_lo = cx * 16
            z_lo = cz * 16
            bx = 0 if x_lo <= origin_x <= x_lo + 15 else min(abs(x_lo - origin_x),
                                                             abs(x_lo + 15 - origin_x))
            bz = 0 if z_lo <= origin_z <= z_lo + 15 else min(abs(z_lo - origin_z),
                                                             abs(z_lo + 15 - origin_z))
            if bx * bx + bz * bz > r2:
                continue
            bridge.lib.mc_worldgen_chunk_biomes_dim(seed, dim, cx, cz, cells)
            for lz in range(4):
                z0 = z_lo + lz * 4
                rz = z0 if origin_z < z0 else (z0 + 3 if origin_z > z0 + 3 else origin_z)
                for lx in range(4):
                    x0 = x_lo + lx * 4
                    rx = x0 if origin_x < x0 else (x0 + 3 if origin_x > x0 + 3 else origin_x)
                    d2 = (rx - origin_x) ** 2 + (rz - origin_z) ** 2
                    if d2 > r2:
                        continue
                    bid = int(cells[lz * 4 + lx])
                    if bid in best:
                        key = (d2, rx, rz)
                        if best[bid] is None or key < best[bid]:
                            best[bid] = key
    return best


def run_locate_cabi_checks(bridge, seed, checks, result):
    """Round 128: mc_worldgen_locate_biome (pure worldgen) vs independent brute force."""
    names = ['swamp', 'jungle', 'desert', 'badlands', 'plains']
    ids = {n: int(bridge.lib.mc_worldgen_biome_wire_id(('minecraft:' + n).encode()))
           for n in names + ['mushroom_fields', 'soul_sand_valley', 'the_end']}
    out_x = ct.c_int(0)
    out_z = ct.c_int(0)

    def call(seed_, dim, target, ox, oz, radius):
        out_x.value, out_z.value = 0, 0
        rc = int(bridge.lib.mc_worldgen_locate_biome(
            seed_, dim, target, ox, oz, radius, ct.byref(out_x), ct.byref(out_z)))
        return rc, out_x.value, out_z.value

    checks.check('locate_cabi.wire_ids',
                 all(ids[n] >= 0 for n in names + ['mushroom_fields', 'soul_sand_valley',
                                                   'the_end']) and ids['badlands'] == 0,
                 str(ids))
    # Overworld: nearest cells at origin (0,0). Expected from independent brute force.
    exp = locate_bruteforce(bridge, seed, 0, 0, 0, 1024,
                            [ids[n] for n in names + ['mushroom_fields']])
    results = {}
    for n in names:
        rc, x, z = call(seed, 0, ids[n], 0, 0, 1024)
        e = exp[ids[n]]
        results[n] = {'rc': rc, 'got': [x, z], 'expected': list(e[1:]) if e else None,
                      'd2': e[0] if e else None}
        checks.check('locate_cabi.overworld_%s_matches_bruteforce' % n,
                     e is not None and rc == 0 and (x, z) == (e[1], e[2]),
                     'got=(%d,%d) rc=%d expected=%s' % (x, z, rc, e))
    # radius boundary: swamp rep (36,-57) d2=67.4^2 -> absent at 64, found at 68
    rc64, _, _ = call(seed, 0, ids['swamp'], 0, 0, 64)
    rc68, x68, z68 = call(seed, 0, ids['swamp'], 0, 0, 68)
    checks.check('locate_cabi.radius_boundary_swamp_64_vs_68',
                 rc64 == 1 and rc68 == 0 and (x68, z68) == (36, -57),
                 'rc64=%d rc68=%d coords=(%d,%d)' % (rc64, rc68, x68, z68))
    # absent biome (valid registry id, not in 13-biome worldgen) -> not found (1)
    rc_abs, _, _ = call(seed, 0, ids['mushroom_fields'], 0, 0, 1024)
    checks.check('locate_cabi.absent_mushroom_not_found', rc_abs == 1, 'rc=%d' % rc_abs)
    # determinism
    rc_a, xa, za = call(seed, 0, ids['desert'], 0, 0, 1024)
    rc_b, xb, zb = call(seed, 0, ids['desert'], 0, 0, 1024)
    checks.check('locate_cabi.deterministic_repeat',
                 rc_a == rc_b == 0 and (xa, za) == (xb, zb), '(%d,%d) vs (%d,%d)' % (xa, za, xb, zb))
    # Nether: soul_sand_valley nearest vs brute force (dim=1)
    exp_n = locate_bruteforce(bridge, seed, 1, 0, 0, 512, [ids['soul_sand_valley']])
    e_n = exp_n[ids['soul_sand_valley']]
    rc_n, xn, zn = call(seed, 1, ids['soul_sand_valley'], 0, 0, 512)
    checks.check('locate_cabi.nether_soul_sand_valley_matches_bruteforce',
                 e_n is not None and rc_n == 0 and (xn, zn) == (e_n[1], e_n[2]),
                 'got=(%d,%d) rc=%d expected=%s' % (xn, zn, rc_n, e_n))
    # End: single biome -> origin cell rep (0,0), distance 0
    rc_e, xe, ze = call(seed, 2, ids['the_end'], 0, 0, 64)
    checks.check('locate_cabi.end_the_end_at_origin',
                 rc_e == 0 and (xe, ze) == (0, 0), 'rc=%d coords=(%d,%d)' % (rc_e, xe, ze))
    # invalid params -> -1
    bad = [call(seed, 3, ids['swamp'], 0, 0, 64)[0],
           call(seed, 0, 65, 0, 0, 64)[0],
           call(seed, 0, -1, 0, 0, 64)[0],
           call(seed, 0, ids['swamp'], 0, 0, 0)[0]]
    checks.check('locate_cabi.invalid_params_rejected', all(b == -1 for b in bad), str(bad))
    result['locate_cabi'] = results


# ---------------------------------------------------------------------------
#  Round 147: /locate structure（纯世界生成结构选址 C ABI + 生成标记一致性）。
#  三维度结构；锚点按 fixture 种子（2357701890557313181）
#  由 origin (0,0) 半径 1024 实测，并用真实生成区块的结构标记逐项验证（见
#  run_locate_structure_marker_checks）。
# ---------------------------------------------------------------------------
STRUCTURE_NAMES = [
    'village_plains', 'desert_pyramid', 'swamp_hut', 'jungle_temple',
    'pillager_outpost', 'shipwreck_beached', 'igloo', 'woodland_mansion',
    'trail_ruins', 'ruined_portal', 'ocean_monument', 'ocean_ruin_cold',
    'buried_treasure', 'mineshaft', 'stronghold', 'trial_chambers', 'ancient_city',
    'fortress', 'bastion_remnant', 'nether_fossil', 'end_city',
]
STRUCTURE_DIMENSIONS = [0] * 17 + [1] * 3 + [2]
STRUCTURE_ANCHORS = [
    (7, -9), (184, -40), (36, -88), (-104, 104), (101, 54), (219, -37),
    (7, 167), (166, 182), (20, 260), (36, -28), (-264, -424), (284, 51),
    (296, -8), (-8, -23), (-8, -8), (23, -9), (7, 23),
    (0, 8), (87, 87), (229, 133), (104, 104),
]
# 生成区块后校验结构标记：kind -> (local x0,x1, z0,z1, ylo,yhi, {blocks})
STRUCTURE_MARKERS = {
    0: (2, 13, 2, 13, 60, 104, {'torch'}),
    1: (4, 12, 4, 12, 60, 96, {'orange_terracotta'}),
    2: (1, 7, 5, 11, 70, 101, {'cauldron'}),
    3: (4, 12, 4, 12, 60, 106, {'chiseled_stone_bricks'}),
    4: (1, 10, 1, 11, 60, 111, {'white_wool'}),
    5: (7, 15, 7, 15, 60, 111, {'white_wool'}),
    6: (4, 10, 4, 10, 60, 111, {'snow_block'}),
    7: (0, 12, 0, 12, 60, 121, {'bookshelf'}),
    8: (0, 8, 0, 8, 60, 96, {'mud_bricks'}),
    9: (2, 12, 2, 12, 60, 100, {'netherrack', 'crying_obsidian'}),
    10: (1, 15, 1, 15, 50, 63, {'sea_lantern'}),
    11: (9, 15, 0, 6, 60, 76, {'mossy_stone_bricks'}),
    12: (8, 8, 8, 8, 55, 69, {'chest', 'trapped_chest'}),
    13: (8, 8, 9, 9, 33, 42, {'rail'}),
    14: (6, 10, 6, 10, -40, -27, {'end_portal_frame'}),
    15: (7, 7, 7, 7, -24, -8, {'trial_spawner'}),
    16: (5, 9, 7, 7, -52, -40, {'reinforced_deepslate'}),
    17: (0, 0, 8, 8, 64, 64, {'nether_bricks'}),
    18: (7, 7, 7, 7, 31, 90, {'gold_block'}),
    19: (5, 5, 5, 5, 32, 90, {'bone_block'}),
    20: (6, 10, 6, 10, 63, 83, {'purpur_block'}),
}


def run_locate_structure_cabi_checks(bridge, seed, checks, result):
    """Round 147: mc_worldgen_locate_structure C ABI（锚点/半径/维度/非法参数）。"""
    out_x = ct.c_int(0)
    out_z = ct.c_int(0)
    fn = bridge.lib.mc_worldgen_locate_structure

    def call(seed_, dim, kind, ox, oz, radius):
        out_x.value, out_z.value = 0, 0
        rc = int(fn(seed_, dim, kind, ox, oz, radius, ct.byref(out_x), ct.byref(out_z)))
        return rc, out_x.value, out_z.value

    dim_for = bridge.lib.mc_worldgen_locate_structure_dim
    dim_for.argtypes, dim_for.restype = [ct.c_int], ct.c_int
    checks.check('locate_struct_cabi.dimension_catalog',
                 [dim_for(k) for k in range(-1, 22)] == [-1, *STRUCTURE_DIMENSIONS, -1],
                 str(STRUCTURE_DIMENSIONS))
    anchors = {}
    for k, name in enumerate(STRUCTURE_NAMES):
        rc, x, z = call(seed, STRUCTURE_DIMENSIONS[k], k, 0, 0, 1024)
        anchors[name] = [x, z]
        exp = STRUCTURE_ANCHORS[k]
        checks.check('locate_struct_cabi.%s_anchor' % name,
                     rc == 0 and (x, z) == exp,
                     'got=(%d,%d) rc=%d expected=%s' % (x, z, rc, exp))
    rc_a, xa, za = call(seed, 0, 0, 0, 0, 1024)
    rc_b, xb, zb = call(seed, 0, 0, 0, 0, 1024)
    checks.check('locate_struct_cabi.deterministic_repeat',
                 rc_a == rc_b == 0 and (xa, za) == (xb, zb),
                 '(%d,%d) vs (%d,%d)' % (xa, za, xb, zb))
    # radius = anchor horizontal distance; village (7,-9) d=11.40 -> absent 8, found 12
    r8, _, _ = call(seed, 0, 0, 0, 0, 8)
    r12, x12, z12 = call(seed, 0, 0, 0, 0, 12)
    checks.check('locate_struct_cabi.radius_boundary_village_8_vs_12',
                 r8 == 1 and r12 == 0 and (x12, z12) == (7, -9),
                 'r8=%d r12=%d coords=(%d,%d)' % (r8, r12, x12, z12))
    # hut (36,-88) d=95.06 -> absent 90, found 100
    r90, _, _ = call(seed, 0, 2, 0, 0, 90)
    r100, x100, z100 = call(seed, 0, 2, 0, 0, 100)
    checks.check('locate_struct_cabi.radius_boundary_hut_90_vs_100',
                 r90 == 1 and r100 == 0 and (x100, z100) == (36, -88),
                 'r90=%d r100=%d coords=(%d,%d)' % (r90, r100, x100, z100))
    in128 = {0, 2, 4, 9, 13, 14, 15, 16}
    got128 = {k for k in range(len(STRUCTURE_NAMES)) if call(seed, 0, k, 0, 0, 128)[0] == 0}
    checks.check('locate_struct_cabi.radius_128_site_set',
                 got128 == in128, 'got=%s expected=%s' % (sorted(got128), sorted(in128)))
    for k, dim in enumerate(STRUCTURE_DIMENSIONS):
        wrong = [call(seed, d, k, 0, 0, 1024) for d in range(3) if d != dim]
        ax, az = STRUCTURE_ANCHORS[k]
        exact = call(seed, dim, k, ax - 3, az + 4, 5)
        too_short = call(seed, dim, k, ax - 3, az + 4, 4)
        checks.check('locate_struct_cabi.%s_bounds' % STRUCTURE_NAMES[k],
                     wrong == [(1, 0, 0)] * 2 and exact == (0, ax, az)
                     and too_short == (1, 0, 0),
                     f'wrong={wrong} 5={exact} 4={too_short}')
    # This fossil only exists on a sufficiently high soul-sand-valley footprint.
    absent = call(0, 1, 19, 229, 133, 1024)
    checks.check('locate_struct_cabi.fossil_not_for_every_seed', absent == (1, 0, 0), str(absent))
    far_rcs = [call(seed, d, k, 1000000, 1000000, 1)[0]
               for k, d in enumerate(STRUCTURE_DIMENSIONS)]
    checks.check('locate_struct_cabi.far_origin_not_found',
                 all(r == 1 for r in far_rcs), 'rcs=%s' % far_rcs)
    # invalid params -> -1
    bad = [call(seed, 0, -1, 0, 0, 128)[0],
           call(seed, 0, 21, 0, 0, 128)[0],
           call(seed, 0, 0, -30000001, 0, 1)[0],
           call(seed, 1, 17, 0, 0, 8193)[0],
           call(seed, 0, 0, 0, 0, 0)[0],
           call(seed, 3, 0, 0, 0, 128)[0]]
    checks.check('locate_struct_cabi.invalid_params_rejected',
                 all(b == -1 for b in bad), str(bad))
    result['locate_struct_cabi'] = {'anchors': anchors, 'radius128': sorted(got128)}


def run_locate_structure_marker_checks(bridge, fixture, tmp, seed, checks, result):
    """Generate every reported site in its own dimension and check real block states."""
    out = (Path(tmp) / 'locstruct').resolve()
    world = stage_world(out / 'world', fixture, region_files=set(), patch_noise=True)
    try:
        stores = []
        for d, rel in enumerate(('region', 'DIM-1/region', 'DIM1/region')):
            (world / rel).mkdir(parents=True, exist_ok=True)
            stores.append(bridge.new_store(world / rel, 0, 0, 1, 1, dimension=d))
        out_x = ct.c_int(0)
        out_z = ct.c_int(0)
        fn = bridge.lib.mc_worldgen_locate_structure
        marks = {}
        for k, name in enumerate(STRUCTURE_NAMES):
            dim = STRUCTURE_DIMENSIONS[k]
            store = stores[dim]
            rc = int(fn(seed, dim, k, 0, 0, 1024, ct.byref(out_x), ct.byref(out_z)))
            ax, az = out_x.value, out_z.value
            cx, cz = ax // 16, az // 16
            lrc, lerr = bridge.load_chunk(store, cx, cz)
            x0, x1, z0, z1, ylo, yhi, blocks = STRUCTURE_MARKERS[k]
            ok = rc == 0 and lrc == 0 and any(
                bridge.block_name(bridge.get(store, cx * 16 + xx, y, cz * 16 + zz)) in blocks
                for zz in range(z0, z1 + 1) for xx in range(x0, x1 + 1)
                for y in range(ylo, yhi + 1))
            marks[name] = {'anchor': [ax, az], 'chunk': [cx, cz], 'dim': dim,
                           'load_rc': lrc, 'marker': ok, 'err': lerr}
            checks.check('locate_struct_cabi.%s_generated_marker' % name,
                         rc == 0 and lrc == 0 and ok,
                         'anchor=(%d,%d) chunk=(%d,%d) load_rc=%d marker=%s %s'
                         % (ax, az, cx, cz, lrc, ok, lerr[:80]))
        result['locate_struct_markers'] = marks
    finally:
        bridge.close_stores()


# ---------------------------------------------------------------------------
#  Round 128: /locate biome hybrid expected model + live-bot command checks.
# ---------------------------------------------------------------------------
def locate_hybrid_expected(bridge, seed, world, origin_x, origin_y, origin_z, radius,
                           targets):
    """Independent Python model of host `/locate biome`: loaded save attrs cells override
    worldgen cells; other chunks use worldgen (worldgen is enabled for the staged world).
    Returns {wire_id: (d2, x, z) or None} with representative point = origin clamped into
    the 4x4 cell, key (d2, x, z)."""
    attrs_store = bridge.new_store(world / 'region', 0, 0, 4, 4)
    rc = bridge.lib.mc_attrs_load(attrs_store, os.fsencode(str(world / 'region')), None)
    if rc != 0:
        raise RuntimeError(f'mc_attrs_load rc={rc}')
    cx0 = origin_x >> 4
    cz0 = origin_z >> 4
    max_ring = (radius + 15) // 16 + 2
    r2 = radius * radius
    cells = (ct.c_uint8 * (24 * 64))()
    best = {t: None for t in targets}
    for cx in range(cx0 - max_ring, cx0 + max_ring + 1):
        for cz in range(cz0 - max_ring, cz0 + max_ring + 1):
            x_lo = cx * 16
            z_lo = cz * 16
            bx = 0 if x_lo <= origin_x <= x_lo + 15 else min(abs(x_lo - origin_x),
                                                             abs(x_lo + 15 - origin_x))
            bz = 0 if z_lo <= origin_z <= z_lo + 15 else min(abs(z_lo - origin_z),
                                                             abs(z_lo + 15 - origin_z))
            if bx * bx + bz * bz > r2:
                continue
            has_attrs = bool(bridge.lib.mc_attrs_has_biomes(attrs_store, cx, cz))
            if not has_attrs:
                bridge.lib.mc_worldgen_chunk_biomes_dim(seed, 0, cx, cz, cells)
            for lz in range(4):
                z0 = z_lo + lz * 4
                rz = z0 if origin_z < z0 else (z0 + 3 if origin_z > z0 + 3 else origin_z)
                for lx in range(4):
                    x0 = x_lo + lx * 4
                    rx = x0 if origin_x < x0 else (x0 + 3 if origin_x > x0 + 3 else origin_x)
                    d2 = (rx - origin_x) ** 2 + (rz - origin_z) ** 2
                    if d2 > r2:
                        continue
                    if has_attrs:
                        # attrs local biome id -> name -> worldgen wire id (same space as target)
                        _aname = bridge.lib.mc_attrs_biome_name(
                            int(bridge.lib.mc_attrs_biome(attrs_store, rx, origin_y, rz)))
                        bid = (int(bridge.lib.mc_worldgen_biome_wire_id(_aname))
                               if _aname else -1)
                    else:
                        bid = int(cells[lz * 4 + lx])
                    if bid in best:
                        key = (d2, rx, rz)
                        if best[bid] is None or key < best[bid]:
                            best[bid] = key
    return best, attrs_store


def run_locate_checks(world, seed, bridge, bot, checks, result):
    """Round 128: /locate biome hybrid runtime checks on the staged non-flat world."""
    sys.path.insert(0, str(ROOT / 'tools' / 'server-bench'))
    import functional_probe as fp  # noqa: E402
    origin_x = int(math.floor(bot.pos[0])) if bot.pos else 0
    origin_y = int(math.floor(bot.pos[1])) if bot.pos else -59
    origin_z = int(math.floor(bot.pos[2])) if bot.pos else 0
    names = ('plains', 'swamp', 'badlands', 'jungle', 'desert', 'mushroom_fields')
    ids = {n: int(bridge.lib.mc_worldgen_biome_wire_id(('minecraft:' + n).encode()))
           for n in names}
    expected, _attrs_store = locate_hybrid_expected(
        bridge, seed, world, origin_x, origin_y, origin_z, 1024,
        [ids[n] for n in names])

    def run_cmd(cmd, expect, timeout=8.0):
        start = len(bot.packets)
        bot.command(cmd)
        end = time.monotonic() + timeout
        joined = ''
        while time.monotonic() < end:
            texts = []
            for p in bot.packets[start:]:
                if p[0] in (0x77, 0x3F, 0x21):
                    texts.extend(fp.nbt_texts(p[1]))
            joined = ' | '.join(texts)
            if expect in joined:
                break
            time.sleep(0.03)
        return joined

    def parse_hit(text):
        return re.search(
            r'The nearest minecraft:([a-z0-9_]+) is at \[(-?\d+), (-?\d+), (-?\d+)\] '
            r'\((\d+) blocks? away; ([^)]*)\)', text)

    loc = {'origin': [origin_x, origin_y, origin_z], 'replies': {}}
    checks.check('locate.model_wire_ids',
                 all(ids[n] >= 0 for n in names) and ids['badlands'] == 0,
                 str(ids))
    for name in ('plains', 'swamp', 'badlands', 'jungle', 'desert'):
        exp = expected[ids[name]]
        joined = run_cmd('/locate biome ' + name, 'The nearest', 8.0)
        loc['replies'][name] = joined[:260]
        m = parse_hit(joined)
        got = (int(m.group(2)), int(m.group(4))) if m else None
        checks.check('locate.%s_hybrid_coords_match' % name,
                     m is not None and m.group(1) == name and exp is not None
                     and got == (exp[1], exp[2]),
                     'expected=%s got=%s text=%r' % (exp, got, joined[:220]))
        if m is not None and exp is not None:
            dist = int(m.group(5))
            exp_dist = int(round(exp[0] ** 0.5))
            checks.check('locate.%s_distance_and_y' % name,
                         abs(dist - exp_dist) <= 1 and int(m.group(3)) == origin_y,
                         'dist=%d expected~%d y=%s origin_y=%d' % (
                             dist, exp_dist, m.group(3), origin_y))
            checks.check('locate.%s_scope_loaded_save_plus_worldgen' % name,
                         'searched loaded save + worldgen within 1024 blocks' in joined,
                         joined[:220])
    joined = run_cmd('/locate biome mushroom_fields', 'Could not find biome', 10.0)
    loc['replies']['mushroom_fields'] = joined[:260]
    checks.check('locate.absent_biome_not_found_within_1024',
                 'Could not find biome minecraft:mushroom_fields within 1024 blocks' in joined
                 and 'loaded save chunks and worldgen columns' in joined, joined[:260])
    joined2 = run_cmd('/locate biome swamp', 'The nearest', 8.0)
    checks.check('locate.deterministic_repeat_same_reply',
                 joined2 == loc['replies'].get('swamp'),
                 '%r vs %r' % (joined2[:160], (loc['replies'].get('swamp') or '')[:160]))
    # ---- /locate structure on a live worldgen host, including dimension mismatches ----
    out_x = ct.c_int(0)
    out_z = ct.c_int(0)
    sfn = bridge.lib.mc_worldgen_locate_structure
    s_expected = {}
    for k, name in enumerate(STRUCTURE_NAMES):
        rc = int(sfn(seed, 0, k, origin_x, origin_z, 1024,
                     ct.byref(out_x), ct.byref(out_z)))
        s_expected[name] = (out_x.value, out_z.value) if rc == 0 else None
    struct_replies = {}
    s_re = re.compile(
        r'The nearest minecraft:([a-z0-9_]+) is at \[(-?\d+), ~, (-?\d+)\] '
        r'\((\d+) blocks? away\)')
    for k, name in enumerate(STRUCTURE_NAMES):
        if STRUCTURE_DIMENSIONS[k]:
            target = 'the_end' if STRUCTURE_DIMENSIONS[k] == 2 else 'the_nether'
            msg = 'current: minecraft:overworld, expected: minecraft:' + target
            joined = run_cmd('/locate structure minecraft:' + name, msg, 3.0)
            checks.check('locate.structure_%s_wrong_dimension' % name,
                         msg in joined and not s_re.search(joined), joined[:200])
            continue
        joined = run_cmd('/locate structure minecraft:' + name,
                         'The nearest minecraft:' + name, 10.0)
        struct_replies[name] = joined[:260]
        m = s_re.search(joined)
        exp = s_expected[name]
        exp_dist = int(round(math.hypot(exp[0] - origin_x, exp[1] - origin_z))) if exp else None
        checks.check('locate.structure_%s_reply' % name,
                     m is not None and m.group(1) == name and exp is not None
                     and (int(m.group(2)), int(m.group(3))) == exp
                     and int(m.group(4)) == exp_dist,
                     'expected=%s dist=%s got=%r' % (exp, exp_dist, joined[:220]))
        if m is not None:
            checks.check('locate.structure_%s_vanilla_format_no_scope' % name,
                         'searched' not in joined and '[%d, ~, %d]' % exp in joined,
                         joined[:200])
    rep_village = run_cmd('/locate structure minecraft:village_plains', 'The nearest', 8.0)
    checks.check('locate.structure_deterministic_repeat',
                 rep_village == struct_replies.get('village_plains'),
                 '%r vs %r' % (rep_village[:160],
                               (struct_replies.get('village_plains') or '')[:160]))
    tag_reply = run_cmd('/locate structure #minecraft:village', 'The nearest', 8.0)
    checks.check('locate.structure_village_tag_alias_same_coords',
                 ('[%d, ~, %d]' % s_expected['village_plains']) in tag_reply
                 and 'minecraft:village_plains' in tag_reply,
                 tag_reply[:220])
    for query, key, target in (
            ('jungle_pyramid', 'jungle_pyramid', 'jungle_temple'),
            ('mansion', 'mansion', 'woodland_mansion'),
            ('monument', 'monument', 'ocean_monument'),
            ('#mineshaft', 'mineshaft', 'mineshaft'),
            ('#eye_of_ender_located', 'stronghold', 'stronghold'),
            ('#minecraft:on_trial_chambers_maps', 'trial_chambers', 'trial_chambers'),
            ('#dolphin_located', 'shipwreck_beached', 'shipwreck_beached')):
        reply = run_cmd('/locate structure ' + query, 'The nearest', 3.0)
        checks.check('locate.structure_resolved_' + query,
                     ('The nearest minecraft:%s is at [%d, ~, %d]' %
                      (key, *s_expected[target])) in reply, reply[:210])
    unidx = run_cmd('/locate structure minecraft:mineshaft_mesa', 'not indexed', 5.0)
    checks.check('locate.structure_known_unindexed_explicit',
                 'Structure minecraft:mineshaft_mesa is known but not indexed' in unidx
                 and 'minecraft:village_plains' in unidx, unidx[:260])
    unk = run_cmd('/locate structure minecraft:notastructure', 'Unknown structure', 5.0)
    checks.check('locate.structure_unknown_id_explicit',
                 'Unknown structure: minecraft:notastructure' in unk, unk[:200])
    tagbad = run_cmd('/locate structure #unknown_tag', 'Unknown structure tag', 5.0)
    checks.check('locate.structure_tag_unsupported_explicit',
                 'Unknown structure tag' in tagbad, tagbad[:200])
    usage = run_cmd('/locate structure', 'Usage: /locate', 5.0)
    checks.check('locate.structure_missing_arg_usage',
                 'Usage: /locate' in usage and 'structure' in usage, usage[:200])
    # /execute store result ... run locate structure -> 取整水平距离（round 147）
    add_obj = run_cmd('scoreboard objectives add locstruct dummy', 'Added', 5.0)
    exe = run_cmd('/execute store result score ProbeA locstruct run '
                  'locate structure minecraft:desert_pyramid', 'The nearest', 10.0)
    exp_pyr = s_expected.get('desert_pyramid')
    exp_pyr_dist = (int(round(math.hypot(exp_pyr[0] - origin_x, exp_pyr[1] - origin_z)))
                    if exp_pyr else None)
    got_score = run_cmd('scoreboard players get ProbeA locstruct', 'has ', 5.0)
    checks.check('locate.structure_execute_store_distance',
                 'Added' in add_obj and 'The nearest minecraft:desert_pyramid' in exe
                 and exp_pyr_dist is not None
                 and ('is %d' % exp_pyr_dist) in got_score,
                 'expected=%s add=%r exe=%r score=%r'
                 % (exp_pyr_dist, add_obj[:60], exe[:120], got_score[:120]))
    # Navigation dispatched by execute must use the target dimension's store.
    end = run_cmd('/execute in minecraft:the_end run locate structure end_city', 'The nearest', 3.0)
    checks.check('locate.explicit_dimension_end_city',
                 'minecraft:end_city is at [104, ~, 104]' in end, end[:220])

    def check_fill(label, command, matched, modified, timeout=4.0):
        start = len(bot.packets)
        text = run_cmd(command, 'biome entry/entries set' if matched is not None
                       else 'Cannot save biomes.dat', timeout)
        def received():
            return [body for pid, body, _ in bot.packets[start:] if pid == 0x2C]
        end_time = time.monotonic() + (2 if modified else 0.35)
        while time.monotonic() < end_time and (not modified or len(received()) < len(modified)):
            time.sleep(0.025)
        # A following command is processed on the tick thread, after the network
        # thread has had a chance to flush the pending update for this connection.
        time.sleep(0.1)
        packets = received()
        coords = sorted(struct.unpack_from('>ii', payload) for payload in packets)
        expected = (str(matched) + ' biome entry/entries set' if matched is not None
                    else 'Cannot save biomes.dat')
        checks.check('fillbiome.' + label,
                     expected in text and coords == sorted(modified),
                     f'{text[:130]!r} chunks={coords[:12]} count={len(coords)}')
        return [parse_chunk_payload(body, decode_blocks=False) for body in packets]

    # A live override must win over both stored and generated cells, including id zero.
    for biome in ('mushroom_fields', 'badlands'):
        chunks = check_fill('visible_only_' + biome, '/fillbiome ~ ~ ~ ~ ~ ~ ' + biome,
                            1, [(origin_x >> 4, origin_z >> 4)])
        cell = (((origin_y & 15) >> 2) * 16 + (origin_z & 12) + ((origin_x & 15) >> 2))
        wire = (chunks[0]['sections'][(origin_y + 64) >> 4]['biomes'][cell]
                if len(chunks) == 1 else None)
        here = run_cmd('/locate biome ' + biome, 'The nearest', 4.0)
        checks.check('locate.override_' + biome,
                     wire == ids[biome]
                     and ('[%d, %d, %d] (0 blocks away' % (origin_x, origin_y, origin_z)) in here,
                     f'wire={wire} here={here[:170]}')
    cleared = run_cmd('/locate biome mushroom_fields', 'Could not find biome', 4.0)
    checks.check('locate.override_replaced',
                 'Could not find biome minecraft:mushroom_fields' in cleared
                 and 'biome at origin is minecraft:badlands' in cleared, cleared[:230])
    here = run_cmd('/execute if biome ~ ~ ~ badlands', 'Test passed', 3.0)
    checks.check('fillbiome.execute_wire_zero', 'Test passed, count: 1' in here, here[:150])
    before = (world / 'biomes.dat').read_bytes()
    check_fill('no_match', '/fillbiome ~ ~ ~ ~ ~ ~ plains replace #is_forest', 0, [])
    check_fill('idempotent', '/fillbiome ~ ~ ~ ~ ~ ~ badlands', 1, [])
    checks.check('fillbiome.no_rewrite', before == (world / 'biomes.dat').read_bytes(),
                 'no-op and no match keep identical sidecar')
    # Disallow creation of the temp file in this disposable world, leaving the
    # original readable file in place. Check command, wire, memory and disk.
    blocked = world / 'biomes.dat.tmp'
    blocked.mkdir()
    try:
        check_fill('persist_failure', '/fillbiome ~ ~ ~ ~ ~ ~ desert replace badlands', None, [])
    finally:
        blocked.rmdir()
    after = run_cmd('/execute if biome ~ ~ ~ badlands', 'Test passed', 3.0)
    checks.check('fillbiome.rollback', before == (world / 'biomes.dat').read_bytes()
                 and 'Test passed, count: 1' in after, after[:150])
    check_fill('replace_id_zero', '/fillbiome ~ ~ ~ ~ ~ ~ #is_forest replace badlands', 1,
               [(origin_x >> 4, origin_z >> 4)])
    tag = run_cmd('/execute if biome ~ ~ ~ #is_forest', 'Test passed', 3.0)
    checks.check('fillbiome.tag_execute', 'Test passed, count: 1' in tag, tag[:150])
    # One generated and one saved cell. Quantization crosses zero at x=-1.
    pair = check_fill('filter_initial_sources',
                      '/execute store result score ProbeA locstruct run fillbiome '
                      '-1 79 0 2 78 0 mushroom_fields replace #is_overworld',
                      2, [(-1, 0), (0, 0)])
    by_x = {c['cx']: c['sections'][8]['biomes'] for c in pair}
    score = run_cmd('scoreboard players get ProbeA locstruct', 'has ', 3.0)
    checks.check('fillbiome.store_result_two_sources', 'is 2' in score and len(by_x) == 2
                 and by_x[-1][51] == ids['mushroom_fields']
                 and by_x[0][48] == ids['mushroom_fields'], score[:140])
    check_fill('replace_single_cell', '/fillbiome -1 76 0 -1 79 0 desert replace mushroom_fields',
               1, [(-1, 0)])
    changed = check_fill('filter_subset', '/fillbiome -1 76 0 2 78 0 jungle replace mushroom_fields',
                         1, [(0, 0)])
    checks.check('fillbiome.filter_subregion_wire',
                 len(changed) == 1 and changed[0]['sections'][8]['biomes'][48] == ids['jungle'],
                 'only the saved cell in (0,0) changed')
    loc['structures'] = {'expected': {k: list(v) if v else None
                                      for k, v in s_expected.items()},
                         'replies': struct_replies}
    result['locate'] = loc


# ---------------------------------------------------------------------------
#  Bot join test (real host + protocol 774 bot)
# ---------------------------------------------------------------------------
def run_bot_join(args, fixture, bridge, out_dir, checks):
    sys.path.insert(0, str(ROOT / 'tools' / 'server-bench'))
    import functional_probe as fp  # noqa: E402

    # 第 146 轮（round 108）：out 必须绝对化——host 以 cwd=out 启动，相对 --store-attach
    # 会解析到 out/ 下导致 attach 失败并回落默认世界（runner 传相对 --out 时实测）。
    out = (Path(out_dir) / 'bot').resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    # Only r.0.0.mca is copied (byte-identical): the spawn-centred 7x7 view around
    # chunk (0,0) = chunks -3..3 then straddles saved flat chunks 0..3 (16) and
    # missing negative chunks (33) that worldgen must generate.  The initial chunk
    # batch centre is always (0,0) (session.center init), and the fixture spawn is
    # already (0,-59,0), so no spawn patch or movement is needed.
    world = stage_world(out / 'world', fixture, region_files={'r.0.0.mca'},
                        patch_noise=True)
    seed = leveldat_seed(world)
    checks.check('bot.world_staged',
                 leveldat_spawn(world) == (0, -59, 0) and
                 (world / 'region' / 'r.0.0.mca').is_file() and
                 len(list((world / 'region').glob('r.*.mca'))) == 1,
                 f'spawn={leveldat_spawn(world)} seed={seed} region=r.0.0.mca only')
    port = fp.free_port()
    classes = args.classes or f'{ROOT}/java/rt/build/classes;{ROOT}/java/demo/build/classes'
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    env.pop('MCCHAJIAN_WORLDGEN', None)  # default-on policy must work without env
    ops = [{'uuid': str(uuid.UUID(bytes=fp.offline_uuid(BOT_NAME))), 'name': BOT_NAME,
            'level': 4, 'bypassesPlayerLimit': False}]
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    env['MCCHAJIAN_OPS_JSON'] = str(out / 'ops.json')
    # Host reads tools/codegen/deps-cp.txt relative to its cwd (same as functional_probe).
    deps_dir = out / 'tools' / 'codegen'
    deps_dir.mkdir(parents=True, exist_ok=True)
    (deps_dir / 'deps-cp.txt').write_bytes((ROOT / 'tools' / 'codegen' / 'deps-cp.txt').read_bytes())
    cmd = [str(Path(args.host).resolve()), '40', '--fast', '--no-probe',
           '--net-port', str(port), '--bind-ip', '127.0.0.1',
           '--store-attach', str(world / 'region'), '--store-area', '4',
           '--hold-seconds', str(args.bot_hold), '--classes', classes,
           '--max-players', '8', '--motd', 'WorldgenProbe', '--world-time', '6000']
    log_path = out / 'host.log'
    result = {'host': str(Path(args.host).resolve()), 'cmd': cmd, 'port': port,
              'seed': seed, 'world': str(world), 'chunks': [], 'failed': []}
    payloads = []

    class ChunkBot(fp.Bot):
        def handle_frame(self, raw):
            before = len(self.packets)
            super().handle_frame(raw)
            for pid, body, _rid in self.packets[before:]:
                if pid == 0x2C:
                    payloads.append(bytes(body))

    proc = None
    bot = None
    ready = False
    try:
        with log_path.open('wb') as log:
            proc = subprocess.Popen(cmd, cwd=out, env=env, stdout=log,
                                    stderr=subprocess.STDOUT)
        from host_readiness import wait_for_host
        wait_for_host(proc, log_path, args.startup_timeout)
        st = None
        for _ in range(160):
            if proc.poll() is not None:
                break
            try:
                st = fp.status_query(port)
                break
            except OSError:
                time.sleep(0.05)
        if st is None:
            tail = log_path.read_text('utf8', errors='replace')[-800:] if log_path.exists() else ''
            raise RuntimeError(f'host listener did not start (exit={proc.poll()}): {tail}')
        ready = True
        bot = None
        for _attempt in range(40):
            bot = ChunkBot(port, 1, BOT_NAME, result)
            bot.start()
            if bot.ready.wait(4):
                break
            # 第 157 轮（round 114）：就绪等待超时且 bot.error is None（config/登录阶段
            # 未见错误、仅 4s 内未到 PLAY）也按瞬态重试（同 round 112 connect 加固）；
            # 其它明确错误仍立即抛。
            if (bot.error and '正在启动' in bot.error) or bot.error is None:
                bot.close()
                time.sleep(0.15 if (bot.error and '正在启动' in bot.error) else 0.3)
                continue
            raise RuntimeError('bot failed to reach PLAY: ' + str(bot.error) +
                               ' trace=' + str(bot.trace[-8:]))
        else:
            raise RuntimeError('bot failed to reach PLAY')
        # 7x7 chunks at view radius 3; wait for the full batch.
        deadline = time.monotonic() + 8.0
        while time.monotonic() < deadline:
            if len(payloads) >= 49:
                break
            time.sleep(0.1)
        time.sleep(0.4)
        result['packets'] = dict(collections.Counter(p[0] for p in bot.packets))
        result['bot_pos'] = bot.pos
        result['bot_error'] = bot.error
        # decode_blocks=False: heightmaps/block-counts/biomes/light are enough here
        # (keeps result.json compact and the bot section fast).
        for p in payloads:
            c = parse_chunk_payload(p, decode_blocks=False)
            c['sky_arrays'] = len(c['sky_arrays'])
            c['block_arrays'] = len(c['block_arrays'])
            result['chunks'].append(c)
        # Round 128: /locate biome hybrid search (attrs + worldgen) through the live bot.
        try:
            run_locate_checks(world, seed, bridge, bot, checks, result)
        except Exception as exc:  # noqa: BLE001 - reported as a failed check
            checks.check('locate.run', False, f'exception: {exc!r}')
    finally:
        try:
            if bot is not None:
                bot.close()
        except Exception:
            pass
        if proc is not None:
            try:
                proc.wait(timeout=(args.bot_hold + 15) if ready else 2)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=10)
        result['host_exit'] = proc.returncode if proc is not None else None
        log_text = log_path.read_text('utf8', errors='replace') if log_path.exists() else ''
        result['host_log_tail'] = log_text[-1600:]
        result['crash_markers'] = [m for m in ('ACCESS_VIOLATION', 'FATAL', 'Unhandled exception',
                                               'Assertion failed', 'ABORT')
                                   if m.lower() in log_text.lower()]

    # Summarise received chunks by coordinate. Saved = chunks present in r.0.0.mca
    # (0..14 x 0..14); everything else in the spawn view is worldgen-generated.
    by_coord = {(c['cx'], c['cz']): c for c in result['chunks']}
    gen_coords = [c for c in by_coord if not (0 <= c[0] <= 14 and 0 <= c[1] <= 14)]
    saved_in_view = [c for c in by_coord if (0 <= c[0] <= 14 and 0 <= c[1] <= 14)]
    result['generated_coords'] = sorted(gen_coords)
    result['saved_coords'] = sorted(saved_in_view)
    checks.check('bot.join_and_chunks', bot is not None and bot.entity_id is not None and
                 len(result['chunks']) >= 30,
                 f'chunks={len(result["chunks"])} pos={result["bot_pos"]} err={result["bot_error"]}')
    checks.check('bot.generated_chunks_in_view', len(gen_coords) >= 20,
                 f'generated={len(gen_coords)} saved={len(saved_in_view)} coords={sorted(gen_coords)[:6]}...')
    checks.check('bot.host_clean_exit', result['host_exit'] == 0 and not result['crash_markers'],
                 f'exit={result["host_exit"]} crash={result["crash_markers"]}')

    # Decode wire biomes for generated vs saved chunks.
    gen_biomes = set()
    saved_biomes = set()
    gen_nonair = []
    gen_ok = True
    height_ok = True
    for (cx, cz), c in by_coord.items():
        biomes = set()
        for sec in c['sections']:
            biomes.update(sec['biomes'])
        nonair = sum(s['block_count'] for s in c['sections'])
        if (cx, cz) in gen_coords:
            gen_biomes |= biomes
            gen_nonair.append(nonair)
            # biome cells must match worldgen for every section/cell
            expect = bridge.biome_cells(seed, cx, cz)
            got = bytes(v for sec in c['sections'] for v in sec['biomes'])
            if got != expect or nonair < 10000:
                gen_ok = False
            # WORLD_SURFACE heightmap: ocean columns -> 63, land -> >= terrain h.
            hm = c['heightmaps'].get(1)
            if hm is None:
                height_ok = False
                continue
            for lz in range(16):
                for lx in range(16):
                    wx, wz = cx * 16 + lx, cz * 16 + lz
                    v = hm_value(hm, lz * 16 + lx)
                    h = bridge.lib.mc_worldgen_height(seed, wx, wz)
                    biome = bridge.lib.mc_worldgen_biome(seed, wx, wz)
                    river = bridge.lib.mc_worldgen_river_at(seed, wx, wz) == 1
                    # 第 123 轮：河流列河床 h=61、水 62..63 → 最高非空气 y=63 → 128。
                    want = 128 if (biome in WATER_BIOMES or river) else (h + 65)
                    if biome in WATER_BIOMES or river:
                        if v != want:
                            height_ok = False
                    elif v < want or v > want + 12:
                        height_ok = False
        else:
            saved_biomes |= biomes
    result['generated_biomes'] = sorted(gen_biomes)
    result['saved_biomes'] = sorted(saved_biomes)
    result['generated_nonair_min'] = min(gen_nonair) if gen_nonair else 0
    # The spawn view's generated subset covers beach/forest/ocean/hills; plains only
    # occurs in positive chunks (saved flat subset here).  All five main biomes are
    # proven on the generated wire in the direct store test (wire_biomes_cover_main_set).
    BOT_BIOMES = {3, 21, 35, 62}
    checks.check('bot.generated_wire_biomes_varied', BOT_BIOMES <= gen_biomes,
                 'ids=' + ','.join(BIOME_NAMES.get(i, str(i)) for i in sorted(gen_biomes)))
    checks.check('bot.generated_chunk_biomes_match_worldgen',
                 len(gen_coords) > 0 and gen_ok,
                 f'nonair_min={result["generated_nonair_min"]} generated={len(gen_coords)}')
    checks.check('bot.generated_heightmaps_plausible',
                 len(gen_coords) > 0 and height_ok,
                 'ocean columns=128(63+65), land>=h+65')
    # Saved chunks in the spawn view must stay exactly the fixture's flat chunks:
    # compare per-section non-air counts against a baseline load of the unmodified
    # fixture (flat world, worldgen disabled), and biomes must remain plains (40).
    base = bridge.new_store(fixture / 'region', 0, 0, 4, 4)
    baseline_counts = {}
    for cx in range(0, 4):
        for cz in range(0, 4):
            counts = []
            for si in range(24):
                ptr = bridge.lib.mc_store_section_ptr(base, cx, cz, si)
                if not ptr:
                    counts.append(0)
                    continue
                raw = ct.string_at(ptr, 8192)
                cnt = 0
                for i in range(0, 8192, 2):
                    if raw[i] or raw[i + 1]:
                        cnt += 1
                counts.append(cnt)
            baseline_counts[(cx, cz)] = counts
    bridge.lib.mc_store_destroy(base)
    bridge._regions.remove(base)
    saved_flat_ok = bool(saved_in_view) and saved_biomes == {40}
    saved_mismatch = []
    for (cx, cz), c in by_coord.items():
        if (cx, cz) in saved_in_view:
            got = [sec['block_count'] for sec in c['sections']]
            if got != baseline_counts.get((cx, cz)):
                saved_mismatch.append(((cx, cz), got[:3], baseline_counts.get((cx, cz), [])[:3]))
    saved_flat_ok = saved_flat_ok and not saved_mismatch
    checks.check('bot.saved_fixture_chunks_unchanged', saved_flat_ok,
                 f'saved={len(saved_in_view)} biomes={sorted(saved_biomes)} '
                 f'mismatch={saved_mismatch[:2]}')
    (out / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                     encoding='utf8')


# ---------------------------------------------------------------------------
#  Main
# ---------------------------------------------------------------------------
def end_spikes():
    """Independent 1.21.11 SpikeCacheLoader reference for the level.dat fixture."""
    # Random(2357701890557313181).nextLong() & 65535 = 59288.
    # The second shuffle uses this derived seed, unlike gateways.
    for i, j in enumerate((6, 0, 8, 7, 2, 1, 9, 4, 3, 5)):
        a = 2 * (-math.pi + math.pi / 10 * i)
        yield (math.floor(42 * math.cos(a)), math.floor(42 * math.sin(a)),
               2 + j // 3, 76 + j * 3, j in (1, 2))


def check_end_layout(b, store, checks):
    """Exercise full-height columns, cross-chunk cages and actual End 0x2C payloads."""
    chunks = sorted({(x >> 4, z >> 4) for sx, sz, r, _, _ in end_spikes()
                     for x in range(sx - r, sx + r + 1) for z in range(sz - r, sz + r + 1)})
    bad, packets, counts = [], {}, collections.Counter()
    for chunk in chunks:
        rc, raw = b.encode(store, *chunk)
        if rc or not raw:
            bad.append(('encode', chunk, rc))
            continue
        packets[chunk] = parse_chunk_payload(raw, section_count=16)

    def expect(x, y, z, name):
        state = b.get(store, x, y, z)
        wire = packets.get((x >> 4, z >> 4))
        got = section_state(wire, y >> 4, y & 15, z & 15, x & 15) if wire else None
        counts[name] += 1
        if (got != state or b.block_name(state) != name) and len(bad) < 10:
            bad.append(((x, y, z), name, b.state_string(state), got))
        return state

    bar_errors = []
    for sx, sz, r, height, guarded in end_spikes():
        for dx in range(-r, r + 1):
            for dz in range(-r, r + 1):
                x, z = sx + dx, sz + dz
                core = dx * dx + dz * dz <= r * r + 1
                for y in range(0 if core else 66, height):
                    expect(x, y, z, 'obsidian' if core else 'air')
                for dy in range(11):
                    is_bar = guarded and (abs(dx) == 2 or abs(dz) == 2 or dy == 3) and dy <= 3
                    block = ('iron_bars' if is_bar else 'bedrock' if dx == dz == dy == 0 else
                             'fire' if dx == dz == 0 and dy == 1 else 'air')
                    state = expect(x, height + dy, z, block)
                    if not is_bar:
                        continue
                    props = dict(re.findall(r'(\w+)=(true|false)', b.state_string(state)))
                    want = {'waterlogged': 'false'}
                    # An iron bar joins exactly its other horizontal cage neighbors.
                    for side, ax, az in (('north', 0, -1), ('south', 0, 1),
                                         ('west', -1, 0), ('east', 1, 0)):
                        edge = max(abs(dx + ax), abs(dz + az))
                        want[side] = str(edge == 2 or (dy == 3 and edge < 2)).lower()
                    if props != want and len(bar_errors) < 4:
                        bar_errors.append(((x, height + dy, z), props, want))
    checks.check('dimensions.end_obsidian_pillars',
                 not bad and counts['obsidian'] > 30000 and counts['bedrock'] == counts['fire'] == 10,
                 {'seed': 2357701890557313181, 'wire_chunks': len(packets),
                  'cells': dict(counts), 'bad': bad[:4]})
    checks.check('dimensions.end_iron_cages', not bar_errors and counts['iron_bars'] == 146,
                 {'bars': counts['iron_bars'], 'state_errors': bar_errors})

    extra = set()
    def ensure(x, z):
        chunk = (x >> 4, z >> 4)
        if chunk not in extra:
            rc, err = b.load_chunk(store, *chunk)
            if rc:
                raise AssertionError(('end.load', chunk, rc, err))
            extra.add(chunk)

    def name_at(x, y, z):
        return b.block_name(b.get(store, x, y, z))

    apron, slopes, heights = [], [], []
    for x in range(-8, 9):
        for z in range(-8, 9):
            if x * x + z * z <= 64:
                ensure(x, z)
                if name_at(x, 63, z) != 'end_stone' or name_at(x, 64, z) != 'air':
                    apron.append((x, z))
    for offset in (-6, 6):
        for along_x in (True, False):
            previous = None
            for step in range(-62, 63):
                x, z = (step, offset) if along_x else (offset, step)
                ensure(x, z)
                h = next((y for y in range(69, 44, -1) if name_at(x, y, z) == 'end_stone'), -1)
                if previous is not None and abs(h - previous) > 1:
                    slopes.append((x, z, previous, h))
                heights.append(h)
                previous = h
    checks.check('dimensions.end_main_island_walkable',
                 not apron and min(heights) > 45 and max(heights) - min(heights) >= 3 and not slopes,
                 {'apron_errors': apron[:3], 'path_columns': len(heights),
                  'heights': [min(heights), max(heights)], 'steps': slopes[:3]})
    # Worldgen leaves the arrival pad to the live battle manager. In the raw
    # store both chunks must be empty there, even with a random island nearby.
    obstructed = []
    for x in range(98, 103):
        for z in range(-2, 3):
            ensure(x, z)
            for y in range(49, 70):
                if name_at(x, y, z) != 'air':
                    obstructed.append((x, y, z))
    checks.check('dimensions.end_entry_platform_clear', not obstructed, obstructed[:5])

    landing_bad = []
    for i in range(20):
        a = 2 * (-math.pi + math.pi / 20 * i)
        gx, gz = math.floor(1024 * math.cos(a)), math.floor(1024 * math.sin(a))
        for x in range(gx - 1, gx + 5):
            for z in range(gz - 1, gz + 2):
                ensure(x, z)
                for y in range(61, 68):
                    want = 'end_stone' if y <= 62 else 'air'
                    if name_at(x, y, z) != want and len(landing_bad) < 5:
                        landing_bad.append((i, x, y, z, want))
    checks.check('dimensions.end_outer_gateway_landings', not landing_bad,
                 {'islands': 20, 'errors': landing_bad})
    return chunks


def check_nether_fortress(b, store, checks):
    """Check both wings on the protocol 774 chunk wire and in the block store."""
    packets = {}
    errors = []
    counts = collections.Counter()

    def expect(x, y, z, name, **props):
        chunk = x >> 4, z >> 4
        if chunk not in packets:
            rc, err = b.load_chunk(store, *chunk)
            if rc:
                raise AssertionError(('nether.fortress.load', chunk, rc, err))
            rc, raw = b.encode(store, *chunk)
            if rc:
                raise AssertionError(('nether.fortress.encode', chunk, rc))
            packets[chunk] = parse_chunk_payload(raw, section_count=16)
        wire = section_state(packets[chunk], y >> 4, y & 15, z & 15, x & 15)
        block = b.get(store, x, y, z)
        counts[name] += 1
        matches = b.block_name(block) == name and wire == block
        if props:
            actual = dict(re.findall(r'(\w+)=(\w+)', b.state_string(block)))
            matches &= all(actual.get(key) == value for key, value in props.items())
        if not matches and len(errors) < 8:
            errors.append(((x, y, z), name, props, b.state_string(block), wire))

    # Continuous central lane, including both entrances. Neither plant
    # decorations nor a high terrain sample should seal the approach.
    for x in range(-96, 97):
        for y in range(65, 69):
            expect(x, y, 8, 'air')
    open_floor = 0
    for side in (-1, 1):
        centre, face = side * 48, 'north' if side < 0 else 'south'
        for dx in range(-1, 2):
            for distance in range(1, 28):
                x, z = centre + dx, 8 + side * distance
                floor = 65 if distance == 1 else 66
                if distance <= 2:
                    expect(x, floor, z, 'nether_brick_stairs', facing=face, half='bottom',
                           shape='straight', waterlogged='false')
                else:
                    expect(x, floor, z, 'nether_bricks')
                for y in range(floor + 1, floor + 4):
                    expect(x, y, z, 'spawner' if (dx, distance, y) == (0, 21, 67) else 'air')
        for dx in (-2, 2):
            for distance in range(2, 14):
                expect(centre + dx, 67, 8 + side * distance, 'nether_brick_fence',
                       north='true', south='true', east='false', west='false')
        for dx in range(-7, 8):
            for distance in range(15, 28):
                x, z = centre + dx, 8 + side * distance
                if abs(dx) in (5, 6) and 18 <= distance <= 24:
                    expect(x, 66, z, 'soul_sand')
                    expect(x, 67, z, 'nether_wart', age='3')
                elif dx == 0 and distance == 21:
                    expect(x, 66, z, 'nether_bricks')
                    expect(x, 67, z, 'spawner')
                else:
                    expect(x, 66, z, 'nether_bricks')
                    expect(x, 67, z, 'air')
                    open_floor += 1
                for y in range(68, 72):
                    expect(x, y, z, 'air')
                expect(x, 72, z, 'glowstone' if abs(dx) == 5 and distance in (16, 26)
                       else 'nether_bricks')
                if 5 <= abs(dx) <= 7 and distance in (15, 16, 17, 25, 26, 27):
                    for y in range(20, 64):
                        expect(x, y, z, 'nether_bricks')
    cages = {p: row for packet in packets.values() for p, row in packet['spawners'].items()}
    expected = {p: {'Delay': 20, 'SpawnData': {'entity': {'id': 'minecraft:blaze'}}}
                for p in ((-48, 67, -13), (48, 67, 29))}
    checks.check('dimensions.nether_fortress_spawners', cages == expected, cages)
    checks.check('dimensions.nether_fortress_wings',
                 not errors and open_floor == 332 and counts['nether_wart'] == 56 and
                 counts['glowstone'] == 8 and counts['nether_brick_stairs'] == 12,
                 {'wire_chunks': len(packets), 'clear_hall_floors': open_floor,
                  'expected': dict(counts), 'errors': errors})


def run_dimension_checks(b, fixture, tmp, checks):
    """第 117 轮：下界/末地世界生成（真实 store 维度 1/2，空 DIM region 目录从零生成）。

    - 下界：y=0/127 基岩、下界岩地形、熔岩海、石英/下界金/古残骸/岩浆块/萤石/灵魂沙，
      无末地石；5 群系（wastes/soul_sand_valley/crimson_forest/warped_forest/
      basalt_deltas）表面与 0x2C 线缆 biome cells 一致；菌类/根植被；
    - 末地：末地石主岛、10 根按种子洗牌的黑曜石柱、双铁笼、外岛落点和紫颂植株/花；
      0x2C 线缆 biome cells = 真实 minecraft:the_end；确定性。
    """
    dim_world = stage_world(Path(tmp) / 'noise-dim', fixture, patch_noise=True)
    (dim_world / 'DIM-1' / 'region').mkdir(parents=True, exist_ok=True)
    (dim_world / 'DIM1' / 'region').mkdir(parents=True, exist_ok=True)
    out = {}

    # ---------------- Nether (dimension=1) ----------------
    n_keys = {
        'wastes': 'minecraft:nether_wastes',
        'soul_sand_valley': 'minecraft:soul_sand_valley',
        'crimson_forest': 'minecraft:crimson_forest',
        'warped_forest': 'minecraft:warped_forest',
        'basalt_deltas': 'minecraft:basalt_deltas',
    }
    n_ids = {k: b.lib.mc_worldgen_biome_wire_id(v.encode()) for k, v in n_keys.items()}
    id_to_name = {v: k for k, v in n_ids.items()}
    ns = b.lib.mc_store_create()
    b.lib.mc_store_set_dimension(ns, 1)
    b._regions.append(ns)
    rc_n = b.lib.mc_store_load_region(ns, os.fsencode(str(dim_world / 'DIM-1' / 'region')),
                                      0, 0, 1, 1, None)
    # 第 118 轮：先在 (-10..10 步 2) 区块网格用 C++ 线缆 cells 找齐 5 群系，再选代表性
    # 区块生成并逐列校验“群系 cells ↔ 顶层方块”。
    grid_biomes = set()
    cands = {}
    seed64 = ct.c_int64(2357701890557313181)
    for gcz in range(-10, 11, 2):
        for gcx in range(-10, 11, 2):
            gcells = (ct.c_uint8 * (24 * 64))()
            if b.lib.mc_worldgen_chunk_biomes_dim(seed64, 1, gcx, gcz, gcells) != 0:
                continue
            vals = set(int(v) for v in gcells)
            grid_biomes.update(vals)
            for v in vals:
                lst = cands.setdefault(v, [])
                if len(lst) < 3:
                    lst.append((gcx, gcz))
    n_chunks = [(0, 0), (1, 0), (-1, 2), (5, 5)]
    for v in sorted(cands):
        for c in cands[v]:
            if c not in n_chunks:
                n_chunks.append(c)
    # 每个群系至少保留 2 个候选区块（提高非熔岩表面采样概率），总量控制 <= 14。
    n_chunks = n_chunks[:14]
    # 第 177 轮（round 125）：下界化石固定站点 (14,8)（3×3 群系 cell 全 soul_sand_valley，
    # h 47..50 无熔岩海；x=224..239, z=128..143，避开桥/堡垒）。
    if (14, 8) not in n_chunks:
        n_chunks.append((14, 8))
    # 第 120 轮：下界要塞桥沿 x 轴 z=6..10、x∈[-96,96] → 区块 cx -6..6, cz 0。
    bridge_chunks = [(bx, 0) for bx in range(-6, 7)]
    n_chunks = bridge_chunks + [c for c in n_chunks if c not in bridge_chunks]
    n_loads = {c: b.load_chunk(ns, *c)[0] for c in n_chunks}
    ncnt = collections.Counter()
    n_bed_ok = True
    n_seen = 0
    n_biome_cols = collections.Counter()
    n_biome_top = collections.defaultdict(collections.Counter)
    # 熔岩海（y<=31）覆盖的列顶层为 lava，对所有群系合法；其余列必须与该群系表面规则一致。
    # 下界要塞桥（nether_bricks/fence）覆盖在任意群系地表之上，顶层允许。
    bridge_top = {'nether_bricks', 'nether_brick_fence'}
    # 第 162 轮（round 117）：下界堡垒遗迹（固定区块 (5,5)，足迹 x1..13,z1..13）顶层允许块。
    BASTION_CHUNK = (5, 5)
    BASTION_TOPS = {'polished_blackstone_bricks', 'chiseled_polished_blackstone',
                    'shroomlight', 'gold_block'}
    # 第 125 轮：巨型菌（菌柄/疣块/菌光体）位于地表上方，顶层判定跳过它们。
    huge_fungi = {'crimson_stem', 'warped_stem', 'nether_wart_block',
                  'warped_wart_block', 'shroomlight'}
    allowed_top = {
        n_ids['wastes']: {'netherrack', 'soul_sand', 'gravel', 'blackstone', 'lava'} | bridge_top,
        n_ids['soul_sand_valley']: {'soul_sand', 'soul_soil', 'lava', 'bone_block'} | bridge_top,
        n_ids['crimson_forest']: {'crimson_nylium', 'lava'} | bridge_top,
        n_ids['warped_forest']: {'warped_nylium', 'lava'} | bridge_top,
        n_ids['basalt_deltas']: {'basalt', 'blackstone', 'lava'} | bridge_top,
    }
    n_bad_top = collections.Counter()
    for (cx, cz) in n_chunks:
        if b.lib.mc_store_has_chunk(ns, cx, cz) != 1:
            continue
        n_seen += 16 * 16
        ccells = (ct.c_uint8 * (24 * 64))()
        b.lib.mc_worldgen_chunk_biomes_dim(seed64, 1, cx, cz, ccells)
        for lz in range(16):
            for lx in range(16):
                wx, wz = cx * 16 + lx, cz * 16 + lz
                if b.block_name(b.get(ns, wx, 0, wz)) != 'bedrock' or \
                        b.block_name(b.get(ns, wx, 127, wz)) != 'bedrock':
                    n_bed_ok = False
                cid = int(ccells[(lz // 4) * 4 + (lx // 4)])
                n_biome_cols[cid] += 1
                top = None
                for y in range(95, 0, -1):  # 天花板最低 96；只看地面顶层
                    nm0 = b.block_name(b.get(ns, wx, y, wz))
                    if nm0 in ('crimson_fungus', 'warped_fungus', 'crimson_roots',
                               'warped_roots', 'glowstone') or nm0 in huge_fungi:
                        continue
                    if nm0 != 'air':
                        top = (y, nm0)
                        break
                if top is not None:
                    n_biome_top[cid][top[1]] += 1
                    allowed = allowed_top.get(cid, set())
                    if any(abs(wx - sign * 48) <= 1 and wz in (8 + sign, 8 + sign * 2)
                           for sign in (-1, 1)):
                        allowed = allowed | {'nether_brick_stairs'}
                    if ((cx, cz) == BASTION_CHUNK and 1 <= lx <= 13
                            and 1 <= lz <= 13):
                        allowed = allowed | BASTION_TOPS
                    if top[1] not in allowed:
                        n_bad_top[(cid, top[1])] += 1
                for y in range(128):
                    nm = b.block_name(b.get(ns, wx, y, wz))
                    if nm in ('netherrack', 'nether_quartz_ore', 'quartz_ore',
                              'nether_gold_ore', 'ancient_debris', 'magma_block',
                              'lava', 'glowstone', 'soul_sand', 'soul_soil',
                              'blackstone', 'gravel', 'bedrock', 'crimson_nylium',
                              'warped_nylium', 'basalt', 'crimson_fungus',
                              'warped_fungus', 'crimson_roots', 'warped_roots',
                              'nether_bricks', 'nether_brick_fence', 'nether_brick_stairs', 'nether_wart',
                              'crimson_stem', 'warped_stem', 'nether_wart_block',
                              'warped_wart_block', 'shroomlight',
                              'polished_blackstone', 'polished_blackstone_bricks',
                              'chiseled_polished_blackstone', 'gilded_blackstone',
                              'gold_block', 'bone_block'):
                        ncnt['quartz_ore' if nm == 'nether_quartz_ore' else nm] += 1
                    elif nm != 'air':
                        ncnt['other:' + nm] += 1
    n_other = sum(v for k, v in ncnt.items() if k.startswith('other:'))
    checks.check('dimensions.nether_loaded_and_generated',
                 rc_n == 0 and all(v == 0 for v in n_loads.values())
                 and n_seen == len(n_chunks) * 256,
                 f'rc_load_region={rc_n} loads={n_loads} columns={n_seen} chunks={len(n_chunks)}')
    n_other_names = {k[6:]: v for k, v in ncnt.items() if k.startswith('other:')}
    checks.check('dimensions.nether_terrain_and_bedrock',
                 n_bed_ok and ncnt['netherrack'] > 10000 and ncnt['lava'] > 100
                 and n_other == 0,
                 {'bedrock_floor_ceiling': n_bed_ok, 'netherrack': ncnt['netherrack'],
                  'lava': ncnt['lava'], 'other': n_other, 'other_names': n_other_names})
    checks.check('dimensions.nether_ores_and_features',
                 ncnt['quartz_ore'] > 0 and ncnt['nether_gold_ore'] > 0
                 and ncnt['ancient_debris'] > 0 and ncnt['magma_block'] > 0
                 and ncnt['glowstone'] > 0
                 and ncnt['crimson_fungus'] + ncnt['warped_fungus'] > 0
                 and ncnt['crimson_roots'] + ncnt['warped_roots'] > 0,
                 {k: ncnt[k] for k in ('quartz_ore', 'nether_gold_ore', 'ancient_debris',
                                       'magma_block', 'glowstone', 'soul_sand',
                                       'soul_soil', 'blackstone')} |
                 {'fungi': ncnt['crimson_fungus'] + ncnt['warped_fungus'],
                  'roots': ncnt['crimson_roots'] + ncnt['warped_roots']})
    n_expected = n_ids['wastes']
    _rc_n, raw_n = b.encode(ns, 0, 0)
    pn = parse_chunk_payload(raw_n, decode_blocks=False, section_count=16)
    n_cells = set()
    for sec in pn['sections']:
        n_cells.update(sec['biomes'])
    missing_keys = [k for k, v in n_ids.items() if v < 0 or v not in grid_biomes]
    checks.check('dimensions.nether_biome_cells',
                 not missing_keys and grid_biomes <= set(n_ids.values())
                 and len(grid_biomes) == 5 and n_cells <= set(n_ids.values())
                 and n_cells,
                 {'ids': n_ids, 'grid_cells': sorted(grid_biomes),
                  'chunk0_cells': sorted(n_cells), 'missing': missing_keys})
    n_surf_ok = all(n_biome_cols.get(v, 0) > 0 for v in n_ids.values())
    n_surf_ok = n_surf_ok and not n_bad_top
    n_surf_ok = n_surf_ok and all(
        any(n_biome_top[v].get(t, 0) > 0 for t in allowed_top[v] if t != 'lava')
        for v in n_ids.values())
    # 第 125 轮：巨型菌（绯红/诡异森林各至少 1 株：菌柄/疣块/菌光体齐全）。
    checks.check('dimensions.nether_huge_fungi',
                 ncnt['crimson_stem'] > 0 and ncnt['nether_wart_block'] > 0
                 and ncnt['warped_stem'] > 0 and ncnt['warped_wart_block'] > 0
                 and ncnt['shroomlight'] > 0,
                 {k: ncnt[k] for k in ('crimson_stem', 'nether_wart_block',
                                       'warped_stem', 'warped_wart_block',
                                       'shroomlight')})
    checks.check('dimensions.nether_biome_surfaces', n_surf_ok,
                 {'columns_by_biome': {id_to_name.get(k, k): v for k, v in n_biome_cols.items()},
                  'top_by_biome': {id_to_name.get(k, k): dict(v) for k, v in n_biome_top.items()},
                  'bad_top': {f'{id_to_name.get(k[0], k[0])}:{k[1]}': v
                              for k, v in n_bad_top.items()}})
    # ---- 第 177 轮（round 125）：下界化石（灵魂沙峡谷地表骨块，固定 (14,8)） ----
    #   足迹 x2..8,z2..8（7×7）；3×3 群系 cell 全 soul_sand_valley；地面 h 47..50（无熔岩海）。
    #   骨块替换各列地表顶（y=h）：脊柱 (x,5) x2..8（7）、肋 (3,4)(3,6)(5,4)(5,6)（4）、
    #   两端 (2,4)(2,6)(8,4)(8,6)（4）→ 15。扫描全部 n_chunks 的 bone_block 唯一性；
    #   逐列表层推导 h（骨块列 = 首个非空气骨块 y；其它列 = 首个非空气表层 y；跳过植物/
    #   菌光体/巨型菌），逐列核对 骨块/灵魂沙/灵魂土 与 expected 15 格地图；骨块列下方
    #   h-1,h-2 为 soul_soil；生物群系 cells 全为 soul_sand_valley。
    NF_CELLS = {(2, 5), (3, 5), (4, 5), (5, 5), (6, 5), (7, 5), (8, 5),
                (3, 4), (3, 6), (5, 4), (5, 6),
                (2, 4), (2, 6), (8, 4), (8, 6)}
    NF_SKIP = {'crimson_fungus', 'warped_fungus', 'crimson_roots', 'warped_roots',
               'glowstone'} | huge_fungi
    nf_bones = []
    for (ncx, ncz) in n_chunks:
        if b.lib.mc_store_has_chunk(ns, ncx, ncz) != 1:
            continue
        for nlz in range(16):
            for nlx in range(16):
                for ny in range(20, 96):
                    if b.block_name(b.get(ns, ncx * 16 + nlx, ny,
                                          ncz * 16 + nlz)) == 'bone_block':
                        nf_bones.append((ncx, ncz, nlx, ny, nlz))
    nf_errs = []
    nf_found = [(x[2], x[3], x[4]) for x in nf_bones]
    if sorted(nf_found) != sorted([(x, 0, z) for (x, z) in []]) and False:
        pass
    nf_expected = set(NF_CELLS)
    nf_bad_sites = []
    nf_top = {}
    nf_biomes = {}
    for (ncx, ncz) in n_chunks:
        if b.lib.mc_store_has_chunk(ns, ncx, ncz) != 1:
            continue
        if not any(x[0] == ncx and x[1] == ncz for x in nf_bones):
            continue
        ccells = (ct.c_uint8 * (24 * 64))()
        b.lib.mc_worldgen_chunk_biomes_dim(seed64, 1, ncx, ncz, ccells)
        e = []
        for nlz in range(2, 9):
            for nlx in range(2, 9):
                cid = int(ccells[(nlz // 4) * 4 + (nlx // 4)])
                nf_biomes[(nlx, nlz)] = cid
                if cid != n_ids['soul_sand_valley']:
                    e.append(('biome', nlx, nlz, cid))
                # derive natural top: scan down; skip plants/glowstone; stop at first non-air.
                top = None
                for ny in range(95, 0, -1):
                    nm = b.block_name(b.get(ns, ncx * 16 + nlx, ny, ncz * 16 + nlz))
                    if nm == 'air' or nm in NF_SKIP:
                        continue
                    top = (ny, nm)
                    break
                if top is None:
                    e.append(('no_top', nlx, nlz))
                    continue
                ty, tnm = top
                nf_top[(nlx, nlz)] = top
                if (nlx, nlz) in NF_CELLS:
                    if tnm != 'bone_block':
                        e.append(('expected_bone', nlx, nlz, ty, tnm))
                    elif not (44 <= ty <= 60):
                        e.append(('bone_y', nlx, nlz, ty))
                    else:
                        for dy in (1, 2):
                            subn = b.block_name(b.get(ns, ncx * 16 + nlx, ty - dy,
                                                       ncz * 16 + nlz))
                            if subn != 'soul_soil':
                                e.append(('sub', nlx, nlz, ty - dy, subn))
                                break
                else:
                    if tnm not in ('soul_sand', 'soul_soil'):
                        e.append(('top', nlx, nlz, ty, tnm))
        # footprint 里除 expected 外不得有 bone_block
        for (bx, bz, blx, by, blz) in nf_bones:
            if (bx, bz) == (ncx, ncz) and (blx, blz) not in NF_CELLS:
                e.append(('extra_bone', blx, by, blz))
        nf_bad_sites.append((ncx, ncz, e[:8]))
    nf_ok = (len(nf_bones) == 15 and len(nf_bad_sites) == 1
             and nf_bad_sites[0][0] == 14 and nf_bad_sites[0][1] == 8
             and not nf_bad_sites[0][2]
             and sorted((x[2], x[3], x[4]) for x in nf_bones)
             == sorted((lx, nf_top[(lx, lz)][0], lz) for (lx, lz) in NF_CELLS))
    if not nf_ok:
        nf_errs.append(('bones', len(nf_bones), [(x[2], x[3], x[4]) for x in nf_bones][:8],
                        nf_bad_sites[:2]))
    checks.check('features.nether_fossils', nf_ok,
                 {'sites': [(14, 8)], 'count': 1 if nf_ok else 0,
                  'bone_blocks': len(nf_bones), 'bad': nf_errs[:3]})
    checks.check('features.nether_fossil_layout',
                 nf_ok and nf_top.get((4, 5), (0, ''))[0] in range(44, 61),
                 {'sites': 1, 'chunk': [14, 8], 'footprint': [7, 7], 'bone_blocks': 15,
                  'spine': 7, 'ribs': 8, 'surface_h': {k: nf_top[k][0]
                                                       for k in ((2, 5), (5, 5), (8, 5))},
                  'loot_or_be': False, 'bad': nf_errs[:3]})

    # ---- 第 120 轮：下界要塞桥（跨区块确定性拼接） ----
    b_deck = 0
    b_fence = 0
    b_pier = 0
    b_bad = 0
    for (bcx, bcz) in bridge_chunks:
        for lx in range(16):
            wx = bcx * 16 + lx
            if wx < -96 or wx > 96:
                continue
            for wz in range(6, 11):
                if b.block_name(b.get(ns, wx, 64, wz)) == 'nether_bricks':
                    b_deck += 1
                else:
                    b_bad += 1
                for y in range(40, 64):
                    if b.block_name(b.get(ns, wx, y, wz)) == 'nether_bricks':
                        b_pier += 1
            for wz in (6, 10):
                if b.block_name(b.get(ns, wx, 65, wz)) == 'nether_brick_fence':
                    b_fence += 1
                else:
                    b_bad += 1
    # 范围外区块（(7,0)、(0,7)、(-7,0)）不应出现桥方块。
    b_outside = 0
    for (bcx, bcz) in [(7, 0), (-7, 0), (0, 7), (0, -7), (7, 7)]:
        b.load_chunk(ns, bcx, bcz)
        for lx in range(16):
            for lz in range(16):
                for y in range(40, 67):
                    nm = b.block_name(b.get(ns, bcx * 16 + lx, y, bcz * 16 + lz))
                    if nm in ('nether_bricks', 'nether_brick_fence'):
                        b_outside += 1
    # 桥墩：9 根（x=-96..96 步 24），两端柱因桥体限制各收 2 列 → 25 列 × 5 × 24。
    checks.check('dimensions.nether_fortress_bridge',
                 b_deck == 193 * 5 and b_fence == 193 * 2
                 and b_pier == 25 * 5 * 24 and b_bad == 0 and b_outside == 0,
                 {'deck': b_deck, 'fence': b_fence, 'pier': b_pier, 'bad': b_bad,
                  'outside_range': b_outside, 'span_x': [-96, 96], 'z': [6, 10]})
    check_nether_fortress(b, ns, checks)
    # ---- 第 162 轮（round 117）：下界堡垒遗迹（固定区块 (5,5)；13×13 桥式前哨） ----
    #   by = 足迹内最大地面 h + 1（确定性派生；由最小金块 y - 1 反推）；黑石填基；by 平台：
    #   边黑石砖/内磨制黑石 + 4 镀金角饰；外墙 by+1..+3（4 角雕纹、南门 3×2 x6..8 z13 空气 +
    #   by+3 门楣雕纹、北/东/西 2 宽窗 by+2 空气、其余黑石砖）；室内 by+1..+3 空气，by+1 中央
    #   2×2 金块 + 4 镀金基座；by+4 全屋顶黑石砖；by+5 垛口（角雕纹 / 8 灯位菌光体 / 奇数和
    #   黑石砖）；中央 3×3 塔 x6..8,z6..8：by+5..+7 砖环+中心空气、by+8 全雕纹、by+9 (7,7)
    #   金块；by+5..+9 先清空再放（防巨型菌残留）。逐格期望地图精确比对 6 类方块。
    BCX, BCZ = BASTION_CHUNK
    b_actual = {}
    b_names = ('gold_block', 'gilded_blackstone', 'chiseled_polished_blackstone',
               'shroomlight', 'polished_blackstone_bricks', 'polished_blackstone')
    for blx in range(1, 14):
        for blz in range(1, 14):
            for byy in range(20, 96):
                nm = b.block_name(b.get(ns, BCX * 16 + blx, byy, BCZ * 16 + blz))
                if nm in b_names:
                    b_actual[(blx, byy, blz)] = nm
    b_golds = [k for k, v in b_actual.items() if v == 'gold_block']
    by = (min(y for (_x, y, _z) in b_golds) - 1) if b_golds else -1
    b_errs = []
    b_exp = {}
    if by >= 24 and by <= 80:
        def brings(lx, lz):
            return lx in (1, 13) or lz in (1, 13)

        def bcorner(lx, lz):
            return lx in (1, 13) and lz in (1, 13)

        def bgate(lx, lz):
            return lz == 13 and 6 <= lx <= 8

        def bwin(lx, lz):
            return ((lz == 1 and lx in (6, 7)) or (lx == 13 and lz in (6, 7))
                    or (lx == 1 and lz in (6, 7)))

        def blant(lx, lz):
            return ((lx in (1, 13) and lz in (6, 8))
                    or (lz in (1, 13) and lx in (6, 8)))

        for blz in range(1, 14):
            for blx in range(1, 14):
                # by 平台
                if brings(blx, blz):
                    b_exp[(blx, by, blz)] = 'polished_blackstone_bricks'
                elif blx in (3, 11) and blz in (3, 11):
                    b_exp[(blx, by, blz)] = 'gilded_blackstone'
                else:
                    b_exp[(blx, by, blz)] = 'polished_blackstone'
                # 外墙与室内
                for yy in range(by + 1, by + 4):
                    if brings(blx, blz):
                        if bcorner(blx, blz):
                            b_exp[(blx, yy, blz)] = 'chiseled_polished_blackstone'
                        elif bgate(blx, blz) and yy <= by + 2:
                            pass  # 南门空气
                        elif bgate(blx, blz) and yy == by + 3:
                            b_exp[(blx, yy, blz)] = 'chiseled_polished_blackstone'
                        elif yy == by + 2 and bwin(blx, blz):
                            pass  # 窗空气
                        else:
                            b_exp[(blx, yy, blz)] = 'polished_blackstone_bricks'
                    else:
                        if yy == by + 1 and 6 <= blx <= 7 and 6 <= blz <= 7:
                            b_exp[(blx, yy, blz)] = 'gold_block'
                        elif yy == by + 1 and blx in (5, 8) and blz in (6, 7):
                            b_exp[(blx, yy, blz)] = 'gilded_blackstone'
                        # 其余室内空气
                # by+4 屋顶
                b_exp[(blx, by + 4, blz)] = 'polished_blackstone_bricks'
                # by+5 垛口（环）
                if brings(blx, blz):
                    if bcorner(blx, blz):
                        b_exp[(blx, by + 5, blz)] = 'chiseled_polished_blackstone'
                    elif blant(blx, blz):
                        b_exp[(blx, by + 5, blz)] = 'shroomlight'
                    elif (blx + blz) % 2 == 1:
                        b_exp[(blx, by + 5, blz)] = 'polished_blackstone_bricks'
                # 中央 3×3 塔
                if 6 <= blx <= 8 and 6 <= blz <= 8:
                    for yy in range(by + 5, by + 8):
                        if not (blx == 7 and blz == 7):
                            b_exp[(blx, yy, blz)] = 'polished_blackstone_bricks'
                    b_exp[(blx, by + 8, blz)] = 'chiseled_polished_blackstone'
                if blx == 7 and blz == 7:
                    b_exp[(blx, by + 9, blz)] = 'gold_block'
        # 顶层不得出现 6 类之外的结构块（actual 仅收 6 类）；精确比对
        if b_actual != b_exp:
            only_act = sorted(set(b_actual.items()) - set(b_exp.items()))
            only_exp = sorted(set(b_exp.items()) - set(b_actual.items()))
            b_errs.append(('mismatch', len(only_act), only_act[:5], len(only_exp),
                           only_exp[:5]))
        # 精确计数（expected）
        b_cnt = collections.Counter(b_exp.values())
        exp_gold = 5
        if len(b_golds) != exp_gold:
            b_errs.append(('gold_count', len(b_golds), exp_gold))
        exp_cnt = {'gold_block': 5, 'gilded_blackstone': 8,
                   'chiseled_polished_blackstone': 28, 'shroomlight': 8,
                   'polished_blackstone_bricks': 374,
                   'polished_blackstone': 117}
        for k, v in exp_cnt.items():
            if b_cnt.get(k, 0) != v:
                b_errs.append(('count', k, b_cnt.get(k, 0), v))
    else:
        b_errs.append(('base_y', by, len(b_actual)))
    b_ok = bool(b_actual) and not b_errs
    checks.check('features.bastions', b_ok,
                 {'bastion': [BCX, BCZ, by], 'blocks': len(b_actual),
                  'gold_blocks': len(b_golds), 'bad': b_errs[:4]})
    checks.check('features.bastion_layout', b_ok,
                 {'chunk': [BCX, BCZ], 'base_y': by, 'footprint': [13, 13],
                  'gold_blocks': 5, 'gilded': 8, 'chiseled': 28, 'shroomlight': 8,
                  'bricks': 374, 'polished': 117,
                  'gate': [[6, 7, 8], 13], 'tower': [[6, 8], [6, 8]],
                  'bad': b_errs[:4]})
    ns2 = b.lib.mc_store_create()
    b.lib.mc_store_set_dimension(ns2, 1)
    b._regions.append(ns2)
    b.lib.mc_store_load_region(ns2, os.fsencode(str(dim_world / 'DIM-1' / 'region')),
                               0, 0, 1, 1, None)
    b.load_chunk(ns2, 0, 0)
    b.load_chunk(ns2, 5, 5)
    checks.check('dimensions.nether_deterministic',
                 b.digest(ns2, 0, 0) == b.digest(ns, 0, 0)
                 and b.digest(ns2, 5, 5) == b.digest(ns, 5, 5),
                 'fresh store chunk(0,0)+(5,5) digest equal')
    # ---------------- End (dimension=2) ----------------
    es = b.lib.mc_store_create()
    b.lib.mc_store_set_dimension(es, 2)
    b._regions.append(es)
    rc_e = b.lib.mc_store_load_region(es, os.fsencode(str(dim_world / 'DIM1' / 'region')),
                                      0, 0, 1, 1, None)
    e_chunks = [(0, 0), (1, 1), (-2, 1), (-2, -2), (1, -2), (1, 0), (0, 1),
                (-1, 0), (0, -1),
                # 第 119 轮：末地外岛/末地城（区块中心距原点 >=96；城市固定在 (6,6)）。
                (6, 6), (7, 6), (-7, 6), (6, -7), (-7, -7), (8, 8), (-8, 8),
                (8, -8), (-8, -8), (0, 8), (8, 0), (-8, 0), (0, -8)]
    outer_chunks = e_chunks[9:]
    e_chunks.extend(sorted({(x >> 4, z >> 4) for sx, sz, r, _, _ in end_spikes()
                            for x in (sx - r, sx + r) for z in (sz - r, sz + r)} - set(e_chunks)))
    e_loads = {c: b.load_chunk(es, *c)[0] for c in e_chunks}
    ecnt = collections.Counter()
    for (cx, cz) in e_chunks:
        if b.lib.mc_store_has_chunk(es, cx, cz) != 1:
            continue
        for lz in range(16):
            for lx in range(16):
                wx, wz = cx * 16 + lx, cz * 16 + lz
                for y in range(20, 100):
                    nm = b.block_name(b.get(es, wx, y, wz))
                    if nm in ('end_stone', 'obsidian', 'chorus_plant', 'chorus_flower',
                              'purpur_block', 'end_rod', 'iron_bars', 'bedrock', 'fire',
                              # 第 157 轮：末地船方块（端石砖饰带/舱顶 + 白羊毛帆）
                              'end_stone_bricks', 'white_wool'):
                        ecnt[nm] += 1
                    elif nm != 'air':
                        ecnt['other:' + nm] += 1
    e_other = sum(v for k, v in ecnt.items() if k.startswith('other:'))
    e_expected = b.lib.mc_worldgen_biome_wire_id(b'minecraft:the_end')
    _rc_e, raw_e = b.encode(es, 0, 0)
    pe = parse_chunk_payload(raw_e, decode_blocks=False, section_count=16)
    e_cells = set()
    for sec in pe['sections']:
        e_cells.update(sec['biomes'])
    checks.check('dimensions.end_loaded_and_islands',
                 rc_e == 0 and all(v == 0 for v in e_loads.values())
                 and ecnt['end_stone'] > 5000 and e_other == 0,
                 f'rc_load_region={rc_e} loads={e_loads} end_stone={ecnt["end_stone"]} '
                 f'other={e_other}')
    spike_chunks = check_end_layout(b, es, checks)
    # 第 119 轮：外岛（外层区块中至少 2 个含末地石岛）+ 末地城（(6,6) 紫珀塔 + 末地烛）。
    outer_with_land = 0
    for (ocx, ocz) in outer_chunks:
        ccx, ccz = ocx * 16 + 8, ocz * 16 + 8
        if ccx * ccx + ccz * ccz < 96 * 96:
            continue
        land = 0
        for lz in range(16):
            for lx in range(16):
                if b.block_name(b.get(es, ocx * 16 + lx, 60, ocz * 16 + lz)) == 'end_stone':
                    land += 1
        if land > 8:
            outer_with_land += 1
    city_purpur = 0
    city_rod = 0
    for lz in range(16):
        for lx in range(16):
            for y in range(20, 100):
                nm = b.block_name(b.get(es, 6 * 16 + lx, y, 6 * 16 + lz))
                if nm == 'purpur_block':
                    city_purpur += 1
                elif nm == 'end_rod':
                    city_rod += 1
    # 外岛：除末地城所在 (6,6) 外，至少 1 个额外外层区块有陆地（概率 45%/区块，
    # 13 个样本）；末地城 (6,6) 自身必须含陆地。
    city_land = sum(1 for lz in range(16) for lx in range(16)
                    if b.block_name(b.get(es, 6 * 16 + lx, 60, 6 * 16 + lz)) == 'end_stone') > 8
    checks.check('dimensions.end_outer_islands',
                 outer_with_land >= 2 and city_land and ecnt['end_stone'] > 5000,
                 {'outer_chunks_with_land': outer_with_land,
                  'outer_chunks_scanned': len(outer_chunks),
                  'city_chunk_land': city_land, 'end_stone_total': ecnt['end_stone']})
    checks.check('dimensions.end_city',
                 city_purpur > 150 and city_rod >= 8 and ecnt['purpur_block'] > 150
                 and ecnt['end_rod'] >= 8,
                 {'city_purpur': city_purpur, 'city_end_rod': city_rod,
                  'total_purpur': ecnt['purpur_block'], 'total_end_rod': ecnt['end_rod']})
    # ---- 第 157 轮（round 114）：末地船（外岛区块 (7,6)；y=63 船底；端石平台 58..62） ----
    #   紫珀船体 H 115 格：船首 z1 尖 (8)+z2 x7..9+z3 x6..10+z4..14 x4..12+z15 x5..11；
    #   by/by+1 全 H 紫珀；by+2 边缘紫珀/内部空气/桅杆/船尾舱 x6..10,z12..14（门 (8,12)
    #   & 舱内 x7..9,z13 空气）；by+3 边缘末地石砖带/内部空气/桅杆/舱墙；by+4 舱顶 5×3
    #   末地石砖 + 桅杆 + 船首/船尾末地烛；by+5..by+8 桅杆（by+1..by+8 共 8 高）；by+6..7
    #   白羊毛帆 z=8 x=5,6,7,9,10,11（12 格）；by+9 桅杆顶末地烛；by+10..12 空气。
    ship_bad = []

    def esnm(lx, y, lz):
        return b.block_name(b.get(es, 7 * 16 + lx, y, 6 * 16 + lz))

    def e_in_hull(lx, lz):
        if lz == 1:
            return lx == 8
        if lz == 2:
            return 7 <= lx <= 9
        if lz == 3:
            return 6 <= lx <= 10
        if 4 <= lz <= 14:
            return 4 <= lx <= 12
        if lz == 15:
            return 5 <= lx <= 11
        return False

    def e_ring(lx, lz):
        if not e_in_hull(lx, lz):
            return False
        return (not e_in_hull(lx - 1, lz) or not e_in_hull(lx + 1, lz)
                or not e_in_hull(lx, lz - 1) or not e_in_hull(lx, lz + 1))

    ship_counts = collections.Counter()
    purp_ys = []
    for slz in range(0, 16):
        for slx in range(0, 16):
            for sy in range(50, 90):
                nm = esnm(slx, sy, slz)
                if nm in ('purpur_block', 'end_rod', 'white_wool', 'end_stone_bricks'):
                    if not (4 <= slx <= 12 and 1 <= slz <= 15):
                        ship_bad.append(('outside_rect', slx, sy, slz, nm))
                    ship_counts[nm] += 1
                    if nm == 'purpur_block':
                        purp_ys.append(sy)
    ship_by = min(purp_ys) if purp_ys else -1
    if ship_by != 63:
        ship_bad.append(('base_y', ship_by))
    # 端石平台 by-5..by-1。
    for py in range(ship_by - 5, ship_by):
        for slz in range(1, 16):
            for slx in range(4, 13):
                if esnm(slx, py, slz) != 'end_stone':
                    ship_bad.append(('pad', slx, py, slz, esnm(slx, py, slz)))
                    break
    # 逐格 by..by+9。
    for sy in range(ship_by, ship_by + 10):
        for slz in range(1, 16):
            for slx in range(4, 13):
                want = 'air'
                if sy in (ship_by, ship_by + 1):
                    want = 'purpur_block' if e_in_hull(slx, slz) else 'air'
                elif sy == ship_by + 2:
                    if e_in_hull(slx, slz):
                        want = 'purpur_block' if e_ring(slx, slz) else 'air'
                    if (slx, slz) == (8, 8):
                        want = 'purpur_block'
                    if 6 <= slx <= 10 and 12 <= slz <= 14:
                        inside = 7 <= slx <= 9 and slz == 13
                        door = slx == 8 and slz == 12
                        want = 'air' if (inside or door) else 'purpur_block'
                elif sy == ship_by + 3:
                    if e_in_hull(slx, slz):
                        want = 'end_stone_bricks' if e_ring(slx, slz) else 'air'
                    if (slx, slz) == (8, 8):
                        want = 'purpur_block'
                    if 6 <= slx <= 10 and 12 <= slz <= 14:
                        inside = 7 <= slx <= 9 and slz == 13
                        want = 'air' if inside else 'purpur_block'
                elif sy == ship_by + 4:
                    if 6 <= slx <= 10 and 12 <= slz <= 14:
                        want = 'end_stone_bricks'
                    if (slx, slz) == (8, 8):
                        want = 'purpur_block'
                    if (slx, slz) in ((8, 1), (8, 15)):
                        want = 'end_rod'
                elif sy == ship_by + 5:
                    want = 'purpur_block' if (slx, slz) == (8, 8) else 'air'
                elif sy in (ship_by + 6, ship_by + 7):
                    if slz == 8 and slx in (5, 6, 7, 9, 10, 11):
                        want = 'white_wool'
                    if (slx, slz) == (8, 8):
                        want = 'purpur_block'
                elif sy == ship_by + 8:
                    want = 'purpur_block' if (slx, slz) == (8, 8) else 'air'
                elif sy == ship_by + 9:
                    want = 'end_rod' if (slx, slz) == (8, 8) else 'air'
                nm = esnm(slx, sy, slz)
                if nm != want:
                    ship_bad.append(('cell', slx, sy, slz, nm, want))
    # 上方 by+10..by+12 全空气。
    for sy in range(ship_by + 10, ship_by + 13):
        for slz in range(1, 16):
            for slx in range(4, 13):
                if esnm(slx, sy, slz) != 'air':
                    ship_bad.append(('above', slx, sy, slz, esnm(slx, sy, slz)))
                    break
    checks.check('features.end_ship', not ship_bad,
                 {'chunk': [7, 6], 'base_y': ship_by, 'hull_cells': 115,
                  'pad_y': [ship_by - 5, ship_by - 1], 'sail': ship_counts['white_wool'],
                  'end_rods': ship_counts['end_rod'],
                  'end_stone_bricks': ship_counts['end_stone_bricks'],
                  'purpur_blocks': ship_counts['purpur_block'],
                  'bad': ship_bad[:6]})
    checks.check('dimensions.end_chorus_plants',
                 ecnt['chorus_plant'] > 0 and ecnt['chorus_flower'] > 0,
                 {'chorus_plant': ecnt['chorus_plant'],
                  'chorus_flower': ecnt['chorus_flower']})
    checks.check('dimensions.end_biome_cells',
                 e_expected >= 0 and e_cells == {e_expected},
                 f'want={e_expected} got={sorted(e_cells)}')
    # 第 171 轮（round 121）：末地新结构（末地城 (6,6) / 末地船 (7,6)）重载确定性。
    es2 = b.lib.mc_store_create()
    b.lib.mc_store_set_dimension(es2, 2)
    b._regions.append(es2)
    b.lib.mc_store_load_region(es2, os.fsencode(str(dim_world / 'DIM1' / 'region')),
                               0, 0, 1, 1, None)
    b.load_chunk(es2, 6, 6)
    b.load_chunk(es2, 7, 6)
    for chunk in reversed(spike_chunks):
        b.load_chunk(es2, *chunk)
    checks.check('dimensions.end_spikes_reverse_generation',
                 all(b.digest(es2, *chunk) == b.digest(es, *chunk) for chunk in spike_chunks),
                 f'{len(spike_chunks)} complete chunk digests, reverse generation order')
    checks.check('dimensions.end_deterministic',
                 b.digest(es2, 6, 6) == b.digest(es, 6, 6)
                 and b.digest(es2, 7, 6) == b.digest(es, 7, 6),
                 'fresh store chunks (6,6)+(7,6) digest equal')
    out = {
        'nether': dict(ncnt),
        'end': dict(ecnt),
        'nether_biome_wire': n_expected,
        'end_biome_wire': e_expected,
        'nether_chunks': len(n_chunks),
        'end_chunks': len(e_chunks),
    }
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dll', default=str(DEFAULT_DLL))
    ap.add_argument('--host', default=str(ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_host.exe'))
    ap.add_argument('--region', default=None, help='fixture world dir (contains region/ + level.dat)')
    ap.add_argument('--out', default=str(ROOT / 'build' / 'worldgen-probe'))
    ap.add_argument('--no-bot', action='store_true', help='skip the real host + bot join section')
    ap.add_argument('--classes', help='Optional absolute host runtime classpath')
    ap.add_argument('--bot-hold', type=int, default=42, help='host --hold-seconds for bot test')
    ap.add_argument('--startup-timeout', type=float, default=180.0)
    args = ap.parse_args()

    dll = Path(args.dll)
    if not dll.is_file():
        raise SystemExit(f'bridge DLL not found: {dll}')
    fixture = None
    cands = ([Path(args.region)] if args.region else []) + FIXTURE_CANDIDATES
    for cand in cands:
        if (cand / 'region').is_dir() and (cand / 'level.dat').is_file():
            fixture = cand
            break
    if fixture is None:
        raise SystemExit('world fixture (region/ + level.dat) not found; pass --region')
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    print(f'[worldgen-probe] dll={dll}')
    print(f'[worldgen-probe] fixture={fixture}')
    print(f'[worldgen-probe] out={out_dir}')

    saved_env = {k: os.environ.get(k) for k in ('MCCHAJIAN_WORLDGEN', 'MCCHAJIAN_WORLDGEN_SEED')}
    for k in saved_env:
        os.environ.pop(k, None)

    checks = Checks()
    result = {'dll': str(dll), 'fixture': str(fixture), 'sections': {}}
    try:
        b = Bridge(dll)

        # ================================================================
        # A. exports, biome mapping, flat fixture regression
        # ================================================================
        exports_ok = all(hasattr(b.lib, n) for n in (
            'mc_worldgen_height', 'mc_worldgen_biome', 'mc_worldgen_biome_by_key',
            'mc_worldgen_chunk_biomes', 'mc_worldgen_store_chunk_biomes',
            'mc_worldgen_env_enabled', 'mc_worldgen_default_seed',
            'mc_worldgen_locate_biome', 'mc_attrs_load', 'mc_attrs_has_biomes',
            'mc_attrs_biome', 'mc_attrs_biome_name'))
        checks.check('exports.worldgen_api', exports_ok)
        checks.check('env.default_enabled', b.lib.mc_worldgen_env_enabled() == 1,
                     f'default_seed={b.lib.mc_worldgen_default_seed()}')
        # 第 114 轮：新群系按真实注册表解析 wire id 并回填全局映射。
        for _name, _key in NEW_BIOME_KEYS.items():
            _id = b.lib.mc_worldgen_biome_by_key(_key.encode())
            if _id >= 0:
                NEW_BIOMES.add(_id)
                BIOME_NAMES[_id] = _name
                SURFACE_FOR_BIOME[_id] = ('sand',) if _name == 'desert' else ('grass_block',)
                if _name == 'desert':
                    SAND_SUBSURFACE.add(_id)
                if _name == 'badlands':
                    SURFACE_FOR_BIOME[_id] = ('red_sand',)
                    RED_SAND_SUBSURFACE.add(_id)
                if _name in ('swamp', 'savanna', 'jungle'):
                    POND_BIOMES.add(_id)
        expected_keys = {
            'minecraft:ocean': 35, 'minecraft:deep_ocean': 13, 'minecraft:beach': 3,
            'minecraft:plains': 40, 'minecraft:forest': 21,
            'minecraft:windswept_hills': 62,
        }
        for _name, _key in NEW_BIOME_KEYS.items():
            _id = b.lib.mc_worldgen_biome_by_key(_key.encode())
            if _id >= 0:
                expected_keys[_key] = _id
        key_ids = {k: b.lib.mc_worldgen_biome_by_key(k.encode()) for k in expected_keys}
        checks.check('biomes.wire_ids_match_tags_table', key_ids == expected_keys,
                     key_ids)
        checks.check('biomes.unknown_key_rejected', b.lib.mc_worldgen_biome_by_key(b'minecraft:ice_spikes') == -1)

        full_region_files = {p.name for p in (fixture / 'region').glob('r.*.mca')}
        fixture_md5 = file_hashes(fixture / 'region')
        fixture_seed = leveldat_seed(fixture)

        with tempfile.TemporaryDirectory(prefix='worldgen-probe-') as tmp:
            tmp = Path(tmp)

            # ---- A1: unmodified flat fixture, default env ----
            flat_world = stage_world(tmp / 'flat', fixture)
            md5_before = file_hashes(flat_world / 'region')
            b.lib.mc_world_dirty_clear()
            flat_store = b.new_store(flat_world / 'region')
            rc, err = b.load_chunk(flat_store, 40, 40)
            checks.check('flat.missing_chunk_not_generated', rc == 1 and
                         b.lib.mc_store_has_chunk(flat_store, 40, 40) == 0,
                         f'load_chunk(40,40) rc={rc} err={err!r}')
            rc2, _ = b.load_chunk(flat_store, 15, 0)
            checks.check('flat.missing_chunk_15_0_not_generated', rc2 == 1,
                         f'load_chunk(15,0) rc={rc2}')
            flat_00 = b.digest(flat_store, 0, 0)
            flat_13 = b.digest(flat_store, 13, 0)
            rc13, _ = b.load_chunk(flat_store, 13, 0)
            flat_13 = b.digest(flat_store, 13, 0)
            checks.check('flat.saved_chunk_resident', rc13 == 0,
                         f'load_chunk(13,0) rc={rc13}')
            flat_enc_00 = b.encode(flat_store, 0, 0)[1]
            flat_enc_13 = b.encode(flat_store, 13, 0)[1]
            checks.check('flat.dirty_untouched', b.lib.mc_world_dirty_count() == 0,
                         f'dirty={b.lib.mc_world_dirty_count()}')

            # ---- A2: flat fixture with MCCHAJIAN_WORLDGEN=1 (flat never generated) ----
            os.environ['MCCHAJIAN_WORLDGEN'] = '1'
            flat_env_store = b.new_store(tmp / 'flat' / 'region')
            rc, err = b.load_chunk(flat_env_store, 40, 40)
            checks.check('flat.never_generated_even_env_1', rc == 1,
                         f'load_chunk(40,40) rc={rc} err={err!r}')
            os.environ.pop('MCCHAJIAN_WORLDGEN', None)

            # ---- A3: flat completion (features=0) still works ----
            flatc_world = stage_world(tmp / 'flat_complete', fixture, no_features=True)
            fc_store = b.new_store(flatc_world / 'region')
            b.lib.mc_world_dirty_clear()
            rc, err = b.load_chunk(fc_store, 40, 40)
            fc_ok = (rc == 0 and b.lib.mc_store_has_chunk(fc_store, 40, 40) == 1 and
                     b.block_name(b.get(fc_store, 640, -64, 640)) == 'bedrock' and
                     b.block_name(b.get(fc_store, 640, -63, 640)) == 'dirt' and
                     b.block_name(b.get(fc_store, 640, -60, 640)) == 'grass_block' and
                     b.block_name(b.get(fc_store, 640, -59, 640)) == 'air')
            checks.check('flat.completion_path_preserved', fc_ok,
                         f'rc={rc} err={err!r} layers=-64..-60')
            # flat completion also with env=1 (flat preset wins)
            os.environ['MCCHAJIAN_WORLDGEN'] = '1'
            fc2_store = b.new_store(flatc_world / 'region')
            rc, err = b.load_chunk(fc2_store, 40, 40)
            checks.check('flat.completion_preserved_env_1', rc == 0 and
                         b.block_name(b.get(fc2_store, 640, -60, 640)) == 'grass_block',
                         f'rc={rc}')
            os.environ.pop('MCCHAJIAN_WORLDGEN', None)
            checks.check('flat.region_files_untouched',
                         file_hashes(flat_world / 'region') == md5_before ==
                         {k: fixture_md5[k] for k in full_region_files},
                         'md5 before==after==fixture')
            b.close_stores()

            # ============================================================
            # B. non-flat disposable world (level.dat only: flat -> noise)
            # ============================================================
            noise_world = stage_world(tmp / 'noise', fixture, patch_noise=True)
            noise_md5_before = file_hashes(noise_world / 'region')
            noise_seed = leveldat_seed(noise_world)
            checks.check('noise.leveldat_seed_parsed',
                         noise_seed == fixture_seed == 2357701890557313181,
                         f'seed={noise_seed}')
            checks.check('noise.region_bytes_verbatim',
                         noise_md5_before == {k: fixture_md5[k] for k in full_region_files},
                         'region copied verbatim')
            checks.check('noise.generator_patched_only_in_temp',
                         b'noise' in leveldat_raw(noise_world) and
                         b'minecraft:flat' not in leveldat_raw(noise_world))

            b.lib.mc_world_dirty_clear()
            store = b.new_store(noise_world / 'region')
            checks.check('noise.dirty_clean_after_load', b.lib.mc_world_dirty_count() == 0,
                         f'dirty={b.lib.mc_world_dirty_count()}')

            # ---- B1: default-on generation of missing chunks ----
            load_cases = [(16, 0), (15, 0), (17, -14), (-15, 31), (40, 40)]
            load_results = {}
            for (cx, cz) in load_cases:
                rc, err = b.load_chunk(store, cx, cz)
                load_results[(cx, cz)] = rc
            checks.check('gen.default_on_missing_chunks_loaded',
                         all(v == 0 for v in load_results.values()) and
                         all(b.lib.mc_store_has_chunk(store, cx, cz) == 1 for cx, cz in load_cases),
                         {k: v for k, v in load_results.items()})
            checks.check('gen.no_dirty_from_generated',
                         b.lib.mc_world_dirty_count() == 0,
                         f'dirty={b.lib.mc_world_dirty_count()}')

            # ---- B2: saved fixture chunks unchanged while worldgen active ----
            saved_cases = [(0, 0), (13, 0), (5, 5)]
            digest_ok = True
            saved_detail = {}
            for c in saved_cases:
                rc, err = b.load_chunk(store, *c)
                if rc != 0:
                    digest_ok = False
                    saved_detail[str(c)] = f'rc={rc}'
                    continue
                got = b.digest(store, *c)
                if c == (0, 0):
                    want = flat_00
                elif c == (13, 0):
                    want = flat_13
                else:
                    want = None
                saved_detail[str(c)] = got[:12]
                if want is not None and got != want:
                    digest_ok = False
                if b.store_biome_cells(store, *c) is not None:
                    digest_ok = False  # saved chunks must not be marked generated
            checks.check('saved.chunks_identical_to_fixture', digest_ok, saved_detail)
            enc_00 = b.encode(store, 0, 0)[1]
            enc_13 = b.encode(store, 13, 0)[1]
            checks.check('saved.chunk_packet_bytes_unchanged',
                         enc_00 == flat_enc_00 and enc_13 == flat_enc_13 and
                         len(enc_00) > 0,
                         f'00={len(enc_00)}B 13={len(enc_13)}B')
            # A missing chunk was not turned into fixture data; region files unchanged.
            checks.check('saved.region_files_untouched',
                         file_hashes(noise_world / 'region') == noise_md5_before,
                         'md5 after generation == before')

            # ---- B3: seed from level.dat drives generation ----
            s00 = b.lib.mc_worldgen_height(noise_seed, 0, 0)
            bi00 = b.lib.mc_worldgen_biome(noise_seed, 0, 0)
            checks.check('seed.leveldat_height_matches', s00 == 86 and bi00 == 21,
                         f'height(0,0)={s00} biome={bi00} (forest=21)')
            # column at chunk (16,0): x=264,z=8 (spawn column); ocean/land from h
            h264 = b.lib.mc_worldgen_height(noise_seed, 264, 8)
            top264 = b.block_name(b.get(store, 264, h264, 8))
            want_surf = SURFACE_FOR_BIOME[b.lib.mc_worldgen_biome(noise_seed, 264, 8)]
            checks.check('seed.generated_column_matches_leveldat_seed',
                         top264 in want_surf and h264 == b.lib.mc_worldgen_height(noise_seed, 264, 8),
                         f'h(264,8)={h264} top={top264}')

            # ---- B4: env=0 disables generation ----
            os.environ['MCCHAJIAN_WORLDGEN'] = '0'
            off_store = b.new_store(noise_world / 'region')
            rc, err = b.load_chunk(off_store, 16, 0)
            checks.check('env.worldgen_0_disables', rc == 1 and
                         b.lib.mc_store_has_chunk(off_store, 16, 0) == 0,
                         f'load_chunk(16,0) rc={rc} err={err!r}')
            b.lib.mc_store_destroy(off_store)
            b._regions.remove(off_store)
            os.environ.pop('MCCHAJIAN_WORLDGEN', None)

            # ---- B5: seed override ----
            os.environ['MCCHAJIAN_WORLDGEN_SEED'] = '12345'
            alt_store = b.new_store(noise_world / 'region')
            rc, err = b.load_chunk(alt_store, 16, 0)
            ha = b.lib.mc_worldgen_height(12345, 264, 8)
            alt_ok = (rc == 0 and
                      b.block_name(b.get(alt_store, 264, ha, 8)) in
                      SURFACE_FOR_BIOME[b.lib.mc_worldgen_biome(12345, 264, 8)])
            alt_digest = b.digest(alt_store, 16, 0)
            default_digest = b.digest(store, 16, 0)
            checks.check('seed.env_override_used', alt_ok and alt_digest != default_digest,
                         f'h12345(264,8)={ha} digest_diff={alt_digest != default_digest}')
            b.lib.mc_store_destroy(alt_store)
            b._regions.remove(alt_store)
            os.environ.pop('MCCHAJIAN_WORLDGEN_SEED', None)

            # ---- B6: determinism across stores and load order ----
            order_a = b.new_store(noise_world / 'region')
            b.load_chunk(order_a, 16, 0)
            b.load_chunk(order_a, 15, 0)
            order_b = b.new_store(noise_world / 'region')
            b.load_chunk(order_b, 15, 0)
            b.load_chunk(order_b, 16, 0)
            det_ok = (b.digest(order_a, 16, 0) == b.digest(order_b, 16, 0) == default_digest and
                      b.digest(order_a, 15, 0) == b.digest(order_b, 15, 0))
            checks.check('determinism.same_seed_load_order_independent', det_ok,
                         f'digest(16,0)={default_digest[:16]}...')
            d15 = b.digest(order_a, 15, 0)
            checks.check('determinism.different_coords_differ', d15 != default_digest,
                         f'15,0={d15[:12]} 16,0={default_digest[:12]}')
            # direct API determinism / pure functions
            pure_ok = all(
                b.lib.mc_worldgen_height(noise_seed, x, z) == b.lib.mc_worldgen_height(noise_seed, x, z)
                for x, z in ((264, 8), (448, 8), (-33, 7), (137, 219)))
            checks.check('determinism.pure_queries_repeatable', pure_ok)
            b.lib.mc_store_destroy(order_a)
            b._regions.remove(order_a)
            b.lib.mc_store_destroy(order_b)
            b._regions.remove(order_b)

            # ---- B7: terrain / surface / biomes across generated chunks ----
            gen_chunks = generated_chunk_list()
            missing_loaded = []
            for (cx, cz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, cx, cz) == 0:
                    rc, err = b.load_chunk(store, cx, cz)
                    if rc != 0:
                        missing_loaded.append((cx, cz, rc, err))
            checks.check('terrain.generated_chunk_set_loaded', not missing_loaded,
                         f'chunks={len(gen_chunks)} failed={missing_loaded[:3]}')
            biome_counts = check_generated_terrain(b, store, noise_seed, gen_chunks, checks)

            # ---- B8: caves / ores / trees ----
            feature_chunks = [(16, 0), (15, 0), (17, 0), (18, 0), (19, 0),
                              (15, -3), (16, -3), (17, -3), (18, -3), (19, -3),
                              (15, 3), (16, 3), (40, 40), (-15, 31)]
            feature_chunks = [c for c in feature_chunks
                              if b.lib.mc_store_has_chunk(store, *c) == 1]
            # 第 114 轮：把含新群系的生成区块各取最多 2 个纳入特征扫描，确保
            # 沙漠/寒带/沼泽的特征（仙人掌/枯灌木/雪/蓝花）被实际采样到。
            if NEW_BIOMES:
                for _nb in sorted(NEW_BIOMES):
                    _picked = 0
                    for _c in gen_chunks:
                        if _c in feature_chunks:
                            continue
                        _cx, _cz = _c
                        _has = any(
                            b.lib.mc_worldgen_biome(noise_seed, _cx * 16 + _lx,
                                                    _cz * 16 + _lz) == _nb
                            for _lz in (0, 8, 15) for _lx in (0, 8, 15))
                        if _has:
                            feature_chunks.append(_c)
                            _picked += 1
                            if _picked >= 2:
                                break
            counts, cave_chunks, tree_chunks, ore_above, tree_bad = scan_features(
                b, store, noise_seed, feature_chunks)
            checks.check('features.caves_exist', cave_chunks >= 3 and
                         counts['air'] >= 0,
                         f'chunks_with_caves={cave_chunks}/{len(feature_chunks)}')
            checks.check('features.protected_top_layers_solid', tree_bad == 0 and ore_above == 0,
                         f'protected_holes={tree_bad} ore_above_surface={ore_above}')
            checks.check('features.ores_present',
                         all(counts[n] > 0 for n in ('coal_ore', 'iron_ore', 'copper_ore')),
                         {n: counts[n] for n in ('coal_ore', 'iron_ore', 'copper_ore')})
            checks.check('features.oak_trees_present',
                         tree_chunks >= 2 and counts['oak_log'] > 0 and counts['oak_leaves'] > 0,
                         f'tree_chunks={tree_chunks}/{len(feature_chunks)} logs={counts["oak_log"]} leaves={counts["oak_leaves"]}')
            # ---- 第 112 轮：扩展矿种 / 新树种 / 地表植被 ----
            checks.check('features.expanded_ores_present',
                         all(counts[n] > 50 for n in ('gold_ore', 'redstone_ore',
                                                      'diamond_ore', 'lapis_ore')),
                         {n: counts[n] for n in ('gold_ore', 'redstone_ore',
                                                 'diamond_ore', 'lapis_ore',
                                                 'emerald_ore')})
            checks.check('features.birch_spruce_trees_present',
                         counts['birch_log'] > 0 and counts['birch_leaves'] > 0
                         and counts['spruce_log'] > 0 and counts['spruce_leaves'] > 0,
                         {n: counts[n] for n in ('birch_log', 'birch_leaves',
                                                 'spruce_log', 'spruce_leaves')})
            # ---- 第 124 轮：金合欢树（热带草原平顶/斜枝） ----
            checks.check('features.acacia_trees_present',
                         counts['acacia_log'] > 0 and counts['acacia_leaves'] > 0
                         and counts['oak_log'] > 0,
                         {n: counts[n] for n in ('acacia_log', 'acacia_leaves',
                                                 'oak_log', 'oak_leaves')})
            checks.check('features.vegetation_present',
                         counts['short_grass'] > 20
                         and counts['dandelion'] + counts['poppy'] + counts['cornflower'] > 0,
                         {n: counts[n] for n in VEG_NAMES})
            # ---- 第 112b 轮：深板岩层 / 深板岩矿 / 深层岩浆囊 ----
            deep_ores = {n: counts[n] for n in DEEPSLATE_ORE_NAMES}
            checks.check('features.deepslate_present',
                         counts['deepslate'] > 500 and sum(deep_ores.values()) > 20,
                         {'deepslate': counts['deepslate'], **deep_ores})
            checks.check('features.lava_pockets_present',
                         counts['lava'] > 0,
                         {'lava': counts['lava']})
            # ---- 第 121 轮：地下洞穴水囊 ----
            checks.check('features.cave_water_pockets',
                         counts['cave_water'] > 0,
                         {'cave_water': counts['cave_water']})
            # ---- 第 121 轮：沙漠水井（扫描全部 52 生成区块的区块中心 8,8 列） ----
            well_sites = []
            for (wcx, wcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, wcx, wcz) != 1:
                    continue
                cwx, cwz = wcx * 16 + 8, wcz * 16 + 8
                ch = b.lib.mc_worldgen_height(noise_seed, cwx, cwz)
                cb = b.lib.mc_worldgen_biome(noise_seed, cwx, cwz)
                if cb not in NEW_BIOMES or 66 > ch or ch > 84:
                    continue
                if (b.block_name(b.get(store, cwx, ch, cwz)) == 'water'
                        and b.block_name(b.get(store, cwx, ch + 1, cwz)) == 'water'
                        and b.block_name(b.get(store, cwx, ch + 5, cwz)) == 'sandstone'
                        and b.block_name(b.get(store, cwx + 2, ch + 1, cwz + 2)) == 'sandstone'):
                    well_sites.append((wcx, wcz, ch))
            checks.check('features.desert_wells', len(well_sites) >= 1,
                         {'wells': well_sites[:4], 'count': len(well_sites)})
            # ---- 第 122 轮：废弃传送门（黑曜石框/中空/基座/金块/哭黑曜石/破败下界岩） ----
            portal_chunks = []
            for (pcx, pcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, pcx, pcz) != 1:
                    continue
                obs = []
                for plz in range(16):
                    for plx in range(16):
                        pw, pz = pcx * 16 + plx, pcz * 16 + plz
                        phh = b.lib.mc_worldgen_height(noise_seed, pw, pz)
                        for py in range(max(phh, 60), min(phh + 6, 100) + 1):
                            nm = b.block_name(b.get(store, pw, py, pz))
                            if nm in PORTAL_BLOCKS:
                                if nm == 'obsidian':
                                    obs.append((plx, py, plz))
                if len(obs) < 12:
                    continue
                ymin = min(o[1] for o in obs)
                bottom = [o for o in obs if o[1] == ymin]
                zs = sorted(set(o[2] for o in bottom))
                xs = sorted(set(o[0] for o in bottom))
                if len(zs) != 1 or len(xs) != 5 or xs[-1] - xs[0] != 4:
                    continue
                clx = xs[0] + 2
                clz = zs[0]
                by = ymin - 1
                ok = True
                # 中空 3x3 内部必须空气；框完整；基座与装饰正确。
                for yy in range(by + 2, by + 5):
                    for dx in (-1, 0, 1):
                        if b.block_name(b.get(store, pcx * 16 + clx + dx, yy,
                                             pcz * 16 + clz)) != 'air':
                            ok = False
                    for ex in (-2, 2):
                        if b.block_name(b.get(store, pcx * 16 + clx + ex, yy,
                                             pcz * 16 + clz)) != 'obsidian':
                            ok = False
                for dx in range(-2, 3):
                    if b.block_name(b.get(store, pcx * 16 + clx + dx, by + 5,
                                         pcz * 16 + clz)) != 'obsidian':
                        ok = False
                base = {}
                for dz in range(-2, 3):
                    for dx in range(-2, 3):
                        nm = b.block_name(b.get(store, pcx * 16 + clx + dx, by,
                                                pcz * 16 + clz + dz))
                        base[(dx, dz)] = nm
                corners = all(base[(dx, dz)] == 'crying_obsidian'
                              for dx in (-2, 2) for dz in (-2, 2))
                golds = all(base[(dx, 0)] == 'gold_block' for dx in (-2, 2))
                deck = sum(1 for v in base.values() if v == 'netherrack')
                extra = (b.block_name(b.get(store, pcx * 16 + clx - 2, by + 1,
                                            pcz * 16 + clz - 2)) == 'netherrack'
                         and b.block_name(b.get(store, pcx * 16 + clx + 2, by + 1,
                                                pcz * 16 + clz + 2)) == 'netherrack')
                if ok and corners and golds and deck == 19 and extra:
                    portal_chunks.append((pcx, pcz, clx, clz, by))
            checks.check('features.ruined_portals', len(portal_chunks) >= 1,
                         {'portals': portal_chunks[:4], 'count': len(portal_chunks)})
            # ---- 第 126/131 轮：村庄（9x9 足迹：5x5 木屋 + 圆石地基 + 屋顶 + 火把 +
            #      门前砾石路 + 2x7 农田（水格/湿润耕地/小麦+胡萝卜+马铃薯+甜菜根）+ 路侧 2 盏灯） ----
            village_sites = []
            for (vcx, vcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, vcx, vcz) != 1:
                    continue
                torches = []
                for tlz in range(16):
                    for tlx in range(16):
                        twx0, twz0 = vcx * 16 + tlx, vcz * 16 + tlz
                        th = b.lib.mc_worldgen_height(noise_seed, twx0, twz0)
                        for ty in range(max(th, 60), 104):
                            if b.block_name(b.get(store, twx0, ty, twz0)) == 'torch':
                                torches.append((tlx, ty, tlz))
                for (clx, ty, clz) in torches:
                    twx, twz = vcx * 16 + clx, vcz * 16 + clz
                    by = ty - 1
                    okv = True
                    # 前提：火把位于屋中心地板上方；地板 5x5 木板。
                    if not (b.block_name(b.get(store, twx, by, twz)) == 'oak_planks'
                            and b.block_name(b.get(store, twx - 2, by, twz)) == 'oak_planks'
                            and b.block_name(b.get(store, twx + 2, by, twz)) == 'oak_planks'
                            and b.block_name(b.get(store, twx, by, twz - 2)) == 'oak_planks'
                            and b.block_name(b.get(store, twx, by, twz + 2)) == 'oak_planks'):
                        okv = False
                    # 四角原木（by+1..by+3）。
                    for cdx in (-2, 2):
                        for cdz in (-2, 2):
                            for dy in (1, 2, 3):
                                if b.block_name(b.get(store, twx + cdx, by + dy,
                                                     twz + cdz)) != 'oak_log':
                                    okv = False
                    # 三窗玻璃（北/东/西边中点 by+2）；南墙为门洞（by+1..+2 空气）。
                    for (wdx, wdz) in ((0, 2), (-2, 0), (2, 0)):
                        if b.block_name(b.get(store, twx + wdx, by + 2,
                                             twz + wdz)) != 'glass':
                            okv = False
                    if (b.block_name(b.get(store, twx, by + 1, twz - 2)) != 'air'
                            or b.block_name(b.get(store, twx, by + 2, twz - 2)) != 'air'
                            or b.block_name(b.get(store, twx, by + 3, twz - 2)) != 'oak_planks'):
                        okv = False
                    # 屋顶 5x5（by+4）+ 3x3（by+5）。
                    for rdz in (-2, 0, 2):
                        for rdx in (-2, 0, 2):
                            if b.block_name(b.get(store, twx + rdx, by + 4,
                                                 twz + rdz)) != 'oak_planks':
                                okv = False
                    for cdx in (-1, 0, 1):
                        for cdz in (-1, 0, 1):
                            if b.block_name(b.get(store, twx + cdx, by + 5,
                                                 twz + cdz)) != 'oak_planks':
                                okv = False
                    # Beds and workstations fill both side aisles on the first
                    # layer. The doorway, walkway and headroom must remain clear.
                    for side in (-1, 1):
                        if not village_side(b, store, twx, ty, twz, side):
                            okv = False
                    for idz in (-1, 0, 1):
                        for idx in (-1, 0, 1):
                            for dy in (1, 2, 3):
                                if dy == 1 and (idx != 0 or idz == 0):
                                    continue
                                if not b.is_block(b.get(store, twx + idx, by + dy, twz + idz), 'air'):
                                    okv = False
                    # 门前砾石路 3x2（clx-1..+1, clz-3..-4, by）。
                    for pdz in (-3, -4):
                        for pdx in (-1, 0, 1):
                            if b.block_name(b.get(store, twx + pdx, by,
                                                 twz + pdz)) != 'gravel':
                                okv = False
                    # 第 134 轮：农田 2x7：clx+3..+4 × clz-3..+3；水格 (clx+3, by, clz)；
                    # 其余 by 层湿润耕地；dx=0 列成熟小麦；dx=1 列按 dz 分带：
                    # 胡萝卜（-3..-1）、马铃薯（0..1）、甜菜根（2..3）。
                    for fdz in range(-3, 4):
                        for fdx in range(0, 2):
                            fx, fz = twx + 3 + fdx, twz + fdz
                            if fdx == 0 and fdz == 0:
                                if b.block_name(b.get(store, fx, by, fz)) != 'water':
                                    okv = False
                            else:
                                if b.block_name(b.get(store, fx, by, fz)) != 'farmland':
                                    okv = False
                                want_crop = ('wheat' if fdx == 0 else
                                             'carrots' if fdz <= -1 else
                                             'potatoes' if fdz <= 1 else 'beetroots')
                                if b.block_name(b.get(store, fx, by + 1, fz)) != want_crop:
                                    okv = False
                    # 路侧 2 盏灯：(clx-2, by+1, clz-3) 与 (clx+2, by+1, clz-3)。
                    for ldx in (-2, 2):
                        if b.block_name(b.get(store, twx + ldx, by + 1,
                                              twz - 3)) != 'torch':
                            okv = False
                    if okv:
                        village_sites.append((vcx, vcz, clx, clz, by))
                        break
            checks.check('features.villages', len(village_sites) >= 1,
                         {'villages': village_sites[:4], 'count': len(village_sites)})
            # 第 134 轮：逐村统计农田四种作物（每村 6 小麦 + 3 胡萝卜 + 2 马铃薯 + 2 甜菜根）。
            farm_crops = collections.Counter()
            for (vcx, vcz, clx, clz, by) in village_sites:
                for fdz in range(-3, 4):
                    for fdx in range(0, 2):
                        if fdx == 0 and fdz == 0:
                            continue
                        farm_crops[b.block_name(
                            b.get(store, vcx * 16 + clx + 3 + fdx, by + 1,
                                  vcz * 16 + clz + fdz))] += 1
            nv = len(village_sites)
            checks.check('features.village_farm_crops',
                         nv >= 1
                         and farm_crops.get('wheat', 0) >= 6 * nv
                         and farm_crops.get('carrots', 0) >= 3 * nv
                         and farm_crops.get('potatoes', 0) >= 2 * nv
                         and farm_crops.get('beetroots', 0) >= 2 * nv,
                         {'villages': nv, 'crops': dict(farm_crops)})
            # ---- 第 127 轮：地下废弃矿井（3x3x16 走廊 + 铁轨 + 木板地面 + 栅栏支柱 + 火把） ----
            ms_sites = []
            for (mcx, mcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, mcx, mcz) != 1:
                    continue
                rails = []
                for mlz in range(16):
                    for mlx in range(16):
                        mwx, mwz = mcx * 16 + mlx, mcz * 16 + mlz
                        for my in range(32, 47):
                            if b.block_name(b.get(store, mwx, my, mwz)) == 'rail':
                                rails.append((mlx, my, mlz))
                if len(rails) < 16:
                    continue
                by_y = collections.defaultdict(list)
                for (rlx, ry, rlz) in rails:
                    by_y[ry].append((rlx, rlz))
                for y0, cells in by_y.items():
                    if len(cells) != 16:
                        continue
                    xs = sorted(set(x for x, z in cells))
                    zs = sorted(set(z for x, z in cells))
                    if len(xs) == 16 and len(zs) == 1:
                        along_x = True
                        off = zs[0] - 1
                    elif len(zs) == 16 and len(xs) == 1:
                        along_x = False
                        off = xs[0] - 1
                    else:
                        continue
                    if off < 0 or off > 13:
                        continue
                    okm = True
                    for a in range(16):
                        for s in range(3):
                            lx = a if along_x else off + s
                            lz = off + s if along_x else a
                            for dy in (0, 1, 2):
                                nm = b.block_name(b.get(store, mcx * 16 + lx, y0 + dy,
                                                        mcz * 16 + lz))
                                # 栅栏支柱（a=4/10 两侧, dy=1/2）与火把（a=2/8/14 s=0 dy=1）
                                # 占据 carve 空间；其余 3x3x16 必须为空气。
                                is_fence = (a in (4, 10) and s in (0, 2) and dy in (1, 2))
                                is_torch = (a in (2, 8, 14) and s == 0 and dy == 1)
                                is_rail = (dy == 0 and s == 1)
                                want = ('oak_fence' if is_fence
                                        else ('torch' if is_torch
                                              else ('rail' if is_rail else 'air')))
                                if nm != want:
                                    okm = False
                            if b.block_name(b.get(store, mcx * 16 + lx, y0 - 1,
                                                  mcz * 16 + lz)) != 'oak_planks':
                                okm = False
                        clx = a if along_x else off + 1
                        clz = off + 1 if along_x else a
                        if b.block_name(b.get(store, mcx * 16 + clx, y0,
                                              mcz * 16 + clz)) != 'rail':
                            okm = False
                    for a in (4, 10):
                        for s in (0, 2):
                            lx = a if along_x else off + s
                            lz = off + s if along_x else a
                            for dy in (1, 2):
                                if b.block_name(b.get(store, mcx * 16 + lx, y0 + dy,
                                                      mcz * 16 + lz)) != 'oak_fence':
                                    okm = False
                    for a in (2, 8, 14):
                        lx = a if along_x else off
                        lz = off if along_x else a
                        if b.block_name(b.get(store, mcx * 16 + lx, y0 + 1,
                                              mcz * 16 + lz)) != 'torch':
                            okm = False
                    if okm:
                        ms_sites.append((mcx, mcz, y0, 'x' if along_x else 'z', off))
            checks.check('features.mineshafts', len(ms_sites) >= 1,
                         {'mineshafts': ms_sites[:4], 'count': len(ms_sites)})
            # ---- 第 128 轮：地下紫水晶洞（r=5 球壳：平滑玄武岩/方解石/紫水晶块/母岩 + 空腔） ----
            geode_sites = []
            for (gcx, gcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, gcx, gcz) != 1:
                    continue
                buds = []
                for glz in range(16):
                    for glx in range(16):
                        gwx, gwz = gcx * 16 + glx, gcz * 16 + glz
                        for gy in range(-5, 26):
                            if b.block_name(b.get(store, gwx, gy, gwz)) == 'budding_amethyst':
                                buds.append((glx, gy, glz))
                if not buds:
                    continue
                # 母岩壳层关于球心对称；均值即球心。
                mx = sum(x for x, y, z in buds) / len(buds)
                my = sum(y for x, y, z in buds) / len(buds)
                mz = sum(z for x, y, z in buds) / len(buds)
                clx, cy, clz = round(mx), round(my), round(mz)
                if abs(mx - clx) > 1e-6 or abs(my - cy) > 1e-6 or abs(mz - clz) > 1e-6:
                    continue
                okg = True
                for ddy in range(-5, 6):
                    for ddz in range(-5, 6):
                        for ddx in range(-5, 6):
                            d2 = ddx * ddx + ddy * ddy + ddz * ddz
                            if d2 > 25:
                                continue
                            lx, lz = clx + ddx, clz + ddz
                            if lx < 0 or lx > 15 or lz < 0 or lz > 15:
                                okg = False
                                continue
                            want = ('smooth_basalt' if d2 > 16
                                    else 'calcite' if d2 > 12
                                    else 'amethyst_block' if d2 > 8
                                    else 'budding_amethyst' if d2 > 5 else 'air')
                            nm = b.block_name(b.get(store, gcx * 16 + lx, cy + ddy,
                                                    gcz * 16 + lz))
                            if nm != want:
                                okg = False
                if okg:
                    geode_sites.append((gcx, gcz, clx, clz, cy))
            checks.check('features.amethyst_geodes', len(geode_sites) >= 1,
                         {'geodes': geode_sites[:4], 'count': len(geode_sites)})
            # ---- 第 135/136 轮（round 103/104）：地下要塞（石砖房间 + 末地传送门框架 + 走廊） ----
            #   站点：chunk 哈希 1/8（salt 438）；y0∈[-40,-32]（结构 y∈[-40,-28]）；12 框架
            #   （2 眼：北中 (8,6)/东中 (10,8)；facing 朝外）；**中央 3x3 初始为空气（未激活，
            #   round 104 起由运行时在 12 眼后写 end_portal）**；9x9 房间 + 西侧 3 宽走廊
            #   （x0..3,z6..10）+ 铁栏窗 + 房间两角火把；全在 y<=-28，不改地表。
            STRONGHOLD_BRICKS = ('stone_bricks', 'mossy_stone_bricks',
                                 'cracked_stone_bricks', 'chiseled_stone_bricks')
            stronghold_sites = []
            stronghold_bad = []
            for (scx, scz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, scx, scz) != 1:
                    continue
                sh_frames = []
                for slz in range(16):
                    for slx in range(16):
                        swx, swz = scx * 16 + slx, scz * 16 + slz
                        for sy in range(-45, -24):
                            sst = b.get(store, swx, sy, swz)
                            if b.block_name(sst) == 'end_portal_frame':
                                sh_frames.append((slx, sy, slz, b.state_string(sst)))
                if len(sh_frames) < 12:
                    continue
                sys_ = sorted(set(f[1] for f in sh_frames))
                if len(sys_) != 1 or len(sh_frames) != 12:
                    stronghold_bad.append(('frames', scx, scz, len(sh_frames), sys_))
                    continue
                fy = sys_[0]
                y0 = fy - 1
                # 12 框架 5x5 环去四角对称中心 = 坐标均值；本实现固定中心 (8,8)。
                ccx = round(sum(f[0] for f in sh_frames) / 12.0)
                ccz = round(sum(f[2] for f in sh_frames) / 12.0)
                okh = (ccx == 8 and ccz == 8 and -40 <= y0 <= -32)
                errs = []

                def hnm(lx, y, lz):
                    return b.block_name(b.get(store, scx * 16 + lx, y, scz * 16 + lz))

                want_face = {}
                want_eye = {(8, 6), (10, 8)}
                for dz in range(-2, 3):
                    for dx in range(-2, 3):
                        if abs(dx) != 2 and abs(dz) != 2:
                            continue
                        if abs(dx) == 2 and abs(dz) == 2:
                            if hnm(8 + dx, fy, 8 + dz) != 'air':
                                errs.append(('ring_corner', dx, dz, hnm(8 + dx, fy, 8 + dz)))
                            continue
                        face = ('north' if dz == -2 else 'south' if dz == 2
                                else 'west' if dx == -2 else 'east')
                        want_face[(8 + dx, 8 + dz)] = face
                for (flx, fyy, flz, fss) in sh_frames:
                    if (flx, flz) not in want_face:
                        errs.append(('frame_pos', flx, flz))
                        continue
                    props = fss.split('[', 1)[1].rstrip(']') if '[' in fss else ''
                    kv = dict(pp.split('=') for pp in props.split(',') if '=' in pp)
                    if kv.get('facing') != want_face[(flx, flz)]:
                        errs.append(('frame_face', flx, flz, kv.get('facing')))
                    if (kv.get('eye') == 'true') != ((flx, flz) in want_eye):
                        errs.append(('frame_eye', flx, flz, kv.get('eye')))
                # 第 136 轮（round 104）：中央 3x3 初始为未激活空气（12 眼后运行时写 end_portal）。
                for dz in range(-1, 2):
                    for dx in range(-1, 2):
                        if hnm(8 + dx, fy, 8 + dz) != 'air':
                            errs.append(('dormant_center', dx, dz, hnm(8 + dx, fy, 8 + dz)))
                # 房间内部：走道环 + 角火把；框架区在 y0+1 已检查。
                for lz in range(5, 12):
                    for lx in range(5, 12):
                        for y in range(y0 + 1, y0 + 4):
                            if y == y0 + 1 and (6 <= lx <= 10 and 6 <= lz <= 10):
                                continue
                            if y == y0 + 1 and (lx, lz) in ((5, 5), (11, 11)):
                                if hnm(lx, y, lz) != 'torch':
                                    errs.append(('room_torch', lx, lz, hnm(lx, y, lz)))
                                continue
                            if hnm(lx, y, lz) != 'air':
                                errs.append(('room_air', lx, y, lz, hnm(lx, y, lz)))
                for lz in range(4, 13):
                    for lx in range(4, 13):
                        if hnm(lx, y0, lz) not in STRONGHOLD_BRICKS:
                            errs.append(('floor', lx, lz, hnm(lx, y0, lz)))
                        if hnm(lx, y0 + 4, lz) not in STRONGHOLD_BRICKS:
                            errs.append(('ceil', lx, lz, hnm(lx, y0 + 4, lz)))
                        ring = lx in (4, 12) or lz in (4, 12)
                        if ring and not (lx == 4 and 7 <= lz <= 9):
                            for y in range(y0 + 1, y0 + 4):
                                if hnm(lx, y, lz) not in STRONGHOLD_BRICKS:
                                    errs.append(('wall', lx, y, lz, hnm(lx, y, lz)))
                # 走廊 x0..3,z6..10：地板/顶棚/侧墙(z=6/10；x=2,y0+2 铁栏窗)/端墙(x=0)/内部空气。
                for lx in range(0, 4):
                    for lz in range(6, 11):
                        if hnm(lx, y0, lz) not in STRONGHOLD_BRICKS:
                            errs.append(('cfloor', lx, lz, hnm(lx, y0, lz)))
                        if hnm(lx, y0 + 4, lz) not in STRONGHOLD_BRICKS:
                            errs.append(('cceil', lx, lz, hnm(lx, y0 + 4, lz)))
                        for y in range(y0 + 1, y0 + 4):
                            if lz in (6, 10):
                                if lx == 2 and y == y0 + 2:
                                    if hnm(lx, y, lz) != 'iron_bars':
                                        errs.append(('cwin', lx, y, lz, hnm(lx, y, lz)))
                                elif hnm(lx, y, lz) not in STRONGHOLD_BRICKS:
                                    errs.append(('cwall', lx, y, lz, hnm(lx, y, lz)))
                            elif lx == 0:
                                if hnm(lx, y, lz) not in STRONGHOLD_BRICKS:
                                    errs.append(('cend', lx, y, lz, hnm(lx, y, lz)))
                            elif hnm(lx, y, lz) != 'air':
                                errs.append(('cair', lx, y, lz, hnm(lx, y, lz)))
                for lz in range(7, 10):
                    for y in range(y0 + 1, y0 + 4):
                        if hnm(4, y, lz) != 'air':
                            errs.append(('door', 4, y, lz, hnm(4, y, lz)))
                # 足迹列地表未被要塞改动（结构全在 y<=-28；足迹列 h>=34）。
                for lz in range(4, 13):
                    for lx in range(0, 13):
                        swx, swz = scx * 16 + lx, scz * 16 + lz
                        sh_h = b.lib.mc_worldgen_height(noise_seed, swx, swz)
                        if hnm(lx, sh_h, lz) in (STRONGHOLD_BRICKS + ('air', 'end_portal',
                                                                     'end_portal_frame', 'iron_bars')):
                            errs.append(('surface', lx, lz, sh_h, hnm(lx, sh_h, lz)))
                if not okh or errs:
                    stronghold_bad.append((scx, scz, ccx, ccz, y0, errs[:6]))
                else:
                    stronghold_sites.append((scx, scz, y0))
            checks.check('features.strongholds', len(stronghold_sites) >= 1 and not stronghold_bad,
                         {'strongholds': stronghold_sites[:5], 'count': len(stronghold_sites),
                          'bad': stronghold_bad[:4]})
            checks.check('features.stronghold_layout',
                         len(stronghold_sites) >= 1 and not stronghold_bad,
                         {'sites': len(stronghold_sites), 'frames_per_site': 12,
                          'dormant_center_air': 9, 'eyes_prefilled': 2,
                          'bad': stronghold_bad[:4]})
            # ---- 第 139 轮（round 106）：地下试炼密室（凝灰岩厅 + trial_spawner/vault/亮铜灯/铜格栅） ----
            #   站点：chunk 哈希 1/10（salt 439）；y0∈[-24,-14]（结构 y∈[-24,-9]）；足迹
            #   x,z∈[1,13]（13×13）；中央 (7,7,y0+1) trial_spawner；四角 vault ×4；四向
            #   亮铜灯（lit=true）×4；南/东墙 y0+2 铜格栅窗 ×2；全封闭；不改地表。
            TUFF_FAMILY = ('tuff_bricks', 'polished_tuff', 'chiseled_tuff')
            trial_sites = []
            trial_bad = []
            for (tcx, tcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, tcx, tcz) != 1:
                    continue
                spawners = []
                for tlz in range(16):
                    for tlx in range(16):
                        twx, twz = tcx * 16 + tlx, tcz * 16 + tlz
                        for ty in range(-26, -7):
                            tst = b.get(store, twx, ty, twz)
                            if b.block_name(tst) == 'trial_spawner':
                                spawners.append((tlx, ty, tlz))
                if not spawners:
                    continue
                if len(spawners) != 1:
                    trial_bad.append(('spawners', tcx, tcz, len(spawners)))
                    continue
                sx0, sy, sz0 = spawners[0]
                y0 = sy - 1
                okh = (sx0 == 7 and sz0 == 7 and -24 <= y0 <= -14)
                errs = []

                def tnm(lx, y, lz):
                    return b.block_name(b.get(store, tcx * 16 + lx, y, tcz * 16 + lz))

                # 地板 y0 / 顶棚 y0+5：x,z∈[1,13] 凝灰岩族。
                for lz in range(1, 14):
                    for lx in range(1, 14):
                        if tnm(lx, y0, lz) not in TUFF_FAMILY:
                            errs.append(('floor', lx, lz, tnm(lx, y0, lz)))
                        if tnm(lx, y0 + 5, lz) not in TUFF_FAMILY:
                            errs.append(('ceil', lx, lz, tnm(lx, y0 + 5, lz)))
                # 外墙环 x/z∈{1,13}，y0+1..y0+4：凝灰岩族；两处铜格栅窗 (7,13)/(13,7) y0+2。
                grates = {(7, 13, y0 + 2), (13, 7, y0 + 2)}
                for y in range(y0 + 1, y0 + 5):
                    for lz in range(1, 14):
                        for lx in range(1, 14):
                            if not (lx in (1, 13) or lz in (1, 13)):
                                continue
                            nm = tnm(lx, y, lz)
                            if (lx, lz, y) in grates:
                                if nm != 'copper_grate':
                                    errs.append(('grate', lx, y, lz, nm))
                            elif nm not in TUFF_FAMILY:
                                errs.append(('wall', lx, y, lz, nm))
                # 厅内（x,z∈[2,12]；y0+1..y0+4）：默认空气；仅功能方块（中心 spawner、
                # 四角 vault、四向亮铜灯 lit=true）。
                special = {(7, 7, y0 + 1): 'trial_spawner'}
                for (vx, vz) in ((3, 3), (3, 11), (11, 3), (11, 11)):
                    special[(vx, vz, y0 + 1)] = 'vault'
                bulbs = {(7, 3, y0 + 1), (7, 11, y0 + 1), (3, 7, y0 + 1), (11, 7, y0 + 1)}
                for lz in range(2, 13):
                    for lx in range(2, 13):
                        for y in range(y0 + 1, y0 + 5):
                            nm = tnm(lx, y, lz)
                            want = special.get((lx, lz, y))
                            if want is not None:
                                if nm != want:
                                    errs.append(('feature', lx, y, lz, nm, want))
                            elif (lx, lz, y) in bulbs:
                                if nm != 'copper_bulb':
                                    errs.append(('bulb', lx, y, lz, nm))
                                else:
                                    ss = b.state_string(b.get(store, tcx * 16 + lx, y,
                                                             tcz * 16 + lz))
                                    if 'lit=true' not in ss or 'powered=false' not in ss:
                                        errs.append(('bulb_state', lx, y, lz, ss))
                            elif nm != 'air':
                                errs.append(('interior', lx, y, lz, nm))
                # 足迹列（x,z∈[1,13]）地表 y=h 未被试炼密室改动（结构 y<=-9；足迹列 h>=0；
                # 但若 h<9 结构可能穿出地表——本轮 52 chunks 最小 h=34；仍逐列核对）。
                for lz in range(1, 14):
                    for lx in range(1, 14):
                        twx, twz = tcx * 16 + lx, tcz * 16 + lz
                        th_h = b.lib.mc_worldgen_height(noise_seed, twx, twz)
                        if tnm(lx, th_h, lz) in (TUFF_FAMILY + ('air', 'trial_spawner',
                                                                 'vault', 'copper_bulb',
                                                                 'copper_grate')):
                            errs.append(('surface', lx, lz, th_h, tnm(lx, th_h, lz)))
                if not okh or errs:
                    trial_bad.append((tcx, tcz, y0, errs[:6]))
                else:
                    trial_sites.append((tcx, tcz, y0))
            checks.check('features.trial_chambers',
                         len(trial_sites) >= 1 and not trial_bad,
                         {'trial_chambers': trial_sites[:6], 'count': len(trial_sites),
                          'bad': trial_bad[:4]})
            checks.check('features.trial_chamber_layout',
                         len(trial_sites) >= 1 and not trial_bad,
                         {'sites': len(trial_sites), 'size': [13, 13], 'spawners': 1,
                          'vaults': 4, 'lit_bulbs': 4, 'grates': 2,
                          'bad': trial_bad[:4]})
            # ---- 第 141 轮（round 107）：地下远古城市（深板岩砖厅 + 强化深板岩传送门框 +
            #      幽匿/灵魂火/点亮蜡烛/幽匿催化体） ----
            #   站点：chunk 哈希 1/10（salt 447）；y0∈[-52,-47]（结构 y∈[y0,y0+6]⊆[-52,-41]；
            #   位于要塞(-40..-28)之下、基岩(-57 顶)之上）；足迹 x,z∈[1,13]（13×13）；中央
            #   z=7 平面 5×5 框环（x 5..9；y0+1..y0+5；16 强化深板岩；3×3 开口）；地板
            #   (4,4)/(10,10) 灵魂沙 + 上方灵魂火；地板 (7,3)/(7,11) 点亮蜡烛 lit=true；
            #   (2,12)/(12,2) 幽匿催化体；幽匿斑块/深板岩族混砌；不改地表。
            ANCIENT_FAMILY = ('deepslate_tiles', 'deepslate_bricks', 'cracked_deepslate_bricks',
                              'cracked_deepslate_tiles', 'polished_deepslate', 'sculk')
            ancient_sites = []
            ancient_bad = []
            for (acx, acz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, acx, acz) != 1:
                    continue
                anchors = []
                for alz in range(16):
                    for alx in range(16):
                        awx, awz = acx * 16 + alx, acz * 16 + alz
                        for ay in range(-56, -39):
                            ast = b.get(store, awx, ay, awz)
                            if b.block_name(ast) == 'reinforced_deepslate':
                                anchors.append((alx, ay, alz))
                if not anchors:
                    continue
                ys = [a[1] for a in anchors]
                y0 = min(ys) - 1
                okh = (-52 <= y0 <= -47)
                errs = []

                def anm(lx, y, lz):
                    return b.block_name(b.get(store, acx * 16 + lx, y, acx * 16 + lz - acx * 16 + acz * 16))

                def anm(lx, y, lz):  # noqa: F811
                    return b.block_name(b.get(store, acx * 16 + lx, y, acz * 16 + lz))

                # 传送门框：z=7，x 5..9，y y0+1..y0+5 的 5×5 环（16 格）；3×3 开口为空气。
                want_frame = set()
                for y in range(y0 + 1, y0 + 6):
                    for lx in range(5, 10):
                        if lx in (5, 9) or y in (y0 + 1, y0 + 5):
                            want_frame.add((lx, y, 7))
                got_frame = set(a for a in anchors if a[2] == 7)
                if len(anchors) != 16 or got_frame != want_frame:
                    errs.append(('frame', sorted(anchors)[:6], len(anchors)))
                for y in range(y0 + 2, y0 + 5):
                    for lx in range(6, 9):
                        if anm(lx, y, 7) != 'air':
                            errs.append(('opening', lx, y, anm(lx, y, 7)))
                # 地板 y0 / 顶棚 y0+6：x,z∈[1,13] 深板岩族/幽匿；地板 (4,4)/(10,10) 灵魂沙。
                for lz in range(1, 14):
                    for lx in range(1, 14):
                        fl = anm(lx, y0, lz)
                        if (lx, lz) in ((4, 4), (10, 10)):
                            if fl != 'soul_sand':
                                errs.append(('soul_sand', lx, lz, fl))
                        elif fl not in ANCIENT_FAMILY:
                            errs.append(('floor', lx, lz, fl))
                        if anm(lx, y0 + 6, lz) not in ANCIENT_FAMILY:
                            errs.append(('ceil', lx, lz, anm(lx, y0 + 6, lz)))
                # 外墙环（x/z∈{1,13}，y0+1..y0+5）：深板岩族/幽匿。
                for y in range(y0 + 1, y0 + 6):
                    for lz in range(1, 14):
                        for lx in range(1, 14):
                            if lx not in (1, 13) and lz not in (1, 13):
                                continue
                            if anm(lx, y, lz) not in ANCIENT_FAMILY:
                                errs.append(('wall', lx, y, lz, anm(lx, y, lz)))
                # 厅内：框环 + 灵魂火/蜡烛/催化体之外为空气。
                special = {(lx, 7, y): 'reinforced_deepslate' for (lx, y, _z) in want_frame}
                special[(4, 4, y0 + 1)] = 'soul_fire'
                special[(10, 10, y0 + 1)] = 'soul_fire'
                special[(2, 12, y0 + 1)] = 'sculk_catalyst'
                special[(12, 2, y0 + 1)] = 'sculk_catalyst'
                candle_cells = {(7, 3, y0 + 1), (7, 11, y0 + 1)}
                for lz in range(2, 13):
                    for lx in range(2, 13):
                        for y in range(y0 + 1, y0 + 6):
                            nm = anm(lx, y, lz)
                            want = special.get((lx, lz, y))
                            if want is not None:
                                if nm != want:
                                    errs.append(('feature', lx, y, lz, nm, want))
                            elif (lx, lz, y) in candle_cells:
                                if nm != 'candle':
                                    errs.append(('candle', lx, y, lz, nm))
                                else:
                                    ss = b.state_string(b.get(store, acx * 16 + lx, y,
                                                             acz * 16 + lz))
                                    if 'lit=true' not in ss:
                                        errs.append(('candle_state', lx, y, lz, ss))
                            elif nm != 'air':
                                errs.append(('interior', lx, y, lz, nm))
                # 地表列未改。
                for lz in range(1, 14):
                    for lx in range(1, 14):
                        twx, twz = acx * 16 + lx, acz * 16 + lz
                        th_h = b.lib.mc_worldgen_height(noise_seed, twx, twz)
                        if anm(lx, th_h, lz) in (ANCIENT_FAMILY + (
                                'air', 'reinforced_deepslate', 'soul_sand', 'soul_fire',
                                'candle', 'sculk_catalyst')):
                            errs.append(('surface', lx, lz, th_h, anm(lx, th_h, lz)))
                if not okh or errs:
                    ancient_bad.append((acx, acz, y0, errs[:6]))
                else:
                    ancient_sites.append((acx, acz, y0))
            checks.check('features.ancient_city',
                         len(ancient_sites) >= 1 and not ancient_bad,
                         {'ancient_cities': ancient_sites[:6], 'count': len(ancient_sites),
                          'bad': ancient_bad[:4]})
            checks.check('features.ancient_city_layout',
                         len(ancient_sites) >= 1 and not ancient_bad,
                         {'sites': len(ancient_sites), 'size': [13, 13],
                          'reinforced_frame': 16, 'soul_fire': 2, 'lit_candles': 2,
                          'sculk_catalysts': 2, 'bad': ancient_bad[:4]})
            # ---- 第 143 轮（round 108）：沼泽女巫小屋（7×7 高脚屋：圆石基/云杉墙/原木
            #      角柱/阶梯屋顶/门洞；炼药锅 + 工作台） ----
            #   站点：仅 swamp 群系；区块哈希 1/2（salt 449，y 980）；足迹 x∈[1,7],
            #   z∈[5,11]（7×7）；base_y = 足迹最大 h；低洼列 h+1..by-1 圆石填基；by 层
            #   地板（角柱位圆石，余云杉木板）；by+1..by+3 墙（角柱云杉原木；北墙 z=5
            #   x=3..4 为 2×2 门洞；by+1 非角/非门圆石，by+2/3 云杉木板）；室内 x2..6,
            #   z6..10 空气 + 炼药锅 (2,6,by+1) + 工作台 (6,10,by+1)；屋顶 by+4 7×7、
            #   by+5 5×5、by+6 3×3 云杉木板 + (4,by+7,8) 云杉原木顶饰；全足迹沼泽；
            #   屋顶上方 by+8..by+12 为空气（不长树）。
            SWAMP_ID = b.lib.mc_worldgen_biome_wire_id(b'minecraft:swamp')
            hut_sites = []
            hut_bad = []
            for (hcx, hcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, hcx, hcz) != 1:
                    continue
                cauldrons = []
                for hlz in range(5, 12):
                    for hlx in range(1, 8):
                        hwx, hwz = hcx * 16 + hlx, hcz * 16 + hlz
                        for hy in range(70, 101):
                            if b.block_name(b.get(store, hwx, hy, hwz)) == 'cauldron':
                                cauldrons.append((hlx, hy, hlz))
                if not cauldrons:
                    continue
                if len(cauldrons) != 1 or cauldrons[0][0] != 2 or cauldrons[0][2] != 6:
                    hut_bad.append((hcx, hcz, 'cauldron', cauldrons[:3]))
                    continue
                by = cauldrons[0][1] - 1
                errs = []

                def hnm(lx, y, lz):
                    return b.block_name(b.get(store, hcx * 16 + lx, y, hcz * 16 + lz))

                if not (66 <= by <= 100):
                    errs.append(('base_y', by))
                # 全足迹沼泽 + 地基/地板/原地表。
                for lz in range(5, 12):
                    for lx in range(1, 8):
                        hwx, hwz = hcx * 16 + lx, hcz * 16 + lz
                        if b.lib.mc_worldgen_biome(noise_seed, hwx, hwz) != SWAMP_ID:
                            errs.append(('biome', lx, lz,
                                         b.lib.mc_worldgen_biome(noise_seed, hwx, hwz)))
                        hh = b.lib.mc_worldgen_height(noise_seed, hwx, hwz)
                        corner = (lx in (1, 7)) and (lz in (5, 11))
                        floor_want = 'cobblestone' if corner else 'spruce_planks'
                        if hh < by:
                            if hnm(lx, hh, lz) not in ('grass_block', 'water'):
                                errs.append(('top', lx, lz, hh, hnm(lx, hh, lz)))
                            for y in range(hh + 1, by):
                                if hnm(lx, y, lz) != 'cobblestone':
                                    errs.append(('foundation', lx, y, lz, hnm(lx, y, lz)))
                                    break
                        elif hh > by:
                            errs.append(('hh>by', lx, lz, hh, by))
                        if hnm(lx, by, lz) != floor_want:
                            errs.append(('floor', lx, lz, hnm(lx, by, lz), floor_want))
                # 墙环 by+1..by+3。
                for y in range(by + 1, by + 4):
                    for lz in range(5, 12):
                        for lx in range(1, 8):
                            if lx not in (1, 7) and lz not in (5, 11):
                                continue
                            nm = hnm(lx, y, lz)
                            corner = (lx in (1, 7)) and (lz in (5, 11))
                            if corner:
                                if nm != 'spruce_log':
                                    errs.append(('corner', lx, y, lz, nm))
                                continue
                            if lz == 5 and lx in (3, 4) and y <= by + 2:
                                if nm != 'air':
                                    errs.append(('door', lx, y, lz, nm))
                                continue
                            want = 'cobblestone' if y == by + 1 else 'spruce_planks'
                            if nm != want:
                                errs.append(('wall', lx, y, lz, nm, want))
                # 室内：空气 + 炼药锅 + 工作台。
                for y in range(by + 1, by + 4):
                    for lz in range(6, 11):
                        for lx in range(2, 7):
                            nm = hnm(lx, y, lz)
                            if (lx, lz, y) == (2, 6, by + 1):
                                if nm != 'cauldron':
                                    errs.append(('cauldron', lx, y, lz, nm))
                            elif (lx, lz, y) == (6, 10, by + 1):
                                if nm != 'crafting_table':
                                    errs.append(('crafting_table', lx, y, lz, nm))
                            elif nm != 'air':
                                errs.append(('interior', lx, y, lz, nm))
                # 屋顶：by+4 7×7、by+5 5×5、by+6 3×3 云杉木板；顶饰 (4,by+7,8) 云杉原木。
                for (ry, x0, x1, z0, z1) in ((by + 4, 1, 7, 5, 11),
                                             (by + 5, 2, 6, 6, 10),
                                             (by + 6, 3, 5, 7, 9)):
                    for lz in range(z0, z1 + 1):
                        for lx in range(x0, x1 + 1):
                            if hnm(lx, ry, lz) != 'spruce_planks':
                                errs.append(('roof', lx, ry, lz, hnm(lx, ry, lz)))
                if hnm(4, by + 7, 8) != 'spruce_log':
                    errs.append(('finial', 4, by + 7, 8, hnm(4, by + 7, 8)))
                # 屋顶上方无树干（by+8..by+12 仅允许空气/邻树树冠叶；不允许原木）。
                for lz in range(5, 12):
                    for lx in range(1, 8):
                        for y in range(by + 8, by + 13):
                            nm = hnm(lx, y, lz)
                            if nm != 'air' and nm not in LEAF_NAMES:
                                errs.append(('above_roof', lx, y, lz, nm))
                                break
                if errs:
                    hut_bad.append((hcx, hcz, by, errs[:6]))
                else:
                    hut_sites.append((hcx, hcz, by))
            checks.check('features.witch_huts',
                         len(hut_sites) >= 1 and not hut_bad,
                         {'witch_huts': hut_sites[:4], 'count': len(hut_sites),
                          'bad': hut_bad[:4]})
            checks.check('features.witch_hut_layout',
                         len(hut_sites) >= 1 and not hut_bad,
                         {'sites': len(hut_sites), 'size': [7, 7],
                          'cauldrons': 1, 'crafting_tables': 1, 'door': [3, 4],
                          'bad': hut_bad[:4]})
            # ---- 第 149 轮（round 110）：丛林神庙（9×9 阶梯石庙：基座 + 7×7 下殿 + 5×5
            #      上殿 + 顶饰；苔石/圆石/石砖/雕纹石砖；门洞/双祭台） ----
            #   站点：仅 jungle 群系；9×9 足迹 x,z∈[4,12]（中心 (8,8)）；区块哈希 1/2
            #   （salt 453，y 序 1000）；base_y=max h∈[66,100]（本种子 (-12,0)：h 77..81 →
            #   base_y=81）；低洼列圆石填基；基座 by（角雕纹/边苔石/内石砖-圆石棋格）；
            #   下殿墙 x/z∈[5,11]、by+1..by+3（角雕纹；北 z=5 x=7..8 2×2 门洞；苔石/石砖/
            #   圆石混砌）；室内 x,z∈[6,10] 空气 + (8,by+1,8) 雕纹祭台；露台 by+4 7×7
            #   （角雕纹/边苔石/内石砖）；上殿墙 x/z∈[6,10]、by+5..by+6（角雕纹；苔石/圆石）
            #   + 室内 (8,by+5,8) 雕纹祭台；顶 by+7 5×5（边苔石/内石砖）+ 顶饰 (8,by+8,8)
            #   雕纹；屋顶上方 by+9..by+12 仅 air/树叶（无原木）。
            JUNGLE_ID = b.lib.mc_worldgen_biome_wire_id(b'minecraft:jungle')
            temple_sites = []
            temple_bad = []
            for (jcx, jcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, jcx, jcz) != 1:
                    continue
                chis = set()
                for jlz in range(4, 13):
                    for jlx in range(4, 13):
                        jwx, jwz = jcx * 16 + jlx, jcz * 16 + jlz
                        for jy in range(60, 106):
                            if b.block_name(b.get(store, jwx, jy, jwz)) == 'chiseled_stone_bricks':
                                chis.add((jlx, jy, jlz))
                if not chis:
                    continue
                by = min(y for (_x, y, _z) in chis)
                errs = []

                def jnm(lx, y, lz):
                    return b.block_name(b.get(store, jcx * 16 + lx, y, jcz * 16 + lz))

                # 期望雕纹集合（精确匹配：基座角/下殿角/下殿祭台/露台角/上殿角/上殿祭台/顶饰）。
                exp = set()
                for (ex, ez) in ((4, 4), (4, 12), (12, 4), (12, 12)):
                    exp.add((ex, by, ez))
                for y in range(by + 1, by + 4):
                    for (ex, ez) in ((5, 5), (5, 11), (11, 5), (11, 11)):
                        exp.add((ex, y, ez))
                exp.add((8, by + 1, 8))
                for (ex, ez) in ((5, 5), (5, 11), (11, 5), (11, 11)):
                    exp.add((ex, by + 4, ez))
                for y in range(by + 5, by + 7):
                    for (ex, ez) in ((6, 6), (6, 10), (10, 6), (10, 10)):
                        exp.add((ex, y, ez))
                exp.add((8, by + 5, 8))
                exp.add((8, by + 8, 8))
                if chis != exp:
                    errs.append(('chiseled_set', sorted(chis - exp)[:4], sorted(exp - chis)[:4]))
                if not (66 <= by <= 100):
                    errs.append(('base_y', by))
                # 全足迹 jungle + h<=by（base_y=max h）。
                for lz in range(4, 13):
                    for lx in range(4, 13):
                        hwx, hwz = jcx * 16 + lx, jcz * 16 + lz
                        if b.lib.mc_worldgen_biome(noise_seed, hwx, hwz) != JUNGLE_ID:
                            errs.append(('biome', lx, lz,
                                         b.lib.mc_worldgen_biome(noise_seed, hwx, hwz)))
                        hh = b.lib.mc_worldgen_height(noise_seed, hwx, hwz)
                        if hh > by:
                            errs.append(('hh>by', lx, lz, hh, by))
                        if hh < by:
                            if jnm(lx, hh, lz) not in ('grass_block', 'water'):
                                errs.append(('top', lx, lz, hh, jnm(lx, hh, lz)))
                            for y in range(hh + 1, by):
                                if jnm(lx, y, lz) != 'cobblestone':
                                    errs.append(('foundation', lx, y, lz, jnm(lx, y, lz)))
                                    break
                # 基座 by 9×9。
                for lz in range(4, 13):
                    for lx in range(4, 13):
                        corner = (lx in (4, 12)) and (lz in (4, 12))
                        border = lx in (4, 12) or lz in (4, 12)
                        want = ('chiseled_stone_bricks' if corner else
                                ('mossy_cobblestone' if border else
                                 ('stone_bricks' if ((lx + lz) & 1) == 0 else 'cobblestone')))
                        if jnm(lx, by, lz) != want:
                            errs.append(('base', lx, lz, jnm(lx, by, lz), want))
                # 下殿墙/门洞/室内。
                for y in range(by + 1, by + 4):
                    for lz in range(5, 12):
                        for lx in range(5, 12):
                            if lx not in (5, 11) and lz not in (5, 11):
                                continue
                            nm = jnm(lx, y, lz)
                            corner = (lx in (5, 11)) and (lz in (5, 11))
                            if corner:
                                if nm != 'chiseled_stone_bricks':
                                    errs.append(('low_corner', lx, y, lz, nm))
                                continue
                            if lz == 5 and lx in (7, 8) and y <= by + 2:
                                if nm != 'air':
                                    errs.append(('door', lx, y, lz, nm))
                                continue
                            if nm not in ('mossy_cobblestone', 'stone_bricks', 'cobblestone'):
                                errs.append(('low_wall', lx, y, lz, nm))
                for y in range(by + 1, by + 4):
                    for lz in range(6, 11):
                        for lx in range(6, 11):
                            nm = jnm(lx, y, lz)
                            if (lx, lz, y) == (8, 8, by + 1):
                                if nm != 'chiseled_stone_bricks':
                                    errs.append(('pedestal', lx, y, lz, nm))
                            elif nm != 'air':
                                errs.append(('low_interior', lx, y, lz, nm))
                # 露台 by+4（x,z∈[5,11]）。
                for lz in range(5, 12):
                    for lx in range(5, 12):
                        corner = (lx in (5, 11)) and (lz in (5, 11))
                        border = lx in (5, 11) or lz in (5, 11)
                        want = ('chiseled_stone_bricks' if corner else
                                ('mossy_cobblestone' if border else 'stone_bricks'))
                        if jnm(lx, by + 4, lz) != want:
                            errs.append(('terrace', lx, lz, jnm(lx, by + 4, lz), want))
                # 上殿墙/室内 by+5..by+6。
                for y in range(by + 5, by + 7):
                    for lz in range(6, 11):
                        for lx in range(6, 11):
                            if lx not in (6, 10) and lz not in (6, 10):
                                continue
                            nm = jnm(lx, y, lz)
                            corner = (lx in (6, 10)) and (lz in (6, 10))
                            if corner:
                                if nm != 'chiseled_stone_bricks':
                                    errs.append(('up_corner', lx, y, lz, nm))
                                continue
                            if nm not in ('mossy_cobblestone', 'cobblestone'):
                                errs.append(('up_wall', lx, y, lz, nm))
                for y in range(by + 5, by + 7):
                    for lz in range(7, 10):
                        for lx in range(7, 10):
                            nm = jnm(lx, y, lz)
                            if (lx, lz, y) == (8, 8, by + 5):
                                if nm != 'chiseled_stone_bricks':
                                    errs.append(('up_altar', lx, y, lz, nm))
                            elif nm != 'air':
                                errs.append(('up_interior', lx, y, lz, nm))
                # 顶 by+7（x,z∈[6,10]）：边苔石/内石砖。
                for lz in range(6, 11):
                    for lx in range(6, 11):
                        border = lx in (6, 10) or lz in (6, 10)
                        want = 'mossy_cobblestone' if border else 'stone_bricks'
                        if jnm(lx, by + 7, lz) != want:
                            errs.append(('cap', lx, lz, jnm(lx, by + 7, lz), want))
                if jnm(8, by + 8, 8) != 'chiseled_stone_bricks':
                    errs.append(('knob', jnm(8, by + 8, 8)))
                # 屋顶上方 by+9..by+12：仅 air 或树叶（无原木/其它）。
                for lz in range(4, 13):
                    for lx in range(4, 13):
                        for y in range(by + 9, by + 13):
                            nm = jnm(lx, y, lz)
                            if nm != 'air' and nm not in LEAF_NAMES:
                                errs.append(('above_roof', lx, y, lz, nm))
                                break
                if errs:
                    temple_bad.append((jcx, jcz, by, errs[:6]))
                else:
                    temple_sites.append((jcx, jcz, by))
            checks.check('features.jungle_temples',
                         len(temple_sites) >= 1 and not temple_bad,
                         {'jungle_temples': temple_sites[:4], 'count': len(temple_sites),
                          'bad': temple_bad[:4]})
            checks.check('features.jungle_temple_layout',
                         len(temple_sites) >= 1 and not temple_bad,
                         {'sites': len(temple_sites), 'size': [9, 9], 'tiers': 3,
                          'chiseled_cells': 31, 'altars': 2, 'door': [7, 8],
                          'bad': temple_bad[:4]})
            # ---- 第 151 轮（round 111）：掠夺者前哨（7×7 瞭望塔 + 4×4 白羊毛帐篷） ----
            #   站点：仅 savanna；足迹 x∈[1,10], z∈[1,11]；区块哈希 1/2（salt 457，y 序 1010）；
            #   base_y=max h∈[66,100]（本种子 (19,2)：h 70..80 → base_y=80）；塔 x4..10,z1..7
            #   （by 圆石台；by+1..by+6 墙：角原木/底圆石/木板/四向铁栏窗 (7,1)(7,7)(4,4)(10,4)/
            #   南门 z=7 x=6..7 的 by+1..by+2；室内 x5..9,z2..6：by+3 木板楼板；by+7 7×7 木板顶；
            #   by+8 四角原木）；帐篷 x1..4,z8..11（by 木板地板；四角橡木栅栏 by+1..by+2；
            #   (2,by+1,9) 工作台；by+3 4×4 白羊毛顶；其余空气）；上方仅 air/树叶（无原木）。
            SAVANNA_ID = b.lib.mc_worldgen_biome_wire_id(b'minecraft:savanna')
            outpost_sites = []
            outpost_bad = []
            for (ocx, ocz) in gen_chunks:
                if b.lib.mc_worldgen_biome(noise_seed, ocx * 16 + 8, ocz * 16 + 8) != SAVANNA_ID:
                    continue
                if b.lib.mc_store_has_chunk(store, ocx, ocz) != 1:
                    continue
                wools = set()
                for olz in range(1, 12):
                    for olx in range(1, 11):
                        owx, owz = ocx * 16 + olx, ocz * 16 + olz
                        for oy in range(60, 111):
                            if b.block_name(b.get(store, owx, oy, owz)) == 'white_wool':
                                wools.add((olx, oy, olz))
                if not wools:
                    continue
                by = min(y for (_x, y, _z) in wools) - 3
                errs = []

                def onm(lx, y, lz):
                    return b.block_name(b.get(store, ocx * 16 + lx, y, ocz * 16 + lz))

                exp_wool = {(lx, by + 3, lz) for lz in range(8, 12) for lx in range(1, 5)}
                if wools != exp_wool:
                    errs.append(('wool_set', sorted(wools - exp_wool)[:4],
                                 sorted(exp_wool - wools)[:4]))
                if not (66 <= by <= 100):
                    errs.append(('base_y', by))
                max_hh = 0
                for lz in range(1, 12):
                    for lx in range(1, 11):
                        wx, wz = ocx * 16 + lx, ocz * 16 + lz
                        if b.lib.mc_worldgen_biome(noise_seed, wx, wz) != SAVANNA_ID:
                            errs.append(('biome', lx, lz,
                                         b.lib.mc_worldgen_biome(noise_seed, wx, wz)))
                        hh = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                        max_hh = max(max_hh, hh)
                        if hh > by:
                            errs.append(('hh>by', lx, lz, hh, by))
                        if hh < by:
                            if onm(lx, hh, lz) not in ('grass_block', 'water'):
                                errs.append(('top', lx, lz, hh, onm(lx, hh, lz)))
                            for y in range(hh + 1, by):
                                if onm(lx, y, lz) != 'cobblestone':
                                    errs.append(('foundation', lx, y, lz, onm(lx, y, lz)))
                                    break
                if max_hh != by:
                    errs.append(('by!=max_h', by, max_hh))
                # by 层：塔台圆石 / 帐篷地板木板 / 其余（hh==by→草，hh<by→空气）。
                for lz in range(1, 12):
                    for lx in range(1, 11):
                        hh = b.lib.mc_worldgen_height(noise_seed, ocx * 16 + lx, ocz * 16 + lz)
                        nm = onm(lx, by, lz)
                        if 4 <= lx <= 10 and 1 <= lz <= 7:
                            want = 'cobblestone'
                        elif 1 <= lx <= 4 and 8 <= lz <= 11:
                            want = 'dark_oak_planks'
                        else:
                            want = 'grass_block' if hh == by else 'air'
                        if nm != want:
                            errs.append(('floor', lx, lz, nm, want))
                # 塔墙 by+1..by+6。
                win = {(7, 1), (7, 7), (4, 4), (10, 4)}
                for y in range(by + 1, by + 7):
                    for lz in range(1, 8):
                        for lx in range(4, 11):
                            if not (lx in (4, 10) or lz in (1, 7)):
                                continue
                            nm = onm(lx, y, lz)
                            corner = (lx in (4, 10)) and (lz in (1, 7))
                            if corner:
                                if nm != 'dark_oak_log':
                                    errs.append(('tower_corner', lx, y, lz, nm))
                                continue
                            if lz == 7 and lx in (6, 7) and y <= by + 2:
                                if nm != 'air':
                                    errs.append(('door', lx, y, lz, nm))
                                continue
                            if y == by + 4 and (lx, lz) in win:
                                if nm != 'iron_bars':
                                    errs.append(('window', lx, y, lz, nm))
                                continue
                            want = 'cobblestone' if y == by + 1 else 'dark_oak_planks'
                            if nm != want:
                                errs.append(('tower_wall', lx, y, lz, nm, want))
                # 塔内 x5..9,z2..6：by+3 木板楼板，其余空气。
                for y in range(by + 1, by + 7):
                    for lz in range(2, 7):
                        for lx in range(5, 10):
                            want = 'dark_oak_planks' if y == by + 3 else 'air'
                            if onm(lx, y, lz) != want:
                                errs.append(('tower_interior', lx, y, lz,
                                             onm(lx, y, lz), want))
                # 屋顶 by+7 / 角饰 by+8。
                for lz in range(1, 8):
                    for lx in range(4, 11):
                        if onm(lx, by + 7, lz) != 'dark_oak_planks':
                            errs.append(('roof', lx, lz, onm(lx, by + 7, lz)))
                for (fx, fz) in ((4, 1), (4, 7), (10, 1), (10, 7)):
                    if onm(fx, by + 8, fz) != 'dark_oak_log':
                        errs.append(('finial', fx, fz, onm(fx, by + 8, fz)))
                # 帐篷 by+1..by+2：柱/工作台/空气（by+3 白羊毛已校验）。
                for y in range(by + 1, by + 3):
                    for lz in range(8, 12):
                        for lx in range(1, 5):
                            nm = onm(lx, y, lz)
                            if (lx in (1, 4)) and (lz in (8, 11)):
                                if nm != 'oak_fence':
                                    errs.append(('tent_post', lx, y, lz, nm))
                            elif (lx, lz, y) == (2, 9, by + 1):
                                if nm != 'crafting_table':
                                    errs.append(('tent_table', lx, y, lz, nm))
                            elif nm != 'air':
                                errs.append(('tent_interior', lx, y, lz, nm))
                # 上方：by+8 除塔四角/帐篷顶/屋顶外仅 air/树叶；by+9..by+12 仅 air/树叶。
                finials = {(4, 1), (4, 7), (10, 1), (10, 7)}
                for lz in range(1, 12):
                    for lx in range(1, 11):
                        for y in range(by + 9, by + 13):
                            nm = onm(lx, y, lz)
                            if nm != 'air' and nm not in LEAF_NAMES:
                                errs.append(('above_roof', lx, y, lz, nm))
                                break
                        nm8 = onm(lx, by + 8, lz)
                        skip8 = ((4 <= lx <= 10 and 1 <= lz <= 7) or
                                 (1 <= lx <= 4 and 8 <= lz <= 11) or (lx, lz) in finials)
                        if not skip8 and nm8 != 'air' and nm8 not in LEAF_NAMES:
                            errs.append(('above_by8', lx, lz, nm8))
                if errs:
                    outpost_bad.append((ocx, ocz, by, errs[:6]))
                else:
                    outpost_sites.append((ocx, ocz, by))
            checks.check('features.outposts',
                         len(outpost_sites) >= 1 and not outpost_bad,
                         {'outposts': outpost_sites[:4], 'count': len(outpost_sites),
                          'bad': outpost_bad[:4]})
            checks.check('features.outpost_layout',
                         len(outpost_sites) >= 1 and not outpost_bad,
                         {'sites': len(outpost_sites), 'footprint': [10, 11],
                          'tower': [7, 7], 'tent': [4, 4], 'windows': 4, 'wool': 16,
                          'bad': outpost_bad[:4]})
            # ---- 第 153 轮（round 112）：船难（9×9 搁浅木船：船首北 z=7、船尾南 z=15） ----
            #   站点：仅 beach；足迹 x∈[7,15], z∈[7,15]；区块哈希 1/2（salt 458，y 序 1020）；
            #   base_y=max h∈[63,100]（本种子 (17,2)：h 63..65 → base_y=65）；低洼列砂岩填基；
            #   船体 H：船首尖 (11,7) + x10..12@z8 + x9..13@z9..15（39 格）；by 橡木底板；
            #   by+1 边缘云杉木板/内部橡木甲板/桅杆；by+2 边缘云杉木板（船首原木）/
            #   内部空气/桅杆/船尾 3×3 船舱（北门 & 舱内空气、墙云杉木板）；by+3 边缘
            #   橡木栅栏护栏 + 船舱墙；by+4 船舱顶 + 白羊毛帆 z=11 x=9,10,12,13 + 桅杆；
            #   by+5 帆 + 桅杆；by+6..by+7 桅杆；帆精确 8 格；上方仅 air/树叶。
            BEACH_ID = b.lib.mc_worldgen_biome_wire_id(b'minecraft:beach')
            ship_sites = []
            ship_bad = []
            for (scx, scz) in gen_chunks:
                if b.lib.mc_worldgen_biome(noise_seed, scx * 16 + 8, scz * 16 + 8) != BEACH_ID:
                    continue
                if b.lib.mc_store_has_chunk(store, scx, scz) != 1:
                    continue
                wools = set()
                for slz in range(7, 16):
                    for slx in range(7, 16):
                        swx, swz = scx * 16 + slx, scz * 16 + slz
                        for sy in range(60, 111):
                            if b.block_name(b.get(store, swx, sy, swz)) == 'white_wool':
                                wools.add((slx, sy, slz))
                if not wools:
                    continue
                by = min(y for (_x, y, _z) in wools) - 4
                errs = []

                def snm(lx, y, lz):
                    return b.block_name(b.get(store, scx * 16 + lx, y, scz * 16 + lz))

                def in_hull(lx, lz):
                    if lx == 11 and lz == 7:
                        return True
                    if lz == 8 and 10 <= lx <= 12:
                        return True
                    return 9 <= lz <= 15 and 9 <= lx <= 13

                def is_ring(lx, lz):
                    if not in_hull(lx, lz):
                        return False
                    return (not in_hull(lx - 1, lz) or not in_hull(lx + 1, lz)
                            or not in_hull(lx, lz - 1) or not in_hull(lx, lz + 1))

                def in_cabin(lx, lz):
                    return 10 <= lx <= 12 and 12 <= lz <= 14

                exp_wool = {(lx, by + 4, 11) for lx in (9, 10, 12, 13)} | \
                           {(lx, by + 5, 11) for lx in (9, 10, 12, 13)}
                if wools != exp_wool:
                    errs.append(('wool_set', sorted(wools - exp_wool)[:4],
                                 sorted(exp_wool - wools)[:4]))
                if not (63 <= by <= 100):
                    errs.append(('base_y', by))
                max_hh = 0
                for lz in range(7, 16):
                    for lx in range(7, 16):
                        wx, wz = scx * 16 + lx, scz * 16 + lz
                        if b.lib.mc_worldgen_biome(noise_seed, wx, wz) != BEACH_ID:
                            errs.append(('biome', lx, lz,
                                         b.lib.mc_worldgen_biome(noise_seed, wx, wz)))
                        hh = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                        max_hh = max(max_hh, hh)
                        if hh > by:
                            errs.append(('hh>by', lx, lz, hh, by))
                        if hh < by:
                            if snm(lx, hh, lz) != 'sand':
                                errs.append(('top', lx, lz, hh, snm(lx, hh, lz)))
                            for y in range(hh + 1, by):
                                if snm(lx, y, lz) != 'sandstone':
                                    errs.append(('foundation', lx, y, lz, snm(lx, y, lz)))
                                    break
                if max_hh != by:
                    errs.append(('by!=max_h', by, max_hh))
                # by 层：船体橡木底板；非船体（hh==by→沙，hh<by→空气）。
                for lz in range(7, 16):
                    for lx in range(7, 16):
                        hh = b.lib.mc_worldgen_height(noise_seed, scx * 16 + lx, scz * 16 + lz)
                        nm = snm(lx, by, lz)
                        if in_hull(lx, lz):
                            want = 'oak_planks'
                        else:
                            want = 'sand' if hh == by else 'air'
                        if nm != want:
                            errs.append(('floor', lx, lz, nm, want))
                # 通用上方检查：非指定格应为 air/树叶。
                sail = {(lx, 11) for lx in (9, 10, 12, 13)}
                for lz in range(7, 16):
                    for lx in range(7, 16):
                        ys = {}
                        if in_hull(lx, lz):
                            if lz == 7 and lx == 11:
                                ys[by + 1] = 'spruce_planks'
                                ys[by + 2] = 'spruce_log'
                                ys[by + 3] = 'oak_fence'
                            elif is_ring(lx, lz):
                                ys[by + 1] = 'spruce_planks'
                                ys[by + 2] = 'spruce_planks'
                                ys[by + 3] = 'oak_fence'
                            else:
                                ys[by + 1] = 'oak_planks'
                                ys[by + 2] = 'air'
                                ys[by + 3] = 'air'
                        else:
                            ys[by + 1] = 'air'
                            ys[by + 2] = 'air'
                            ys[by + 3] = 'air'
                        # 桅杆 (11,11)：by+1..by+7 原木（覆盖甲板/空气/帆列）。
                        if (lx, lz) == (11, 11):
                            for y in range(by + 1, by + 8):
                                ys[y] = 'spruce_log'
                        # 船舱 C x10..12,z12..14：by+2/3 墙+门；by+4 顶。
                        if in_cabin(lx, lz):
                            if lx == 11 and lz in (12, 13):
                                ys[by + 2] = 'air'
                            else:
                                ys[by + 2] = 'spruce_planks'
                            ys[by + 3] = 'air' if (lx == 11 and lz == 13) else 'spruce_planks'
                            ys[by + 4] = 'oak_planks'
                        # 帆：by+4..by+5 z=11 x=9,10,12,13 白羊毛。
                        if lz == 11 and lx in (9, 10, 12, 13):
                            ys[by + 4] = 'white_wool'
                            ys[by + 5] = 'white_wool'
                        elif (lx, lz) == (11, 11):
                            ys[by + 4] = 'spruce_log'
                            ys[by + 5] = 'spruce_log'
                        else:
                            ys[by + 4] = 'oak_planks' if in_cabin(lx, lz) else 'air'
                            ys[by + 5] = 'air'
                        if (lx, lz) == (11, 11):
                            ys[by + 6] = 'spruce_log'
                            ys[by + 7] = 'spruce_log'
                        else:
                            ys[by + 6] = 'air'
                            ys[by + 7] = 'air'
                        for y in (by + 1, by + 2, by + 3, by + 4, by + 5, by + 6, by + 7):
                            want = ys[y]
                            nm = snm(lx, y, lz)
                            if want == 'air':
                                if nm not in ('air',) and nm not in LEAF_NAMES:
                                    errs.append(('cell', lx, y, lz, nm, 'air'))
                            elif nm != want:
                                errs.append(('cell', lx, y, lz, nm, want))
                        for y in range(by + 8, by + 12):
                            nm = snm(lx, y, lz)
                            if nm != 'air' and nm not in LEAF_NAMES:
                                errs.append(('above', lx, y, lz, nm))
                                break
                if errs:
                    ship_bad.append((scx, scz, by, errs[:6]))
                else:
                    ship_sites.append((scx, scz, by))
            checks.check('features.shipwrecks',
                         len(ship_sites) >= 1 and not ship_bad,
                         {'shipwrecks': ship_sites[:4], 'count': len(ship_sites),
                          'bad': ship_bad[:4]})
            checks.check('features.shipwreck_layout',
                         len(ship_sites) >= 1 and not ship_bad,
                         {'sites': len(ship_sites), 'footprint': [9, 9], 'hull': 39,
                          'sail': 8, 'mast_h': 7, 'cabin': [3, 3], 'door': [11, 12],
                          'bad': ship_bad[:4]})
            # ---- 第 155 轮（round 113）：雪屋（7×7 雪块穹顶屋：浮冰地面 + 三向冰窗 + 南门 +
            #      2×2 白地毯 + 工作台/熔炉；7/5/3 雪块穹顶） ----
            #   站点：仅 snowy_plains；足迹 x∈[4,10], z∈[4,10]（7×7）；区块哈希 1/2
            #   （salt 461，y 序 1030）；base_y=max h∈[66,100]（本种子 (31,-8)：h 72..77 →
            #   base_y=77；原 (0,15) 足迹含 taiga 且与废弃传送门重叠 → 不生成）；低洼列
            #   雪块填基；by 边雪块/内浮冰；墙 by+1..by+3 环：角雪块、南门 (7,by+1..2,10)
            #   空气 + by+3 门楣、by+2 冰窗 (7,4)/(4,7)/(10,7)、其余雪块；室内 x5..9,z5..9：
            #   by+1 白地毯 2×2 (6..7,6..7) + 工作台 (5,5) + 熔炉 (9,5) + 其余空气，by+2
            #   空气；by+4 7×7 雪块、by+5 5×5、by+6 3×3 穹顶；上方仅 air/树叶。
            SNOWY_ID = b.lib.mc_worldgen_biome_wire_id(b'minecraft:snowy_plains')
            igloo_sites = []
            igloo_bad = []
            for (icx, icz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, icx, icz) != 1:
                    continue
                snow_ys = []
                for ilz in range(4, 11):
                    for ilx in range(4, 11):
                        iwx, iwz = icx * 16 + ilx, icz * 16 + ilz
                        for iy in range(60, 111):
                            if b.block_name(b.get(store, iwx, iy, iwz)) == 'snow_block':
                                snow_ys.append(iy)
                if not snow_ys:
                    continue
                by = max(snow_ys) - 6
                errs = []

                def inm(lx, y, lz):
                    return b.block_name(b.get(store, icx * 16 + lx, y, icz * 16 + lz))

                if not (66 <= by <= 100):
                    errs.append(('base_y', by))
                max_hh = 0
                for lz in range(4, 11):
                    for lx in range(4, 11):
                        wx, wz = icx * 16 + lx, icz * 16 + lz
                        if b.lib.mc_worldgen_biome(noise_seed, wx, wz) != SNOWY_ID:
                            errs.append(('biome', lx, lz,
                                         b.lib.mc_worldgen_biome(noise_seed, wx, wz)))
                        hh = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                        max_hh = max(max_hh, hh)
                        if hh > by:
                            errs.append(('hh>by', lx, lz, hh, by))
                        if hh < by:
                            if inm(lx, hh, lz) != 'grass_block':
                                if not ((lx, lz) == (8, 6) and inm(lx, hh, lz) == 'ladder'):
                                    errs.append(('top', lx, lz, hh, inm(lx, hh, lz)))
                            for y in range(hh + 1, by):
                                if inm(lx, y, lz) != 'snow_block':
                                    errs.append(('foundation', lx, y, lz, inm(lx, y, lz)))
                                    break
                if max_hh != by:
                    errs.append(('by!=max_h', by, max_hh))
                # by 层：边雪块/内浮冰。
                for lz in range(4, 11):
                    for lx in range(4, 11):
                        border = lx in (4, 10) or lz in (4, 10)
                        want = 'snow_block' if border else 'packed_ice'
                        if inm(lx, by, lz) != want:
                            if not ((lx, lz) == (8, 6) and inm(lx, by, lz) == 'ladder'):
                                errs.append(('floor', lx, lz, inm(lx, by, lz), want))
                # 墙 by+1..by+3。
                win = {(7, 4), (4, 7), (10, 7)}
                for y in range(by + 1, by + 4):
                    for lz in range(4, 11):
                        for lx in range(4, 11):
                            if not (lx in (4, 10) or lz in (4, 10)):
                                continue
                            nm = inm(lx, y, lz)
                            if lz == 10 and lx == 7 and y <= by + 2:
                                if nm != 'air':
                                    errs.append(('door', lx, y, lz, nm))
                                continue
                            if y == by + 2 and (lx, lz) in win:
                                if nm != 'ice':
                                    errs.append(('window', lx, y, lz, nm))
                                continue
                            if nm != 'snow_block':
                                errs.append(('wall', lx, y, lz, nm))
                # 室内 x5..9,z5..9：by+1 地毯/工作台/熔炉/空气；by+2 空气。
                for y in range(by + 1, by + 3):
                    for lz in range(5, 10):
                        for lx in range(5, 10):
                            nm = inm(lx, y, lz)
                            if y == by + 1 and lx in (6, 7) and lz in (6, 7):
                                want = 'white_carpet'
                            elif y == by + 1 and (lx, lz) == (5, 5):
                                want = 'crafting_table'
                            elif y == by + 1 and (lx, lz) == (9, 5):
                                want = 'furnace'
                            else:
                                want = 'air'
                            if nm != want:
                                errs.append(('interior', lx, y, lz, nm, want))
                # 穹顶 by+4 7×7、by+5 5×5、by+6 3×3。
                for lz in range(4, 11):
                    for lx in range(4, 11):
                        if inm(lx, by + 4, lz) != 'snow_block':
                            errs.append(('roof4', lx, lz, inm(lx, by + 4, lz)))
                        n5 = inm(lx, by + 5, lz)
                        want5 = 'snow_block' if (5 <= lx <= 9 and 5 <= lz <= 9) else 'air'
                        if want5 == 'air':
                            if n5 != 'air' and n5 not in LEAF_NAMES:
                                errs.append(('roof5', lx, lz, n5))
                        elif n5 != 'snow_block':
                            errs.append(('roof5', lx, lz, n5))
                        n6 = inm(lx, by + 6, lz)
                        want6 = 'snow_block' if (6 <= lx <= 8 and 6 <= lz <= 8) else 'air'
                        if want6 == 'air':
                            if n6 != 'air' and n6 not in LEAF_NAMES:
                                errs.append(('roof6', lx, lz, n6))
                        elif n6 != 'snow_block':
                            errs.append(('roof6', lx, lz, n6))
                        for y in range(by + 7, by + 11):
                            nm = inm(lx, y, lz)
                            if nm != 'air' and nm not in LEAF_NAMES:
                                errs.append(('above', lx, y, lz, nm))
                                break
                if errs:
                    igloo_bad.append((icx, icz, by, errs[:6]))
                else:
                    igloo_sites.append((icx, icz, by))
            checks.check('features.igloos',
                         len(igloo_sites) >= 1 and not igloo_bad,
                         {'igloos': igloo_sites[:4], 'count': len(igloo_sites),
                          'bad': igloo_bad[:4]})
            checks.check('features.igloo_layout',
                         len(igloo_sites) >= 1 and not igloo_bad,
                         {'sites': len(igloo_sites), 'footprint': [7, 7], 'windows': 3,
                          'door': [7, 10], 'dome': [7, 5, 3], 'carpet': 4,
                          'furniture': ['crafting_table', 'furnace'],
                          'bad': igloo_bad[:4]})
            # ---- 第 175 轮（round 124）：雪屋地下室（静态 7×7 石室 + 酿造台/炼药锅/箱子/梯子） ----
            #   区块 (31,-8) 脚印 x4..10,z4..10；by=77；floor fy=60，室内 61..64，ceiling 65；
            #   墙环 61..64：角或 (lx+lz)%2==0 苔石（12/层）、其余圆石（12/层）；室内空气 +
            #   brewing_stand (6,61,6)、cauldron (5,61,8)、chest (9,61,8)；梯子竖井 (8,6)：
            #   ladder y=61..77（穿 ceiling/自然 66..76/浮冰地板 77）。逐格期望地图比对 +
            #   精确计数（圆石 145 = 49+48+48、苔石 48、梯子 17、空气 93、3 陈设）+ 石室
            #   完全位于 h-3 之下且低列受保护顶层 [h-7,h] 全实心（min h=72：ceiling 65 在
            #   [65,72] 内且实心，内部 61..64 < 65）。
            igb_sites = []
            igb_bad = []
            for (icx, icz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, icx, icz) != 1:
                    continue
                stands = []
                for ilz in range(4, 11):
                    for ilx in range(4, 11):
                        for iy in range(58, 70):
                            if b.block_name(b.get(store, icx * 16 + ilx, iy,
                                                  icz * 16 + ilz)) == 'brewing_stand':
                                stands.append((ilx, iy, ilz))
                if not stands:
                    continue
                errs = []
                if (icx, icz) != (31, -8):
                    errs.append(('chunk', icx, icz))
                if len(stands) != 1:
                    errs.append(('stand_count', len(stands)))
                else:
                    slx, sly, slz = stands[0]
                    fy = sly - 1
                    by = fy + 17

                    def ibm(lx, y, lz):
                        return b.block_name(b.get(store, icx * 16 + lx, y, icz * 16 + lz))

                    if (slx, slz) != (6, 6) or sly != 61:
                        errs.append(('stand_pos', slx, sly, slz))
                    if fy != 60 or by != 77:
                        errs.append(('fy_by', fy, by))
                    exp = {}
                    for lz in range(4, 11):
                        for lx in range(4, 11):
                            exp[(lx, fy, lz)] = 'cobblestone'
                            exp[(lx, fy + 5, lz)] = 'cobblestone'
                            exp[(lx, fy + 1, lz)] = 'cobblestone'
                            exp[(lx, fy + 2, lz)] = 'cobblestone'
                            exp[(lx, fy + 3, lz)] = 'cobblestone'
                            exp[(lx, fy + 4, lz)] = 'cobblestone'
                    for y in range(fy + 1, fy + 5):
                        for lz in range(4, 11):
                            for lx in range(4, 11):
                                ring = lx in (4, 10) or lz in (4, 10)
                                if ring:
                                    corner = lx in (4, 10) and lz in (4, 10)
                                    mossy = corner or ((lx + lz) % 2 == 0)
                                    exp[(lx, y, lz)] = ('mossy_cobblestone' if mossy
                                                        else 'cobblestone')
                                else:
                                    exp[(lx, y, lz)] = 'air'
                    exp[(6, fy + 1, 6)] = 'brewing_stand'
                    exp[(5, fy + 1, 8)] = 'cauldron'
                    exp[(9, fy + 1, 8)] = 'chest'
                    for y in range(fy + 1, by + 1):
                        exp[(8, y, 6)] = 'ladder'
                    from collections import Counter as _IC
                    act = {key: ibm(*key) for key in exp}
                    ac = dict(_IC(act.values()))
                    want_c = {'cobblestone': 145, 'mossy_cobblestone': 48, 'air': 93,
                              'ladder': 17, 'brewing_stand': 1, 'cauldron': 1,
                              'chest': 1}
                    if ac != want_c:
                        errs.append(('counts', {k: (ac.get(k), v) for k, v in want_c.items()
                                                if ac.get(k) != v}))
                    if act != exp:
                        oa = sorted(set(act.items()) - set(exp.items()))
                        oe = sorted(set(exp.items()) - set(act.items()))
                        errs.append(('map', len(oa), oa[:5], len(oe), oe[:5]))
                    # 竖井延伸到浮冰地板之上：y=77 ladder、y=78 室内空气。
                    for y in range(fy + 1, by + 1):
                        if ibm(8, y, 6) != 'ladder':
                            errs.append(('shaft', y, ibm(8, y, 6)))
                    if ibm(8, by + 1, 6) != 'air':
                        errs.append(('shaft_top', by + 1, ibm(8, by + 1, 6)))
                    # 石室顶 65 必须低于每列 h-3（不改地表/次表层），且低列受保护顶层
                    # [h-7,h] 全实心（内部 61..64 < h-7；min h=72 → h-7=65=ceiling）。
                    for lz in range(4, 11):
                        for lx in range(4, 11):
                            hh = b.lib.mc_worldgen_height(noise_seed, icx * 16 + lx,
                                                          icz * 16 + lz)
                            if hh - 3 <= fy + 5:
                                errs.append(('depth', lx, lz, hh, fy + 5))
                            if hh - 7 < fy + 5:
                                errs.append(('protected', lx, lz, hh, fy + 5))
                    # 地下室所在区块里 酿造台/炼药锅/箱子 各 1（箱子唯一性）。
                    for nm in ('brewing_stand', 'cauldron', 'chest', 'ladder'):
                        cnt = 0
                        for lz in range(16):
                            for lx in range(16):
                                for yy in range(58, 80):
                                    if ibm(lx, yy, lz) == nm:
                                        cnt += 1
                        if nm == 'chest' and cnt != 1:
                            errs.append(('chunk_chests', cnt))
                        if nm == 'ladder' and cnt != 17:
                            errs.append(('chunk_ladders', cnt))
                        if nm in ('brewing_stand', 'cauldron') and cnt != 1:
                            errs.append(('chunk_' + nm, cnt))
                if errs:
                    igb_bad.append((icx, icz, errs[:6]))
                else:
                    igb_sites.append((icx, icz, 60, 77))
            checks.check('features.igloo_basements',
                         len(igb_sites) >= 1 and not igb_bad,
                         {'sites': igb_sites[:4], 'count': len(igb_sites),
                          'bad': igb_bad[:4]})
            checks.check('features.igloo_basement_layout',
                         len(igb_sites) >= 1 and not igb_bad,
                         {'sites': len(igb_sites), 'chunk': [31, -8],
                          'footprint': [7, 7], 'floor_y': 60, 'ceiling_y': 65,
                          'cobblestone': 145, 'mossy_cobblestone': 48, 'air': 93,
                          'ladder': 17, 'brewing_stand': 1, 'cauldron': 1, 'chest': 1,
                          'shaft': [8, 6], 'bad': igb_bad[:4]})
            # ---- 第 159 轮（round 115）：林地府邸（13×13 两层深色橡木府邸 + 阶梯屋顶） ----
            #   站点：仅 forest；足迹 x∈[0,12], z∈[0,12]；区块哈希 1/2（salt 462，y 序 1040）；
            #   base_y=max h∈[66,74]（本种子 (-4,-40)：h 66..72 → base_y=72；上界 74 使
            #   出生点视野内 base_y≥76 的森林候选不生成，避免 bot 高度图越界）；低洼列圆石
            #   填基；by 边圆石/内木板；一层墙 by+1..by+3（角+北/西/东中柱原木；南门 3×2
            #   z=12 x=5..7；by+2 玻璃窗北/南 x=2,4,8,10 / 西/东 z=2,4,8,10；其余木板）；
            #   一层室内：by+1 白地毯 3×3、书架 4、工作台 (1,11)、火把 4；by+4 整层木板；
            #   二层墙 by+5..by+7（角+四向中柱原木；by+6 玻璃窗；其余木板）；二层室内：
            #   by+5 白地毯 3×3、书架 3、火把 4；屋顶 by+8 13×13、by+9 11×11、by+10 7×7、
            #   by+11 3×3 木板；顶饰 (6,by+12,6) 原木；上方 only air/树叶。
            FOREST_ID = b.lib.mc_worldgen_biome_wire_id(b'minecraft:forest')
            mansion_sites = []
            mansion_bad = []
            for (mcx, mcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, mcx, mcz) != 1:
                    continue
                bss = set()
                for mlz in range(0, 13):
                    for mlx in range(0, 13):
                        mwx, mwz = mcx * 16 + mlx, mcz * 16 + mlz
                        for my in range(60, 121):
                            if b.block_name(b.get(store, mwx, my, mwz)) == 'bookshelf':
                                bss.add((mlx, my, mlz))
                if not bss:
                    continue
                by = min(y for (_x, y, _z) in bss) - 1
                errs = []

                def mnm(lx, y, lz):
                    return b.block_name(b.get(store, mcx * 16 + lx, y, mcz * 16 + lz))

                def ring(lx, lz):
                    return lx in (0, 12) or lz in (0, 12)

                def corner(lx, lz):
                    return lx in (0, 12) and lz in (0, 12)

                def mid1(lx, lz):
                    return (lx == 6 and lz == 0) or (lz == 6 and lx in (0, 12))

                def mid2(lx, lz):
                    return (lx == 6 and lz in (0, 12)) or (lz == 6 and lx in (0, 12))

                def window(lx, lz):
                    return ((lz in (0, 12) and lx in (2, 4, 8, 10))
                            or (lx in (0, 12) and lz in (2, 4, 8, 10)))

                # 精确藏书集合（一层 4 + 二层 3）。
                exp_bs = {(10, by + 1, 1), (11, by + 1, 1), (10, by + 1, 2), (11, by + 1, 2),
                          (1, by + 5, 1), (1, by + 5, 2), (1, by + 5, 3)}
                if bss != exp_bs:
                    errs.append(('bookshelf_set', sorted(bss - exp_bs)[:4],
                                 sorted(exp_bs - bss)[:4]))
                if not (66 <= by <= 74):
                    errs.append(('base_y', by))
                max_hh = 0
                for lz in range(0, 13):
                    for lx in range(0, 13):
                        wx, wz = mcx * 16 + lx, mcz * 16 + lz
                        if b.lib.mc_worldgen_biome(noise_seed, wx, wz) != FOREST_ID:
                            errs.append(('biome', lx, lz,
                                         b.lib.mc_worldgen_biome(noise_seed, wx, wz)))
                        hh = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                        max_hh = max(max_hh, hh)
                        if hh > by:
                            errs.append(('hh>by', lx, lz, hh, by))
                        if hh < by:
                            # 森林水塘列：hh 顶面为 water（结构以圆石填基覆盖其上，保留 hh 处水面）。
                            if mnm(lx, hh, lz) not in ('grass_block', 'water'):
                                errs.append(('top', lx, lz, hh, mnm(lx, hh, lz)))
                            for y in range(hh + 1, by):
                                if mnm(lx, y, lz) != 'cobblestone':
                                    errs.append(('foundation', lx, y, lz, mnm(lx, y, lz)))
                                    break
                if max_hh != by:
                    errs.append(('by!=max_h', by, max_hh))
                # by 层：边圆石/内木板。
                for lz in range(0, 13):
                    for lx in range(0, 13):
                        want = 'cobblestone' if ring(lx, lz) else 'dark_oak_planks'
                        if mnm(lx, by, lz) != want:
                            errs.append(('floor', lx, lz, mnm(lx, by, lz), want))
                # 一层墙 by+1..by+3。
                for y in range(by + 1, by + 4):
                    for lz in range(0, 13):
                        for lx in range(0, 13):
                            if not ring(lx, lz):
                                continue
                            if corner(lx, lz) or mid1(lx, lz):
                                want = 'dark_oak_log'
                            elif lz == 12 and lx in (5, 6, 7) and y <= by + 2:
                                want = 'air'
                            elif y == by + 2 and window(lx, lz):
                                want = 'glass'
                            else:
                                want = 'dark_oak_planks'
                            if mnm(lx, y, lz) != want:
                                errs.append(('wall1', lx, y, lz, mnm(lx, y, lz), want))
                # 一层室内 x1..11,z1..11：by+1 地毯/书架/工作台/火把；其余空气。
                for y in range(by + 1, by + 4):
                    for lz in range(1, 12):
                        for lx in range(1, 12):
                            want = 'air'
                            if y == by + 1:
                                if 5 <= lx <= 7 and 5 <= lz <= 7:
                                    want = 'white_carpet'
                                elif (lx, lz) in ((10, 1), (11, 1), (10, 2), (11, 2)):
                                    want = 'bookshelf'
                                elif (lx, lz) == (1, 11):
                                    want = 'crafting_table'
                                elif (lx, lz) in ((2, 2), (8, 2), (2, 10), (10, 10)):
                                    want = 'torch'
                            if mnm(lx, y, lz) != want:
                                errs.append(('in1', lx, y, lz, mnm(lx, y, lz), want))
                # by+4 整层楼板。
                for lz in range(0, 13):
                    for lx in range(0, 13):
                        if mnm(lx, by + 4, lz) != 'dark_oak_planks':
                            errs.append(('slab', lx, lz, mnm(lx, by + 4, lz)))
                # 二层墙 by+5..by+7。
                for y in range(by + 5, by + 8):
                    for lz in range(0, 13):
                        for lx in range(0, 13):
                            if not ring(lx, lz):
                                continue
                            if corner(lx, lz) or mid2(lx, lz):
                                want = 'dark_oak_log'
                            elif y == by + 6 and window(lx, lz):
                                want = 'glass'
                            else:
                                want = 'dark_oak_planks'
                            if mnm(lx, y, lz) != want:
                                errs.append(('wall2', lx, y, lz, mnm(lx, y, lz), want))
                # 二层室内 x1..11,z1..11：by+5 地毯/书架/火把；其余空气。
                for y in range(by + 5, by + 8):
                    for lz in range(1, 12):
                        for lx in range(1, 12):
                            want = 'air'
                            if y == by + 5:
                                if 5 <= lx <= 7 and 5 <= lz <= 7:
                                    want = 'white_carpet'
                                elif lx == 1 and lz in (1, 2, 3):
                                    want = 'bookshelf'
                                elif (lx, lz) in ((2, 2), (2, 10), (10, 2), (10, 10)):
                                    want = 'torch'
                            if mnm(lx, y, lz) != want:
                                errs.append(('in2', lx, y, lz, mnm(lx, y, lz), want))
                # 阶梯屋顶 + 顶饰 + 上方。
                for lz in range(0, 13):
                    for lx in range(0, 13):
                        for (ry, inside) in (
                                (by + 8, True),
                                (by + 9, 1 <= lx <= 11 and 1 <= lz <= 11),
                                (by + 10, 3 <= lx <= 9 and 3 <= lz <= 9),
                                (by + 11, 5 <= lx <= 7 and 5 <= lz <= 7)):
                            nm = mnm(lx, ry, lz)
                            if inside:
                                if nm != 'dark_oak_planks':
                                    errs.append(('roof', lx, ry, lz, nm))
                            elif nm != 'air' and nm not in LEAF_NAMES:
                                errs.append(('roof', lx, ry, lz, nm))
                        nm12 = mnm(lx, by + 12, lz)
                        if (lx, lz) == (6, 6):
                            if nm12 != 'dark_oak_log':
                                errs.append(('finial', lx, lz, nm12))
                        elif nm12 != 'air' and nm12 not in LEAF_NAMES:
                            errs.append(('finial', lx, lz, nm12))
                        for y in range(by + 13, by + 17):
                            nm = mnm(lx, y, lz)
                            if nm != 'air' and nm not in LEAF_NAMES:
                                errs.append(('above', lx, y, lz, nm))
                                break
                if errs:
                    mansion_bad.append((mcx, mcz, by, errs[:6]))
                else:
                    mansion_sites.append((mcx, mcz, by))
            checks.check('features.mansions',
                         len(mansion_sites) >= 1 and not mansion_bad,
                         {'mansions': mansion_sites[:4], 'count': len(mansion_sites),
                          'bad': mansion_bad[:4]})
            checks.check('features.mansion_layout',
                         len(mansion_sites) >= 1 and not mansion_bad,
                         {'sites': len(mansion_sites), 'footprint': [13, 13],
                          'floors': 2, 'bookshelves': 7, 'carpet': 18, 'torches': 8,
                          'roof_steps': [13, 11, 7, 3], 'finial': [6, 6],
                          'bad': mansion_bad[:4]})
            # ---- 第 164 轮（round 118）：古迹废墟（trail ruins：9×9 三塔遗迹 + 十字砾石路） ----
            #   站点：仅 taiga；足迹 x∈[0,8], z∈[0,8]；区块哈希 1/2（salt 464，y 序 1050）；
            #   base_y=max h∈[68,80]（本种子 (22,8)：h 70..74 → base_y=74）；低洼列 h+1..by-1
            #   夯土填基；by：砂土 + 十字砾石路（行 z=4 / 列 x=4，17 格）+ 西北/东南泥砖塔基
            #   + 东北夯土塔基 + 4 碎块；by+1..by+4：西北塔（by+1 环 8：泥砖 + 赤陶 (1,2)(2,2)；
            #   by+2 北/西 5 泥砖 + (2,2) 白赤陶；by+3 (0,0) 泥砖/(1,0) 白赤陶/(0,1) 赤陶）；
            #   东南塔（by+1 环 8：泥砖 + (7,6) 淡蓝赤陶；by+2 环 8：泥砖 + (8,8) 黄赤陶；
            #   by+3 南/东 L 5 泥砖；by+4 (8,8) 泥砖/(8,7) 淡蓝赤陶/(7,8) 白赤陶）；东北塔
            #   （by+1 北/西 5 夯土；by+2 (6,0)(7,0) 泥砖 + (6,1) 棕赤陶；by+3 (6,0) 夯土/
            #   (7,0) 棕赤陶）；栅栏 by+1 (2,3)(2,5)(6,3)(6,5)。逐格 12 类方块期望地图精确比对。
            TAIGA_ID = b.lib.mc_worldgen_biome_wire_id(b'minecraft:taiga')
            TRAIL_BLOCKS = ('coarse_dirt', 'gravel', 'mud_bricks', 'packed_mud',
                            'mossy_cobblestone', 'cobblestone', 'terracotta',
                            'white_terracotta', 'light_blue_terracotta',
                            'brown_terracotta', 'yellow_terracotta', 'oak_fence')
            TRAIL_COUNTS = {'mud_bricks': 52, 'packed_mud': 15, 'terracotta': 3,
                            'white_terracotta': 3, 'light_blue_terracotta': 2,
                            'brown_terracotta': 2, 'yellow_terracotta': 1,
                            'oak_fence': 4, 'gravel': 17, 'coarse_dirt': 33,
                            'mossy_cobblestone': 2, 'cobblestone': 2}
            trail_sites = []
            trail_bad = []
            for (tcx, tcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, tcx, tcz) != 1:
                    continue
                muds = 0
                for tlx in range(0, 9):
                    for tlz in range(0, 9):
                        for ty in range(60, 96):
                            if b.block_name(b.get(store, tcx * 16 + tlx, ty,
                                                  tcz * 16 + tlz)) == 'mud_bricks':
                                muds += 1
                if muds == 0:
                    continue
                tr_errs = []

                def tnm(lx, y, lz):
                    return b.block_name(b.get(store, tcx * 16 + lx, y, tcz * 16 + lz))

                gravel_ys = []
                for tlx in range(0, 9):
                    for tlz in range(0, 9):
                        for ty in range(60, 96):
                            if tnm(tlx, ty, tlz) == 'gravel':
                                gravel_ys.append(ty)
                tby = min(gravel_ys) if gravel_ys else -1
                if not (68 <= tby <= 80):
                    tr_errs.append(('base_y', tby))
                exp = {}
                if tby >= 0:
                    for tlz in range(0, 9):
                        for tlx in range(0, 9):
                            st = 'coarse_dirt'
                            if tlz == 4 or tlx == 4:
                                st = 'gravel'
                            if tlx <= 2 and tlz <= 2:
                                st = 'mud_bricks'
                            if tlx >= 6 and tlz >= 6:
                                st = 'mud_bricks'
                            if tlx >= 6 and tlz <= 2:
                                st = 'packed_mud'
                            if (tlx, tlz) in ((3, 3), (2, 6)):
                                st = 'mossy_cobblestone'
                            if (tlx, tlz) in ((5, 3), (5, 6)):
                                st = 'cobblestone'
                            exp[(tlx, tby, tlz)] = st

                    def tput(lx, dy, lz, st):
                        exp[(lx, tby + dy, lz)] = st

                    # 西北塔（x0..2, z0..2）
                    tput(0, 1, 0, 'mud_bricks'); tput(1, 1, 0, 'mud_bricks')
                    tput(2, 1, 0, 'mud_bricks'); tput(0, 1, 1, 'mud_bricks')
                    tput(2, 1, 1, 'mud_bricks'); tput(0, 1, 2, 'mud_bricks')
                    tput(1, 1, 2, 'terracotta'); tput(2, 1, 2, 'terracotta')
                    tput(0, 2, 0, 'mud_bricks'); tput(1, 2, 0, 'mud_bricks')
                    tput(2, 2, 0, 'mud_bricks'); tput(0, 2, 1, 'mud_bricks')
                    tput(0, 2, 2, 'mud_bricks'); tput(2, 2, 2, 'white_terracotta')
                    tput(0, 3, 0, 'mud_bricks'); tput(1, 3, 0, 'white_terracotta')
                    tput(0, 3, 1, 'terracotta')
                    # 东南塔（x6..8, z6..8）
                    tput(6, 1, 6, 'mud_bricks'); tput(7, 1, 6, 'light_blue_terracotta')
                    tput(8, 1, 6, 'mud_bricks'); tput(6, 1, 7, 'mud_bricks')
                    tput(8, 1, 7, 'mud_bricks'); tput(6, 1, 8, 'mud_bricks')
                    tput(7, 1, 8, 'mud_bricks'); tput(8, 1, 8, 'mud_bricks')
                    tput(6, 2, 6, 'mud_bricks'); tput(7, 2, 6, 'mud_bricks')
                    tput(8, 2, 6, 'mud_bricks'); tput(6, 2, 7, 'mud_bricks')
                    tput(8, 2, 7, 'mud_bricks'); tput(6, 2, 8, 'mud_bricks')
                    tput(7, 2, 8, 'mud_bricks'); tput(8, 2, 8, 'yellow_terracotta')
                    tput(6, 3, 8, 'mud_bricks'); tput(7, 3, 8, 'mud_bricks')
                    tput(8, 3, 8, 'mud_bricks'); tput(8, 3, 7, 'mud_bricks')
                    tput(8, 3, 6, 'mud_bricks')
                    tput(8, 4, 8, 'mud_bricks'); tput(8, 4, 7, 'light_blue_terracotta')
                    tput(7, 4, 8, 'white_terracotta')
                    # 东北塔（x6..8, z0..2）
                    tput(6, 1, 0, 'packed_mud'); tput(7, 1, 0, 'packed_mud')
                    tput(8, 1, 0, 'packed_mud'); tput(6, 1, 1, 'packed_mud')
                    tput(6, 1, 2, 'packed_mud')
                    tput(6, 2, 0, 'mud_bricks'); tput(7, 2, 0, 'mud_bricks')
                    tput(6, 2, 1, 'brown_terracotta')
                    tput(6, 3, 0, 'packed_mud'); tput(7, 3, 0, 'brown_terracotta')
                    # 栅栏
                    tput(2, 1, 3, 'oak_fence'); tput(2, 1, 5, 'oak_fence')
                    tput(6, 1, 3, 'oak_fence'); tput(6, 1, 5, 'oak_fence')
                    # 精确计数
                    from collections import Counter as _C
                    ec = dict(_C(exp.values()))
                    if ec != TRAIL_COUNTS:
                        tr_errs.append(('counts', {k: (ec.get(k), v) for k, v in TRAIL_COUNTS.items()
                                                    if ec.get(k) != v}))
                    # 逐格实际地图（by..by+4）
                    act = {}
                    for ty in range(tby, tby + 5):
                        for tlx in range(0, 9):
                            for tlz in range(0, 9):
                                nm = tnm(tlx, ty, tlz)
                                if nm in TRAIL_BLOCKS:
                                    act[(tlx, ty, tlz)] = nm
                    if act != exp:
                        oa = sorted(set(act.items()) - set(exp.items()))
                        oe = sorted(set(exp.items()) - set(act.items()))
                        tr_errs.append(('map', len(oa), oa[:5], len(oe), oe[:5]))
                    # 地形/填基：全 taiga、hh<=by、max_hh==by；hh<by 处 h 顶自然、h+1..by-1 夯土。
                    max_hh = 0
                    for tlz in range(0, 9):
                        for tlx in range(0, 9):
                            wx, wz = tcx * 16 + tlx, tcz * 16 + tlz
                            if b.lib.mc_worldgen_biome(noise_seed, wx, wz) != TAIGA_ID:
                                tr_errs.append(('biome', tlx, tlz))
                            hh = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                            max_hh = max(max_hh, hh)
                            if hh > tby:
                                tr_errs.append(('hh>by', tlx, tlz, hh, tby))
                            if hh < tby:
                                if tnm(tlx, hh, tlz) not in ('grass_block', 'snow'):
                                    tr_errs.append(('top', tlx, tlz, hh, tnm(tlx, hh, tlz)))
                                for ty in range(hh + 1, tby):
                                    if tnm(tlx, ty, tlz) != 'packed_mud':
                                        tr_errs.append(('foundation', tlx, ty, tlz,
                                                        tnm(tlx, ty, tlz)))
                                        break
                    if max_hh != tby:
                        tr_errs.append(('by!=max_h', tby, max_hh))
                    # 上方 by+5..by+8：仅 air/树叶。
                    for ty in range(tby + 5, tby + 9):
                        for tlx in range(0, 9):
                            for tlz in range(0, 9):
                                nm = tnm(tlx, ty, tlz)
                                if nm != 'air' and nm not in LEAF_NAMES:
                                    tr_errs.append(('above', tlx, ty, tlz, nm))
                                    break
                if tr_errs:
                    trail_bad.append((tcx, tcz, tby, tr_errs[:6]))
                else:
                    trail_sites.append((tcx, tcz, tby))
            checks.check('features.trail_ruins',
                         len(trail_sites) >= 1 and not trail_bad,
                         {'sites': trail_sites[:4], 'count': len(trail_sites),
                          'bad': trail_bad[:4]})
            checks.check('features.trail_ruins_layout',
                         len(trail_sites) >= 1 and not trail_bad,
                         {'sites': len(trail_sites), 'footprint': [9, 9],
                          'towers': 3, 'gravel_path': 17, 'fence': 4,
                          'mud_bricks': 52, 'packed_mud': 15, 'coarse_dirt': 33,
                          'terracotta': 3, 'white_terracotta': 3,
                          'light_blue_terracotta': 2, 'brown_terracotta': 2,
                          'yellow_terracotta': 1, 'bad': trail_bad[:4]})
            # ---- 第 166 轮（round 119）：海底神殿（ocean monument，固定海洋区块 (-17,-27)） ----
            #   站点：区块 (-17,-27)、足迹 x1..15,z1..15（15×15）全 ocean/deep_ocean、h∈[28,50]
            #   （本种子 h 40..45）；固定 by=54，结构 y=54..62，水面 63 保留（高度图 128）；
            #   h+1..by-1 海晶石填基（不触地表 h）。by：边海晶石/内海晶石砖/中央 3×3 暗海晶石；
            #   by+1..+3：外墙环（4 角暗海晶石；by+2 四边中点海晶灯；其余海晶石）+ 室内空气 +
            #   5×5 密室（墙环 x6..10,z6..10 海晶石砖；南门 (8,by+1..+2,10) 空气、by+3 门楣砖；
            #   室内 x7..9,z7..9 空气 + 顶灯 (8,by+3,8) 海晶灯）；by+4 15×15 海晶石；
            #   by+5 11×11 海晶石砖；by+6 7×7 海晶石；by+7 3×3 海晶石砖；四角塔 (1,1)(1,15)
            #   (15,1)(15,15)：by+5..+6 暗海晶石、by+7 海晶灯；by+8 顶灯 (8,by+8,8) 海晶灯。
            #   逐格 4 类方块期望地图精确比对 + 填基/地表/水面/上方校验。
            OCEAN_IDS = {b.lib.mc_worldgen_biome_wire_id(b'minecraft:ocean'),
                         b.lib.mc_worldgen_biome_wire_id(b'minecraft:deep_ocean')}
            MON_BLOCKS = ('prismarine', 'prismarine_bricks', 'dark_prismarine', 'sea_lantern')
            MON_COUNTS = {'prismarine': 482, 'prismarine_bricks': 336,
                          'dark_prismarine': 29, 'sea_lantern': 10}
            mon_sites = []
            mon_bad = []
            for (mcx, mcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, mcx, mcz) != 1:
                    continue
                lants = []
                for mlx in range(1, 16):
                    for mlz in range(1, 16):
                        for my in range(50, 63):
                            if b.block_name(b.get(store, mcx * 16 + mlx, my,
                                                  mcz * 16 + mlz)) == 'sea_lantern':
                                lants.append((mlx, my, mlz))
                if not lants:
                    continue
                mby = min(y for (_x, y, _z) in lants) - 2
                m_errs = []

                def mnm(lx, y, lz):
                    return b.block_name(b.get(store, mcx * 16 + lx, y, mcz * 16 + lz))

                if mby != 54:
                    m_errs.append(('base_y', mby))
                if mby >= 0:
                    def mring(lx, lz):
                        return lx in (1, 15) or lz in (1, 15)

                    def mcorner(lx, lz):
                        return lx in (1, 15) and lz in (1, 15)

                    def mmid(lx, lz):
                        return ((lx == 8 and lz in (1, 15))
                                or (lz == 8 and lx in (1, 15)))

                    def mcwall(lx, lz):
                        return (6 <= lx <= 10 and 6 <= lz <= 10
                                and (lx in (6, 10) or lz in (6, 10)))

                    exp = {}
                    # by 层
                    for mlz in range(1, 16):
                        for mlx in range(1, 16):
                            st = 'prismarine' if mring(mlx, mlz) else 'prismarine_bricks'
                            if 7 <= mlx <= 9 and 7 <= mlz <= 9:
                                st = 'dark_prismarine'
                            exp[(mlx, mby, mlz)] = st
                    # by+1..+3
                    for dy in (1, 2, 3):
                        for mlz in range(1, 16):
                            for mlx in range(1, 16):
                                if not mring(mlx, mlz):
                                    continue
                                if mcorner(mlx, mlz):
                                    st = 'dark_prismarine'
                                elif dy == 2 and mmid(mlx, mlz):
                                    st = 'sea_lantern'
                                else:
                                    st = 'prismarine'
                                exp[(mlx, mby + dy, mlz)] = st
                        for mlz in range(6, 11):
                            for mlx in range(6, 11):
                                if not mcwall(mlx, mlz):
                                    continue
                                if mlz == 10 and mlx == 8 and dy <= 2:
                                    continue  # 南门空气
                                exp[(mlx, mby + dy, mlz)] = 'prismarine_bricks'
                    exp[(8, mby + 3, 8)] = 'sea_lantern'
                    # by+4..+8
                    for mlz in range(1, 16):
                        for mlx in range(1, 16):
                            exp[(mlx, mby + 4, mlz)] = 'prismarine'
                    for mlz in range(3, 14):
                        for mlx in range(3, 14):
                            exp[(mlx, mby + 5, mlz)] = 'prismarine_bricks'
                    for mlz in range(5, 12):
                        for mlx in range(5, 12):
                            exp[(mlx, mby + 6, mlz)] = 'prismarine'
                    for mlz in range(7, 10):
                        for mlx in range(7, 10):
                            exp[(mlx, mby + 7, mlz)] = 'prismarine_bricks'
                    for (clx, clz) in ((1, 1), (1, 15), (15, 1), (15, 15)):
                        exp[(clx, mby + 5, clz)] = 'dark_prismarine'
                        exp[(clx, mby + 6, clz)] = 'dark_prismarine'
                        exp[(clx, mby + 7, clz)] = 'sea_lantern'
                    exp[(8, mby + 8, 8)] = 'sea_lantern'
                    from collections import Counter as _MC
                    ec = dict(_MC(exp.values()))
                    if ec != MON_COUNTS:
                        m_errs.append(('counts', {k: (ec.get(k), v) for k, v in MON_COUNTS.items()
                                                  if ec.get(k) != v}))
                    # 实际 4 类地图（by..by+8）
                    act = {}
                    for my in range(mby, mby + 9):
                        for mlx in range(1, 16):
                            for mlz in range(1, 16):
                                nm = mnm(mlx, my, mlz)
                                if nm in MON_BLOCKS:
                                    act[(mlx, my, mlz)] = nm
                    if act != exp:
                        oa = sorted(set(act.items()) - set(exp.items()))
                        oe = sorted(set(exp.items()) - set(act.items()))
                        m_errs.append(('map', len(oa), oa[:5], len(oe), oe[:5]))
                    # 逐列：海洋、h、自然海床、填基、水面 63、上方 64。
                    max_hh = 0
                    for mlz in range(1, 16):
                        for mlx in range(1, 16):
                            wx, wz = mcx * 16 + mlx, mcz * 16 + mlz
                            if b.lib.mc_worldgen_biome(noise_seed, wx, wz) not in OCEAN_IDS:
                                m_errs.append(('biome', mlx, mlz))
                            hh = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                            max_hh = max(max_hh, hh)
                            if not (28 <= hh <= 50):
                                m_errs.append(('h', mlx, mlz, hh))
                            if mnm(mlx, hh, mlz) not in ('sand', 'gravel', 'clay'):
                                m_errs.append(('floor', mlx, mlz, hh, mnm(mlx, hh, mlz)))
                            for y in range(hh + 1, 54):
                                if mnm(mlx, y, mlz) != 'prismarine':
                                    m_errs.append(('fill', mlx, y, mlz, mnm(mlx, y, mlz)))
                                    break
                            if mnm(mlx, 63, mlz) != 'water':
                                m_errs.append(('water63', mlx, mlz, mnm(mlx, 63, mlz)))
                            if mnm(mlx, 64, mlz) != 'air':
                                m_errs.append(('above64', mlx, mlz, mnm(mlx, 64, mlz)))
                    if max_hh > 50:
                        m_errs.append(('max_h', max_hh))
                if m_errs:
                    mon_bad.append((mcx, mcz, mby, m_errs[:6]))
                else:
                    mon_sites.append((mcx, mcz, mby))
            checks.check('features.ocean_monuments',
                         len(mon_sites) >= 1 and not mon_bad,
                         {'sites': mon_sites[:4], 'count': len(mon_sites),
                          'bad': mon_bad[:4]})
            checks.check('features.ocean_monument_layout',
                         len(mon_sites) >= 1 and not mon_bad,
                         {'sites': len(mon_sites), 'chunk': [-17, -27],
                          'footprint': [15, 15], 'base_y': 54, 'top_lantern_y': 62,
                          'water_y': 63, 'prismarine': 482, 'prismarine_bricks': 336,
                          'dark_prismarine': 29, 'sea_lantern': 10,
                          'bad': mon_bad[:4]})
            # ---- 第 173 轮（round 122）：海底废墟（海滩 7×7 石砖/砂岩遗迹，固定 (17,3)） ----
            #   足迹 x9..15,z0..6；全 beach、h∈[62,72]、by=max h（本种子 h 65..65 → by=65）；
            #   低洼列 h+1..by-1 砾石填基；by（u=lx-9,v=lz）：默认沙；中央 5×5 平台 u1..5/v1..5
            #   （边苔石砖 16、内石砖 8、中心雕纹石砖 1）；四角石砖；四边中点苔石砖；砂岩
            #   (1,0)(5,0)(1,6)(5,6)；雕纹砂岩 (2,0)(4,0)(2,6)(4,6)；切制砂岩 (0,1)(0,5)(6,1)
            #   (6,5)；其余 (0,2)(0,4)(6,2)(6,4) 沙；by+1 四角苔石砖 + 四边中点石砖；
            #   by+2 (0,0)(6,6) 裂纹石砖。逐格 8 类方块期望地图精确比对 + 精确计数。
            OR_BLOCKS = ('sand', 'mossy_stone_bricks', 'stone_bricks',
                         'chiseled_stone_bricks', 'cracked_stone_bricks', 'sandstone',
                         'chiseled_sandstone', 'cut_sandstone')
            OR_COUNTS = {'mossy_stone_bricks': 24, 'stone_bricks': 16,
                         'chiseled_stone_bricks': 1, 'cracked_stone_bricks': 2,
                         'sandstone': 4, 'chiseled_sandstone': 4, 'cut_sandstone': 4,
                         'sand': 4}
            ru_sites = []
            ru_bad = []
            for (rcx, rcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, rcx, rcz) != 1:
                    continue
                rmoss = []
                for rlz in range(0, 7):
                    for rlx in range(9, 16):
                        for ry in range(60, 76):
                            if b.block_name(b.get(store, rcx * 16 + rlx, ry,
                                                  rcz * 16 + rlz)) == 'mossy_stone_bricks':
                                rmoss.append((rlx, ry, rlz))
                if not rmoss:
                    continue
                rby = min(y for (_x, y, _z) in rmoss)
                r_errs = []

                def rnm(lx, y, lz):
                    return b.block_name(b.get(store, rcx * 16 + lx, y, rcz * 16 + lz))

                if not (62 <= rby <= 72):
                    r_errs.append(('base_y', rby))
                if rby >= 0:
                    exp = {}
                    for v in range(0, 7):
                        for u in range(0, 7):
                            st = 'sand'
                            if 1 <= u <= 5 and 1 <= v <= 5:
                                if u in (1, 5) or v in (1, 5):
                                    st = 'mossy_stone_bricks'
                                elif (u, v) == (3, 3):
                                    st = 'chiseled_stone_bricks'
                                else:
                                    st = 'stone_bricks'
                            if u in (0, 6) and v in (0, 6):
                                st = 'stone_bricks'
                            if u in (0, 6) and v == 3:
                                st = 'mossy_stone_bricks'
                            if u == 3 and v in (0, 6):
                                st = 'mossy_stone_bricks'
                            if u in (1, 5) and v in (0, 6):
                                st = 'sandstone'
                            if u in (2, 4) and v in (0, 6):
                                st = 'chiseled_sandstone'
                            if u in (0, 6) and v in (1, 5):
                                st = 'cut_sandstone'
                            exp[(9 + u, rby, v)] = st
                    for (u, v) in ((0, 0), (0, 6), (6, 0), (6, 6)):
                        exp[(9 + u, rby + 1, v)] = 'mossy_stone_bricks'
                    for (u, v) in ((0, 3), (6, 3), (3, 0), (3, 6)):
                        exp[(9 + u, rby + 1, v)] = 'stone_bricks'
                    exp[(9, rby + 2, 0)] = 'cracked_stone_bricks'
                    exp[(15, rby + 2, 6)] = 'cracked_stone_bricks'
                    from collections import Counter as _RC
                    ec = dict(_RC(exp.values()))
                    if ec != OR_COUNTS:
                        r_errs.append(('counts', {k: (ec.get(k), v) for k, v in OR_COUNTS.items()
                                                  if ec.get(k) != v}))
                    act = {}
                    for ry in range(rby, rby + 3):
                        for rlx in range(9, 16):
                            for rlz in range(0, 7):
                                nm = rnm(rlx, ry, rlz)
                                if nm in OR_BLOCKS:
                                    act[(rlx, ry, rlz)] = nm
                    if act != exp:
                        oa = sorted(set(act.items()) - set(exp.items()))
                        oe = sorted(set(exp.items()) - set(act.items()))
                        r_errs.append(('map', len(oa), oa[:5], len(oe), oe[:5]))
                    max_hh = 0
                    for rlz in range(0, 7):
                        for rlx in range(9, 16):
                            wx, wz = rcx * 16 + rlx, rcz * 16 + rlz
                            if b.lib.mc_worldgen_biome(noise_seed, wx, wz) != BEACH_ID:
                                r_errs.append(('biome', rlx, rlz,
                                               b.lib.mc_worldgen_biome(noise_seed, wx, wz)))
                            hh = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                            max_hh = max(max_hh, hh)
                            if not (62 <= hh <= 72):
                                r_errs.append(('h', rlx, rlz, hh))
                            if hh > rby:
                                r_errs.append(('hh>by', rlx, rlz, hh, rby))
                            if hh < rby:
                                if rnm(rlx, hh, rlz) != 'sand':
                                    r_errs.append(('top', rlx, rlz, hh, rnm(rlx, hh, rlz)))
                                for ry in range(hh + 1, rby):
                                    if rnm(rlx, ry, rlz) != 'gravel':
                                        r_errs.append(('foundation', rlx, ry, rlz,
                                                       rnm(rlx, ry, rlz)))
                                        break
                    if max_hh != rby:
                        r_errs.append(('by!=max_h', rby, max_hh))
                    for ry in range(rby + 3, rby + 7):
                        for rlx in range(9, 16):
                            for rlz in range(0, 7):
                                nm = rnm(rlx, ry, rlz)
                                if nm != 'air' and nm not in LEAF_NAMES:
                                    r_errs.append(('above', rlx, ry, rlz, nm))
                                    break
                if r_errs:
                    ru_bad.append((rcx, rcz, rby, r_errs[:6]))
                else:
                    ru_sites.append((rcx, rcz, rby))
            checks.check('features.ocean_ruins',
                         len(ru_sites) >= 1 and not ru_bad,
                         {'sites': ru_sites[:4], 'count': len(ru_sites),
                          'bad': ru_bad[:4]})
            checks.check('features.ocean_ruin_layout',
                         len(ru_sites) >= 1 and not ru_bad,
                         {'sites': len(ru_sites), 'chunk': [17, 3], 'footprint': [7, 7],
                          'mossy_stone_bricks': 24, 'stone_bricks': 16,
                          'chiseled_stone_bricks': 1, 'cracked_stone_bricks': 2,
                          'sandstone': 4, 'chiseled_sandstone': 4, 'cut_sandstone': 4,
                          'sand': 4, 'bad': ru_bad[:4]})

            # ---- 第 173 轮（round 122）：埋藏宝藏（海滩沙下 4 格箱子，固定 (18,-1)） ----
            #   本地 (8,8)（世界 (296,-8)），h=64（beach）：y=h-4=60 为 chest（默认
            #   chest[facing=north,type=single]），h-3..h 为自然沙（未破坏地表/次表层）；
            #   无 BlockEntity/战利品表（诚实边界）。扫描 gen_chunks 的 chest 唯一识别。
            tr_sites = []
            tr_bad = []
            for (tcx, tcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, tcx, tcz) != 1:
                    continue
                # 第 175 轮（round 124）：雪屋地下室 (31,-8) 也有箱子；埋藏宝藏固定在海滩
                # 区块（本地 (8,8) 为 beach），只扫描中心为 beach 的区块以免误判。
                if b.lib.mc_worldgen_biome(noise_seed, tcx * 16 + 8,
                                           tcz * 16 + 8) != BEACH_ID:
                    continue
                chests = []
                for tlz in range(0, 16):
                    for tlx in range(0, 16):
                        for ty in range(55, 91):
                            if b.block_name(b.get(store, tcx * 16 + tlx, ty,
                                                  tcz * 16 + tlz)) == 'chest':
                                chests.append((tlx, ty, tlz))
                if not chests:
                    continue
                t_errs = []
                if (tcx, tcz) != (18, -1):
                    t_errs.append(('chunk', tcx, tcz))
                elif len(chests) != 1:
                    t_errs.append(('count', len(chests)))
                else:
                    clx, cty, clz = chests[0]
                    th = b.lib.mc_worldgen_height(noise_seed, tcx * 16 + 8, tcz * 16 + 8)
                    if (clx, clz) != (8, 8):
                        t_errs.append(('pos', clx, clz))
                    if cty != th - 4:
                        t_errs.append(('y', cty, th - 4))
                    if b.lib.mc_worldgen_biome(noise_seed, tcx * 16 + 8,
                                               tcz * 16 + 8) != BEACH_ID:
                        t_errs.append(('biome',))
                    for dy, want in ((0, 'sand'), (-1, 'sand'), (-2, 'sand'), (-3, 'sand'),
                                     (1, 'air')):
                        nm = b.block_name(b.get(store, tcx * 16 + 8, th + dy,
                                                tcz * 16 + 8))
                        if nm != want:
                            t_errs.append(('col', dy, nm, want))
                    if b.block_name(b.get(store, tcx * 16 + 8, cty, tcz * 16 + 8)) != 'chest':
                        t_errs.append(('chest',))
                if t_errs:
                    tr_bad.append((tcx, tcz, t_errs[:6]))
                else:
                    th = b.lib.mc_worldgen_height(noise_seed, tcx * 16 + 8, tcz * 16 + 8)
                    tr_sites.append((tcx, tcz, th - 4, th))
            checks.check('features.buried_treasures',
                         len(tr_sites) >= 1 and not tr_bad,
                         {'sites': tr_sites[:4], 'count': len(tr_sites),
                          'bad': tr_bad[:4]})
            checks.check('features.buried_treasure_layout',
                         len(tr_sites) >= 1 and not tr_bad,
                         {'sites': len(tr_sites), 'chunk': [18, -1], 'local': [8, 8],
                          'chest_y': 60, 'surface_h': 64, 'cover_sand': 4,
                          'loot_or_be': False, 'bad': tr_bad[:4]})

            # ---- 第 177 轮（round 125）：沙漠化石（地下 9×9 骨块/煤矿，固定 (16,2)） ----
            #   足迹 x0..8,z4..12（9×9；全 Desert，h 62..72 → min_h=66，base=min_h-6=60）。
            #   单层 y=60：脊柱 (x,8) x0..8（9）；肋 x∈{1,3,5,7},z∈{6,10}（8）；肋
            #   x∈{2,4,6},z∈{7,9}（6）；煤矿 (0,6)(0,10)（2）→ 骨块 23 + 煤矿 2。
            #   全在 h-4 以下（最低列 h=66 → h-4=62 > 60）；地表/次表层/受保护顶层不变。
            DF_BONES = {(0, 8), (1, 8), (2, 8), (3, 8), (4, 8), (5, 8), (6, 8), (7, 8),
                        (8, 8), (1, 6), (3, 6), (5, 6), (7, 6), (1, 10), (3, 10),
                        (5, 10), (7, 10), (2, 7), (4, 7), (6, 7), (2, 9), (4, 9),
                        (6, 9)}
            DF_COAL = {(0, 6), (0, 10)}
            df_bones = []
            for (dcx, dcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, dcx, dcz) != 1:
                    continue
                for dlz in range(16):
                    for dlx in range(16):
                        for dy in range(45, 81):
                            if b.block_name(b.get(store, dcx * 16 + dlx, dy,
                                                  dcz * 16 + dlz)) == 'bone_block':
                                df_bones.append((dcx, dcz, dlx, dy, dlz))
            df_sites = []
            df_bad = []
            if df_bones:
                for (dcx, dcz) in sorted({(x[0], x[1]) for x in df_bones}):
                    errs = []
                    if (dcx, dcz) != (16, 2):
                        errs.append(('chunk', dcx, dcz))
                    min_h = 1000
                    max_h = 0
                    for dlz in range(4, 13):
                        for dlx in range(0, 9):
                            dwx, dwz = dcx * 16 + dlx, dcz * 16 + dlz
                            if b.lib.mc_worldgen_biome(noise_seed, dwx, dwz) != 14:
                                errs.append(('biome', dlx, dlz))
                            hh = b.lib.mc_worldgen_height(noise_seed, dwx, dwz)
                            min_h = min(min_h, hh)
                            max_h = max(max_h, hh)
                    base = min_h - 6
                    if not (62 <= min_h and max_h <= 72) or base != 60:
                        errs.append(('h', min_h, max_h, base))
                    for dlz in range(4, 13):
                        for dlx in range(0, 9):
                            dwx, dwz = dcx * 16 + dlx, dcz * 16 + dlz
                            hh = b.lib.mc_worldgen_height(noise_seed, dwx, dwz)
                            if base > hh - 4:
                                errs.append(('depth', dlx, dlz, hh, base))
                            if b.block_name(b.get(store, dwx, hh, dwz)) != 'sand':
                                errs.append(('top', dlx, dlz, hh,
                                             b.block_name(b.get(store, dwx, hh, dwz))))
                    # actual bone/coal map at y=base over footprint
                    act = {}
                    for dlz in range(4, 13):
                        for dlx in range(0, 9):
                            nm = b.block_name(b.get(store, dcx * 16 + dlx, base,
                                                    dcz * 16 + dlz))
                            if nm in ('bone_block', 'coal_ore'):
                                act[(dlx, dlz)] = nm
                    exp = {c: 'bone_block' for c in DF_BONES}
                    exp.update({c: 'coal_ore' for c in DF_COAL})
                    if act != exp:
                        oa = sorted(set(act.items()) - set(exp.items()))
                        oe = sorted(set(exp.items()) - set(act.items()))
                        errs.append(('map', len(oa), oa[:5], len(oe), oe[:5]))
                    # all bones in chunk must equal DF_BONES at base; count 23
                    cb = [(x[2], x[3], x[4]) for x in df_bones if (x[0], x[1]) == (dcx, dcz)]
                    want_b = sorted((lx, base, lz) for (lx, lz) in DF_BONES)
                    if sorted(cb) != want_b:
                        errs.append(('bones', len(cb), cb[:6]))
                    if len(cb) != 23:
                        errs.append(('bone_count', len(cb)))
                    if errs:
                        df_bad.append((dcx, dcz, errs[:8]))
                    else:
                        df_sites.append((dcx, dcz, base, min_h, max_h))
            checks.check('features.desert_fossils',
                         len(df_sites) == 1 and not df_bad and len(df_bones) == 23,
                         {'sites': df_sites[:4], 'count': len(df_sites),
                          'bones_total': len(df_bones), 'bad': df_bad[:4]})
            checks.check('features.desert_fossil_layout',
                         len(df_sites) == 1 and not df_bad,
                         {'sites': len(df_sites), 'chunk': [16, 2], 'footprint': [9, 9],
                          'base_y': 60, 'bone_blocks': 23, 'coal_ore': 2,
                          'surface_h': [66, 72], 'loot_or_be': False, 'bad': df_bad[:4]})

            # ---- 第 129 轮：沙漠金字塔（9/7/5/3 阶梯 + 橙色陶瓦角饰 + 地下密室 4 金块） ----
            pyr_sites = []
            for (pcx, pcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, pcx, pcz) != 1:
                    continue
                golds = set()
                for glz in range(16):
                    for glx in range(16):
                        gwx, gwz = pcx * 16 + glx, pcz * 16 + glz
                        for gy in range(55, 77):
                            if b.block_name(b.get(store, gwx, gy, gwz)) == 'gold_block':
                                golds.add((glx, gy, glz))
                if len(golds) < 4:
                    continue
                for (gx, gy, gz) in sorted(golds):
                    # 密室四角：间距 4 的 2x2 金块阵列（左上角 gx,gz）。
                    if not all(((gx + dx, gy, gz + dz) in golds)
                               for dx in (0, 4) for dz in (0, 4)):
                        continue
                    clx, clz = gx + 2, gz + 2
                    if not (4 <= clx <= 11 and 4 <= clz <= 11):
                        continue
                    # 金块层 gy = min_h-9；密室在 gy-1..gy+1；地板 gy-2；
                    # 金字塔底层 base_y = 足迹 9x9 最高 h。
                    by = 0
                    for dz in range(-4, 5):
                        for dx in range(-4, 5):
                            by = max(by, b.lib.mc_worldgen_height(
                                noise_seed, pcx * 16 + clx + dx, pcz * 16 + clz + dz))
                    okp = (66 <= by <= 84)
                    # 阶梯层 l=0..3。
                    for l in range(4):
                        rad = 4 - l
                        yy = by + l
                        for dz in range(-rad, rad + 1):
                            for dx in range(-rad, rad + 1):
                                want = ('orange_terracotta'
                                        if (l in (1, 2) and abs(dx) == rad
                                            and abs(dz) == rad) else 'sandstone')
                                if b.block_name(b.get(store, pcx * 16 + clx + dx, yy,
                                                      pcz * 16 + clz + dz)) != want:
                                    okp = False
                    # 地下密室 y=gy-1..gy+1（5x5；gy 层四角金块），地板 gy-2 砂岩。
                    for dy in (-1, 0, 1):
                        for dz in range(-2, 3):
                            for dx in range(-2, 3):
                                want = ('gold_block'
                                        if (dy == 0 and abs(dx) == 2 and abs(dz) == 2)
                                        else 'air')
                                if b.block_name(b.get(store, pcx * 16 + clx + dx,
                                                      gy + dy, pcz * 16 + clz + dz)) != want:
                                    okp = False
                    for dz in range(-2, 3):
                        for dx in range(-2, 3):
                            if b.block_name(b.get(store, pcx * 16 + clx + dx, gy - 2,
                                                  pcz * 16 + clz + dz)) != 'sandstone':
                                okp = False
                    # 低洼列地基：h+1 处为砂岩/橙色陶瓦（base 层或填基）。
                    for dz in range(-4, 5):
                        for dx in range(-4, 5):
                            hh = b.lib.mc_worldgen_height(noise_seed,
                                                          pcx * 16 + clx + dx,
                                                          pcz * 16 + clz + dz)
                            if hh < by:
                                nm = b.block_name(b.get(store, pcx * 16 + clx + dx,
                                                        hh + 1, pcz * 16 + clz + dz))
                                if nm not in ('sandstone', 'orange_terracotta'):
                                    okp = False
                    if okp:
                        pyr_sites.append((pcx, pcz, clx, clz, by))
                        break
            checks.check('features.desert_pyramids', len(pyr_sites) >= 1,
                         {'pyramids': pyr_sites[:4], 'count': len(pyr_sites)})
            # ---- 第 114 轮：新群系地表特征（沙漠仙人掌/枯灌木、寒带雪层、沼泽蓝花） ----
            # ---- 第 123 轮：河流（陆地 63..80 高度带沿噪声零带下切至 h=61；水 62..63） ----
            river_cols = 0
            river_bad = 0
            river_examples = []
            for (rcx, rcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, rcx, rcz) != 1:
                    continue
                for rlz in range(16):
                    for rlx in range(16):
                        rwx, rwz = rcx * 16 + rlx, rcz * 16 + rlz
                        if b.lib.mc_worldgen_river_at(noise_seed, rwx, rwz) != 1:
                            continue
                        river_cols += 1
                        rh = b.lib.mc_worldgen_height(noise_seed, rwx, rwz)
                        w62 = b.block_name(b.get(store, rwx, 62, rwz))
                        w63 = b.block_name(b.get(store, rwx, 63, rwz))
                        if not (rh == 61 and w62 == 'water' and w63 == 'water'):
                            river_bad += 1
                        if len(river_examples) < 4:
                            river_examples.append((rwx, rwz, rh, w62, w63))
            checks.check('features.rivers', river_cols > 0 and river_bad == 0,
                         {'river_cols': river_cols, 'bad': river_bad,
                          'examples': river_examples})
            # ---- 第 130 轮：湖泊（陆地噪声团块；h=61、水 62..63、湖床沙/砾/黏土、
            #      Ocean 群系、高度图 128；与河流带互斥） ----
            lake_cols = 0
            lake_bad = 0
            lake_chunks = set()
            lake_examples = []
            for (lcx, lcz) in gen_chunks:
                if b.lib.mc_store_has_chunk(store, lcx, lcz) != 1:
                    continue
                for llz in range(16):
                    for llx in range(16):
                        lwx, lwz = lcx * 16 + llx, lcz * 16 + llz
                        if b.lib.mc_worldgen_lake_at(noise_seed, lwx, lwz) != 1:
                            continue
                        lake_cols += 1
                        lake_chunks.add((lcx, lcz))
                        lh = b.lib.mc_worldgen_height(noise_seed, lwx, lwz)
                        w62 = b.block_name(b.get(store, lwx, 62, lwz))
                        w63 = b.block_name(b.get(store, lwx, 63, lwz))
                        w64 = b.block_name(b.get(store, lwx, 64, lwz))
                        bed = b.block_name(b.get(store, lwx, 61, lwz))
                        lbi = b.lib.mc_worldgen_biome(noise_seed, lwx, lwz)
                        ok_l = (lh == 61 and w62 == 'water' and w63 == 'water'
                                and w64 == 'air' and bed in ('sand', 'gravel', 'clay')
                                and lbi in WATER_BIOMES
                                and b.lib.mc_worldgen_river_at(noise_seed, lwx, lwz) == 0)
                        if not ok_l:
                            lake_bad += 1
                            if len(lake_examples) < 4:
                                lake_examples.append((lwx, lwz, lh, bed, w62, w63, w64,
                                                      lbi))
            checks.check('features.lakes', lake_cols >= 20 and lake_bad == 0,
                         {'lake_cols': lake_cols, 'bad': lake_bad,
                          'chunks': len(lake_chunks),
                          'examples': lake_examples[:4]})
            checks.check('features.new_biome_features',
                         counts['cactus'] + counts['dead_bush'] > 0
                         and counts['snow'] > 0 and counts['blue_orchid'] > 0,
                         {n: counts[n] for n in NEW_BIOME_FEATURES})
            # ---- 第 115 轮：恶地陶瓦带 + 丛林西瓜 ----
            checks.check('features.badlands_jungle_features',
                         counts['terracotta'] > 100 and counts['melon'] > 0,
                         {'terracotta': counts['terracotta'], 'melon': counts['melon'],
                          'red_sand': counts.get('red_sand', 0)})
            # ---- 第 116 轮：地表水塘 / 海洋黏土 / 南瓜 ----
            checks.check('features.ponds_clay_pumpkins',
                         counts['ponds'] > 0 and counts['clay'] > 0 and counts['pumpkin'] > 0,
                         {'ponds': counts['ponds'], 'clay': counts['clay'],
                          'pumpkin': counts['pumpkin']})

            # ---- B9: chunk encode / biome hook / heightmaps / light ----
            cells = b.store_biome_cells(store, 16, 0)
            expect_cells = b.biome_cells(noise_seed, 16, 0)
            checks.check('chunk.biome_hook_generated_only',
                         cells == expect_cells and cells is not None and
                         b.store_biome_cells(store, 0, 0) is None,
                         f'gen_cells={len(cells or b"")}B saved=None')
            lc = b.lib.mc_light_create()
            try:
                lrc = b.lib.mc_light_compute(lc, store, 16, 0)
                sky_mask = b.lib.mc_light_sky_mask(lc)
                block_mask = b.lib.mc_light_block_mask(lc)
                checks.check('light.compute_generated_chunk', lrc == 0 and
                             b.lib.mc_light_has_data(lc) != 0 and sky_mask != 0,
                             f'rc={lrc} sky_mask=0x{sky_mask:x} block_mask=0x{block_mask:x}')
                # pick a land column with no tree above for open-sky check
                open_col = None
                deep_col = None
                for lx in range(16):
                    for lz in range(16):
                        wx, wz = 16 * 16 + lx, 0 * 16 + lz
                        h = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                        biome = b.lib.mc_worldgen_biome(noise_seed, wx, wz)
                        if biome in WATER_BIOMES:
                            continue
                        if all(b.get(store, wx, y, wz) == 0 for y in range(h + 1, h + 8)):
                            open_col = (wx, wz, h)
                            break
                        if deep_col is None and b.get(store, wx, -50, wz) != 0:
                            deep_col = (wx, wz)
                    if open_col is not None and deep_col is not None:
                        break
                if deep_col is None:
                    deep_col = (16 * 16 + 1, 1)
                sky_top = b.lib.mc_light_sky_at(lc, open_col[0], open_col[2] + 5, open_col[1]) if open_col else -1
                sky_deep = b.lib.mc_light_sky_at(lc, deep_col[0], -50, deep_col[1])
                block_top = b.lib.mc_light_block_at(lc, open_col[0], open_col[2] + 5, open_col[1]) if open_col else -1
                checks.check('light.sky_open_surface_and_dark_deep',
                             open_col is not None and sky_top == 15 and sky_deep == 0 and block_top == 0,
                             f'open={open_col} sky_top={sky_top} deep={deep_col} sky_deep={sky_deep} block_top={block_top}')

                # real-light 0x2C encode + full decode
                erc, light_bytes = b.encode(store, 16, 0, light=lc)
                checks.check('chunk.encode_light_ok', erc == 0 and len(light_bytes) > 2000,
                             f'rc={erc} bytes={len(light_bytes)}')
                parsed = parse_chunk_payload(light_bytes)
                checks.check('chunk.payload_coords_heightmaps',
                             (parsed['cx'], parsed['cz']) == (16, 0) and
                             set(parsed['heightmaps']) == {1, 4, 5} and
                             all(len(v) == 37 for v in parsed['heightmaps'].values()),
                             f'cx,cz={parsed["cx"],parsed["cz"]} hm={sorted(parsed["heightmaps"])}')

                # biome cells in 0x2C == worldgen cells for all 24 sections * 64
                got_cells = bytes(v for sec in parsed['sections'] for v in sec['biomes'])
                checks.check('chunk.wire_biomes_match_worldgen', got_cells == expect_cells,
                             f'biome_ids={sorted(set(got_cells))}')

                # block states round-trip: decode vs store at key positions
                block_bad = []
                for lx in range(16):
                    for lz in range(16):
                        wx, wz = 16 * 16 + lx, 0 * 16 + lz
                        h = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                        for y in (-64, h, h + 1, 63):
                            want = b.get(store, wx, y, wz)
                            got = packet_state(parsed, wx, y, wz)
                            if got != want:
                                block_bad.append((wx, y, wz, got, want))
                                break
                        if len(block_bad) > 4:
                            break
                    if len(block_bad) > 4:
                        break
                checks.check('chunk.wire_blocks_match_store', not block_bad,
                             f'bad={block_bad[:3]}')
                # block counts per section match decoded states
                count_ok = True
                for si, sec in enumerate(parsed['sections']):
                    if sec['uniform'] is not None:
                        nonair = 4096 if sec['uniform'] != 0 else 0
                    else:
                        nonair = sum(1 for s in sec['states'] if s != 0)
                    if nonair != sec['block_count']:
                        count_ok = False
                        break
                checks.check('chunk.wire_block_counts_consistent', count_ok)

                # heightmaps match decoded/store columns
                hm_surface = parsed['heightmaps'][1]
                hm_motion = parsed['heightmaps'][4]
                hm_noleaves = parsed['heightmaps'][5]
                surf_bad = []
                for lz in range(16):
                    for lx in range(16):
                        wx, wz = 16 * 16 + lx, lz
                        top = None
                        for y in range(170, -65, -1):
                            if b.get(store, wx, y, wz) != 0:
                                top = y
                                break
                        want = 0 if top is None else top + 65
                        if hm_value(hm_surface, lz * 16 + lx) != want:
                            surf_bad.append((wx, wz, hm_value(hm_surface, lz * 16 + lx), want))
                            break
                    if surf_bad:
                        break
                checks.check('chunk.wire_heightmap_surface_matches_store', not surf_bad,
                             f'bad={surf_bad[:3]}')
                hm_ok = True
                for lz in range(16):
                    for lx in range(16):
                        wx, wz = 16 * 16 + lx, lz
                        h = b.lib.mc_worldgen_height(noise_seed, wx, wz)
                        biome = b.lib.mc_worldgen_biome(noise_seed, wx, wz)
                        col = lz * 16 + lx
                        mv = hm_value(hm_motion, col)
                        nv = hm_value(hm_noleaves, col)
                        if biome in WATER_BIOMES:
                            if mv != 128 or nv != 128:
                                hm_ok = False
                        else:
                            if mv < h + 65 or nv < h + 65:
                                hm_ok = False
                        if not hm_ok:
                            break
                    if not hm_ok:
                        break
                checks.check('chunk.wire_heightmaps_motion_and_leaves', hm_ok,
                             'ocean cols=128; land >= h+65')

                # light arrays in 0x2C carry real values
                pkt_sky_top = packet_light_at(parsed['sky_arrays'], parsed['sky_mask'],
                                              parsed['sky_empty'], open_col[0], open_col[2] + 5,
                                              open_col[1]) if open_col else -1
                pkt_sky_deep = packet_light_at(parsed['sky_arrays'], parsed['sky_mask'],
                                               parsed['sky_empty'], deep_col[0], -50, deep_col[1])
                pkt_block_top = packet_light_at(parsed['block_arrays'], parsed['block_mask'],
                                                parsed['block_empty'], open_col[0],
                                                open_col[2] + 5, open_col[1]) if open_col else None
                checks.check('chunk.wire_light_sky_and_block',
                             pkt_sky_top == 15 and pkt_sky_deep == 0 and pkt_block_top == 0 and
                             parsed['sky_mask'] != 0,
                             f'sky_top={pkt_sky_top} sky_deep={pkt_sky_deep} block_top={pkt_block_top} '
                             f'sky_mask=0x{parsed["sky_mask"]:x}')

                # old-path encode: same blocks/biomes/heightmaps, old light (all 15 sky)
                orc, old_bytes = b.encode(store, 16, 0)
                old_parsed = parse_chunk_payload(old_bytes)
                old_same = (orc == 0 and
                            old_bytes[:parsed['block_entities_end']] ==
                            light_bytes[:parsed['block_entities_end']])
                checks.check('chunk.old_path_prefix_identical', old_same,
                             f'rc={orc} prefix={parsed["block_entities_end"]}B old={len(old_bytes)}B light={len(light_bytes)}B')
                old_sky_full = all(
                    arr == b'\xff' * 2048 for arr in old_parsed['sky_arrays'].values())
                checks.check('chunk.old_path_light_frozen',
                             old_parsed['sky_mask'] == 0x3FFFFFF and old_parsed['block_mask'] == 0 and
                             len(old_parsed['sky_arrays']) == 26 and old_sky_full,
                             f'sky_mask=0x{old_parsed["sky_mask"]:x} arrays={len(old_parsed["sky_arrays"])}')

                # generated 0x2C biomes across the whole view cover the main biome set
                wire_gen_biomes = set()
                wire_cells_match = True
                for (cx, cz) in [(cx, cz) for cz in range(-3, 4) for cx in range(15, 20)]:
                    _, raw = b.encode(store, cx, cz, light=None)
                    p = parse_chunk_payload(raw, decode_blocks=False)
                    got = bytearray()
                    for sec in p['sections']:
                        got.extend(sec['biomes'])
                        wire_gen_biomes.update(sec['biomes'])
                    if bytes(got) != b.biome_cells(noise_seed, cx, cz):
                        wire_cells_match = False
                checks.check('chunk.wire_biomes_cover_main_set',
                             MAIN_BIOMES <= wire_gen_biomes and wire_cells_match,
                             'ids=' + ','.join(BIOME_NAMES.get(i, str(i)) for i in sorted(wire_gen_biomes)))
            finally:
                b.lib.mc_light_destroy(lc)

            # regenerated chunk after reload matches (fresh store from same world)
            fresh = b.new_store(noise_world / 'region')
            b.load_chunk(fresh, 16, 0)
            checks.check('determinism.fresh_store_matches',
                         b.digest(fresh, 16, 0) == default_digest)
            b.lib.mc_store_destroy(fresh)
            b._regions.remove(fresh)

            # 第 171 轮（round 121）：新结构所在区块（古迹废墟 (22,8)、海底神殿 (-17,-27)）
            # 重载/重生成后的 section digest 必须与主 store 一致。
            ns_ok = True
            ns_bad = []
            for (dcx, dcz) in ((22, 8), (-17, -27)):
                fresh_s = b.new_store(noise_world / 'region', dcx, dcz, dcx + 1, dcz + 1)
                try:
                    b.load_chunk(fresh_s, dcx, dcz)
                    dmain = b.digest(store, dcx, dcz)
                    dfresh = b.digest(fresh_s, dcx, dcz)
                    if dfresh != dmain:
                        ns_ok = False
                        ns_bad.append((dcx, dcz, dmain[:12], dfresh[:12]))
                finally:
                    b.lib.mc_store_destroy(fresh_s)
                    b._regions.remove(fresh_s)
            checks.check('determinism.new_structures_regenerate', ns_ok,
                         {'chunks': [[22, 8], [-17, -27]], 'bad': ns_bad})

            result['sections']['terrain'] = {
                'generated_chunks_checked': len(gen_chunks),
                'biomes': {BIOME_NAMES.get(k, str(k)): v for k, v in sorted(biome_counts.items())},
                'features': {k: counts[k] for k in ('coal_ore', 'iron_ore', 'copper_ore', 'oak_log', 'oak_leaves')},
                'feature_chunks': len(feature_chunks),
                'cave_chunks': cave_chunks,
                'tree_chunks': tree_chunks,
                'default_seed': noise_seed,
                'digest_16_0': default_digest,
            }
            result['sections']['chunk_wire'] = {
                'light_payload_bytes': len(light_bytes),
                'old_payload_bytes': len(old_bytes),
                'biome_ids_16_0': sorted(set(got_cells)),
                'wire_biomes_multi_chunk': sorted(wire_gen_biomes),
            }
            # 第 117 轮：下界/末地世界生成（直接 store + 真实维度配置/群系线缆 cells）。
            try:
                result['sections']['dimensions'] = run_dimension_checks(
                    b, fixture, tmp, checks)
            except Exception as exc:  # noqa: BLE001 - reported as a failed check
                checks.check('dimensions.run', False, f'exception: {exc!r}')
            # Round 128: pure-worldgen /locate biome C ABI vs independent brute force.
            try:
                run_locate_cabi_checks(b, noise_seed, checks, result)
            except Exception as exc:  # noqa: BLE001 - reported as a failed check
                checks.check('locate_cabi.run', False, f'exception: {exc!r}')
            # /locate structure C ABI + 生成标记一致性（含下界和末地）。
            try:
                run_locate_structure_cabi_checks(b, noise_seed, checks, result)
            except Exception as exc:  # noqa: BLE001 - reported as a failed check
                checks.check('locate_struct_cabi.run', False, f'exception: {exc!r}')
            try:
                run_locate_structure_marker_checks(b, fixture, Path(out_dir), noise_seed,
                                                   checks, result)
            except Exception as exc:  # noqa: BLE001 - reported as a failed check
                checks.check('locate_struct_markers.run', False, f'exception: {exc!r}')
            b.close_stores()

            try:
                from biome_storage_probe import check_storage
                check_storage(b, fixture, Path(out_dir), checks, result)
            except Exception as exc:
                import traceback
                traceback.print_exc()
                checks.check('storage.run', False, f'exception: {exc!r}')
            try:
                from chunk_metadata_probe import check_metadata
                check_metadata(b, fixture, Path(out_dir), checks, result)
            except Exception as exc:
                import traceback
                traceback.print_exc()
                checks.check('metadata.run', False, f'exception: {exc!r}')
            # ============================================================
            # C. protocol bot join
            # ============================================================
            if not args.no_bot:
                try:
                    run_bot_join(args, fixture, b, out_dir, checks)
                except Exception as exc:  # noqa: BLE001 - reported as a failed check
                    checks.check('bot.join_and_chunks', False, f'exception: {exc!r}')
            else:
                print('[worldgen-probe] bot join skipped (--no-bot)', flush=True)

        # fixture itself must be untouched
        checks.check('fixture.files_untouched', file_hashes(fixture / 'region') == fixture_md5,
                     f'files={len(fixture_md5)}')

    finally:
        for k, v in saved_env.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v
        try:
            b.close_stores()
        except Exception:
            pass

    passed = len(checks.rows) - checks.failures
    result['checks'] = checks.rows
    result['passed'] = passed
    result['total'] = len(checks.rows)
    result['failures'] = checks.failures
    result['pass'] = checks.failures == 0
    (out_dir / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                         encoding='utf8')
    print(f'[worldgen-probe] RESULT {"PASS" if checks.failures == 0 else "FAIL"} '
          f'({passed}/{len(checks.rows)} checks, {checks.failures} failure(s))')
    return 0 if checks.failures == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
