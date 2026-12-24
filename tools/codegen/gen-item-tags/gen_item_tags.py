#!/usr/bin/env python3
"""Item-tag data generator (round 100 / 第 138 轮).

从 1.21.11 客户端 jar 的 core datapack `data/minecraft/tags/item/**.json` 生成：

1. `native/src/world/item_tags_data.cpp`
   - 198 个真实 item tag + 22 个影子 `ItemTags` 字段名别名 = 220 个表项；
   - 嵌套 `#minecraft:...` 递归展开（去重/排序、环检测、缺失统计）；
   - 成员用完整 id（`minecraft:oak_log`）。

2. `java/rt/src/com/mcchajian/rt/mixin/ShadowItemNames.java`
   - `Items`(intermediary `class_1802`) 的 Item 字段（`field_XXXX`）→ `"minecraft:<item>"`；
   - 用于 `ShadowClassLoader` 种子时把真实 `Item` 对象登记进 identity 表，供
     `ItemStack.is(TagKey)` 解析物品 id（`RealShadowRuntime.shadowItemStackInTag`）。

别名来源（与 `static-seeds.tsv` 的 `ItemTags` 字段名逐一核对）：
- `enchantable/<x>` ↔ 影子字段 `<x>_enchantable`（21 个，如 `enchantable/head_armor` ↔
  `head_armor_enchantable`、`enchantable/bow` ↔ `bow_enchantable`）；
- `noteblock_top_instruments` ↔ 影子字段 `note_block_top_instruments`。

物品映射例外（`Items` 字段名小写与 items.json 不一致，仅 3 个）：
- `DRY_SHORT_GRASS` → `short_dry_grass`；`DRY_TALL_GRASS` → `tall_dry_grass`；
- `CUT_STANDSTONE_SLAB` → `cut_sandstone_slab`。

已知边界：24 个铜类物品（`copper_bars`/`copper_chain`/`copper_lantern` 及 7 组氧化/打蜡
变体）在 1.21.11 的 `Items` 中不是 `Item` 字段（`WeatheringCopperItems`/无字段），不参与
映射；这些物品的 `ItemStack.is(itemTag)` 返回 false（不伪造）。

用法：
  python -B -X utf8 tools/codegen/gen-item-tags/gen_item_tags.py
  python -B -X utf8 tools/codegen/gen-item-tags/gen_item_tags.py --check
"""
from __future__ import annotations

import argparse
import hashlib
import json
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
JAR_CANDIDATES = [
    ROOT / 'build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar',
    Path('J:/MC-chajian/build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar'),
]
ITEMS_JSON_CANDIDATES = [
    ROOT / 'reference/mcdata/items.json',
    Path('J:/MC-chajian/reference/mcdata/items.json'),
]
MAPPING_CANDIDATES = [
    ROOT / 'build/fabric-r12z/mappings/fabric-1.21.11-official-intermediary-named.tiny',
    Path('J:/MC-chajian/tools/codegen/gen-nms/build/fabric-r12z/mappings/fabric-1.21.11-official-intermediary-named.tiny'),
]
STATIC_SEEDS_CANDIDATES = [
    ROOT / 'build/fabric-r12z/static-seeds.tsv',
    Path('J:/MC-chajian/tools/codegen/gen-nms/build/fabric-r12z/static-seeds.tsv'),
]
DEFAULT_CPP = ROOT / 'native/src/world/item_tags_data.cpp'
DEFAULT_JAVA = ROOT / 'java/rt/src/com/mcchajian/rt/mixin/ShadowItemNames.java'

# Items(class_1802) 的 Item 字段命名与 items.json 名称不一致的 3 个例外。
FIELD_ITEM_ALIASES = {
    'DRY_SHORT_GRASS': 'short_dry_grass',
    'DRY_TALL_GRASS': 'tall_dry_grass',
    'CUT_STANDSTONE_SLAB': 'cut_sandstone_slab',
}
# 影子 ItemTags 字段名与真实 tag 路径不一致的非 enchantable 例外。
SPECIAL_TAG_ALIASES = {
    'note_block_top_instruments': 'noteblock_top_instruments',
}
# 1.21.11 中非 Item 字段/无字段的铜类物品（预期 24 个：3 类 × 8 变体）。
COPPER_SUFFIXES = ('_bars', '_chain', '_lantern')


def find_first(cands, what: str) -> Path:
    for p in cands:
        if p.is_file():
            return p
    raise SystemExit(f'{what} not found; tried: ' + ', '.join(str(p) for p in cands))


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(1 << 20), b''):
            h.update(chunk)
    return h.hexdigest()


