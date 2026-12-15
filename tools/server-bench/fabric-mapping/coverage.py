#!/usr/bin/env python3
"""Coverage of real Fabric intermediary references from heavy mod jars against the
generated real-intermediary shadow tree.

For every scanned mod jar (including Fabric nested jars under META-INF/jars/*.jar) we
collect from the bytecode constant pool:

* class references  -- every ``net/minecraft/class_*`` token (CONSTANT_Class entries,
  descriptors, signatures/generics);
* method references -- ``Methodref``/``InterfaceMethodref`` with a ``net/minecraft/`` owner;
* field references  -- ``Fieldref`` with a ``net/minecraft/`` owner.

Each unique reference is resolved against the compiled shadow tree:

* class  -> exact binary name in the tree, or the sanitized source alias
  (anonymous ``$1`` nested classes cannot be spelled in Java source, so the generator
  emits them as ``$_1``; the alias table records mapping-name -> emitted-name);
* member -> declared in the owner class or any superclass/interface of it (exact
  name+descriptor first, then name-only), which mirrors JVM resolution for the common
  inherited-member case.

The output separates server-side coverage (references whose class exists in the
server tree / full mapping) from client-only gaps (classes present in the complete
1.21.11 mapping but absent from the server jar), and writes an explicit uncovered list.

Usage:
    python tools/server-bench/fabric-mapping/coverage.py \
        --tree build/fabric-intermediary/classes-real-intermediary \
        --mapping build/fabric-intermediary/mappings/fabric-1.21.11-official-intermediary-named.tiny \
        --heavy-pack build/heavy-pack/jars \
        --out build/fabric-intermediary/coverage.json [--all]
"""

from __future__ import annotations

import argparse
import glob
import io
import json
import os
import re
import sys
import zipfile
from collections import Counter, defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import jvmclass  # noqa: E402

MOD_PATTERNS = [
    ("big-globe", "*Big Globe*.jar"),
    ("cc-tweaked", "*cc-tweaked*.jar"),
    ("farmers-delight", "*FarmersDelight*.jar"),
    ("fabric-api", "*fabric-api*.jar"),
]

# Methods inherited from JDK supertypes (Object / Enum / Iterable / Collection / Map / Iterator).
# The fabricated server shadow tree only declares the members present in the Fabric intermediary
# mapping; these names are resolved by the JVM from the JDK supertype at runtime (or by the real
# java.lang.Enum for bridged enums) and are therefore not gaps in the shadow tree.
JDK_METHOD_NAMES = {
    # java.lang.Object
    "getClass", "hashCode", "equals", "toString", "clone", "notify", "notifyAll", "wait",
    "finalize",
    # java.lang.Enum
    "ordinal", "name", "compareTo", "getDeclaringClass", "describeConstable", "valueOf", "values",
    # java.lang.Iterable / Iterator
    "iterator", "forEach", "spliterator", "hasNext", "next", "remove", "forEachRemaining",
    # java.util.Collection / List / Set / Map
    "size", "isEmpty", "contains", "containsAll", "add", "addAll", "removeAll", "retainAll",
    "clear", "toArray", "stream", "parallelStream", "removeIf", "get", "set", "indexOf",
    "lastIndexOf", "subList", "listIterator", "sort", "replaceAll", "containsKey",
    "containsValue", "put", "putAll", "getOrDefault", "putIfAbsent", "compute", "computeIfAbsent",
    "computeIfPresent", "merge", "replace", "keySet", "values", "entrySet", "of", "copyOf",
    "compare", "getFirst", "getLast", "addFirst", "addLast", "removeFirst", "removeLast",
    "reversed", "sequencedKeySet", "sequencedValues", "sequencedEntrySet",
    # java.util.function / Misc JDK interfaces commonly implemented
    "apply", "accept", "test", "get", "run", "call", "compareTo", "close", "hasNext",
}


