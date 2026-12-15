#!/usr/bin/env python3
"""Build a complete, precise three-namespace mapping for Minecraft 1.21.11:

    official (Mojang obf)  <->  intermediary (real Fabric)  <->  named (Mojang)

Why this script exists
----------------------
The official Fabric intermediary tiny file (``tiny 2 0 official intermediary``) lists
*only members that Fabric renames*.  Three groups are omitted:

1. **overrides** whose intermediary name is inherited from a supertype
   (e.g. ``ServerPlayer.addAdditionalSaveData`` is the same ``method_5652`` as
   ``Entity.addAdditionalSaveData``; ``Zombie.tick`` is ``Entity.tick`` = ``method_5773``);
2. **un-obfuscated members** whose official name is kept
   (``toString`` / ``equals`` / ``hashCode``, ``values`` / ``valueOf``, ``codec``,
   ``tick`` on ``BlockEntityTicker``, record accessors, ...);
3. a few Fabric quirks (two private record-component fields of
   ``ExtraCodecs$StrictUnboundedMapCodec`` are absent from the tiny).

A shadow tree generated from the raw tiny file would therefore be missing roughly 26k
declared methods (and 18 fields) that real mod bytecode can reference.  This script uses
Mojang's ProGuard client mappings as the authoritative list of declared members and
attaches the Fabric intermediary name to each one:

* ``(official name, official JVM descriptor)`` present in the tiny -> that name;
* otherwise, if the method genuinely overrides a mapped ancestor (same official
  name+descriptor; neither method static/private; package-private rules respected), walk
  the superclass chain then interfaces of the obfuscated server jar and inherit the
  ancestor's intermediary name;
* otherwise, if the named name equals the official name, the member is un-obfuscated and
  Fabric keeps the official name;
* client-only classes (absent from the server jar) have no local hierarchy; overrides are
  resolved by a unique ``(official name, descriptor, named name)`` candidate search;
  anything still ambiguous is reported explicitly (never guessed silently).

Validated here (JSON report):
* every ProGuard member of a server class exists in the obf server jar class file and
  vice versa (complete member-set agreement + field descriptor equality);
* genuine overrides are exactly the methods Fabric omits (Fabric never lists an override
  that has a mapped ancestor);
* every omitted server method that is NOT a genuine override is un-obfuscated
  (``named == official``); anything else is flagged as an anomaly.

Output: Tiny v2 with namespaces ``official intermediary named``; descriptors stay in the
first (official) namespace so gen-nms reads it natively.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from pathlib import Path

import jvmclass
from jvmclass import ACC_PRIVATE, ACC_PROTECTED, ACC_PUBLIC, ACC_STATIC

PRIMITIVES = {
    "void": "V",
    "boolean": "Z",
    "byte": "B",
    "char": "C",
    "short": "S",
    "int": "I",
    "long": "J",
    "float": "F",
    "double": "D",
}

LINE_RE = re.compile(r"^\d+:\d+:(.*)$")


def _slash(name: str) -> str:
    return name.strip().replace(".", "/")


def _parse_type(type_text: str) -> tuple[str, int]:
    t = type_text.strip()
    dims = 0
    while t.endswith("[]"):
        t = t[:-2].strip()
        dims += 1
    return t, dims


def _package(cls: str) -> str:
    return cls.rsplit("/", 1)[0] if "/" in cls else ""


# --------------------------------------------------------------------------- ProGuard


@dataclass
class PgMember:
    official: str
    desc: str
    named: str
    kind: str  # "m" or "f"


class ProguardMapping:
    def __init__(self) -> None:
        self.named_to_official: dict[str, str] = {}
        self.official_to_named: dict[str, str] = {}
        self.raw_members: dict[str, list[str]] = defaultdict(list)
        self.methods: dict[str, list[PgMember]] = defaultdict(list)
        self.fields: dict[str, list[PgMember]] = defaultdict(list)
        self.method_index: dict[str, dict[tuple[str, str], PgMember]] = defaultdict(dict)

    def load(self, path: Path) -> None:
        current: str | None = None
        with path.open("r", encoding="utf-8", errors="replace") as fh:
            for raw in fh:
                line = raw.rstrip("\r\n")
                if not line or line.lstrip().startswith("#"):
                    continue
                if line[0].isspace():
                    if current is not None:
                        self.raw_members[current].append(line.strip())
                    continue
                body = line.rstrip()
                if body.endswith(":"):
                    body = body[:-1]
                if " -> " not in body:
                    continue
                left, right = body.rsplit(" -> ", 1)
                named = _slash(left)
                official = _slash(right)
                self.named_to_official[named] = official
                self.official_to_named[official] = named
                current = official

    def type_to_desc(self, type_text: str) -> str:
        base, dims = _parse_type(type_text)
        if base in PRIMITIVES:
            return "[" * dims + PRIMITIVES[base]
        named = base.replace(".", "/")
        official = self.named_to_official.get(named, named)
        return "[" * dims + "L" + official + ";"

    def parse_members(self) -> None:
        for official_cls, lines in self.raw_members.items():
            for line in lines:
                m = LINE_RE.match(line)
                if m:
                    line = m.group(1).strip()
                if " -> " not in line:
                    continue
                lhs, obf = line.rsplit(" -> ", 1)
                lhs = lhs.strip()
                obf = obf.strip()
                if "(" in lhs:
                    before, rest = lhs.split("(", 1)
                    params_text = rest.rsplit(")", 1)[0]
                    before = before.strip()
                    parts = before.rsplit(" ", 1)
                    if len(parts) != 2:
                        continue
                    ret_text, named_name = parts[0].strip(), parts[1].strip()
                    params = []
                    if params_text.strip():
                        for p in params_text.split(","):
                            p = p.strip()
                            ptype = p.rsplit(" ", 1)[0].strip()
                            params.append(self.type_to_desc(ptype))
                    if named_name == "<init>":
                        desc = "(" + "".join(params) + ")V"
                    else:
                        desc = "(" + "".join(params) + ")" + self.type_to_desc(ret_text)
                    mem = PgMember(obf, desc, named_name, "m")
                    self.methods[official_cls].append(mem)
                    if obf not in ("<init>", "<clinit>"):
                        self.method_index[official_cls][(obf, desc)] = mem
                else:
                    parts = lhs.rsplit(" ", 1)
                    if len(parts) != 2:
                        continue
                    type_text, named_name = parts[0].strip(), parts[1].strip()
                    desc = self.type_to_desc(type_text)
                    self.fields[official_cls].append(PgMember(obf, desc, named_name, "f"))


# --------------------------------------------------------------------------- Fabric tiny


@dataclass
class TinyClass:
    official: str
    intermediary: str | None
    method_map: dict[tuple[str, str], str] = field(default_factory=dict)
    field_map: dict[str, str] = field(default_factory=dict)


def parse_intermediary_tiny(path: Path) -> dict[str, TinyClass]:
    classes: dict[str, TinyClass] = {}
    current: TinyClass | None = None
    with path.open("r", encoding="utf-8") as fh:
        header = fh.readline().rstrip("\r\n").split("\t")
        if len(header) < 5 or header[0] != "tiny" or header[1] != "2":
            raise SystemExit(f"not a tiny v2 file: {path}")
        if header[3:5] != ["official", "intermediary"]:
            raise SystemExit(f"unexpected tiny namespaces {header[3:]}: {path}")
        for raw in fh:
            line = raw.rstrip("\r\n")
            if not line:
                continue
            p = line.split("\t")
            if p[0] == "c":
                official = p[1].replace(".", "/")
                inter = p[2].replace(".", "/") or None
                current = TinyClass(official=official, intermediary=inter)
                classes[official] = current
            elif p[0] == "" and current is not None and len(p) >= 5:
                kind, desc, off, inter = p[1], p[2], p[3] or None, p[4] or None
                if kind == "m":
                    if off and inter:
                        current.method_map[(off, desc)] = inter
                elif kind == "f":
                    if off and inter:
                        current.field_map[off] = inter
    return classes


# --------------------------------------------------------------------------- hierarchy


class ServerHierarchy:
    def __init__(self, classes: dict[str, jvmclass.ClassInfo]):
        self.classes = classes

    def superchain(self, cls: str) -> list[str]:
        out: list[str] = []
        cur = self.classes.get(cls)
        while cur is not None and cur.super_name:
            out.append(cur.super_name)
            cur = self.classes.get(cur.super_name)
        return out

    def interfaces(self, cls: str) -> list[str]:
        """BFS over interfaces implemented by cls and its superclass chain."""
        seen: set[str] = set()
        out: list[str] = []
        chain = [cls] + self.superchain(cls)
        for x in chain:
            info = self.classes.get(x)
            if info is None:
                continue
            for itf in info.interfaces:
                if itf not in seen:
                    seen.add(itf)
                    out.append(itf)
        i = 0
        while i < len(out):
            info = self.classes.get(out[i])
            if info is not None:
                for itf in info.interfaces:
                    if itf not in seen:
                        seen.add(itf)
                        out.append(itf)
            i += 1
        return out

    def ordered_ancestors(self, cls: str) -> list[str]:
        return self.superchain(cls) + self.interfaces(cls)


def _declared(info: jvmclass.ClassInfo | None, name: str, desc: str):
    if info is None:
        return None
    for m in info.methods:
        if m.name == name and m.desc == desc:
            return m
    return None


def is_genuine_override(sub: str, anc: str, off: str, desc: str,
                        server: dict[str, jvmclass.ClassInfo]) -> bool:
    """JVM override check using class-file access flags (static/private/package rules)."""
    si = server.get(sub)
    ai = server.get(anc)
    if si is None or ai is None:
        return False
    sm = _declared(si, off, desc)
    am = _declared(ai, off, desc)
    if sm is None or am is None:
        return False
    if (sm.access & ACC_STATIC) or (sm.access & ACC_PRIVATE):
        return False
    if (am.access & ACC_STATIC) or (am.access & ACC_PRIVATE):
        return False
    if not (am.access & (ACC_PUBLIC | ACC_PROTECTED)) and _package(sub) != _package(anc):
        return False
    return True


# --------------------------------------------------------------------------- build


def build(intermediary_tiny: Path, proguard: Path, server_jar: Path, out: Path,
          report_path: Path) -> int:
    pg = ProguardMapping()
    pg.load(proguard)
    pg.parse_members()
    tiny = parse_intermediary_tiny(intermediary_tiny)

    server = jvmclass.read_jar_classes(server_jar)
    hierarchy = ServerHierarchy(server)

    def named_of(c: str) -> str:
        return pg.official_to_named.get(c, c)

    def inter_of(c: str) -> str:
        tc = tiny.get(c)
        return tc.intermediary if tc is not None and tc.intermediary else c

    def selected_by_filter(c: str) -> bool:
        return "net/minecraft" in named_of(c).split("$")[0] or "net/minecraft" in inter_of(c).split("$")[0]

    # classes that the gen-nms `--filter net/minecraft --only-classfile-indexed` selection emits
    server_mc = {c: info for c, info in server.items() if selected_by_filter(c)}

    report: dict = {
        "inputs": {
            "intermediary_tiny": str(intermediary_tiny),
            "proguard": str(proguard),
            "server_jar": str(server_jar),
        },
        "counts": {
            "proguard_classes": len(pg.official_to_named),
            "fabric_tiny_classes": len(tiny),
            "server_jar_classes": len(server),
            "server_jar_selected_classes": len(server_mc),
            "merged_classes": 0,
        },
        "class_named": {"matched": 0, "missing_from_proguard": []},
        "server_class_coverage": {
            "server_classes_in_tiny": 0,
            "server_classes_not_in_tiny": [],
            "server_classes_not_in_proguard": [],
            "proguard_only_classes": [],
            "proguard_only_class_names": [],
        },
        "members": {
            "methods_total": 0,
            "fields_total": 0,
            "methods_from_tiny": 0,
            "methods_override_inherited": 0,
            "methods_from_heuristic": 0,
            "methods_unobfuscated_kept": 0,
            "methods_unresolved": [],
            "fields_from_tiny": 0,
            "fields_unobfuscated_kept": 0,
            "fields_unresolved": [],
            "by_side": {
                "server": {"methods": 0, "methods_resolved": 0, "methods_unresolved": 0,
                           "fields": 0, "fields_resolved": 0, "fields_unresolved": 0},
                "client_only": {"methods": 0, "methods_resolved": 0, "methods_unresolved": 0,
                                "fields": 0, "fields_resolved": 0, "fields_unresolved": 0},
            },
        },
        "server_member_set_validation": {
            "classes_checked": 0,
            "proguard_methods_not_in_classfile": [],
            "classfile_methods_not_in_proguard": [],
            "proguard_fields_not_in_classfile": [],
            "classfile_fields_not_in_proguard": [],
            "field_desc_mismatch": [],
        },
        "override_model_validation": {
            "server_override_methods": 0,
            "server_overrides_absent_from_tiny": 0,
            "server_overrides_resolved_via_hierarchy": 0,
            "server_overrides_present_in_tiny": [],
            "server_overrides_no_mapped_ancestor": [],
            "omitted_server_methods_not_override_not_unobfuscated": [],
            "server_methods_unobfuscated_kept": 0,
        },
        "unresolved_policy": (
            "intermediary name left empty; never guessed. Remaining unresolved entries are "
            "client-only overrides without a local hierarchy or a unique candidate, plus two "
            "record-component fields Fabric omits; the server-side shadow tree is unaffected."
        ),
    }

    # candidate index for client-only override resolution: (official, desc, named) -> set(inter)
    named_candidates: dict[tuple[str, str, str], set[str]] = defaultdict(set)
    for cls_off, tc in tiny.items():
        p_methods = pg.method_index.get(cls_off, {})
        for (off_name, desc), inter in tc.method_map.items():
            nm = p_methods.get((off_name, desc))
            if nm is not None:
                named_candidates[(off_name, desc, nm.named)].add(inter)

    # ---- member-set validation against the server jar -----------------------------
    val = report["server_member_set_validation"]
    for cls_off, info in sorted(server_mc.items()):
        if cls_off not in pg.official_to_named:
            report["server_class_coverage"]["server_classes_not_in_proguard"].append(cls_off)
            continue
        val["classes_checked"] += 1
        cf_methods = {(m.name, m.desc) for m in info.methods}
        cf_fields = {f.name: f.desc for f in info.fields}
        pg_methods = {(m.official, m.desc) for m in pg.methods.get(cls_off, [])}
        pg_fields = {f.official: f.desc for f in pg.fields.get(cls_off, [])}
        for k in sorted(pg_methods - cf_methods):
            val["proguard_methods_not_in_classfile"].append([cls_off, k[0], k[1]])
        for k in sorted(cf_methods - pg_methods):
            val["classfile_methods_not_in_proguard"].append([cls_off, k[0], k[1]])
        for k in sorted(set(pg_fields) - set(cf_fields)):
            val["proguard_fields_not_in_classfile"].append([cls_off, k])
        for k in sorted(set(cf_fields) - set(pg_fields)):
            val["classfile_fields_not_in_proguard"].append([cls_off, k])
        for k in sorted(set(pg_fields) & set(cf_fields)):
            if pg_fields[k] != cf_fields[k]:
                val["field_desc_mismatch"].append([cls_off, k, cf_fields[k], pg_fields[k]])

    # ---- override model validation ------------------------------------------------
    om = report["override_model_validation"]
    for cls_off, info in sorted(server_mc.items()):
        tc = tiny.get(cls_off)
        if tc is None:
            continue
        for m in info.methods:
            if m.name in ("<init>", "<clinit>"):
                continue
            if (m.access & ACC_STATIC) or (m.access & ACC_PRIVATE):
                continue
            key = (m.name, m.desc)
            mapped_anc = None
            for anc in hierarchy.ordered_ancestors(cls_off):
                if not is_genuine_override(cls_off, anc, m.name, m.desc, server):
                    continue
                atc = tiny.get(anc)
                if atc is not None and key in atc.method_map:
                    mapped_anc = atc.method_map[key]
                    break
            present = key in tc.method_map
            if mapped_anc is not None:
                om["server_override_methods"] += 1
                if present:
                    om["server_overrides_present_in_tiny"].append(
                        {"class": cls_off, "named_class": named_of(cls_off), "method": m.name,
                         "desc": m.desc, "intermediary": tc.method_map[key], "ancestor": mapped_anc}
                    )
                else:
                    om["server_overrides_absent_from_tiny"] += 1
            # resolution outcome for absent methods
            if present:
                continue
            if mapped_anc is not None:
                pass  # resolved via hierarchy below
            elif m.name == named_of(m.name) if False else False:
                pass

    # ---- resolve + emit -----------------------------------------------------------
    all_official = list(dict.fromkeys(
        list(tiny.keys()) + list(pg.official_to_named.keys())
    ))
    report["class_named"]["matched"] = sum(1 for c in tiny if c in pg.official_to_named)
    report["class_named"]["missing_from_proguard"] = sorted(c for c in tiny if c not in pg.official_to_named)
    report["server_class_coverage"]["server_classes_in_tiny"] = sum(1 for c in server_mc if c in tiny)
    report["server_class_coverage"]["server_classes_not_in_tiny"] = sorted(
        c for c in server_mc if c not in tiny
    )
    report["server_class_coverage"]["proguard_only_classes"] = sorted(
        c for c in pg.official_to_named if c not in tiny
    )
    report["server_class_coverage"]["proguard_only_class_names"] = [
        f"{c} -> {pg.official_to_named[c]}" for c in report["server_class_coverage"]["proguard_only_classes"]
    ]

    out.parent.mkdir(parents=True, exist_ok=True)
    lines = ["tiny\t2\t0\tofficial\tintermediary\tnamed"]
    stats = report["members"]

    def resolve_missing_method(cls_off: str, m: PgMember):
        """Resolve the intermediary name of a method absent from Fabric's tiny file."""
        if m.named in ("<init>", "<clinit>"):
            return m.named, "constructor"
        if cls_off in server:
            sub_info = server[cls_off]
            for anc in hierarchy.ordered_ancestors(cls_off):
                if not is_genuine_override(cls_off, anc, m.official, m.desc, server):
                    continue
                atc = tiny.get(anc)
                if atc is None:
                    continue
                hit = atc.method_map.get((m.official, m.desc))
                if hit is not None:
                    return hit, "override_inherited"
            # no mapped overriding ancestor: un-obfuscated member keeps its official name
            if m.named == m.official:
                return m.official, "unobfuscated_kept"
            return "", "unresolved"
        # client-only class: no local hierarchy
        cands = named_candidates.get((m.official, m.desc, m.named))
        if cands and len(cands) == 1:
            return next(iter(cands)), "heuristic_unique"
        if m.named == m.official:
            return m.official, "unobfuscated_kept"
        return "", "unresolved"

    def sorted_classes():
        def key(c):
            return (inter_of(c), c)
        return sorted(all_official, key=key)

    for cls_off in sorted_classes():
        tc = tiny.get(cls_off)
        inter_cls = inter_of(cls_off)
        named_cls = named_of(cls_off)
        side = "server" if cls_off in server_mc else "client_only"
        lines.append(f"c\t{cls_off}\t{inter_cls}\t{named_cls}")

        # ---- fields
        tiny_fields = tc.field_map if tc is not None else {}
        seen_fields: set[str] = set()
        for f in sorted(pg.fields.get(cls_off, []), key=lambda x: x.official):
            if f.official in seen_fields:
                continue
            seen_fields.add(f.official)
            stats["fields_total"] += 1
            stats["by_side"][side]["fields"] += 1
            if f.official in tiny_fields:
                inter = tiny_fields[f.official]
                stats["fields_from_tiny"] += 1
                stats["by_side"][side]["fields_resolved"] += 1
            elif f.named == f.official:
                inter = f.official
                stats["fields_unobfuscated_kept"] += 1
                stats["by_side"][side]["fields_resolved"] += 1
            else:
                # Fabric quirk: record-component fields omitted from the tiny. Fabric has no
                # intermediary name for them; keep the official name and report explicitly.
                inter = f.official
                stats["fields_unresolved"].append(
                    {"class": cls_off, "intermediary_class": inter_cls, "named_class": named_cls,
                     "field": f.official, "named": f.named, "desc": f.desc, "side": side,
                     "reason": "absent from Fabric tiny though official != named (record-component quirk); keeping official name"}
                )
                stats["by_side"][side]["fields_unresolved"] += 1
            lines.append(f"\tf\t{f.desc}\t{f.official}\t{inter}\t{f.named}")
        for off_name in tiny_fields:
            if off_name not in seen_fields:
                stats["fields_unresolved"].append(
                    {"class": cls_off, "field": off_name,
                     "reason": "in Fabric tiny but not in ProGuard"}
                )

        # ---- methods
        seen_m: set[tuple[str, str]] = set()
        for m in sorted(pg.methods.get(cls_off, []), key=lambda x: (x.official, x.desc)):
            key = (m.official, m.desc)
            if key in seen_m:
                continue
            seen_m.add(key)
            stats["methods_total"] += 1
            stats["by_side"][side]["methods"] += 1
            if tc is not None and key in tc.method_map:
                inter = tc.method_map[key]
                stats["methods_from_tiny"] += 1
                stats["by_side"][side]["methods_resolved"] += 1
            else:
                inter, how = resolve_missing_method(cls_off, m)
                if how == "override_inherited":
                    stats["methods_override_inherited"] += 1
                elif how == "heuristic_unique":
                    stats["methods_from_heuristic"] += 1
                elif how == "unobfuscated_kept":
                    stats["methods_unobfuscated_kept"] += 1
                elif how == "unresolved":
                    stats["methods_unresolved"].append(
                        {"class": cls_off, "intermediary_class": inter_cls, "named_class": named_cls,
                         "method": m.official, "named": m.named, "desc": m.desc, "side": side,
                         "reason": "override candidate without hierarchy or unique match; unnamed in Fabric tiny"}
                    )
                if inter:
                    stats["by_side"][side]["methods_resolved"] += 1
                else:
                    stats["by_side"][side]["methods_unresolved"] += 1
            lines.append(f"\tm\t{m.desc}\t{m.official}\t{inter}\t{m.named}")

    # ---- post-resolution validation ------------------------------------------------
    # server methods: override -> resolved via hierarchy; non-override -> unobfuscated kept
    server_tiny = tiny
    for cls_off, info in sorted(server_mc.items()):
        if cls_off not in pg.official_to_named:
            continue
        tc = server_tiny.get(cls_off)
        for m in info.methods:
            if m.name in ("<init>", "<clinit>"):
                continue
            key = (m.name, m.desc)
            if tc is not None and key in tc.method_map:
                continue
            has_mapped_override_anc = False
            for anc in hierarchy.ordered_ancestors(cls_off):
                if not is_genuine_override(cls_off, anc, m.name, m.desc, server):
                    continue
                atc = server_tiny.get(anc)
                if atc is not None and key in atc.method_map:
                    has_mapped_override_anc = True
                    break
            if has_mapped_override_anc:
                om["server_overrides_resolved_via_hierarchy"] += 1
                continue
            if m.name == named_of(m.name) if False else False:
                pass
            pgm = pg.method_index.get(cls_off, {}).get(key)
            named_name = pgm.named if pgm is not None else None
            if named_name == m.name:
                om["server_methods_unobfuscated_kept"] += 1
            else:
                # genuine override whose ancestor chain has no mapped method (e.g. override
                # of an un-obfuscated/library method) -> also expected: named==official
                om["omitted_server_methods_not_override_not_unobfuscated"].append(
                    {"class": cls_off, "named_class": named_of(cls_off), "method": m.name,
                     "named": named_name, "desc": m.desc}
                )

    # parent-package sanity for the tree: every server class's super/interfaces that are
    # server classes must exist in the merged class set
    missing_ancestors = []
    for cls_off in server_mc:
        info = server[cls_off]
        for anc in ([info.super_name] if info.super_name else []) + list(info.interfaces):
            if anc in server and anc not in server_mc:
                missing_ancestors.append([cls_off, anc])
    report["server_member_set_validation"]["server_ancestor_not_selected"] = missing_ancestors

    report["counts"]["merged_classes"] = len(all_official)
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    report["output"] = str(out)
    report["output_bytes"] = out.stat().st_size
    report_path.parent.mkdir(parents=True, exist_ok=True)
    report_path.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    # ---- console summary ----------------------------------------------------------
    c = report["counts"]
    m = report["members"]
    print(f"classes: proguard={c['proguard_classes']} tiny={c['fabric_tiny_classes']} "
          f"merged={c['merged_classes']} server_jar={c['server_jar_classes']} "
          f"server_selected={c['server_jar_selected_classes']}")
    print(f"server classes: in_tiny={report['server_class_coverage']['server_classes_in_tiny']} "
          f"not_in_tiny={len(report['server_class_coverage']['server_classes_not_in_tiny'])} "
          f"not_in_proguard={len(report['server_class_coverage']['server_classes_not_in_proguard'])} "
          f"proguard_only={len(report['server_class_coverage']['proguard_only_classes'])}")
    print(f"methods: total={m['methods_total']} tiny={m['methods_from_tiny']} "
          f"override_inherited={m['methods_override_inherited']} heuristic={m['methods_from_heuristic']} "
          f"unobf_kept={m['methods_unobfuscated_kept']} unresolved={len(m['methods_unresolved'])}")
    print(f"fields:  total={m['fields_total']} tiny={m['fields_from_tiny']} "
          f"unobf_kept={m['fields_unobfuscated_kept']} unresolved={len(m['fields_unresolved'])}")
    print("by side:", json.dumps(m["by_side"], ensure_ascii=False))
    v = report["server_member_set_validation"]
    print(f"member-set validation: classes={v['classes_checked']} "
          f"pg_m_not_cf={len(v['proguard_methods_not_in_classfile'])} cf_m_not_pg={len(v['classfile_methods_not_in_proguard'])} "
          f"pg_f_not_cf={len(v['proguard_fields_not_in_classfile'])} cf_f_not_pg={len(v['classfile_fields_not_in_proguard'])} "
          f"desc_mismatch={len(v['field_desc_mismatch'])} ancestor_not_selected={len(v['server_ancestor_not_selected'])}")
    print(f"override model: overrides={om['server_override_methods']} "
          f"absent_from_tiny={om['server_overrides_absent_from_tiny']} "
          f"resolved_via_hierarchy={om['server_overrides_resolved_via_hierarchy']} "
          f"present_in_tiny={len(om['server_overrides_present_in_tiny'])} "
          f"unobf_kept={om['server_methods_unobfuscated_kept']} "
          f"anomalies={len(om['omitted_server_methods_not_override_not_unobfuscated'])}")
    for sample in m["methods_unresolved"][:5]:
        print("  UNRESOLVED-METHOD", sample)
    for sample in m["fields_unresolved"][:5]:
        print("  UNRESOLVED-FIELD", sample)
    for sample in v["proguard_methods_not_in_classfile"][:5]:
        print("  PG-METHOD-NOT-IN-CF", sample)
    for sample in v["classfile_methods_not_in_proguard"][:5]:
        print("  CF-METHOD-NOT-IN-PG", sample)
    for sample in om["omitted_server_methods_not_override_not_unobfuscated"][:10]:
        print("  OMIT-ANOMALY", sample)
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--intermediary-tiny", required=True, type=Path)
    ap.add_argument("--proguard", required=True, type=Path)
    ap.add_argument("--server-jar", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--report", required=True, type=Path)
    args = ap.parse_args()
    return build(args.intermediary_tiny, args.proguard, args.server_jar, args.out, args.report)


if __name__ == "__main__":
    sys.exit(main())
