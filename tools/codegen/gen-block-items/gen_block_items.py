#!/usr/bin/env python3
"""Block→BlockItem 映射数据生成器（round 101 / 第 139 轮）。

输入：`tools/codegen/gen-block-items/block_items.tsv`（由
`tools/codegen/lootgen/export_block_items.py` 的 NMS 探针导出；1166 方块，
其中 1025 个 BlockItem + 141 个无物品方块标记为 air）。
可选校验：`reference/mcdata/blocks.json`、`items.json`、`item_block_alias.json`
（存在时校验全部 block/item 名与 14 个不同名别名一致）。

输出：`native/src/world/block_items_data.cpp`
  - 表 1166 项（按方块短名排序）：`{"oak_log", "minecraft:oak_log"}`；
    无 BlockItem 的方块为 `"minecraft:air"`；
  - `mc_block_item_id(block_name)`（短名或 `minecraft:` 完整名；未知 NULL）、
    `mc_block_item_is_known`、`mc_block_item_count`。

用法：
  python -B -X utf8 tools/codegen/gen-block-items/gen_block_items.py
  python -B -X utf8 tools/codegen/gen-block-items/gen_block_items.py --check
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
DEFAULT_TSV = ROOT / 'tools/codegen/gen-block-items/block_items.tsv'
DEFAULT_CPP = ROOT / 'native/src/world/block_items_data.cpp'
MC_DATA_CANDIDATES = [
    ROOT / 'reference/mcdata',
    Path('J:/MC-chajian/reference/mcdata'),
]


def parse_tsv(path: Path):
    rows = []
    meta = {}
    for ln in path.read_text(encoding='utf-8').splitlines():
        if not ln:
            continue
        if ln.startswith('#'):
            for tok in ln[1:].split():
                if '=' in tok:
                    k, v = tok.split('=', 1)
                    meta[k] = v
            continue
        parts = ln.split('\t')
        if len(parts) != 2:
            raise SystemExit(f'bad TSV row: {ln!r}')
        rows.append((parts[0], parts[1]))
    return meta, rows


def mcdata_file(name: str):
    for d in MC_DATA_CANDIDATES:
        p = d / name
        if p.is_file():
            return p
    return None


def validate(meta, rows):
    # 1) TSV 自洽
    blocks = [b for b, _ in rows]
    items = [i for _, i in rows]
    if len(set(blocks)) != len(blocks):
        raise SystemExit('duplicate block names in TSV')
    if len(rows) != 1166:
        raise SystemExit(f'expected 1166 blocks, got {len(rows)}')
    air = sum(1 for i in items if i == 'air')
    blockitems = len(rows) - air
    if meta.get('version') != '1.21.11':
        raise SystemExit(f"unexpected version: {meta.get('version')}")
    if int(meta.get('blocks', -1)) != len(rows) or int(meta.get('air', -1)) != air \
            or int(meta.get('blockitems', -1)) != blockitems:
        raise SystemExit(f'TSV header counts mismatch: {meta} vs blocks={len(rows)} '
                         f'blockitems={blockitems} air={air}')
    if air != 141 or blockitems != 1025:
        raise SystemExit(f'expected 1025 blockitems / 141 air, got {blockitems}/{air}')
    # 2) 与 mcdata 交叉校验（存在时）
    checked = []
    bp = mcdata_file('blocks.json')
    ip = mcdata_file('items.json')
    ap = mcdata_file('item_block_alias.json')
    if bp and ip:
        names_b = {x['name'] for x in json.loads(bp.read_text(encoding='utf-8'))}
        names_i = {x['name'] for x in json.loads(ip.read_text(encoding='utf-8'))}
        bad_b = [b for b in blocks if b not in names_b]
        bad_i = [i for i in items if i not in names_i]
        if bad_b or bad_i:
            raise SystemExit(f'unknown names vs mcdata: blocks={bad_b[:5]} items={bad_i[:5]}')
        checked.append(f'blocks.json({len(names_b)})/items.json({len(names_i)})')
    if ap:
        aliases = json.loads(ap.read_text(encoding='utf-8'))['aliases']
        exp = sorted((a['block'], a['item']) for a in aliases)
        got = sorted((b, i) for b, i in rows if i != 'air' and b != i)
        if exp != got:
            raise SystemExit(f'alias mismatch: tsV={got} vs json={exp}')
        checked.append(f'item_block_alias.json({len(exp)} aliases)')
    # 3) 分项统计
    same = sum(1 for b, i in rows if b == i)
    diff = sum(1 for b, i in rows if i != 'air' and b != i)
    return {'blocks': len(rows), 'blockitems': blockitems, 'air': air,
            'same_name': same, 'aliases': diff, 'checked': checked}


def quote(s: str) -> str:
    return '"' + s.replace('\\', '\\\\').replace('"', '\\"') + '"'


def render(rows, stats, tsv_sha: str):
    out = []
    out.append('// ============================================================================')
    out.append('//  native/src/world/block_items_data.cpp —— 由生成器产出，禁止手工修改。')
    out.append('//  生成器：tools/codegen/gen-block-items/gen_block_items.py')
    out.append('//  输入：tools/codegen/gen-block-items/block_items.tsv（NMS BlockItemProbe 导出；')
    out.append(f'//        sha256={tsv_sha[:16]}…）；{stats["blocks"]} 方块 = {stats["blockitems"]} BlockItem')
    out.append(f'//        + {stats["air"]} 无物品(air)；同名 {stats["same_name"]} / 别名 {stats["aliases"]}。')
    out.append('//  语义：真实 Item.byBlock(block) / Block.asItem()：有 BlockItem 的方块返回对应物品；')
    out.append('//        无 BlockItem 的方块（墙火把/墙告示牌/盆栽/墙旗/技术方块等）返回 minecraft:air；')
    out.append('//        表外方块（运行时模组方块）返回 NULL（不伪造）。')
    out.append('// ============================================================================')
    out.append('#include "block_items.h"')
    out.append('')
    out.append('#include <cstring>')
    out.append('')
    out.append('namespace {')
    out.append('')
    out.append('struct BlockItemDef {')
    out.append('    const char* block;')
    out.append('    const char* item;')
    out.append('};')
    out.append('')
    out.append('const BlockItemDef kDefs[] = {')
    for b, i in sorted(rows):
        out.append(f'    {{{quote(b)}, {quote("minecraft:" + i)}}},')
    out.append('};')
    out.append('')
    out.append(f'constexpr unsigned int kCount = {len(rows)}u;')
    out.append('')
    out.append('const char* bare_name(const char* block_name) {')
    out.append('    static const char kPrefix[] = "minecraft:";')
    out.append('    if (block_name == nullptr) {')
    out.append('        return nullptr;')
    out.append('    }')
    out.append('    if (std::strncmp(block_name, kPrefix, sizeof(kPrefix) - 1u) == 0) {')
    out.append('        return block_name + (sizeof(kPrefix) - 1u);')
    out.append('    }')
    out.append('    return block_name;')
    out.append('}')
    out.append('')
    out.append('const BlockItemDef* find_def(const char* block_name) {')
    out.append('    const char* name = bare_name(block_name);')
    out.append('    if (name == nullptr) {')
    out.append('        return nullptr;')
    out.append('    }')
    out.append('    unsigned int lo = 0;')
    out.append('    unsigned int hi = kCount;')
    out.append('    while (lo < hi) {')
    out.append('        const unsigned int mid = lo + (hi - lo) / 2u;')
    out.append('        const int c = std::strcmp(name, kDefs[mid].block);')
    out.append('        if (c == 0) {')
    out.append('            return &kDefs[mid];')
    out.append('        }')
    out.append('        if (c < 0) {')
    out.append('            hi = mid;')
    out.append('        } else {')
    out.append('            lo = mid + 1u;')
    out.append('        }')
    out.append('    }')
    out.append('    return nullptr;')
    out.append('}')
    out.append('')
    out.append('}  // namespace')
    out.append('')
    out.append('extern "C" uint32_t mc_block_item_count(void) {')
    out.append('    return kCount;')
    out.append('}')
    out.append('')
    out.append('extern "C" int mc_block_item_is_known(const char* block_name) {')
    out.append('    return find_def(block_name) != nullptr ? 1 : 0;')
    out.append('}')
    out.append('')
    out.append('extern "C" const char* mc_block_item_id(const char* block_name) {')
    out.append('    const BlockItemDef* def = find_def(block_name);')
    out.append('    return def == nullptr ? nullptr : def->item;')
    out.append('}')
    out.append('')
    return '\n'.join(out)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--tsv', default=str(DEFAULT_TSV))
    ap.add_argument('--out', default=str(DEFAULT_CPP))
    ap.add_argument('--check', action='store_true')
    args = ap.parse_args()
    tsv = Path(args.tsv)
    if not tsv.is_file():
        raise SystemExit(f'TSV not found: {tsv} (run export_block_items.py first)')
    import hashlib
    tsv_sha = hashlib.sha256(tsv.read_bytes()).hexdigest()
    meta, rows = parse_tsv(tsv)
    stats = validate(meta, rows)
    cpp = render(rows, stats, tsv_sha)
    out = Path(args.out)
    if args.check:
        ok = out.is_file() and out.read_text(encoding='utf-8') == cpp
        print('CHECK:', 'OK' if ok else 'STALE')
        return 0 if ok else 1
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(cpp, encoding='utf-8', newline='\n')
    print('wrote', out, stats)
    return 0


if __name__ == '__main__':
    sys.exit(main())
