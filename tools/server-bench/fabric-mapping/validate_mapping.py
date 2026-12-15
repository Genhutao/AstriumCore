#!/usr/bin/env python3
"""Random-sample validation of the merged official <-> real Fabric intermediary <-> named
mapping and the emitted real-intermediary shadow tree.

For a deterministic random sample (seed default 20261215) this script checks, independently
of the generator:

* **classes** (server + client-only):
    - merged class line namespaces agree with the raw Fabric intermediary tiny
      (official -> intermediary) and with the Mojang ProGuard mapping (official -> named);
    - merged intermediary name is not invented (present in raw Fabric tiny, or the class
      is un-obfuscated: named == official);
    - server classes exist in the obfuscated server jar and the shadow tree contains the
      emitted class (binary name, or the documented sanitized source alias for anonymous
      `$1` nested classes);
    - client-only classes exist in the client jar and are (correctly) absent from the
      server tree.
* **methods**:
    - merged intermediary name equals raw Fabric tiny when Fabric lists the member;
    - otherwise it is an inherited override (an ancestor maps the same official name +
      descriptor to the same intermediary name) or an un-obfuscated member (named ==
      official); server-side unresolved count must be zero;
    - the obfuscated server jar declares the method with that descriptor;
    - the compiled shadow tree declares the method with the same intermediary name and
      descriptor (official descriptor remapped through the merged mapping).
* **fields**: same chain, including field descriptor equality against the server jar and
  the tree.

The full-population invariants (member-set agreement with the obfuscated server jar,
override model, unresolved policy) are produced by ``build_merged_mapping.py`` into the
merge report; this script embeds that summary and re-checks a random sample end to end.

Usage:
    python tools/server-bench/fabric-mapping/validate_mapping.py \
        --merged build/fabric-intermediary/mappings/fabric-1.21.11-official-intermediary-named.tiny \
        --fabric-tiny build/lead-recipe/intermediary-mappings.tiny \
        --proguard J:/MC-chajian/build/tmp/traffic/client-mappings-1.21.11.txt \
        --server-jar J:/MC-chajian/build/tmp/server-1.21.11.jar \
        --client-jar J:/MC-chajian/_testserver/cache/client_1.21.11.jar \
        --tree build/fabric-intermediary/classes-real-intermediary \
        --merge-report build/fabric-intermediary/mappings/merge-report.json \
        --out build/fabric-intermediary/mapping-sample-validation.json
"""

from __future__ import annotations

import argparse
import json
import random
import re
import sys
from collections import defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import jvmclass  # noqa: E402
import coverage  # noqa: E402

# --------------------------------------------------------------------------- parsers


def parse_merged_tiny(path: Path):
    classes = {}  # official -> {"inter":..., "named":...}
    fields = defaultdict(dict)   # official class -> {official field: (desc0, inter, named)}
    methods = defaultdict(dict)  # official class -> {(official name, desc0): (inter, named)}
    cur = None
    with path.open("r", encoding="utf-8") as fh:
        header = fh.readline().rstrip("\r\n").split("\t")
        assert header[:2] == ["tiny", "2"] and header[3:] == ["official", "intermediary", "named"], header
        for line in fh:
            p = line.rstrip("\r\n").split("\t")
            # class lines have no leading tab; member lines start with a TAB ("\tm\t...").
            if p and p[0] == "":
                p = p[1:]
            if not p or not p[0]:
                continue
            if p[0] == "c":
                cur = p[1]
                classes[cur] = {"inter": p[2], "named": p[3]}
            elif p[0] == "f" and cur is not None:
                desc0, off, inter, named = p[1], p[2], p[3], p[4]
                fields[cur][off] = (desc0, inter, named)
            elif p[0] == "m" and cur is not None:
                desc0, off, inter, named = p[1], p[2], p[3], p[4]
                methods[cur][(off, desc0)] = (inter, named)
    return classes, fields, methods


