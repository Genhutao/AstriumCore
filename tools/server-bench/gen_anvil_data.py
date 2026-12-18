#!/usr/bin/env python3
"""Generate java/rt/src/com/mcchajian/rt/inventory/AnvilData.java (repair material table)
from the 1.21.11 client jar item tags + reference items list.

Vanilla 1.21.11 repair materials come from item tags:
  * <material>_tool_materials -> <material>_{sword,pickaxe,axe,shovel,hoe,spear}
  * repairs_<material>_armor -> <material>_{helmet,chestplate,leggings,boots}
    (chainmail for chain, leather, copper, iron, gold, diamond, netherite)
  * repairs_turtle_helmet -> turtle_helmet; repairs_wolf_armor -> wolf_armor
  * Item.Properties specials: elytra -> phantom_membrane, mace -> breeze_rod,
    shield -> wooden_tool_materials (planks), from decompiled Items.java.

Usage:
  python3 tools/server-bench/gen_anvil_data.py \
      --jar J:/MC-chajian/_testserver/cache/client_1.21.11.jar \
      --items J:/MC-chajian/reference/mcdata/items.json \
      --out java/rt/src/com/mcchajian/rt/inventory/AnvilData.java
"""
from __future__ import annotations

import argparse
import json
import zipfile
from pathlib import Path

TEMPLATE = '''package com.mcchajian.rt.inventory;

/**
 * 铁砧修理材料表 —— 由 1.21.11 客户端 jar 的物品标签 + Items 代码中 repairable 声明生成
 * （勿手改；生成脚本：{@code tools/server-bench/gen_anvil_data.py}）。
 *
 * <p>与真实注册表对照：{@code <material>_tool_materials} 标签 → 该材质工具（剑/镐/斧/锹/锄/矛）；
 * {@code repairs_*_armor} → 对应盔甲；特殊：elytra→phantom_membrane、mace→breeze_rod、
 * shield→wooden_tool_materials。
 */
final class AnvilData {

    static final String[] REPAIR_KEYS = {
__KEYS__
    };

    static final String[] REPAIR_ROWS = {
__ROWS__
    };

    private AnvilData() {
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


def bare(name: str) -> str:
    return name[len('minecraft:'):] if name.startswith('minecraft:') else name


def load_tags(jar: Path):
    z = zipfile.ZipFile(jar)
    tags = {}
    for n in z.namelist():
        if n.startswith('data/minecraft/tags/item/') and n.endswith('.json'):
            name = n[len('data/minecraft/tags/item/'):-len('.json')]
            data = json.loads(z.read(n).decode('utf-8'))
            vals = []
            for v in data.get('values', []):
                if isinstance(v, dict):
                    vals.append(v.get('id', ''))
                else:
                    vals.append(v)
            tags[name] = vals
    return tags


def expand(tags, name, seen=None):
    seen = seen or set()
    if name in seen:
        return []
    seen = seen | {name}
    out = []
    for v in tags.get(name, []):
        if v.startswith('#'):
            out += expand(tags, v[1:].split(':')[-1] if ':' in v[1:] else v[1:], seen)
        else:
            b = bare(v)
            if b and b not in out:
                out.append(b)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--jar', type=Path, default=Path('J:/MC-chajian/_testserver/cache/client_1.21.11.jar'))
    ap.add_argument('--items', type=Path, default=Path('J:/MC-chajian/reference/mcdata/items.json'))
    ap.add_argument('--out', type=Path, required=True)
    args = ap.parse_args()
    tags = load_tags(args.jar)
    items_raw = json.loads(args.items.read_text(encoding='utf-8'))
    if isinstance(items_raw, dict):
        items = {bare(k): v for k, v in items_raw.items()}
    elif isinstance(items_raw, list):
        items = {}
        for it in items_raw:
            nm = it.get('name') or it.get('id') or ''
            items[bare(str(nm))] = it
    else:
        raise SystemExit('unexpected items.json format')
    repair = {}

    def add(item, materials):
        if item not in items or not materials:
            return
        cur = repair.setdefault(item, [])
        for m in materials:
            if m not in cur:
                cur.append(m)

    # tools: <material>_tool_materials -> <material>_{sword,pickaxe,axe,shovel,hoe,spear}
    tool_types = ('sword', 'pickaxe', 'axe', 'shovel', 'hoe', 'spear')
    for tag, vals in tags.items():
        if tag.endswith('_tool_materials'):
            material = tag[:-len('_tool_materials')]
            materials = expand(tags, tag)
            for t in tool_types:
                add(f'{material}_{t}', materials)
    # armor: repairs_X_armor / repairs_turtle_helmet / repairs_wolf_armor
    armor_prefix = {'leather': 'leather', 'copper': 'copper', 'chain': 'chainmail',
                    'iron': 'iron', 'gold': 'golden', 'diamond': 'diamond',
                    'netherite': 'netherite'}
    for tag in tags:
        if not tag.startswith('repairs_'):
            continue
        materials = expand(tags, tag)
        if tag == 'repairs_turtle_helmet':
            add('turtle_helmet', materials)
        elif tag == 'repairs_wolf_armor':
            add('wolf_armor', materials)
        elif tag.endswith('_armor'):
            material = tag[len('repairs_'):-len('_armor')]
            prefix = armor_prefix.get(material, material)
            for piece in ('helmet', 'chestplate', 'leggings', 'boots'):
                add(f'{prefix}_{piece}', materials)
    # specials from decompiled Items.java
    add('elytra', ['phantom_membrane'])
    add('mace', ['breeze_rod'])
    add('shield', expand(tags, 'wooden_tool_materials'))
    keys = sorted(repair)
    rows = [','.join(repair[k]) for k in keys]
    out = TEMPLATE.replace('__KEYS__', java_str_list(keys)).replace('__ROWS__', java_str_list(rows))
    args.out.write_bytes(out.encode('utf-8'))
    print('generated %s: %d repairable items (tools=%d, armor=%d)'
          % (args.out, len(keys), sum(1 for k in keys if k.split('_')[-1] in tool_types), 0))
    for k in ('diamond_sword', 'iron_pickaxe', 'diamond_chestplate', 'turtle_helmet', 'wolf_armor', 'shield', 'elytra', 'mace'):
        print(' ', k, '->', repair.get(k))


if __name__ == '__main__':
    main()
