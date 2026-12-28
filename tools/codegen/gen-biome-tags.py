#!/usr/bin/env python3
"""Generate java/rt/src/com/mcchajian/rt/command/builtin/BiomeTags.java from the
vanilla server jar's data/minecraft/tags/worldgen/biome/*.json (1.21.11).

Usage: python tools/codegen/gen-biome-tags.py [--jar PATH] [--out PATH]
Default jar: J:/MC-chajian/build/tmp/server-1.21.11.jar
The generated table is committed; runtime never reads the jar.
Tag references (#minecraft:...) are resolved transitively; members are deduped in order.
"""
from __future__ import annotations

import argparse
import json
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_JAR = Path('J:/MC-chajian/build/tmp/server-1.21.11.jar')
DEFAULT_OUT = ROOT / 'java/rt/src/com/mcchajian/rt/command/builtin/BiomeTags.java'


def load_raw(jar: Path) -> dict[str, list[str]]:
    raw: dict[str, list[str]] = {}
    with zipfile.ZipFile(jar) as z:
        for name in z.namelist():
            if not name.startswith('data/') or '/tags/worldgen/biome/' not in name:
                continue
            if not name.endswith('.json'):
                continue
            # data/<ns>/tags/worldgen/biome/<path>.json -> <ns>:<path>
            parts = name.split('/')
            ns = parts[1]
            tag_path = '/'.join(parts[5:])[:-5]
            values = json.loads(z.read(name)).get('values', [])
            raw[f'{ns}:{tag_path}'] = [v for v in values if isinstance(v, str)]
    return raw


def normalize(value: str) -> str:
    return value if ':' in value else f'minecraft:{value}'


def resolve(tag: str, raw: dict[str, list[str]], seen: set[str] | None = None) -> list[str]:
    seen = set() if seen is None else seen
    if tag in seen:
        return []
    seen.add(tag)
    out: list[str] = []
    for entry in raw.get(tag, []):
        if entry.startswith('#'):
            sub = normalize(entry[1:])
            for key in resolve(sub, raw, seen):
                if key not in out:
                    out.append(key)
        else:
            key = normalize(entry)
            if key not in out:
                out.append(key)
    return out


def escape(s: str) -> str:
    return s.replace('\\', '\\\\').replace('"', '\\"')


def generate(raw: dict[str, list[str]], jar: Path) -> str:
    resolved = {tag: resolve(tag, raw) for tag in sorted(raw)}
    lines = [
        'package com.mcchajian.rt.command.builtin;',
        '',
        'import java.util.ArrayList;',
        'import java.util.Collections;',
        'import java.util.LinkedHashMap;',
        'import java.util.List;',
        'import java.util.Map;',
        '',
        '/**',
        ' * 群系标签表（vanilla 1.21.11 data/minecraft/tags/worldgen/biome/*.json）。',
        ' *',
        ' * <p>由 {@code tools/codegen/gen-biome-tags.py} 从 vanilla server jar 生成并提交；运行时不依赖 jar。',
        f' * 共 {len(resolved)} 个 tag、{len({k for v in resolved.values() for k in v})} 个不同群系成员；'
        '所有 {@code #} 引用已在生成期递归展开并保序去重。',
        ' * 键为完整 tag id（如 {@code minecraft:is_forest}），值为群系 key 列表（如 {@code minecraft:forest}）。',
        ' */',
        'public final class BiomeTags {',
        '    private static final Map<String, List<String>> TAGS;',
        '',
        '    static {',
        '        final Map<String, List<String>> m = new LinkedHashMap<String, List<String>>();',
    ]
    for tag in sorted(resolved):
        members = resolved[tag]
        if not members:
            continue
        joined = ','.join(members)
        # keep generated lines readable: split long lists across string concatenations
        chunks = [joined[i:i + 96] for i in range(0, len(joined), 96)]
        if len(chunks) == 1:
            lines.append(f'        m.put("{escape(tag)}", split("{escape(chunks[0])}"));')
        else:
            lines.append(f'        m.put("{escape(tag)}", split(')
            for i, chunk in enumerate(chunks):
                tail = '));' if i == len(chunks) - 1 else ''
                lines.append(f'                "{escape(chunk)}"' + (' +' if not tail else tail))
    lines += [
        '        TAGS = Collections.unmodifiableMap(m);',
        '    }',
        '',
        '    private BiomeTags() {',
        '    }',
        '',
        '    private static List<String> split(final String csv) {',
        '        final List<String> out = new ArrayList<String>();',
        '        int start = 0;',
        '        while (start <= csv.length()) {',
        '            final int comma = csv.indexOf(\',\', start);',
        '            if (comma < 0) {',
        '                out.add(csv.substring(start));',
        '                break;',
        '            }',
        '            out.add(csv.substring(start, comma));',
        '            start = comma + 1;',
        '        }',
        '        return Collections.unmodifiableList(out);',
        '    }',
        '',
        '    /** 解析 tag 的群系成员（已递归展开 # 引用、保序去重）；未知 tag 返回空列表。 */',
        '    public static List<String> members(final String tagKey) {',
        '        if (tagKey == null) {',
        '            return Collections.emptyList();',
        '        }',
        '        final List<String> out = TAGS.get(tagKey);',
        '        return out == null ? Collections.emptyList() : out;',
        '    }',
        '',
        '    /** 已知 tag id（按字典序）。 */',
        '    public static List<String> tagKeys() {',
        '        return new ArrayList<String>(TAGS.keySet());',
        '    }',
        '',
        '    /** tag 数量（自测/诊断）。 */',
        '    public static int size() {',
        '        return TAGS.size();',
        '    }',
        '}',
        '',
    ]
    return '\n'.join(lines)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--jar', type=Path, default=DEFAULT_JAR)
    ap.add_argument('--out', type=Path, default=DEFAULT_OUT)
    args = ap.parse_args()
    raw = load_raw(args.jar)
    if not raw:
        raise SystemExit(f'no biome tags found in {args.jar}')
    text = generate(raw, args.jar)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(text, encoding='utf-8', newline='\n')
    print(f'wrote {args.out} ({len(raw)} tags, {len(text)} bytes)')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