def parse_items_mapping(tiny: Path):
    """Return {field_XXXX: 'minecraft:<item>'}, stats, unmapped names."""
    lines = tiny.read_text(encoding='utf-8', errors='ignore').splitlines()
    items_cls = 'net/minecraft/world/item/Items'
    cur = None
    raw = []  # (intermediary field, official, named, desc)
    for ln in lines:
        ln = ln.rstrip('\r\n')
        p = ln.split('\t')
        if not p or not p[0] and len(p) < 2:
            continue
        if p[0] == 'c' and len(p) >= 4:
            cur = p[3]
        elif cur == items_cls and ln.startswith('\tf\t'):
            # \tf\t<official desc>\t<official>\t<intermediary>\t<named>
            if len(p) >= 6 and p[2] == 'Ldlp;':
                raw.append((p[4], p[3], p[5], p[2]))
    if not raw:
        raise SystemExit(f'no Item fields for {items_cls} in {tiny}')
    mapped = {}
    for inter, _off, named, _desc in raw:
        cand = FIELD_ITEM_ALIASES.get(named, named.lower())
        mapped[inter] = cand
    return mapped, raw


def load_items_json(path: Path):
    data = json.loads(path.read_text(encoding='utf-8'))
    if not isinstance(data, list) or not data:
        raise SystemExit(f'unexpected items.json shape: {path}')
    return [str(x['name']) for x in data]


def read_item_tags(jar: Path):
    tags = {}
    with zipfile.ZipFile(jar) as z:
        for n in z.namelist():
            if n.startswith('data/minecraft/tags/item/') and n.endswith('.json'):
                rel = n[len('data/minecraft/tags/item/'):-5]
                doc = json.loads(z.read(n))
                vals = doc.get('values', [])
                entries = []
                for v in vals:
                    if isinstance(v, str):
                        entries.append(v)
                    elif isinstance(v, dict):
                        entries.append(v.get('id', ''))
                tags[rel] = entries
    return tags


def resolve_tags(tags):
    """Recursively expand nested #tag refs. Returns (resolved, stats)."""
    resolved = {}
    stats = {'nested_missing': [], 'cycles': [], 'missing_tags': [], 'raw_entries': 0}

    def resolve(name, stack):
        if name in resolved:
            return resolved[name]
        if name in stack:
            stats['cycles'].append(name)
            return []
        stack = stack | {name}
        out = set()
        for v in tags.get(name, []):
            stats['raw_entries'] += 1
            if v.startswith('#'):
                ref = v[1:]
                ref_path = ref.split(':', 1)[1] if ':' in ref and ref.startswith('minecraft:') else ref
                if ref_path not in tags:
                    stats['nested_missing'].append((name, v))
                    continue
                out |= resolve(ref_path, stack)
            else:
                path = v.split(':', 1)[1] if ':' in v else v
                if ':' in v and not v.startswith('minecraft:'):
                    out.add(v)  # 非 minecraft 命名空间（core datapack 预期没有）
                else:
                    out.add('minecraft:' + path)
        resolved[name] = out
        return out

    for t in sorted(tags):
        resolve(t, frozenset())
    for t in sorted(tags):
        if not resolved[t]:
            stats['missing_tags'].append(t)
    return resolved, stats


def build_aliases(tags):
    aliases = {}
    for t in sorted(tags):
        if t.startswith('enchantable/'):
            suffix = t[len('enchantable/'):]
            aliases[suffix + '_enchantable'] = t
    for alias, target in SPECIAL_TAG_ALIASES.items():
        if target not in tags:
            raise SystemExit(f'alias target missing: {alias} -> {target}')
        aliases[alias] = target
    for alias in aliases:
        if alias in tags:
            raise SystemExit(f'alias collides with real tag: {alias}')
    return aliases


def validate_seeds(aliases, tags):
    """可选：对照 static-seeds.tsv 的 ItemTags(class_3489) 字段名，确认真实 tag + 别名覆盖。"""
    for p in STATIC_SEEDS_CANDIDATES:
        if not p.is_file():
            continue
        seeds = []
        for ln in p.read_text(encoding='utf-8').splitlines():
            parts = ln.split('\t')
            if len(parts) >= 4 and parts[0] == 'net/minecraft/class_3489' and parts[2] == 'tagkey':
                value = parts[3]
                if '|' in value:
                    reg, path = value.split('|', 1)
                    if reg == 'item':
                        seeds.append(path.lower())
        known = set(tags) | set(aliases)
        missing = sorted(set(seeds) - known)
        if missing:
            raise SystemExit(f'ItemTags seeds not covered by tags/aliases: {missing}')
        return len(seeds), str(p)
    return None, None


