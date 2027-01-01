#!/usr/bin/env python3
"""Generate java/rt/src/com/mcchajian/rt/command/builtin/EnchantmentCompatData.java
from the read-only reference enchantments_full.json and enchantment_tags.json.

Provenance: the reference file is the extracted 1.21.11 enchantment registry
(43 entries with supportedItemIds / maxLevel / exclusive conflicts).  The
generated Java table is only the compatibility/conflict subset consumed by
`/enchant`; it is embedded so the runtime never reads the reference tree at
run time and does not depend on `J:/MC-chajian`.

Usage:
  python3 tools/server-bench/gen_enchantment_data.py \
      --source J:/MC-chajian/reference/mcdata/enchantments_full.json \
      --out java/rt/src/com/mcchajian/rt/command/builtin/EnchantmentCompatData.java
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

from enchantment_conflicts import resolve_conflicts

TEMPLATE = '''package com.mcchajian.rt.command.builtin;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 附魔兼容性 / 互斥表 —— 由 {@code reference/mcdata/enchantments_full.json}
 * 的 1.21.11 附魔注册表数据生成（__COUNT__ 条附魔、supportedItemIds 与 exclusive_set
 * 冲突集），仅服务于 {@code /enchant} 的 vanilla 兼容性判定。
 *
 * <p>数据来源为真实游戏注册表导出（非手写猜测）：{@code supportedItemIds} 逐项列出
 * 可接受该附魔的物品 id；按附魔各自声明的 exclusiveSet 与标签成员展开互斥关系。
 * 生成脚本：{@code tools/server-bench/gen_enchantment_data.py}（勿手改本文件）。
 */
final class EnchantmentCompatData {

    private static final String[] KEYS = {
__KEYS__
    };

    private static final String[] SUPPORTED = {
__SUPPORTED__
    };

    private static final String[] CONFLICTS = {
__CONFLICTS__
    };

    private static final Map<String, Set<String>> SUPPORTED_BY_KEY = build(SUPPORTED);
    private static final Map<String, Set<String>> CONFLICTS_BY_KEY = build(CONFLICTS);

    private EnchantmentCompatData() {
    }

    private static Map<String, Set<String>> build(final String[] rows) {
        final Map<String, Set<String>> out = new HashMap<>();
        for (int i = 0; i < KEYS.length; i++) {
            final Set<String> values = new LinkedHashSet<>();
            final String row = rows[i];
            if (row != null && !row.isEmpty()) {
                for (final String part : row.split(",")) {
                    if (!part.isEmpty()) {
                        values.add(part);
                    }
                }
            }
            out.put(KEYS[i], Collections.unmodifiableSet(values));
        }
        return Collections.unmodifiableMap(out);
    }

    /** 规范 key（小写、无命名空间）。 */
    private static String keyOf(final String enchantmentName) {
        if (enchantmentName == null) {
            return "";
        }
        String key = enchantmentName.toLowerCase(Locale.ROOT);
        if (key.startsWith("minecraft:")) {
            key = key.substring("minecraft:".length());
        }
        return key;
    }

    /** 该附魔是否可作用于给定物品 id（小写、无命名空间，如 {@code diamond_sword}）。 */
    static boolean supports(final String enchantmentKey, final String itemId) {
        final Set<String> supported = SUPPORTED_BY_KEY.get(keyOf(enchantmentKey));
        return supported != null && supported.contains(itemId);
    }

    /** 两个附魔是否互斥（对称判定；数据表只读）。 */
    static boolean conflicts(final String firstKey, final String secondKey) {
        final String a = keyOf(firstKey);
        final String b = keyOf(secondKey);
        final Set<String> ca = CONFLICTS_BY_KEY.get(a);
        final Set<String> cb = CONFLICTS_BY_KEY.get(b);
        return (ca != null && ca.contains(b)) || (cb != null && cb.contains(a));
    }
}
'''


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--source', type=Path, required=True)
    ap.add_argument('--tags', type=Path, help='Defaults to enchantment_tags.json next to --source')
    ap.add_argument('--out', type=Path, required=True)
    args = ap.parse_args()
    data = json.loads(args.source.read_text(encoding='utf8'))
    if not isinstance(data, list) or len(data) != 43:
        raise SystemExit(f'expected 43 enchantment entries, got {len(data)}')
    entries = sorted(data, key=lambda e: e['name'])
    tags = args.tags or args.source.with_name('enchantment_tags.json')
    graph = resolve_conflicts(entries, json.loads(tags.read_text(encoding='utf8')))
    keys, supported, conflicts = [], [], []
    for e in entries:
        name = e['name']
        if not name or not name.isascii():
            raise SystemExit(f'bad enchantment name {name!r}')
        items = sorted(set(e.get('supportedItemIds') or []))
        if not items:
            raise SystemExit(f'{name}: empty supportedItemIds')
        conf = graph[name]
        keys.append(name)
        supported.append(','.join(items))
        conflicts.append(','.join(conf))

    def java_array(values: list[str]) -> str:
        return '\n'.join(f'            "{v}",' for v in values)

    text = (TEMPLATE
            .replace('__COUNT__', str(len(entries)))
            .replace('__KEYS__', java_array(keys))
            .replace('__SUPPORTED__', java_array(supported))
            .replace('__CONFLICTS__', java_array(conflicts)))
    args.out.write_text(text, encoding='utf8', newline='\n')
    print(f'wrote {args.out} ({len(keys)} enchantments, {len(text)} bytes)')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