def safe_ident(name: str) -> str:
    if not name:
        return "_"
    out = []
    for i, ch in enumerate(name):
        ok = ch.isalnum() or ch in "_$"
        if i == 0:
            out.append(ch if (ch.isalpha() or ch in "_$") else "_" + (ch if ok else "_"))
        else:
            out.append(ch if ok else "_")
    s = "".join(out)
    return s


def safe_class_chain(cls_part: str) -> list[str]:
    """Mirror MappingSet.safeClassNameChain (JLS 8.1 same-name-as-enclosing fix)."""
    segs = cls_part.split("$")
    out: list[str] = []
    for seg in segs:
        base = safe_ident(seg)
        cand = base
        n = 1
        while cand in out:
            cand = f"{base}_{n}"
            n += 1
        out.append(cand)
    return out


def mapping_alias(slash_name: str) -> str:
    """Mapping binary name -> emitted compiled binary name."""
    pkg, _, cls = slash_name.rpartition("/")
    chain = safe_class_chain(cls)
    emitted = "$".join(chain)
    return f"{pkg}/{emitted}" if pkg else emitted


def load_tree(classes_dir: Path):
    classes: dict[str, jvmclass.ClassInfo] = {}
    for root, _dirs, files in os.walk(classes_dir):
        for fn in files:
            if not fn.endswith(".class"):
                continue
            p = Path(root) / fn
            info = jvmclass.parse_class(p.read_bytes())
            classes[info.name] = info
    return classes


def load_mapping_classes(tiny: Path) -> set[str]:
    """Intermediary (namespace 1) class names from the merged 3-namespace tiny."""
    out: set[str] = set()
    with tiny.open("r", encoding="utf-8", errors="replace") as fh:
        for line in fh:
            if line.startswith("c\t"):
                parts = line.rstrip("\r\n").split("\t")
                if len(parts) >= 3 and parts[2]:
                    out.add(parts[2])
    return out


class TreeIndex:
    def __init__(self, classes: dict[str, jvmclass.ClassInfo]):
        self.classes = classes
        self.is_enum = {n for n, i in classes.items() if i.access & jvmclass.ACC_ENUM}
        self.methods: dict[str, dict[tuple[str, str], jvmclass.Member]] = {}
        self.method_names: dict[str, dict[str, jvmclass.Member]] = {}
        self.fields: dict[str, dict[tuple[str, str], jvmclass.Member]] = {}
        self.field_names: dict[str, dict[str, jvmclass.Member]] = {}
        for name, info in classes.items():
            self.methods[name] = {(m.name, m.desc): m for m in info.methods}
            self.method_names[name] = {m.name: m for m in info.methods}
            self.fields[name] = {(f.name, f.desc): f for f in info.fields}
            self.field_names[name] = {f.name: f for f in info.fields}
        self._anc_cache: dict[str, set[str]] = {}

    def ancestors(self, name: str) -> set[str]:
        cached = self._anc_cache.get(name)
        if cached is not None:
            return cached
        seen: set[str] = set()
        stack = [name]
        while stack:
            cur = stack.pop()
            info = self.classes.get(cur)
            if info is None:
                continue
            if info.super_name:
                if info.super_name not in seen:
                    seen.add(info.super_name)
                    stack.append(info.super_name)
            for im in info.interfaces:
                if im not in seen:
                    seen.add(im)
                    stack.append(im)
        self._anc_cache[name] = seen
        return seen

    def has_method(self, owner: str, name: str, desc: str) -> tuple[bool, bool]:
        """(exact name+desc anywhere in hierarchy, name only anywhere in hierarchy)."""
        exact = False
        by_name = False
        for cls in [owner] + sorted(self.ancestors(owner)):
            if (name, desc) in self.methods.get(cls, {}):
                exact = True
            if name in self.method_names.get(cls, {}):
                by_name = True
        return exact, by_name

    def has_field(self, owner: str, name: str, desc: str) -> tuple[bool, bool]:
        exact = False
        by_name = False
        for cls in [owner] + sorted(self.ancestors(owner)):
            if (name, desc) in self.fields.get(cls, {}):
                exact = True
            if name in self.field_names.get(cls, {}):
                by_name = True
        return exact, by_name


