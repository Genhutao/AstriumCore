#!/usr/bin/env python3
"""Generate net.minecraft.ShadowVanillaBlockSchemas (real 1.21.11 block-class property schema).

Why: shadow block *subclasses* (StairBlock / CropBlock / FlowerBlock / ...) are generated as
thin storage shells; their createBlockStateDefinition is a native dispatch stub (or absent),
so mod blocks built from vanilla block classes got an empty StateDefinition (1 state). The
schema of every vanilla block class is fixed (1166 blocks / 263 classes, zero conflicts in
BlockStateProperties declaration order) and is captured from the real server by
tools/server-bench/DumpBlockClasses.java (run against paper-1.21.11.jar).

Inputs:
  --dump   JSON from tools/server-bench/DumpBlockClasses.java (block name -> class + props/defaults)
  --tiny   fabric-1.21.11-official-intermediary-named.tiny (named -> intermediary / enum fields)
Output:
  java source (default: tools/codegen/gen-nms/extra-src/net/minecraft/ShadowVanillaBlockSchemas.java)

The shadow runtime compiles extra-src/net/minecraft/*.java together with the generated shadow
tree; for an incremental local rebuild compile just ShadowBlockItems.java +
ShadowVanillaBlockSchemas.java against build/fabric-r12z/classes-real-intermediary and copy the
resulting .class files into that directory.
"""
from __future__ import annotations

import argparse
import json
import re
from collections import defaultdict
from pathlib import Path


