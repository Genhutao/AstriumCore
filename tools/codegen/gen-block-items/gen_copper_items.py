#!/usr/bin/env python3
"""生成 24 个铜类物品的 runtime 表 `ShadowCopperItems.java`（round 102 / 第 140 轮）。

1.21.11 的 24 个铜类物品（copper/exposed/weathered/oxidized × bars/chain/lantern ×
打蜡 4 变体）不是 `Items` 的 `Item` 字段，而是 3 个 `WeatheringCopperItems` 记录
（`class_11708`）的 8 个 record 组件；`Items.COPPER_BARS/COPPER_CHAIN/COPPER_LANTERN`
字段类型是 holder 而非 Item。影子树里 `Items` 种子只创建了无参空壳 holder →
`Items.COPPER_BARS` 的组件为 null、24 个物品无 identity 映射、`blockAsItem` 回落 AIR。

权威输入：
  - `tools/codegen/gen-block-items/copper_items.tsv`：`CopperItemsProbe`（Paper/Mojang
    1.21.11 NMS）导出——3 holder × 8 组件（record 组件顺序 = 构造器参数顺序）→ 物品注册名；
  - `build/fabric-r12z/static-seeds.tsv`：确认 `Items` 铜 holder 字段（`field_61897`/
    `field_61898`/`field_61900`）为 `class_11708` 壳；
  - `tools/codegen/gen-block-items/block_items.tsv`：确认 24 个物品均对应同名方块。

输出：`java/rt/src/com/mcchajian/rt/mixin/ShadowCopperItems.java`（入库，生成物）。

用法：
  python -B -X utf8 tools/codegen/gen-block-items/gen_copper_items.py
  python -B -X utf8 tools/codegen/gen-block-items/gen_copper_items.py --check
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
DEFAULT_TSV = HERE / 'copper_items.tsv'
DEFAULT_OUT = ROOT / 'java/rt/src/com/mcchajian/rt/mixin/ShadowCopperItems.java'
DEFAULT_BLOCKS_TSV = HERE / 'block_items.tsv'
SEED_CANDIDATES = [ROOT / 'build/fabric-r12z/static-seeds.tsv',
                   Path('J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/fabric-r12z/static-seeds.tsv')]
ITEMS_JSON_CANDIDATES = [ROOT / 'reference/mcdata/items.json',
                         Path('J:/MC-chajian/reference/mcdata/items.json')]

# Items 字段名 → intermediary 字段名（来自 mappings/fabric-1.21.11-official-intermediary-named.tiny；
# 由 static-seeds 交叉校验）。
HOLDER_FIELDS = {
    'COPPER_BARS': 'field_61897',
    'COPPER_CHAIN': 'field_61898',
    'COPPER_LANTERN': 'field_61900',
}
HOLDER_ORDER = ['COPPER_BARS', 'COPPER_CHAIN', 'COPPER_LANTERN']
COMPONENT_ORDER = ['unaffected', 'exposed', 'weathered', 'oxidized',
                   'waxed', 'waxedExposed', 'waxedWeathered', 'waxedOxidized']


def first_file(cands):
    for p in cands:
        if Path(p).is_file():
            return Path(p)
    return None


def parse_tsv(path: Path):
    meta = {}
    rows = []
    for ln in path.read_text(encoding='utf-8').splitlines():
        if not ln.strip():
            continue
        if ln.startswith('#'):
            for tok in ln.lstrip('#').strip().split():
                if '=' in tok:
                    k, v = tok.split('=', 1)
                    meta[k] = v
            continue
        rows.append(ln.split('\t'))
    return meta, rows


def validate(meta, rows, items, block_items, seeds):
    errs = []
    if meta.get('holders') != '3' or meta.get('items') != '24':
        errs.append(f'header holders/items mismatch: {meta}')
    by_holder = {}
    for r in rows:
        if len(r) != 4:
            errs.append(f'bad row: {r}')
            continue
        holder, idx, comp, item = r
        if holder not in HOLDER_FIELDS:
            errs.append(f'unknown holder {holder}')
            continue
        if holder not in by_holder:
            by_holder[holder] = {}
        if not idx.isdigit() or not 0 <= int(idx) < 8:
            errs.append(f'bad index: {r}')
            continue
        by_holder[holder][int(idx)] = (comp, item)
    if list(by_holder) != HOLDER_ORDER and set(by_holder) != set(HOLDER_ORDER):
        errs.append(f'holder set mismatch: {sorted(by_holder)}')
    all_items = []
    for holder in HOLDER_ORDER:
        comps = by_holder.get(holder, {})
        if sorted(comps) != list(range(8)):
            errs.append(f'{holder}: component indexes {sorted(comps)} != 0..7')
            continue
        for i in range(8):
            comp, item = comps[i]
            if comp != COMPONENT_ORDER[i]:
                errs.append(f'{holder}[{i}]: component {comp} != {COMPONENT_ORDER[i]}')
            full = 'minecraft:' + item
            if full not in items:
                errs.append(f'{holder}[{i}]: item {full} not in items.json')
            all_items.append(full)
    if len(set(all_items)) != 24:
        errs.append(f'expected 24 unique copper items, got {len(set(all_items))}')
    for full in all_items:
        short = full.split(':', 1)[1]
        want = block_items.get(short)
        if want != short:
            errs.append(f'block_items.tsv: block {short} -> {want}, copper item expects {short}')
    if seeds is not None:
        found = set()
        for ln in seeds.read_text(encoding='utf-8').splitlines():
            p = ln.split('\t')
            if len(p) >= 4 and p[0] == 'net/minecraft/class_1802' and p[2] == 'shell' \
                    and p[3] == 'net.minecraft.class_11708':
                found.add(p[1])
        want_fields = set(HOLDER_FIELDS.values())
        if found != want_fields:
            errs.append(f'static-seeds class_11708 shell fields {sorted(found)} != {sorted(want_fields)}')
    else:
        print('WARN: static-seeds.tsv not found; skipped holder-field cross-check')
    return errs, {h: [by_holder[h][i][1] for i in range(8)] for h in HOLDER_ORDER}


def render(holder_items):
    o = []
    o.append('// Generated by tools/codegen/gen-block-items/gen_copper_items.py — DO NOT EDIT.')
    o.append('// Source: tools/codegen/gen-block-items/copper_items.tsv')
    o.append('//         (CopperItemsProbe -> Paper/Mojang 1.21.11 NMS, 3 WeatheringCopperItems holders x 8 components)')
    o.append('package com.mcchajian.rt.mixin;')
    o.append('')
    o.append('/**')
    o.append(' * 1.21.11 铜类 24 物品表（round 102 / 第 140 轮）。')
    o.append(' *')
    o.append(' * <p>24 个铜类物品（copper/exposed/weathered/oxidized × bars/chain/lantern × 打蜡 4 变体）')
    o.append(' * 不是 {@code Items} 的 {@code Item} 字段，而是 3 个 {@code WeatheringCopperItems}')
    o.append(' * 记录（{@code class_11708}）的 8 个 record 组件；{@code Items.COPPER_BARS} 等字段类型是')
    o.append(' * holder 而非 Item。本表按 NMS 探针导出的 record 组件顺序给出每个 holder 的 8 个物品 id；')
    o.append(' * {@code RealShadowRuntime.seedCopperItems} 据此构造 24 个 Item 壳与 holder，写入 identity 表')
    o.append(' * 并覆盖 {@code Items} 的 holder 字段（组件字段 {@code comp_4568..comp_4575}）。')
    o.append(' */')
    o.append('public final class ShadowCopperItems {')
    o.append('    private ShadowCopperItems() {')
    o.append('    }')
    o.append('')
    o.append('    /** 顺序与 {@link #HOLDER_ITEMS} 行对应。 */')
    o.append('    public static final String[] HOLDER_NAMES = {' + ', '.join(
        '"%s"' % h for h in HOLDER_ORDER) + '};')
    o.append('    /** Items(class_1802) 中对应的 intermediary 字段名。 */')
    o.append('    public static final String[] HOLDER_FIELDS = {' + ', '.join(
        '"%s"' % HOLDER_FIELDS[h] for h in HOLDER_ORDER) + '};')
    o.append('    /**')
    o.append('     * 每个 holder 的 8 个物品（完整 id），顺序 = WeatheringCopperItems record 组件顺序：')
    o.append('     * unaffected/exposed/weathered/oxidized/waxed/waxedExposed/waxedWeathered/waxedOxidized。')
    o.append('     */')
    o.append('    public static final String[][] HOLDER_ITEMS = {')
    for h in HOLDER_ORDER:
        ids = holder_items[h]
        o.append('        {')
        for i in range(0, 8, 4):
            chunk = ', '.join('"minecraft:%s"' % x for x in ids[i:i + 4])
            o.append('            ' + chunk + (',' if i + 4 < 8 else ''))
        o.append('        },')
    o.append('    };')
    o.append('')
    o.append('    /** 全部 24 个铜物品完整 id（生成序：holder 序 × 组件序）。 */')
    o.append('    public static final String[] ALL_ITEM_IDS = {')
    flat = [i for h in HOLDER_ORDER for i in holder_items[h]]
    for i in range(0, len(flat), 4):
        chunk = ', '.join('"minecraft:%s"' % x for x in flat[i:i + 4])
        o.append('        ' + chunk + (',' if i + 4 < len(flat) else ''))
    o.append('    };')
    o.append('')
    o.append('    /** holder 字段名 → 8 个物品 id；未知字段返回 null。 */')
    o.append('    public static String[] itemsForField(final String field) {')
    o.append('        for (int i = 0; i < HOLDER_FIELDS.length; i++) {')
    o.append('            if (HOLDER_FIELDS[i].equals(field)) {')
    o.append('                return HOLDER_ITEMS[i];')
    o.append('            }')
    o.append('        }')
    o.append('        return null;')
    o.append('    }')
    o.append('')
    o.append('    public static boolean isCopperItemId(final String id) {')
    o.append('        if (id == null) {')
    o.append('            return false;')
    o.append('        }')
    o.append('        for (final String s : ALL_ITEM_IDS) {')
    o.append('            if (s.equals(id)) {')
    o.append('                return true;')
    o.append('            }')
    o.append('        }')
    o.append('        return false;')
    o.append('    }')
    o.append('}')
    o.append('')
    return '\n'.join(o)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--tsv', default=str(DEFAULT_TSV))
    ap.add_argument('--blocks-tsv', default=str(DEFAULT_BLOCKS_TSV))
    ap.add_argument('--seeds', default=None)
    ap.add_argument('--out', default=str(DEFAULT_OUT))
    ap.add_argument('--check', action='store_true')
    args = ap.parse_args()
    tsv = Path(args.tsv)
    if not tsv.is_file():
        raise SystemExit(f'TSV not found: {tsv} (run export_block_items.py first)')
    meta, rows = parse_tsv(tsv)

    items_path = first_file(ITEMS_JSON_CANDIDATES)
    items = set()
    if items_path is not None:
        raw = json.loads(items_path.read_text(encoding='utf-8'))
        items = {'minecraft:' + x['name'] for x in raw}
    else:
        print('WARN: items.json not found; skipped item-name validation')

    block_items = {}
    bp = Path(args.blocks_tsv)
    if bp.is_file():
        for ln in bp.read_text(encoding='utf-8').splitlines():
            if ln.startswith('#') or not ln.strip():
                continue
            b, i = ln.split('\t')
            block_items[b] = i
    else:
        print('WARN: block_items.tsv not found; skipped block mapping cross-check')

    seeds = Path(args.seeds) if args.seeds else first_file(SEED_CANDIDATES)
    errs, holder_items = validate(meta, rows, items, block_items, seeds)
    if errs:
        for e in errs:
            print('ERROR:', e)
        return 1
    java = render(holder_items)
    out = Path(args.out)
    if args.check:
        ok = out.is_file() and out.read_text(encoding='utf-8') == java
        print('CHECK:', 'OK' if ok else 'STALE')
        return 0 if ok else 1
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(java, encoding='utf-8', newline='\n')
    print('wrote', out, {'holders': len(HOLDER_ORDER), 'items': 24})
    return 0


if __name__ == '__main__':
    sys.exit(main())
