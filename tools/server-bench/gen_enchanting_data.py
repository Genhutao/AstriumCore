#!/usr/bin/env python3
"""Generate java/rt/src/com/mcchajian/rt/inventory/EnchantingData.java from
the read-only reference datasets (1.21.11 registry exports).

Sources:
  reference/mcdata/enchantments_full.json  (43 enchantments in wire/registry order:
      weight, maxLevel, min/max cost linear params, primaryItemIds, exclusiveSet)
  reference/mcdata/enchantment_tags.json   (in_enchanting_table tag order)
  reference/mcdata/item_components.json    (items with `enchantable` component value)

Usage:
  python3 tools/server-bench/gen_enchanting_data.py \
      --ref J:/MC-chajian/reference/mcdata \
      --out java/rt/src/com/mcchajian/rt/inventory/EnchantingData.java
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

from enchantment_conflicts import resolve_conflicts

TEMPLATE = '''package com.mcchajian.rt.inventory;

/**
 * 附魔台/铁砧数据表 —— 由 1.21.11 真实注册表导出生成（勿手改；生成脚本：
 * {@code tools/server-bench/gen_enchanting_data.py}）。
 *
 * <ul>
 *   <li>{@code KEYS/MAX_LEVEL/WEIGHT/...}：43 条附魔，下标 = 线缆枚举/注册表 id
 *       （与 config Registry Data 的 {@code minecraft:enchantment} 条目顺序一致）；</li>
 *   <li>{@code IN_TABLE_ORDER}：{@code #minecraft:in_enchanting_table} 标签的成员顺序；</li>
 *   <li>{@code PRIMARY}：可被附魔台选中的物品（primaryItemIds，含命名空间已剥离）；</li>
 *   <li>{@code CONFLICTS}：exclusive_set 展开后的互斥附魔名；</li>
 *   <li>{@code ENCHANTABLE_*}：物品的可附魔值（EnchantmentHelper.getEnchantmentCost 用）。</li>
 * </ul>
 */
final class EnchantingData {

    static final String[] KEYS = {
__KEYS__
    };

    static final int[] MAX_LEVEL = {
__MAX_LEVEL__
    };

    static final int[] WEIGHT = {
__WEIGHT__
    };

    static final int[] MIN_BASE = {
__MIN_BASE__
    };

    static final int[] MIN_PER = {
__MIN_PER__
    };

    static final int[] MAX_BASE = {
__MAX_BASE__
    };

    static final int[] MAX_PER = {
__MAX_PER__
    };

    static final int[] ANVIL_COST = {
__ANVIL_COST__
    };

    /** #minecraft:in_enchanting_table 成员（按标签顺序的线缆 id）。 */
    static final int[] IN_TABLE_ORDER = {
__IN_TABLE_ORDER__
    };

    static final String[] PRIMARY = {
__PRIMARY__
    };

    /** 铁砧用：supportedItemIds（可接受该附魔的物品；含命名空间已剥离）。 */
    static final String[] SUPPORTED = {
__SUPPORTED__
    };

    static final String[] CONFLICTS = {
__CONFLICTS__
    };

    /** 带 enchantable 组件的物品：名称与数值（item_components.json）。 */
    static final String[] ENCHANTABLE_NAMES = {
__ENCHANTABLE_NAMES__
    };

    static final int[] ENCHANTABLE_VALUES = {
__ENCHANTABLE_VALUES__
    };

    private EnchantingData() {
    }
}
'''


def java_str_list(items, indent='            '):
    out = []
    line = indent
    for it in items:
        part = '"%s", ' % it
        if len(line) + len(part) > 104:
            out.append(line.rstrip())
            line = indent
        line += part
    if line.strip():
        out.append(line.rstrip())
    return '\n'.join(out)


def java_int_list(items, indent='            ', per_line=16):
    out = []
    for i in range(0, len(items), per_line):
        out.append(indent + ', '.join(str(x) for x in items[i:i + per_line]) + ',')
    return '\n'.join(out)


def bare(name: str) -> str:
    return name[len('minecraft:'):] if name.startswith('minecraft:') else name


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--ref', type=Path, default=Path('J:/MC-chajian/reference/mcdata'))
    ap.add_argument('--out', type=Path, required=True)
    args = ap.parse_args()
    full = json.loads((args.ref / 'enchantments_full.json').read_text(encoding='utf-8'))
    by_id = {}
    for e in full:
        by_id[int(e['id'])] = e
    count = max(by_id) + 1
    assert count == len(full) == 43, (count, len(full))
    ordered = [by_id[i] for i in range(count)]
    keys = [e['name'] for e in ordered]
    max_level = [int(e['maxLevel']) for e in ordered]
    weight = [int(e['weight']) for e in ordered]
    min_base = [int(e['minCostBase']) for e in ordered]
    min_per = [int(e['minCostPerLevel']) for e in ordered]
    max_base = [int(e['maxCostBase']) for e in ordered]
    max_per = [int(e['maxCostPerLevel']) for e in ordered]
    anvil_cost = [int(e['anvilCost']) for e in ordered]
    name_to_id = {e['name']: int(e['id']) for e in ordered}
    tags = json.loads((args.ref / 'enchantment_tags.json').read_text(encoding='utf-8'))
    in_table = [name_to_id[bare(n)] for n in tags['in_enchanting_table']]
    primary_rows = []
    supported_rows = []
    graph = resolve_conflicts(ordered, tags)
    conflicts = []
    for e in ordered:
        items = e.get('primaryItemIds') or e.get('supportedItemIds') or []
        items = [bare(x) for x in items]
        primary_rows.append(','.join(items))
        supported_rows.append(','.join(bare(x) for x in (e.get('supportedItemIds') or [])))
        conflicts.append(','.join(graph[e['name']]))
    comps = json.loads((args.ref / 'item_components.json').read_text(encoding='utf-8'))
    ench_names = []
    ench_vals = []
    for it in comps['items']:
        for c in it.get('components', []):
            if c.get('key') == 'enchantable':
                v = c.get('value')
                if isinstance(v, dict):
                    v = v.get('value')
                if isinstance(v, int):
                    ench_names.append(bare(it['name']))
                    ench_vals.append(v)
                break
    out = (TEMPLATE
           .replace('__KEYS__', java_str_list(keys))
           .replace('__MAX_LEVEL__', java_int_list(max_level))
           .replace('__WEIGHT__', java_int_list(weight))
           .replace('__MIN_BASE__', java_int_list(min_base))
           .replace('__MIN_PER__', java_int_list(min_per))
           .replace('__MAX_BASE__', java_int_list(max_base))
           .replace('__MAX_PER__', java_int_list(max_per))
           .replace('__ANVIL_COST__', java_int_list(anvil_cost))
           .replace('__IN_TABLE_ORDER__', java_int_list(in_table))
           .replace('__PRIMARY__', java_str_list(primary_rows))
           .replace('__SUPPORTED__', java_str_list(supported_rows))
           .replace('__CONFLICTS__', java_str_list(conflicts))
           .replace('__ENCHANTABLE_NAMES__', java_str_list(ench_names))
           .replace('__ENCHANTABLE_VALUES__', java_int_list(ench_vals)))
    args.out.write_bytes(out.encode('utf-8'))
    print('generated %s: %d enchantments, in_table=%d, primary rows=%d, conflicts=%d, enchantable items=%d'
          % (args.out, count, len(in_table), len(primary_rows), len(conflicts), len(ench_names)))


if __name__ == '__main__':
    main()