def iter_jar_classes(data: bytes, label: str, depth: int = 0):
    """Yield (class_name, ClassRefs) for every class in a jar, recursing into nested jars."""
    out = []
    with zipfile.ZipFile(io.BytesIO(data)) as zf:
        for entry in zf.namelist():
            if entry.endswith(".class"):
                raw = zf.read(entry)
                try:
                    out.append(jvmclass.parse_refs(raw))
                except Exception as exc:  # pragma: no cover - corrupt class in a mod jar
                    print(f"warning: skipping corrupt class {label}!{entry}: {exc}", file=sys.stderr)
            elif entry.endswith(".jar") and depth < 3 and entry.startswith("META-INF/jars/"):
                try:
                    out.extend(iter_jar_classes(zf.read(entry), f"{label}!{entry}", depth + 1))
                except Exception as exc:  # pragma: no cover
                    print(f"warning: skipping nested jar {label}!{entry}: {exc}", file=sys.stderr)
    return out


def scan_mod(jars: list[Path], index: TreeIndex, mapping_classes: set[str],
             alias_of: dict[str, str], emitted_names: set[str]):
    class_ref_counts: Counter[str] = Counter()
    method_ref_counts: Counter[tuple[str, str, str]] = Counter()
    ctor_ref_counts: Counter[tuple[str, str]] = Counter()
    field_ref_counts: Counter[tuple[str, str, str]] = Counter()
    source_jars = []
    classes_scanned = 0
    for jar in jars:
        data = jar.read_bytes()
        refs_list = iter_jar_classes(data, jar.name)
        classes_scanned += len(refs_list)
        source_jars.append({"file": jar.name, "bytes": len(data), "classes": len(refs_list)})
        for refs in refs_list:
            # class tokens: CONSTANT_Class entries + every class_* token in descriptors/signatures
            for tok in refs.class_consts:
                if tok.startswith("net/minecraft/class_"):
                    class_ref_counts[tok] += 1
            for tok in refs.class_tokens:
                if tok.startswith("net/minecraft/class_"):
                    class_ref_counts[tok] += 1
            for owner, name, desc in refs.method_refs:
                if not (owner and owner.startswith("net/minecraft/class_")):
                    continue
                if name == "<init>":
                    ctor_ref_counts[(owner, desc or "")] += 1
                else:
                    method_ref_counts[(owner, name, desc or "")] += 1
            for owner, name, desc in refs.field_refs:
                if owner and owner.startswith("net/minecraft/class_"):
                    field_ref_counts[(owner, name, desc or "")] += 1

    def resolve_owner(owner: str) -> tuple[bool, bool, str | None]:
        """(exact tree name hit, alias hit, resolved tree name)."""
        if owner in emitted_names:
            return True, False, owner
        alias = alias_of.get(owner)
        if alias and alias in emitted_names:
            return False, True, alias
        return False, False, None

    # ---- classes
    cls_exact = cls_alias = 0
    missing_classes: list[dict] = []
    for ref, count in sorted(class_ref_counts.items(), key=lambda kv: (-kv[1], kv[0])):
        exact, alias, _resolved = resolve_owner(ref)
        if exact:
            cls_exact += 1
        elif alias:
            cls_alias += 1
        else:
            reason = ("client-only (present in full 1.21.11 mapping, absent from server jar)"
                      if ref in mapping_classes else "unmapped (not in 1.21.11 intermediary mapping)")
            missing_classes.append({"class": ref, "refs": count, "reason": reason})

    # ---- methods
    m_sig = m_name = m_cls_missing = m_missing = 0
    missing_methods: list[dict] = []
    for (owner, name, desc), count in sorted(method_ref_counts.items(), key=lambda kv: (-kv[1], kv[0])):
        exact, alias, resolved = resolve_owner(owner)
        if resolved is None:
            m_cls_missing += 1
            m_missing += 1
            missing_methods.append({"owner": owner, "name": name, "desc": desc, "refs": count,
                                    "reason": "owner class absent from server tree"})
            continue
        has_sig, has_name = index.has_method(resolved, name, desc)
        if has_sig:
            m_sig += 1
        elif has_name:
            m_name += 1
        else:
            m_missing += 1
            if name in JDK_METHOD_NAMES:
                kind = "jdk_inherited"
                reason = ("JDK-inherited method (java.lang.Object / Enum / Iterable / Collection / "
                          "Map): not declared in the shadow tree; resolved by the JVM from the JDK "
                          "supertype at runtime")
            else:
                kind = "non_vanilla"
                reason = ("not a vanilla 1.21.11 member (Fabric API / mixin-injected or "
                          "mod-defined method; absent from the Fabric intermediary mapping and "
                          "from the real vanilla class)")
            missing_methods.append({"owner": owner, "name": name, "desc": desc, "refs": count,
                                    "kind": kind, "reason": reason})

    # ---- constructors (separate from methods: the tree only generates ()V plus internal
    #      (int)/(long) shadow constructors; mods call real parameterized constructors)
    c_exact = c_cls_missing = c_missing = 0
    missing_ctors: list[dict] = []
    for (owner, desc), count in sorted(ctor_ref_counts.items(), key=lambda kv: (-kv[1], kv[0])):
        exact, alias, resolved = resolve_owner(owner)
        if resolved is None:
            c_cls_missing += 1
            c_missing += 1
            missing_ctors.append({"owner": owner, "desc": desc, "refs": count,
                                  "reason": "owner class absent from server tree"})
            continue
        has_ctor = ("<init>", desc) in index.methods.get(resolved, {})
        if has_ctor:
            c_exact += 1
        else:
            c_missing += 1
            missing_ctors.append({
                "owner": owner, "desc": desc, "refs": count,
                "reason": "constructor signature not generated: the shadow tree only emits the "
                          "no-arg ()V constructor plus internal (int)/(long) shadow constructors; "
                          "real parameterized constructors are not part of the generated tree "
                          "(init-safe CompatStubs can inject placeholders; strict mode fails loudly)"})

    # ---- fields
    f_sig = f_name = f_cls_missing = f_missing = 0
    missing_fields: list[dict] = []
    for (owner, name, desc), count in sorted(field_ref_counts.items(), key=lambda kv: (-kv[1], kv[0])):
        exact, alias, resolved = resolve_owner(owner)
        if resolved is None:
            f_cls_missing += 1
            f_missing += 1
            missing_fields.append({"owner": owner, "name": name, "desc": desc, "refs": count,
                                   "reason": "owner class absent from server tree"})
            continue
        has_sig, has_name = index.has_field(resolved, name, desc)
        if has_sig:
            f_sig += 1
        elif has_name:
            f_name += 1
        else:
            f_missing += 1
            missing_fields.append({"owner": owner, "name": name, "desc": desc, "refs": count,
                                   "kind": "non_vanilla",
                                   "reason": "not a vanilla 1.21.11 field (mixin-added / "
                                             "mod-defined field; absent from the Fabric "
                                             "intermediary mapping and from the real vanilla class)"})

    mt = len(method_ref_counts)
    ctor_t = len(ctor_ref_counts)
    ft = len(field_ref_counts)
    ct = len(class_ref_counts)
    server_classes_total = ct - sum(1 for m in missing_classes if m["reason"].startswith("client-only"))
    m_jdk = sum(1 for x in missing_methods if x.get("kind") == "jdk_inherited")
    m_nonvanilla = sum(1 for x in missing_methods if x.get("kind") == "non_vanilla")
    server_mt = mt - m_cls_missing
    server_ft = ft - f_cls_missing
    return {
        "jars": source_jars,
        "classes_scanned": classes_scanned,
        "class_refs": {
            "unique": ct,
            "found_exact": cls_exact,
            "found_via_source_alias": cls_alias,
            "missing": len(missing_classes),
            "rate_exact": round(cls_exact / ct, 6) if ct else 1.0,
            "rate_including_alias": round((cls_exact + cls_alias) / ct, 6) if ct else 1.0,
            "server_side_unique": server_classes_total,
            "server_side_rate_exact": round(cls_exact / server_classes_total, 6) if server_classes_total else 1.0,
        },
        "method_refs": {
            "unique": mt,
            "found_exact_sig": m_sig,
            "found_name_only": m_name,
            "missing": m_missing,
            "missing_owner_class": m_cls_missing,
            "missing_on_existing_owner": {
                "total": m_missing - m_cls_missing,
                "jdk_inherited": m_jdk,
                "non_vanilla_fabric_or_mixin": m_nonvanilla,
            },
            "rate_exact_sig": round(m_sig / mt, 6) if mt else 1.0,
            "rate_name_only": round((m_sig + m_name) / mt, 6) if mt else 1.0,
            "rate_on_existing_owner": round(m_sig / server_mt, 6) if server_mt else 1.0,
        },
        "constructor_refs": {
            "unique": ctor_t,
            "found_exact_sig": c_exact,
            "missing": c_missing,
            "missing_owner_class": c_cls_missing,
            "rate_exact_sig": round(c_exact / ctor_t, 6) if ctor_t else 1.0,
            "rate_on_existing_owner": round(c_exact / (ctor_t - c_cls_missing), 6) if (ctor_t - c_cls_missing) else 1.0,
            "note": "parameterized constructors are a known generator gap; the tree only has "
                    "()V and internal (int)/(long) shadow constructors",
        },
        "field_refs": {
            "unique": ft,
            "found_exact_sig": f_sig,
            "found_name_only": f_name,
            "missing": f_missing,
            "missing_owner_class": f_cls_missing,
            "missing_on_existing_owner": {
                "total": f_missing - f_cls_missing,
                "jdk_inherited": 0,
                "non_vanilla_fabric_or_mixin": f_missing - f_cls_missing,
            },
            "rate_exact_sig": round(f_sig / ft, 6) if ft else 1.0,
            "rate_name_only": round((f_sig + f_name) / ft, 6) if ft else 1.0,
            "rate_on_existing_owner": round(f_sig / server_ft, 6) if server_ft else 1.0,
        },
        "server_side": {
            "note": "references whose owner class exists in the server tree (client-only owners excluded)",
            "class_refs": {
                "unique": server_classes_total,
                "found": cls_exact + cls_alias,
                "rate": round((cls_exact + cls_alias) / server_classes_total, 6) if server_classes_total else 1.0,
            },
            "method_refs": {
                "unique": server_mt,
                "found_exact_sig": m_sig,
                "found_name_only": m_name,
                "missing": m_missing - m_cls_missing,
                "rate_exact_sig": round(m_sig / server_mt, 6) if server_mt else 1.0,
                "rate_name_only": round((m_sig + m_name) / server_mt, 6) if server_mt else 1.0,
            },
            "constructor_refs": {
                "unique": ctor_t - c_cls_missing,
                "found_exact_sig": c_exact,
                "missing": c_missing - c_cls_missing,
                "rate_exact_sig": round(c_exact / (ctor_t - c_cls_missing), 6) if (ctor_t - c_cls_missing) else 1.0,
            },
            "field_refs": {
                "unique": server_ft,
                "found_exact_sig": f_sig,
                "found_name_only": f_name,
                "missing": f_missing - f_cls_missing,
                "rate_exact_sig": round(f_sig / server_ft, 6) if server_ft else 1.0,
                "rate_name_only": round((f_sig + f_name) / server_ft, 6) if server_ft else 1.0,
            },
        },
        "missing_classes": missing_classes[:200],
        "missing_methods": missing_methods[:200],
        "missing_constructors": missing_ctors[:200],
        "missing_fields": missing_fields[:200],
    }