def parse_tiny(path: Path):
    """Return (class_named -> intermediary, {enum class named: {const named: inter field}})."""
    cls_map = {}
    fields = defaultdict(dict)
    cur = None
    for line in path.read_text(encoding='utf-8').splitlines():
        if line.startswith('c\t'):
            p = line.split('\t')
            if len(p) >= 4:
                cur = p[3]
                cls_map[cur] = p[2]
                # nested class named uses $; intermediary uses $ too (class_2690)
        elif line.startswith('\tf\t') and cur is not None:
            p = line.split('\t')
            if len(p) >= 6:
                fields[cur][p[5]] = p[4]
    return cls_map, fields


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dump', type=Path,
                    default=Path('build/tmp/lead15/block_classes.json'))
    ap.add_argument('--tiny', type=Path,
                    default=Path('build/fabric-r12z/mappings/fabric-1.21.11-official-intermediary-named.tiny'))
    ap.add_argument('--out', type=Path,
                    default=Path('tools/codegen/gen-nms/extra-src/net/minecraft/ShadowVanillaBlockSchemas.java'))
    args = ap.parse_args()
    dump = json.loads(args.dump.read_text(encoding='utf-8'))
    cls_map, fields = parse_tiny(args.tiny)

    # class named -> schema; verify unique
    by_cls = defaultdict(list)
    for block, info in dump.items():
        by_cls[info['cls']].append((block, info))
    schemas = {}
    conflicts = 0
    for cls, entries in by_cls.items():
        sigs = set()
        for _, info in entries:
            sig = json.dumps(info['props'], sort_keys=True)
            sigs.add(sig)
        if len(sigs) > 1:
            conflicts += 1
            print('CONFLICT', cls, len(sigs))
        schemas[cls] = entries[0][1]['props']
    print(f'classes={len(schemas)} conflicts={conflicts} block entries={len(dump)}')

    # resolve mappings
    missing_cls = []
    missing_enum = []
    out_entries = []
    def inter_class(named: str):
        key = named.replace('.', '/')
        v = cls_map.get(key)
        return v.replace('/', '.') if v is not None else None

    for cls in sorted(schemas):
        # Base Block: vanilla instances have no properties, but mod subclasses of Block
        # define their own createBlockStateDefinition -> must not match an empty base schema.
        if cls == 'net.minecraft.world.level.block.Block':
            continue
        iname = inter_class(cls)
        if iname is None:
            missing_cls.append(cls)
            continue
        props = schemas[cls]
        specs = []
        ok = True
        for p in props:
            kind = p['kind']
            if kind == 'bool':
                specs.append(('bool', p['name'], 0, 0, None, None, p['default']))
            elif kind == 'int':
                specs.append(('int', p['name'], int(p['min']), int(p['max']), None, None,
                              p['default']))
            elif kind == 'enum':
                ec = p['enum']
                # anonymous enum constant subclass (e.g. Direction$Axis$1) -> real enum parent
                base_ec = re.sub(r'\$\d+$', '', ec)
                ein = inter_class(base_ec)
                if ein is None:
                    missing_enum.append(ec)
                    ok = False
                    break
                consts = []
                for v in p['values']:
                    f = fields.get(base_ec.replace('.', '/'), {}).get(v['const'])
                    if f is None:
                        missing_enum.append(f'{ec}#{v["const"]}')
                        ok = False
                        break
                    consts.append(f)
                if not ok:
                    break
                specs.append(('enum', p['name'], 0, 0, ein, consts, p['default']))
            else:
                print('UNSUPPORTED kind', kind, cls, p['name'])
                ok = False
                break
        if ok:
            out_entries.append((iname, specs))
    if missing_cls or missing_enum:
        print('missing classes:', missing_cls[:10], 'missing enum:', missing_enum[:10])

    # 第 133 轮：blockIndex（blocks.json 名序 = 名序，与 C++ mc_reg_* 的 block_index 一致）
    # → 真实方块类的 schema。静态种子 Blocks.* 是基类 class_2248 壳（非 StairBlock 等子类），
    # 仅按类名查找会漏掉属性 schema；按 blockIndex 回退即可覆盖全部原版方块。
    out_inames = {e[0] for e in out_entries}
    by_index = []
    for bi, block_name in enumerate(sorted(dump)):
        iname = inter_class(dump[block_name]['cls'])
        if iname is not None and iname in out_inames:
            by_index.append((bi, iname))

    lines = []
    A = lines.append
    A('package net.minecraft;')
    A('')
    A('// Generated by tools/server-bench/gen_shadow_block_schemas.py — DO NOT EDIT.')
    A('// Real 1.21.11 block-class property schemas (263 classes / 1166 blocks, unique per class);')
    A('// used by ShadowBlockItems when a shadow block subclass never ran createBlockStateDefinition.')
    A('final class ShadowVanillaBlockSchemas {')
    A('    private ShadowVanillaBlockSchemas() {}')
    A('')
    A('    private static final class Spec {')
    A('        final int kind;        // 0=bool 1=int 2=enum')
    A('        final String name;')
    A('        final int min;')
    A('        final int max;')
    A('        final String enumCls;  // intermediary class name for enum')
    A('        final String[] consts; // intermediary enum field names (same order as values)')
    A('        final String def;      // serialized default value')
    A('        Spec(int kind, String name, int min, int max, String enumCls, String[] consts, String def) {')
    A('            this.kind = kind; this.name = name; this.min = min; this.max = max;')
    A('            this.enumCls = enumCls; this.consts = consts; this.def = def;')
    A('        }')
    A('    }')
    A('')
    A('    private static final java.util.Map<String, Spec[]> BY_CLASS = new java.util.HashMap<>();')
    A('    /** 第 133 轮：blockIndex（名序）→ 真实方块类别 schema（基类壳回退）。 */')
    A('    private static final java.util.Map<Integer, String> BY_INDEX = new java.util.HashMap<>();')
    A('    static {')
    for iname, specs in out_entries:
        A(f'        BY_CLASS.put("{iname}", new Spec[]{{')
        for kind, name, mn, mx, ein, consts, dv in specs:
            if kind == 'bool':
                A(f'            new Spec(0, "{name}", 0, 0, null, null, "{dv}"),')
            elif kind == 'int':
                A(f'            new Spec(1, "{name}", {mn}, {mx}, null, null, "{dv}"),')
            else:
                cs = ', '.join(f'"{c}"' for c in consts)
                A(f'            new Spec(2, "{name}", 0, 0, "{ein}", new String[]{{{cs}}}, "{dv}"),')
        A('        });')
    for bi, iname in by_index:
        A(f'        BY_INDEX.put({bi}, "{iname}");')
    A('    }')
    A('')
    A('    static Spec[] find(final class_2248 owner) {')
    A('        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {')
    A('            final Spec[] s = BY_CLASS.get(c.getName());')
    A('            if (s != null) return s;')
    A('        }')
    A('        try {')
    A('            final int bi = owner.shadowBlockIndex();')
    A('            if (bi >= 0) {')
    A('                final String cn = BY_INDEX.get(Integer.valueOf(bi));')
    A('                if (cn != null) {')
    A('                    final Spec[] s = BY_CLASS.get(cn);')
    A('                    if (s != null) return s;')
    A('                }')
    A('            }')
    A('        } catch (final Throwable ignored) {')
    A('        }')
    A('        return null;')
    A('    }')
    A('')
    A('    /**')
    A('     * 第 133 轮：真实方块类静态 Property 字段（通常来自 BlockStateProperties 单例）。')
    A('     * 模组按 StairBlock.FACING 等静态字段建状态；StateHolder 以 Property 身份/equals')
    A('     * 匹配，schema 必须复用同一实例，否则 hasProperty 为 false 报 Missing property。')
    A('     */')
    A('    private static class_2769 canonicalProperty(final class_2248 owner, final String propName) {')
    A('        Class<?> schemaClass = null;')
    A('        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {')
    A('            if (BY_CLASS.containsKey(c.getName())) { schemaClass = c; break; }')
    A('        }')
    A('        if (schemaClass == null) {')
    A('            try {')
    A('                final int bi = owner.shadowBlockIndex();')
    A('                final String cn = BY_INDEX.get(Integer.valueOf(bi));')
    A('                if (cn != null) {')
    A('                    final ClassLoader[] loaders = { owner.getClass().getClassLoader(),')
    A('                        ShadowVanillaBlockSchemas.class.getClassLoader(),')
    A('                        Thread.currentThread().getContextClassLoader() };')
    A('                    for (final ClassLoader cl : loaders) {')
    A('                        if (cl == null) continue;')
    A('                        try { schemaClass = Class.forName(cn, false, cl); break; }')
    A('                        catch (final ClassNotFoundException ignored) { }')
    A('                    }')
    A('                }')
    A('            } catch (final Throwable ignored) { }')
    A('        }')
    A('        if (schemaClass == null) return null;')
    A('        for (Class<?> c = schemaClass; c != null; c = c.getSuperclass()) {')
    A('            if (!c.getName().startsWith("net.minecraft.")) break;')
    A('            for (final java.lang.reflect.Field f : c.getDeclaredFields()) {')
    A('                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;')
    A('                if (!class_2769.class.isAssignableFrom(f.getType())) continue;')
    A('                try {')
    A('                    f.setAccessible(true);')
    A('                    final Object v = f.get(null);')
    A('                    if (v instanceof class_2769<?> p && propName.equals(p.method_11899())) {')
    A('                        return p;')
    A('                    }')
    A('                } catch (final Throwable ignored) { }')
    A('            }')
    A('        }')
    A('        return null;')
    A('    }')
    A('')
    A('    /** Add one schema property: canonical-only kinds (3/4/5) only use real static fields. */')
    A('    private static boolean addSpec(final class_2248 owner, final class_2689.class_2690 builder, final Spec p) {')
    A('        final class_2769 canonical = canonicalProperty(owner, p.name);')
    A('        if (canonical != null) {')
    A('            builder.method_11667(new class_2769[]{canonical});')
    A('            return true;')
    A('        }')
    A('        if (p.kind >= 3) return false;')
    A('        if (p.kind == 0) {')
    A('            builder.method_11667(new class_2769[]{new class_2746(p.name)});')
    A('        } else if (p.kind == 1) {')
    A('            builder.method_11667(new class_2769[]{new class_2758(p.name, p.min, p.max)});')
    A('        } else {')
    A('            final Class<?> ec = enumClass(owner, p.enumCls);')
    A('            if (ec == null) {')
    A('                throw new IllegalStateException("missing shadow enum class " + p.enumCls')
    A('                        + " for " + owner.getClass().getName());')
    A('            }')
    A('            final Enum[] vals = enumConstants(ec, p.consts);')
    A('            builder.method_11667(new class_2769[]{class_2754.method_11849(p.name, ec, vals)});')
    A('        }')
    A('        return true;')
    A('    }')
    A('')
    A('    /** Add the real vanilla properties of the nearest schema-bearing class to the builder. */')
    A('    static boolean apply(final class_2248 owner, final class_2689.class_2690 builder) {')
    A('        final Spec[] s = find(owner);')
    A('        if (s == null) return false;')
    A('        for (final Spec p : s) {')
    A('            addSpec(owner, builder, p);')
    A('        }')
    A('        return true;')
    A('    }')
    A('')
    A('    /** 第 133 轮：补齐 builder 中缺失的父类/原版属性（不覆盖 mod 已添加属性，不抛重复）。 */')
    A('    static boolean mergeMissing(final class_2248 owner, final class_2689.class_2690 builder) {')
    A('        final Spec[] s = find(owner);')
    A('        if (s == null) return false;')
    A('        boolean any = false;')
    A('        for (final Spec p : s) {')
    A('            if (builder.field_12319.containsKey(p.name)) continue;')
    A('            if (addSpec(owner, builder, p)) any = true;')
    A('        }')
    A('        return any;')
    A('    }')
    A('')
    A('    /** Pick the state whose properties equal the real vanilla default values. */')
    A('    static class_2680 pickDefault(final class_2248 owner, final class_2689 def) {')
    A('        final Spec[] s = find(owner);')
    A('        if (s == null || def.field_12315 == null || s.length == 0) return null;')
    A('        for (final Object o : def.field_12315) {')
    A('            if (!(o instanceof class_2680)) continue;')
    A('            final class_2680 st = (class_2680) o;')
    A('            boolean ok = true;')
    A('            for (final Spec p : s) {')
    A('                if (p.def == null || p.def.isEmpty()) continue;')
    A('                final class_2769 prop = def.method_11663(p.name);')
    A('                if (prop == null) continue;')
    A('                final Object v = st.method_11654(prop);')
    A('                final String ser = (String) prop.method_11901((Comparable) v);')
    A('                if (!p.def.equals(ser)) { ok = false; break; }')
    A('            }')
    A('            if (ok) return st;')
    A('        }')
    A('        return null;')
    A('    }')
    A('')
    A('    private static Class<?> enumClass(final class_2248 owner, final String intermediary) {')
    A('        final ClassLoader[] loaders = {')
    A('            owner.getClass().getClassLoader(),')
    A('            ShadowVanillaBlockSchemas.class.getClassLoader(),')
    A('            Thread.currentThread().getContextClassLoader(),')
    A('            ClassLoader.getSystemClassLoader(),')
    A('        };')
    A('        for (final ClassLoader cl : loaders) {')
    A('            if (cl == null) continue;')
    A('            try { return Class.forName(intermediary, false, cl); } catch (final ClassNotFoundException ignored) { }')
    A('        }')
    A('        return null;')
    A('    }')
    A('')
    A('    private static Enum[] enumConstants(final Class<?> ec, final String[] fieldNames) {')
    A('        final Enum[] out = new Enum[fieldNames.length];')
    A('        for (int i = 0; i < fieldNames.length; i++) {')
    A('            try {')
    A('                out[i] = (Enum) ec.getField(fieldNames[i]).get(null);')
    A('            } catch (final ReflectiveOperationException e) {')
    A('                throw new IllegalStateException("missing enum constant " + ec.getName() + "." + fieldNames[i], e);')
    A('            }')
    A('        }')
    A('        return out;')
    A('    }')
    A('}')
    args.out.write_bytes(('\n'.join(lines) + '\n').encode('utf-8'))
    print(f'wrote {args.out} ({len(out_entries)} classes, {len(lines)} lines)')


if __name__ == '__main__':
    main()
