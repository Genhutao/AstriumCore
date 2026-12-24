#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate native/src/world/block_tags_data.cpp from the vanilla 1.21.11 client jar.

Round 99 (第 137 轮): real block-tag membership for `BlockStateBase#is(TagKey)` and
`FallingBlock.isFree` (BlockTags.FIRE), replacing the previous empty-tag view.

Input: data/minecraft/tags/block/**.json inside the client jar (204 tag files).
Nested references (`#minecraft:foo`) are expanded recursively (cycle-safe); each
tag's block set is deduplicated and sorted. Leaf ids are real block identifiers
(e.g. `minecraft:oak_log`); unknown/skip stats are printed and included in the
header comment -- nothing is invented.

Shadow `BlockTags.*` constants are seeded from static-seeds.tsv by field name
lowercased (`MINEABLE_WITH_AXE` -> `minecraft:mineable_with_axe`), while the real
datapack path is `mineable/axe`. FIELD_ALIASES records these validated
shadow-name -> real-path mappings so `state.is(BlockTags.MINEABLE_WITH_AXE)` works.

Usage:
    python -B -X utf8 tools/codegen/gen-block-tags/gen_block_tags.py [--client-jar PATH] [--check]
"""
from __future__ import annotations

import argparse
import hashlib
import json
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
OUT = ROOT / 'native' / 'src' / 'world' / 'block_tags_data.cpp'
DEFAULT_JARS = [
    ROOT / 'build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar',
    Path('J:/MC-chajian/build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar'),
]

# Shadow BlockTags field-name lowercase -> real datapack block tag path.
# Validated: these are the only 5 of 204 BlockTags seeds whose lowercase field
# name differs from the jar tag path (see static-seeds.tsv class_3481 rows).
FIELD_ALIASES = {
    'minecraft:dripstone_replaceable': 'minecraft:dripstone_replaceable_blocks',
    'minecraft:mineable_with_axe': 'minecraft:mineable/axe',
    'minecraft:mineable_with_hoe': 'minecraft:mineable/hoe',
    'minecraft:mineable_with_pickaxe': 'minecraft:mineable/pickaxe',
    'minecraft:mineable_with_shovel': 'minecraft:mineable/shovel',
}


def load_raw(jar: zipfile.ZipFile):
    raw = {}
    for name in jar.namelist():
        if not (name.startswith('data/') and '/tags/block/' in name and name.endswith('.json')):
            continue
        ns = name.split('/')[1]
        path = name[len('data/' + ns + '/tags/block/'):-5]
        obj = json.loads(jar.read(name).decode('utf-8'))
        raw[f'{ns}:{path}'] = obj.get('values') or []
    return raw


def resolve(tag, raw, cache, stack, stats):
    if tag in cache:
        return cache[tag]
    if tag in stack:
        stats['cycles'] += 1
        return set()
    stack.add(tag)
    members = set()
    values = raw.get(tag)
    if values is not None:
        for entry in values:
            if isinstance(entry, str):
                eid, required = entry, True
            elif isinstance(entry, dict):
                eid, required = str(entry.get('id', '')), bool(entry.get('required', True))
            else:
                continue
            if not eid:
                continue
            if eid.startswith('#'):
                nested = eid[1:]
                if nested not in raw:
                    stats['missing_nested'] += 1
                    continue
                members |= resolve(nested, raw, cache, stack, stats)
            else:
                if ':' not in eid:
                    eid = 'minecraft:' + eid
                members.add(eid)
    else:
        stats['missing_tags'] += 1
    stack.discard(tag)
    cache[tag] = members
    return members


def build(jar_path: Path):
    with zipfile.ZipFile(jar_path) as jar:
        raw = load_raw(jar)
        stats = {'cycles': 0, 'missing_nested': 0, 'missing_tags': 0}
        cache = {}
        table = {}
        for tag in sorted(raw):
            table[tag] = resolve(tag, raw, cache, set(), stats)
        for alias, target in sorted(FIELD_ALIASES.items()):
            if target not in table:
                raise SystemExit(f'alias target missing in jar: {alias} -> {target}')
            table[alias] = table[target]
    stats['tags'] = len(table)
    stats['entries'] = sum(len(v) for v in table.values())
    stats['jar_sha256'] = hashlib.sha256(jar_path.read_bytes()).hexdigest()
    return table, stats


def render(table, stats, jar_path: Path):
    lines = []
    A = lines.append
    A('// ============================================================================')
    A('//  native/src/world/block_tags_data.cpp —— 由生成器产出，禁止手工修改。')
    A('//  生成器：tools/codegen/gen-block-tags/gen_block_tags.py')
    A(f'//  输入：{jar_path.as_posix()}（sha256={stats["jar_sha256"][:16]}…）')
    A(f'//  产物：{stats["tags"]} 个 block tag（含 5 个影子字段名别名）/{stats["entries"]} 条成员；')
    A(f'//        nested 缺失 {stats["missing_nested"]} / 缺失 tag {stats["missing_tags"]} / 环 {stats["cycles"]}。')
    A('//  语义：vanilla core datapack data/minecraft/tags/block/**.json 递归展开；')
    A('//        只覆盖 minecraft 命名空间 block 标签，未知 tag/方块返回 0（不伪造）。')
    A('// ============================================================================')
    A('#include "block_tags.h"')
    A('')
    A('#include <cstring>')
    A('')
    A('namespace {')
    A('')
    A('struct BlockTagDef {')
    A('    const char* id;')
    A('    const char* const* blocks;')
    A('    unsigned int count;')
    A('};')
    A('')
    arr_index = 0
    tag_defs = []
    for tag in sorted(table):
        members = sorted(table[tag])
        if not members:
            tag_defs.append((tag, 'nullptr', 0))
            continue
        arr_name = f'kBlocks{arr_index}'
        arr_index += 1
        A(f'const char* const {arr_name}[] = {{')
        for i in range(0, len(members), 2):
            chunk = members[i:i + 2]
            A('    ' + ', '.join(f'"{m}"' for m in chunk) + ',')
        A('};')
        A('')
        tag_defs.append((tag, arr_name, len(members)))
    A('const BlockTagDef kTagDefs[] = {')
    for tag, arr, count in tag_defs:
        A(f'    {{"{tag}", {arr}, {count}u}},')
    A('};')
    A(f'constexpr unsigned int kTagCount = {len(tag_defs)}u;')
    A('')
    A('} // namespace')
    A('')
    A('extern "C" uint32_t mc_block_tag_count(void) {')
    A('    return kTagCount;')
    A('}')
    A('')
    A('extern "C" int mc_block_tag_is_known(const char* tag_id) {')
    A('    if (tag_id == nullptr) {')
    A('        return 0;')
    A('    }')
    A('    unsigned int lo = 0;')
    A('    unsigned int hi = kTagCount;')
    A('    while (lo < hi) {')
    A('        const unsigned int mid = lo + (hi - lo) / 2u;')
    A('        const int c = std::strcmp(tag_id, kTagDefs[mid].id);')
    A('        if (c == 0) {')
    A('            return 1;')
    A('        }')
    A('        if (c < 0) {')
    A('            hi = mid;')
    A('        } else {')
    A('            lo = mid + 1u;')
    A('        }')
    A('    }')
    A('    return 0;')
    A('}')
    A('')
    A('extern "C" int mc_block_tag_contains(const char* tag_id, const char* block_id) {')
    A('    if (tag_id == nullptr || block_id == nullptr) {')
    A('        return 0;')
    A('    }')
    A('    unsigned int lo = 0;')
    A('    unsigned int hi = kTagCount;')
    A('    const BlockTagDef* def = nullptr;')
    A('    while (lo < hi) {')
    A('        const unsigned int mid = lo + (hi - lo) / 2u;')
    A('        const int c = std::strcmp(tag_id, kTagDefs[mid].id);')
    A('        if (c == 0) {')
    A('            def = &kTagDefs[mid];')
    A('            break;')
    A('        }')
    A('        if (c < 0) {')
    A('            hi = mid;')
    A('        } else {')
    A('            lo = mid + 1u;')
    A('        }')
    A('    }')
    A('    if (def == nullptr || def->blocks == nullptr) {')
    A('        return 0;')
    A('    }')
    A('    unsigned int blo = 0;')
    A('    unsigned int bhi = def->count;')
    A('    while (blo < bhi) {')
    A('        const unsigned int bmid = blo + (bhi - blo) / 2u;')
    A('        const int c = std::strcmp(block_id, def->blocks[bmid]);')
    A('        if (c == 0) {')
    A('            return 1;')
    A('        }')
    A('        if (c < 0) {')
    A('            bhi = bmid;')
    A('        } else {')
    A('            blo = bmid + 1u;')
    A('        }')
    A('    }')
    A('    return 0;')
    A('}')
    A('')
    return '\n'.join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--client-jar', default=None, help='1.21.11 client jar (core datapack)')
    ap.add_argument('--out', default=str(OUT))
    ap.add_argument('--check', action='store_true', help='exit 1 if output differs from disk')
    args = ap.parse_args()
    jar = None
    if args.client_jar:
        jar = Path(args.client_jar)
    else:
        for cand in DEFAULT_JARS:
            if cand.is_file():
                jar = cand
                break
    if jar is None or not jar.is_file():
        raise SystemExit('client jar not found; pass --client-jar (tried: %s)'
                         % ', '.join(str(c) for c in DEFAULT_JARS))
    table, stats = build(jar)
    text = render(table, stats, jar)
    out = Path(args.out)
    if args.check:
        old = out.read_text(encoding='utf-8') if out.is_file() else ''
        if old != text:
            print('OUT OF DATE:', out)
            return 1
        print('block tags up to date:', stats)
        return 0
    out.write_text(text, encoding='utf-8', newline='\n')
    print('wrote', out, stats)
    return 0


if __name__ == '__main__':
    sys.exit(main())