def merge_aggregate(mods: dict, limit: int = 300):
    """Aggregate missing references by (owner/name) across all mods."""
    miss_cls: Counter[str] = Counter()
    miss_meth: Counter[tuple[str, str, str]] = Counter()
    miss_field: Counter[tuple[str, str, str]] = Counter()
    miss_ctor: Counter[tuple[str, str]] = Counter()
    tot = {"classes": 0, "class_found_exact": 0, "class_alias": 0,
           "methods": 0, "meth_sig": 0, "meth_name": 0,
           "fields": 0, "field_sig": 0, "field_name": 0}
    for m in mods.values():
        c = m["class_refs"]
        tot["classes"] += c["unique"]
        # unique sets can overlap between mods; aggregate missing items instead
    # rebuild unique missing across all mods from per-mod lists is capped; aggregate metrics are
    # summed per-mod below for rates, so keep a per-mod table + global missing top list.
    for m in mods.values():
        for item in m["missing_classes"]:
            miss_cls[item["class"]] += item["refs"]
        for item in m["missing_methods"]:
            miss_meth[(item["owner"], item["name"], item["desc"])] += item["refs"]
        for item in m["missing_fields"]:
            miss_field[(item["owner"], item["name"], item["desc"])] += item["refs"]
        for item in m["missing_constructors"]:
            miss_ctor[(item["owner"], item["desc"])] += item["refs"]
    return {
        "missing_classes_top": [{"class": k, "refs": v}
                                for k, v in sorted(miss_cls.items(), key=lambda kv: (-kv[1], kv[0]))[:limit]],
        "missing_methods_top": [{"owner": o, "name": n, "desc": d, "refs": v}
                                for (o, n, d), v in sorted(miss_meth.items(), key=lambda kv: (-kv[1], kv[0]))[:limit]],
        "missing_fields_top": [{"owner": o, "name": n, "desc": d, "refs": v}
                               for (o, n, d), v in sorted(miss_field.items(), key=lambda kv: (-kv[1], kv[0]))[:limit]],
        "missing_constructors_top": [{"owner": o, "desc": d, "refs": v}
                                      for (o, d), v in sorted(miss_ctor.items(), key=lambda kv: (-kv[1], kv[0]))[:limit]],
    }


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--tree", required=True, type=Path, help="compiled shadow tree directory")
    ap.add_argument("--mapping", required=True, type=Path, help="merged tiny (all 1.21.11 classes)")
    ap.add_argument("--heavy-pack", required=True, type=Path, help="directory of heavy-pack mod jars")
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--all", action="store_true", help="also scan every other jar in --heavy-pack")
    ap.add_argument("--limit", type=int, default=300)
    args = ap.parse_args()

    classes = load_tree(args.tree)
    index = TreeIndex(classes)
    emitted_names = set(classes)
    mapping_classes = load_mapping_classes(args.mapping)
    alias_of = {c: mapping_alias(c) for c in mapping_classes}
    # only keep aliases that actually differ and resolve to an emitted class
    alias_of = {k: v for k, v in alias_of.items() if v != k and v in emitted_names}

    generated_server = {c for c in mapping_classes if c in emitted_names or alias_of.get(c) in emitted_names}
    client_only = sorted(mapping_classes - generated_server)

    mods: dict[str, dict] = {}
    named_jars: set[Path] = set()
    for name, pattern in MOD_PATTERNS:
        jars = [Path(p) for p in sorted(glob.glob(str(args.heavy_pack / pattern)))]
        named_jars.update(jars)
        if not jars:
            print(f"warning: no jar matched {pattern} in {args.heavy_pack}", file=sys.stderr)
            continue
        mods[name] = scan_mod(jars, index, mapping_classes, alias_of, emitted_names)

    report = {
        "schema": "astrium.fabric-intermediary-coverage.v1",
        "generated_at": "2026-12-15",
        "tree": str(args.tree).replace("\\", "/"),
        "tree_stats": {
            "compiled_classes": len(classes),
            "methods_declared": sum(len(i.methods) for i in classes.values()),
            "fields_declared": sum(len(i.fields) for i in classes.values()),
        },
        "mapping": {
            "file": str(args.mapping).replace("\\", "/"),
            "mapping_classes_total": len(mapping_classes),
            "server_tree_classes": len(generated_server),
            "client_only_or_unindexed_classes": len(client_only),
            "client_only_note": "present in the complete Fabric 1.21.11 intermediary mapping but absent "
                                "from the Mojang server jar, so intentionally not generated in the "
                                "server shadow tree",
            "client_only_classes": client_only[: args.limit],
            "source_alias_count": len(alias_of),
            "source_alias_note": "anonymous nested classes cannot be spelled in Java source as "
                                 "`$1` (digit after $), so declarations/references use sanitized "
                                 "`_1`; the alias table maps mapping binary name -> emitted name",
            "source_alias_sample": dict(sorted(alias_of.items())[: 20]),
        },
        "mods": mods,
        "targets": {
            "server_side_class_ref_rate_target": 0.99,
        },
        "missing_aggregate": merge_aggregate(mods, args.limit),
    }

    if args.all:
        all_jars = [Path(p) for p in sorted(glob.glob(str(args.heavy_pack / "*.jar")))]
        extra = [p for p in all_jars if p not in named_jars]
        if extra:
            report["heavy_pack_all"] = scan_mod(extra, index, mapping_classes, alias_of, emitted_names)
            report["heavy_pack_all"]["note"] = "all remaining heavy-pack jars (the 4 named mods are excluded; their nested deps are already scanned in their own sections)"

    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(report, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")

    print(f"tree: {len(classes)} classes, {report['tree_stats']['methods_declared']} methods, "
          f"{report['tree_stats']['fields_declared']} fields")
    print(f"mapping: {len(mapping_classes)} classes total, {len(generated_server)} in server tree, "
          f"{len(client_only)} client-only/unindexed, {len(alias_of)} source aliases")
    for name, m in mods.items():
        c, me, f, cr = m["class_refs"], m["method_refs"], m["field_refs"], m["constructor_refs"]
        ss = m["server_side"]
        mk = me["missing_on_existing_owner"]
        fk = f["missing_on_existing_owner"]
        print(f"{name:16s} classes={m['classes_scanned']:5d}  class refs={c['unique']:4d} "
              f"server-side={ss['class_refs']['rate']*100:6.2f}% (all exact={c['rate_exact']*100:6.2f}%)  "
              f"server methods={ss['method_refs']['unique']:4d} sig={ss['method_refs']['rate_exact_sig']*100:6.2f}% "
              f"name={ss['method_refs']['rate_name_only']*100:6.2f}% "
              f"[missing: jdk={mk['jdk_inherited']} nonvanilla={mk['non_vanilla_fabric_or_mixin']}]  "
              f"server fields={ss['field_refs']['unique']:4d} sig={ss['field_refs']['rate_exact_sig']*100:6.2f}% "
              f"[missing nonvanilla={fk['non_vanilla_fabric_or_mixin']}]  "
              f"ctors={cr['unique']:3d} sig={cr['rate_on_existing_owner']*100:6.2f}%")
    if "heavy_pack_all" in report:
        m = report["heavy_pack_all"]
        c, me, f = m["class_refs"], m["method_refs"], m["field_refs"]
        print(f"{'heavy_pack_all':16s} classes={m['classes_scanned']:5d}  class refs={c['unique']:4d} "
              f"exact={c['rate_exact']*100:6.2f}% (+alias {c['rate_including_alias']*100:6.2f}%)  "
              f"method refs={me['unique']:4d} sig={me['rate_exact_sig']*100:6.2f}%  "
              f"field refs={f['unique']:4d} sig={f['rate_exact_sig']*100:6.2f}%")
    print(f"wrote {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