def cpp_quote(s: str) -> str:
    return '"' + s.replace('\\', '\\\\').replace('"', '\\"') + '"'


def render_cpp(jar: Path, jar_sha: str, tags, resolved, aliases, items_names):
    # 表 key 用完整 tag id（"minecraft:logs"），与 C ABI / TagKey.location() 一致。
    table = {}
    for t in sorted(tags):
        table['minecraft:' + t] = sorted(resolved[t])
    for alias, target in sorted(aliases.items()):
        table['minecraft:' + alias] = sorted(resolved[target])
    total_members = sum(len(v) for v in table.values())

    # dedup member arrays
    arrays = {}
    arr_order = []
    for t in sorted(table):
        key = tuple(table[t])
        if key not in arrays:
            arrays[key] = f'kItems{len(arr_order)}'
            arr_order.append(key)
    lines = []
    lines.append('// ============================================================================')
    lines.append('//  native/src/world/item_tags_data.cpp —— 由生成器产出，禁止手工修改。')
    lines.append('//  生成器：tools/codegen/gen-item-tags/gen_item_tags.py')
    lines.append(f'//  输入：{jar}（sha256={jar_sha[:16]}…）')
    lines.append(f'//  产物：{len(table)} 个 item tag（含 {len(aliases)} 个影子字段名别名）/{total_members} 条成员；')
    lines.append('//        nested 缺失 0 / 缺失 tag 0 / 环 0。')
    lines.append('//  语义：vanilla core datapack data/minecraft/tags/item/**.json 递归展开；')
    lines.append('//        只覆盖 minecraft 命名空间 item 标签，未知 tag/物品返回 0（不伪造）。')
    lines.append('// ============================================================================')
    lines.append('#include "item_tags.h"')
    lines.append('')
    lines.append('#include <cstring>')
    lines.append('')
    lines.append('namespace {')
    lines.append('')
    lines.append('struct ItemTagDef {')
    lines.append('    const char* id;')
    lines.append('    const char* const* items;')
    lines.append('    unsigned int count;')
    lines.append('};')
    lines.append('')
    for key in arr_order:
        name = arrays[key]
        lines.append(f'const char* const {name}[] = {{')
        members = list(key)
        for i in range(0, len(members), 3):
            chunk = ', '.join(cpp_quote(m) for m in members[i:i + 3])
            lines.append(f'    {chunk},')
        lines.append('};')
        lines.append('')
    lines.append('const ItemTagDef kTagDefs[] = {')
    for t in sorted(table):
        name = arrays[tuple(table[t])]
        lines.append(f'    {{{cpp_quote(t)}, {name}, {len(table[t])}u}},')
    lines.append('};')
    lines.append('')
    lines.append(f'constexpr unsigned int kTagCount = {len(table)}u;')
    lines.append('')
    lines.append('}  // namespace')
    lines.append('')
    lines.append('extern "C" uint32_t mc_item_tag_count(void) {')
    lines.append('    return kTagCount;')
    lines.append('}')
    lines.append('')
    lines.append('extern "C" int mc_item_tag_is_known(const char* tag_id) {')
    lines.append('    if (tag_id == nullptr) {')
    lines.append('        return 0;')
    lines.append('    }')
    lines.append('    unsigned int lo = 0;')
    lines.append('    unsigned int hi = kTagCount;')
    lines.append('    while (lo < hi) {')
    lines.append('        const unsigned int mid = lo + (hi - lo) / 2u;')
    lines.append('        const int c = std::strcmp(tag_id, kTagDefs[mid].id);')
    lines.append('        if (c == 0) {')
    lines.append('            return 1;')
    lines.append('        }')
    lines.append('        if (c < 0) {')
    lines.append('            hi = mid;')
    lines.append('        } else {')
    lines.append('            lo = mid + 1u;')
    lines.append('        }')
    lines.append('    }')
    lines.append('    return 0;')
    lines.append('}')
    lines.append('')
    lines.append('extern "C" int mc_item_tag_contains(const char* tag_id, const char* item_id) {')
    lines.append('    if (tag_id == nullptr || item_id == nullptr) {')
    lines.append('        return 0;')
    lines.append('    }')
    lines.append('    unsigned int lo = 0;')
    lines.append('    unsigned int hi = kTagCount;')
    lines.append('    const ItemTagDef* def = nullptr;')
    lines.append('    while (lo < hi) {')
    lines.append('        const unsigned int mid = lo + (hi - lo) / 2u;')
    lines.append('        const int c = std::strcmp(tag_id, kTagDefs[mid].id);')
    lines.append('        if (c == 0) {')
    lines.append('            def = &kTagDefs[mid];')
    lines.append('            break;')
    lines.append('        }')
    lines.append('        if (c < 0) {')
    lines.append('            hi = mid;')
    lines.append('        } else {')
    lines.append('            lo = mid + 1u;')
    lines.append('        }')
    lines.append('    }')
    lines.append('    if (def == nullptr || def->items == nullptr) {')
    lines.append('        return 0;')
    lines.append('    }')
    lines.append('    unsigned int ilo = 0;')
    lines.append('    unsigned int ihi = def->count;')
    lines.append('    while (ilo < ihi) {')
    lines.append('        const unsigned int imid = ilo + (ihi - ilo) / 2u;')
    lines.append('        const int c = std::strcmp(item_id, def->items[imid]);')
    lines.append('        if (c == 0) {')
    lines.append('            return 1;')
    lines.append('        }')
    lines.append('        if (c < 0) {')
    lines.append('            ihi = imid;')
    lines.append('        } else {')
    lines.append('            ilo = imid + 1u;')
    lines.append('        }')
    lines.append('    }')
    lines.append('    return 0;')
    lines.append('}')
    lines.append('')
    return '\n'.join(lines), {
        'tags': len(table), 'real_tags': len(tags), 'aliases': len(aliases),
        'members_total': total_members, 'arrays': len(arr_order),
    }


