#!/usr/bin/env python3
"""Derive C++-consumable shadow accessor points from the generated sources + layout TSV.

Single source of truth rule: the slot constant a generated accessor really uses is read
from the generated Java source, then resolved to an offset/width/storage row in
shadow-layout.tsv. Nothing is hard-coded, so the C++ harness tests exactly the slot that
the generated Java getter/setter uses - a mismatch between generator source and layout
file makes the test fail instead of silently testing the wrong offset.

Output (stdout): one line per point, '|'-separated:
  class|getter|setter(- if none)|prim|storage(instance|static)|offset|width

Usage: gen-points.py <gen-nms dir>
"""
import os
import re
import sys

# (class, getter, setter or None, primitive) - one point per primitive width; I16 has no
# generated accessor in the 200-class window, so the harness covers it through the
# ShadowMemory.readI16/writeI16 API (same code path the generator would emit).
SPECS = [
    ("net.minecraft.ChatFormatting", "getChar", None, "C"),
    ("net.minecraft.commands.execution.ChainModifiers", "getFlags", "setFlags", "I8"),
    ("net.minecraft.ChatFormatting", "getId", "setId", "I32"),
    ("net.minecraft.SystemReport", "getBYTES_PER_MEBIBYTE", "setBYTES_PER_MEBIBYTE", "I64"),
    ("net.minecraft.advancements.AdvancementProgress", "getPercent", None, "F32"),
    ("net.minecraft.advancements.DisplayInfo", "getX", "setX", "F32"),
    ("net.minecraft.commands.arguments.coordinates.LocalCoordinates", "getForwards", "setForwards", "F64"),
    ("net.minecraft.ChatFormatting", "getIsFormat", "setIsFormat", "Z"),
]

SLOT_RE = re.compile(r"S_[0-9A-F]{8}")


def slot_of(source_lines, method_name):
    """Slot constant referenced by the generated accessor's single forwarding statement."""
    decl = re.compile(r"^\s+public (?:static )?[^\s(]+ " + re.escape(method_name) + r"\(")
    for i, line in enumerate(source_lines):
        if decl.match(line):
            for j in range(i + 1, min(i + 4, len(source_lines))):
                found = SLOT_RE.search(source_lines[j])
                if found:
                    return found.group(0)
            raise SystemExit("no slot constant in body of %s" % method_name)
    raise SystemExit("method %s not found" % method_name)


def main():
    gen_home = os.path.abspath(sys.argv[1])
    src_root = os.path.join(gen_home, "out", "real", "named")
    layout_path = os.path.join(src_root, "gen_nms", "shadow", "shadow-layout.tsv")

    layout = {}
    with open(layout_path, encoding="utf-8") as handle:
        for line in handle:
            if line.startswith("#") or not line.strip():
                continue
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 7:
                continue
            _ns, cls, storage, slot, offset, width, _members = fields[:7]
            layout[(cls, slot)] = (storage, int(offset), int(width))

    bad = 0
    for cls, getter, setter, prim in SPECS:
        path = os.path.join(src_root, cls.replace(".", os.sep) + ".java")
        with open(path, encoding="utf-8") as handle:
            lines = handle.read().splitlines()
        getter_slot = slot_of(lines, getter)
        setter_slot = slot_of(lines, setter) if setter else None
        key = (cls, getter_slot)
        if key not in layout:
            raise SystemExit("layout row missing for %s.%s slot %s" % (cls, getter, getter_slot))
        storage, offset, width = layout[key]
        if setter_slot is not None:
            setter_row = layout.get((cls, setter_slot))
            if setter_row is None:
                raise SystemExit("layout row missing for %s.%s slot %s" % (cls, setter, setter_slot))
            if setter_slot != getter_slot or setter_row[1] != offset or setter_row[2] != width:
                print("[gen-points] WARN %s: getter slot %s != setter slot %s (read/write cells differ)"
                      % (cls, getter_slot, setter_slot), file=sys.stderr)
                bad += 1
        print("%s|%s|%s|%s|%s|%d|%d" % (cls, getter, setter or "-", prim, storage, offset, width))
    if bad:
        print("[gen-points] %d point(s) with differing getter/setter slots" % bad, file=sys.stderr)


if __name__ == "__main__":
    main()