def parse_raw_fabric_tiny(path: Path):
    classes = {}  # official -> inter
    methods = defaultdict(dict)  # official class -> {(off, desc): inter}
    fields = defaultdict(dict)   # official class -> {off: inter}
    cur = None
    with path.open("r", encoding="utf-8") as fh:
        header = fh.readline().rstrip("\r\n").split("\t")
        assert header[:2] == ["tiny", "2"] and header[3:5] == ["official", "intermediary"], header
        for line in fh:
            p = line.rstrip("\r\n").split("\t")
            if not p:
                continue
            if p[0] == "c":
                cur = p[1].replace(".", "/")
                classes[cur] = p[2].replace(".", "/") or None
            elif p[0] == "" and cur is not None and len(p) >= 5:
                kind, desc, off, inter = p[1], p[2], p[3] or None, p[4] or None
                if kind == "m" and off and inter:
                    methods[cur][(off, desc)] = inter
                elif kind == "f" and off and inter:
                    fields[cur][off] = inter
    return classes, methods, fields


PRIM = {"void": "V", "boolean": "Z", "byte": "B", "char": "C", "short": "S", "int": "I",
        "long": "J", "float": "F", "double": "D"}


def java_type_to_desc(t: str) -> str:
    t = t.strip()
    dims = 0
    while t.endswith("[]"):
        t = t[:-2].strip()
        dims += 1
    # erase generics (keep raw type)
    out = []
    depth = 0
    for ch in t:
        if ch == "<":
            depth += 1
        elif ch == ">":
            depth -= 1
        elif depth == 0:
            out.append(ch)
    t = "".join(out).strip()
    if t in PRIM:
        d = PRIM[t]
    elif t in ("String",) or "." in t:
        d = "L" + t.replace(".", "/") + ";"
    else:
        d = "L" + t.replace(".", "/") + ";"
    return "[" * dims + d


def parse_proguard(path: Path):
    """(official class -> named class, (official class, official member name) -> [(named, desc)])"""
    cls = {}
    members = defaultdict(list)  # (official class, obf member name) -> [(named name, jvm desc)]
    cur_off = None
    in_members = False
    with path.open("r", encoding="utf-8", errors="replace") as fh:
        for raw in fh:
            line = raw.rstrip("\r\n")
            if not line or line.lstrip().startswith("#"):
                continue
            if not line[0].isspace():
                m = re.match(r"^([\w.$]+) -> ([\w.$]+):$", line)
                if m:
                    cur_off = m.group(2)
                    cls[cur_off] = m.group(1).replace(".", "/")
                    in_members = False
                else:
                    in_members = True
                continue
            if cur_off is None:
                continue
            s = line.strip()
            if "(" in s:
                # method: [lines:]ret name(args) -> obf
                m = re.match(r"^(?:\d+:\d+:)?(.+?)\s+([\w$<>.]+)\((.*)\)\s+->\s+(\S+)$", s)
                if not m:
                    continue
                ret, named, args, obf = m.group(1), m.group(2), m.group(3), m.group(4)
                params = []
                if args.strip():
                    depth = 0
                    cur = []
                    for ch in args:
                        if ch == "<":
                            depth += 1
                        elif ch == ">":
                            depth -= 1
                        if ch == "," and depth == 0:
                            params.append("".join(cur).strip())
                            cur = []
                        else:
                            cur.append(ch)
                    params.append("".join(cur).strip())
                desc = "(" + "".join(java_type_to_desc(p) for p in params) + ")" + java_type_to_desc(ret)
                members[(cur_off, obf)].append((named, desc))
            elif "->" in s and ":" not in s.split("->")[0]:
                # field: type name -> obf
                m = re.match(r"^(.+?)\s+([\w$]+)\s+->\s+(\S+)$", s)
                if m:
                    typ, named, obf = m.group(1), m.group(2), m.group(3)
                    members[(cur_off, obf)].append((named, java_type_to_desc(typ)))
    return cls, members


# --------------------------------------------------------------------------- helpers