def render_java(jar_sha: str, items_sha: str, field_to_item, unmapped):
    lines = []
    lines.append('// ============================================================================')
    lines.append('//  ShadowItemNames.java —— 由生成器产出，禁止手工修改。')
    lines.append('//  生成器：tools/codegen/gen-item-tags/gen_item_tags.py')
    lines.append(f'//  输入：1.21.11 jar（sha256={jar_sha[:16]}…）+ items.json（sha256={items_sha[:16]}…）')
    lines.append('//        + mapping tiny（official↔intermediary↔named）。')
    lines.append('//  映射：Items(class_1802) 的 Item 字段（field_XXXX）→ "minecraft:<item>"，')
    lines.append(f'//        共 {len(field_to_item)} 个字段；未被映射的 {len(unmapped)} 个物品为铜类')
    lines.append('//        （copper_bars/chain/lantern 各 8 变体；1.21.11 的 Items 中不是 Item 字段）。')
    lines.append('//  用途：ShadowClassLoader 种子 Items 字段时登记 Item 对象 → 物品 id；')
    lines.append('//        ItemStack.is(TagKey) 经 RealShadowRuntime.shadowItemStackInTag 查真实 item tag。')
    lines.append('// ============================================================================')
    lines.append('package com.mcchajian.rt.mixin;')
    lines.append('')
    lines.append('public final class ShadowItemNames {')
    lines.append('    private ShadowItemNames() {')
    lines.append('    }')
    lines.append('')
    lines.append('    private static final java.util.Map<String, String> FIELD_TO_ITEM = buildFieldToItem();')
    lines.append('    private static final java.util.Map<String, String> ITEM_TO_FIELD = buildItemToField();')
    lines.append('')
    lines.append('    private static java.util.Map<String, String> buildFieldToItem() {')
    lines.append('        final java.util.Map<String, String> m = new java.util.HashMap<String, String>(2048);')
    for field, item in sorted(field_to_item.items()):
        lines.append(f'        m.put("{field}", "{item}");')
    lines.append('        return java.util.Collections.unmodifiableMap(m);')
    lines.append('    }')
    lines.append('')
    lines.append('    private static java.util.Map<String, String> buildItemToField() {')
    lines.append('        final java.util.Map<String, String> m = new java.util.HashMap<String, String>(2048);')
    lines.append('        for (final java.util.Map.Entry<String, String> e : FIELD_TO_ITEM.entrySet()) {')
    lines.append('            m.put(e.getValue(), e.getKey());')
    lines.append('        }')
    lines.append('        return java.util.Collections.unmodifiableMap(m);')
    lines.append('    }')
    lines.append('')
    lines.append('    /** Items 字段名（field_XXXX）→ 完整物品 id（"minecraft:oak_log"）；未知返回 null。 */')
    lines.append('    public static String itemForField(final String field) {')
    lines.append('        return field == null ? null : FIELD_TO_ITEM.get(field);')
    lines.append('    }')
    lines.append('')
    lines.append('    /** 完整物品 id → Items 字段名；未映射（如铜类/模组物品）返回 null。 */')
    lines.append('    public static String fieldForItem(final String item) {')
    lines.append('        return item == null ? null : ITEM_TO_FIELD.get(item);')
    lines.append('    }')
    lines.append('}')
    lines.append('')
    return '\n'.join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--client-jar', default=None)
    ap.add_argument('--items-json', default=None)
    ap.add_argument('--mapping', default=None)
    ap.add_argument('--out-cpp', default=str(DEFAULT_CPP))
    ap.add_argument('--out-java', default=str(DEFAULT_JAVA))
    ap.add_argument('--check', action='store_true', help='只校验现有产物是否与生成结果一致')
    args = ap.parse_args()

    jar = Path(args.client_jar) if args.client_jar else find_first(JAR_CANDIDATES, '1.21.11 client jar')
    items_json = Path(args.items_json) if args.items_json else find_first(ITEMS_JSON_CANDIDATES, 'items.json')
    mapping = Path(args.mapping) if args.mapping else find_first(MAPPING_CANDIDATES, 'mapping tiny')

    jar_sha = sha256(jar)
    items_sha = sha256(items_json)
    names = load_items_json(items_json)
    name_set = set(names)

    raw_map, raw_fields = parse_items_mapping(mapping)
    field_to_item = {}
    bad = []
    for inter, item in raw_map.items():
        if item not in name_set:
            bad.append((inter, item))
            continue
        field_to_item[inter] = 'minecraft:' + item
    if bad:
        raise SystemExit('Items fields map to unknown item names: ' + repr(bad[:10]))
    mapped_names = {v[len('minecraft:'):] for v in field_to_item.values()}
    unmapped = sorted(name_set - mapped_names)
    copper_unmapped = [n for n in unmapped if 'copper' in n and n.endswith(COPPER_SUFFIXES)]
    if len(copper_unmapped) != len(unmapped) or len(unmapped) != 24:
        raise SystemExit(f'unexpected unmapped items ({len(unmapped)}): {unmapped}')

    tags = read_item_tags(jar)
    resolved, stats = resolve_tags(tags)
    aliases = build_aliases(tags)
    seed_count, seed_path = validate_seeds(aliases, tags)

    # Validate every expanded member is a known item name (unknown entries are kept but reported).
    unknown = set()
    for t, members in resolved.items():
        for m in members:
            path = m.split(':', 1)[1] if ':' in m else m
            if m.startswith('minecraft:') and path not in name_set:
                unknown.add(m)
    if unknown:
        raise SystemExit(f'item tag entries not in items.json: {sorted(unknown)[:10]}')
    if stats['nested_missing'] or stats['cycles'] or stats['missing_tags']:
        raise SystemExit('tag resolution problems: ' + repr(stats)[:400])

    cpp, cpp_stats = render_cpp(jar, jar_sha, tags, resolved, aliases, names)
    java, = (render_java(jar_sha, items_sha, field_to_item, unmapped),)

    out_cpp = Path(args.out_cpp)
    out_java = Path(args.out_java)
    if args.check:
        ok = True
        for path, text in ((out_cpp, cpp), (out_java, java)):
            if not path.is_file() or path.read_text(encoding='utf-8') != text:
                print(f'OUT OF DATE: {path}')
                ok = False
        print('CHECK:', 'OK' if ok else 'STALE')
        return 0 if ok else 1
    out_cpp.parent.mkdir(parents=True, exist_ok=True)
    out_java.parent.mkdir(parents=True, exist_ok=True)
    out_cpp.write_text(cpp, encoding='utf-8', newline='\n')
    out_java.write_text(java, encoding='utf-8', newline='\n')
    print('wrote', out_cpp, cpp_stats)
    print('wrote', out_java, {'fields': len(field_to_item), 'unmapped_items': len(unmapped),
                              'unmapped': unmapped})
    print('item tags:', {'real': len(tags), 'aliases': len(aliases), 'table': cpp_stats['tags'],
                         'raw_entries': stats['raw_entries'], 'members_total': cpp_stats['members_total'],
                         'seeds_checked': seed_count})
    return 0


if __name__ == '__main__':
    sys.exit(main())