def remap_desc(desc: str, inter_of: dict[str, str]) -> str:
    def repl(m):
        off = m.group(1)
        return "L" + inter_of.get(off, off) + ";"
    return re.sub(r"L([^;]+);", repl, desc)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--merged", required=True, type=Path)
    ap.add_argument("--fabric-tiny", required=True, type=Path)
    ap.add_argument("--proguard", required=True, type=Path)
    ap.add_argument("--server-jar", required=True, type=Path)
    ap.add_argument("--client-jar", type=Path, default=None)
    ap.add_argument("--tree", required=True, type=Path)
    ap.add_argument("--merge-report", type=Path, default=None)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--samples", type=int, default=40)
    ap.add_argument("--seed", type=int, default=20261215)
    args = ap.parse_args()

    rnd = random.Random(args.seed)
    m_classes, m_fields, m_methods = parse_merged_tiny(args.merged)
    raw_classes, raw_methods, raw_fields = parse_raw_fabric_tiny(args.fabric_tiny)
    pg_classes, pg_members = parse_proguard(args.proguard)
    server = jvmclass.read_jar_classes(args.server_jar)
    client = jvmclass.read_jar_classes(args.client_jar) if args.client_jar and args.client_jar.exists() else {}
    tree = coverage.load_tree(args.tree)
    tree_index = coverage.TreeIndex(tree)
    emitted = set(tree)
    alias_of = {}
    for off, info in m_classes.items():
        inter = info["inter"]
        a = coverage.mapping_alias(inter)
        if a != inter and a in emitted:
            alias_of[inter] = a

    # class name maps
    off2inter = {off: info["inter"] for off, info in m_classes.items()}
    off2named = {off: info["named"] for off, info in m_classes.items()}
    inter2emitted = {}
    for off, inter in off2inter.items():
        inter2emitted[inter] = inter if inter in emitted else alias_of.get(inter)

    # hierarchy from obfuscated server jar (official names)
    def ancestors(off):
        seen = set()
        stack = [off]
        while stack:
            c = stack.pop()
            info = server.get(c)
            if info is None:
                continue
            for p in ([info.super_name] if info.super_name else []) + list(info.interfaces):
                if p not in seen:
                    seen.add(p)
                    stack.append(p)
        return seen

    failures: list[str] = []
    report = {
        "schema": "astrium.fabric-mapping-validation.v1",
        "seed": args.seed,
        "inputs": {
            "merged": str(args.merged).replace("\\", "/"),
            "fabric_tiny": str(args.fabric_tiny).replace("\\", "/"),
            "proguard": str(args.proguard).replace("\\", "/"),
            "server_jar": str(args.server_jar).replace("\\", "/"),
            "client_jar": str(args.client_jar).replace("\\", "/") if args.client_jar else None,
            "tree": str(args.tree).replace("\\", "/"),
        },
        "samples": {"classes": [], "methods": [], "fields": []},
        "checks": {
            "classes": {"sampled": 0, "pass": 0, "fail": 0, "server": 0, "client_only": 0},
            "methods": {"sampled": 0, "pass": 0, "fail": 0, "raw_match": 0,
                        "override_inherited": 0, "unobfuscated": 0},
            "fields": {"sampled": 0, "pass": 0, "fail": 0, "raw_match": 0,
                       "unobfuscated": 0},
        },
    }

    # ---- class sample: all server classes + a sample of client-only classes
    # package-info pseudo-classes are synthetic metadata, not generated classes: skip them.
    def is_package_info(off):
        return off2named.get(off, "").split("$")[0].endswith("package-info")

    server_offs = [o for o in m_classes if o in server and not is_package_info(o)
                   and off2named[o].split("$")[0].startswith("net/minecraft/")]
    client_offs = [o for o in m_classes if o not in server and not off2named[o].split("$")[0].endswith("package-info")]
    sampled_offs = rnd.sample(server_offs, min(args.samples, len(server_offs)))
    sampled_offs += rnd.sample(client_offs, min(args.samples // 2 or 1, len(client_offs)))
    for off in sampled_offs:
        mc = m_classes[off]
        inter, named = mc["inter"], mc["named"]
        rec = {"official": off, "intermediary": inter, "named": named,
               "side": "server" if off in server else "client_only", "checks": []}
        c = report["checks"]["classes"]
        c["sampled"] += 1
        c[rec["side"]] += 1
        ok = True
        # 1. raw Fabric tiny agreement
        raw_inter = raw_classes.get(off)
        if raw_inter is not None:
            if raw_inter != inter:
                ok = False
                failures.append(f"class {off}: merged inter {inter} != raw Fabric tiny {raw_inter}")
                rec["checks"].append({"raw_tiny": "FAIL"})
            else:
                rec["checks"].append({"raw_tiny": "ok", "intermediary": inter})
        else:
            # not in Fabric tiny: must be un-obfuscated (named == official) or a non-minecraft class
            if named != off and not named.startswith("com/mojang/"):
                ok = False
                failures.append(f"class {off}: absent from raw Fabric tiny but named {named} != official")
                rec["checks"].append({"raw_tiny": "FAIL"})
            else:
                rec["checks"].append({"raw_tiny": "ok (un-obfuscated / not in Fabric tiny)"})
        # 2. ProGuard agreement
        pg_named = pg_classes.get(off)
        if pg_named is not None and pg_named != named:
            ok = False
            failures.append(f"class {off}: merged named {named} != proguard {pg_named}")
            rec["checks"].append({"proguard": "FAIL"})
        else:
            rec["checks"].append({"proguard": "ok" if pg_named else "n/a"})
        if rec["side"] == "server":
            # 3. server jar class exists with same declared member set (spot check)
            info = server.get(off)
            if info is None or info.name != off:
                ok = False
                failures.append(f"class {off}: missing from obfuscated server jar")
            # 4. tree class exists and declares all mapped members (names).
            #    Exception: enum-constant body classes (anonymous subclasses of a real enum)
            #    cannot extend a Java enum, so --enum-bridge-all prunes them intentionally.
            super_off = info.super_name if info is not None else None
            super_info = server.get(super_off) if super_off else None
            pruned_enum_body = (
                info is not None
                and (info.access & jvmclass.ACC_ENUM) != 0
                and not any(f.access & jvmclass.ACC_ENUM for f in info.fields)
                and super_info is not None
                and (super_info.access & jvmclass.ACC_ENUM) != 0
            )
            emitted_name = inter2emitted.get(inter)
            if pruned_enum_body:
                if emitted_name is not None:
                    ok = False
                    failures.append(f"enum-constant body class {off} ({inter}) should be pruned from tree")
                rec["checks"].append({"tree": "pruned enum-constant body (expected absent)"})
            elif emitted_name is None:
                ok = False
                failures.append(f"class {off}: emitted class for {inter} missing from tree")
            else:
                ti = tree[emitted_name]
                tree_fields = {f.name for f in ti.fields}
                tree_methods = {m.name for m in ti.methods}
                # synthetic members (lambdas, bridges, enum $VALUES/$values, switch maps) are
                # deliberately not part of the generated shadow tree: mods never call them.
                nonsyn_m = {(m.name, m.desc) for m in info.methods
                            if not (m.access & (jvmclass.ACC_SYNTHETIC | jvmclass.ACC_BRIDGE))}
                nonsyn_f = {(f.name, f.desc) for f in info.fields
                            if not (f.access & jvmclass.ACC_SYNTHETIC)}
                missing_f = [inter for foff, (fdesc, inter, named) in m_fields.get(off, {}).items()
                             if (foff, fdesc) in nonsyn_f and inter and inter not in tree_fields]
                missing_m = [v[0] for (moff, mdesc), v in m_methods.get(off, {}).items()
                             if (moff, mdesc) in nonsyn_m and v[0] and not v[0].startswith("<")
                             and v[0] not in tree_methods]
                if missing_f or missing_m:
                    ok = False
                    failures.append(f"class {off}: tree {emitted_name} missing members "
                                    f"fields={missing_f[:5]} methods={missing_m[:5]}")
                rec["checks"].append({"tree": "ok", "emitted": emitted_name,
                                      "fields": len(m_fields.get(off, {})),
                                      "methods": len(m_methods.get(off, {})),
                                      "non_synthetic_fields": len(nonsyn_f),
                                      "non_synthetic_methods": len(nonsyn_m)})
        else:
            # client-only: must be absent from server tree; present in client jar if given
            if inter in emitted or inter2emitted.get(inter) is not None:
                ok = False
                failures.append(f"client-only class {off} ({inter}) unexpectedly emitted in server tree")
            in_client = off in client
            if args.client_jar and args.client_jar.exists() and not in_client:
                ok = False
                failures.append(f"client-only class {off} not found in client jar")
            rec["checks"].append({"tree_absent": "ok", "client_jar": "ok" if in_client else "n/a"})
        rec["pass"] = ok
        c["pass" if ok else "fail"] += 1
        report["samples"]["classes"].append(rec)

    # ---- method sample: resolvable server methods (non-constructor)
    server_method_keys = []
    for off in server_offs:
        info = server[off]
        nonsyn_m = {(m.name, m.desc) for m in info.methods
                    if not (m.access & (jvmclass.ACC_SYNTHETIC | jvmclass.ACC_BRIDGE))}
        for (moff, desc0), (inter, named) in m_methods.get(off, {}).items():
            if moff in ("<init>", "<clinit>") or not inter or (moff, desc0) not in nonsyn_m:
                continue
            server_method_keys.append((off, moff, desc0, inter, named))
    for off, moff, desc0, inter, named in rnd.sample(server_method_keys, min(args.samples, len(server_method_keys))):
        rec = {"official_class": off, "official_name": moff, "desc0": desc0,
               "intermediary_class": off2inter[off], "intermediary_name": inter,
               "named": named, "checks": []}
        c = report["checks"]["methods"]
        c["sampled"] += 1
        ok = True
        # 1. Fabric tiny or rule
        raw_inter = raw_methods.get(off, {}).get((moff, desc0))
        if raw_inter is not None:
            c["raw_match"] += 1
            if raw_inter != inter:
                ok = False
                failures.append(f"method {off}#{moff}{desc0}: merged {inter} != raw Fabric {raw_inter}")
                rec["checks"].append({"raw_tiny": "FAIL"})
            else:
                rec["checks"].append({"raw_tiny": "ok"})
        else:
            # override inherited or un-obfuscated
            inherited = None
            for anc in sorted(ancestors(off)):
                am = m_methods.get(anc, {}).get((moff, desc0))
                if am is not None:
                    inherited = am[0]
                    break
            if inherited == inter:
                c["override_inherited"] += 1
                rec["checks"].append({"rule": "override_inherited", "ancestor_inter": inter})
            elif named == moff:
                c["unobfuscated"] += 1
                rec["checks"].append({"rule": "unobfuscated_kept"})
            else:
                ok = False
                failures.append(f"method {off}#{moff}{desc0}: absent from Fabric tiny, not an inherited override, "
                                f"named={named} != official; merged inter={inter}")
                rec["checks"].append({"rule": "FAIL"})
        # 2. server jar declares it
        info = server.get(off)
        if info is None or not any(m.name == moff and m.desc == desc0 for m in info.methods):
            ok = False
            failures.append(f"method {off}#{moff}{desc0}: not declared in obfuscated server jar")
        # 3. tree declares (name, remapped desc) on emitted class or ancestor (JVM resolution)
        emitted_name = inter2emitted.get(off2inter[off])
        expected_desc = remap_desc(desc0, off2inter)
        if emitted_name is None:
            ok = False
            failures.append(f"method {off}#{moff}{desc0}: owner class missing from tree")
        else:
            has_sig, _ = tree_index.has_method(emitted_name, inter, expected_desc)
            if not has_sig:
                ok = False
                failures.append(f"method {off}#{moff}{desc0}: tree {emitted_name} lacks {inter}{expected_desc}")
            rec["checks"].append({"tree": "ok" if has_sig else "FAIL", "tree_desc": expected_desc})
        rec["pass"] = ok
        c["pass" if ok else "fail"] += 1
        report["samples"]["methods"].append(rec)

    # ---- field sample
    server_field_keys = []
    for off in server_offs:
        info = server[off]
        nonsyn_f = {(f.name, f.desc) for f in info.fields
                    if not (f.access & jvmclass.ACC_SYNTHETIC)}
        for foff, (desc0, inter, named) in m_fields.get(off, {}).items():
            if not inter or (foff, desc0) not in nonsyn_f:
                continue
            server_field_keys.append((off, foff, desc0, inter, named))
    for off, foff, desc0, inter, named in rnd.sample(server_field_keys, min(args.samples, len(server_field_keys))):
        rec = {"official_class": off, "official_name": foff, "desc0": desc0,
               "intermediary_class": off2inter[off], "intermediary_name": inter,
               "named": named, "checks": []}
        c = report["checks"]["fields"]
        c["sampled"] += 1
        ok = True
        raw_inter = raw_fields.get(off, {}).get(foff)
        if raw_inter is not None:
            c["raw_match"] += 1
            if raw_inter != inter:
                ok = False
                failures.append(f"field {off}#{foff}{desc0}: merged {inter} != raw Fabric {raw_inter}")
                rec["checks"].append({"raw_tiny": "FAIL"})
            else:
                rec["checks"].append({"raw_tiny": "ok"})
        elif named == foff:
            c["unobfuscated"] += 1
            rec["checks"].append({"rule": "unobfuscated_kept"})
        else:
            # Fabric quirk: fields omitted from tiny keep the official name (never guessed)
            if inter == foff:
                rec["checks"].append({"rule": "fabric_quirk_official_name_kept"})
            else:
                ok = False
                failures.append(f"field {off}#{foff}{desc0}: absent from Fabric tiny, named={named} != official; "
                                f"merged inter={inter}")
                rec["checks"].append({"rule": "FAIL"})
        info = server.get(off)
        if info is None or not any(f.name == foff and f.desc == desc0 for f in info.fields):
            ok = False
            failures.append(f"field {off}#{foff}{desc0}: not declared in obfuscated server jar with that descriptor")
        emitted_name = inter2emitted.get(off2inter[off])
        expected_desc = remap_desc(desc0, off2inter)
        if emitted_name is None:
            ok = False
            failures.append(f"field {off}#{foff}{desc0}: owner class missing from tree")
        else:
            has_sig, _ = tree_index.has_field(emitted_name, inter, expected_desc)
            if not has_sig:
                ok = False
                failures.append(f"field {off}#{foff}{desc0}: tree {emitted_name} lacks {inter}:{expected_desc}")
            rec["checks"].append({"tree": "ok" if has_sig else "FAIL", "tree_desc": expected_desc})
        rec["pass"] = ok
        c["pass" if ok else "fail"] += 1
        report["samples"]["fields"].append(rec)

    # ---- embed full-population merge-report summary
    if args.merge_report and args.merge_report.exists():
        mr = json.loads(args.merge_report.read_text(encoding="utf-8"))
        om = mr.get("override_model_validation", {})
        report["full_population_merge_report"] = {
            "counts": mr.get("counts"),
            "server_classes": {k: (len(v) if isinstance(v, list) else v)
                               for k, v in mr.get("server_class_coverage", {}).items()},
            "members": {k: (len(v) if isinstance(v, list) else v)
                        for k, v in mr.get("members", {}).items() if k != "by_side"},
            "members_by_side": mr.get("members", {}).get("by_side"),
            "server_member_set_validation": {k: (len(v) if isinstance(v, list) else v)
                                             for k, v in mr.get("server_member_set_validation", {}).items()},
            "override_model_validation": {k: (len(v) if isinstance(v, list) else v) for k, v in om.items()},
            "unresolved_policy": mr.get("unresolved_policy"),
        }

    report["failures"] = failures
    report["result"] = "PASS" if not failures else "FAIL"
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(report, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")

    ch = report["checks"]
    print(f"classes: {ch['classes']['pass']}/{ch['classes']['sampled']} pass "
          f"(server={ch['classes']['server']}, client_only={ch['classes']['client_only']})")
    print(f"methods: {ch['methods']['pass']}/{ch['methods']['sampled']} pass "
          f"(raw={ch['methods']['raw_match']}, override_inherited={ch['methods']['override_inherited']}, "
          f"unobfuscated={ch['methods']['unobfuscated']})")
    print(f"fields:  {ch['fields']['pass']}/{ch['fields']['sampled']} pass "
          f"(raw={ch['fields']['raw_match']}, unobfuscated={ch['fields']['unobfuscated']})")
    for f in failures[:20]:
        print("FAIL:", f)
    print(f"result: {report['result']}  -> {args.out}")
    return 0 if not failures else 1


if __name__ == "__main__":
    sys.exit(main())
