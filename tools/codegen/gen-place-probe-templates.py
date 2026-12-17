#!/usr/bin/env python3
"""Generate the /place probe structure-template fixtures embedded in heavy_join_probe.py.

Two 1.21.11-format structure templates (gzip NBT with named root compound) are staged
into a probe datapack (world/datapacks/r19place/data/r19place/structure/*.nbt):

place_test (size [3,2,2], 9 blocks):
  palette: 0 minecraft:stone, 1 minecraft:oak_stairs[facing=north],
           2 minecraft:oak_log[axis=x], 3 minecraft:oak_stairs[facing=east]
  blocks:  (0,0,0)0 (1,0,0)1 (2,0,0)2 (0,1,0)0 (1,1,0)0 (2,1,0)3
           (0,0,1)0 (1,0,1)0 (2,0,1)0

place_bad (size [2,1,1], 2 blocks):
  palette: 0 minecraft:stone, 1 minecraft:no_such_block
  blocks:  (0,0,0)0 (1,0,0)1

NBT layout used by the writer below (standard Anvil structure template):
  root TAG_Compound (named, empty name) {
    size: TAG_List<TAG_Int>[3], palette: TAG_List<TAG_Compound>[{Name, Properties?}],
    blocks: TAG_List<TAG_Compound>[{pos: List<Int>[3], state: Int, nbt?}],
    entities: TAG_List<TAG_Compound>[], DataVersion: Int(4671)
  }
NOTE: compound entries are tag_id + name + payload (the value payload has no second tag
id); list elements are payloads only. Getting either wrong yields a template that the
runtime rejects as unparseable ("template NBT is not parseable").

Usage: python tools/codegen/gen-place-probe-templates.py
Also generates the round-37 jigsaw fixtures jig_start / jig_start_east / jig_child /
jig_child_east (template pool + structure JSONs are written as plain text by the probe).
Prints PLACE_TEST_B64 / PLACE_BAD_B64 / JIG_*_B64 to paste into heavy_join_probe.py.
"""
import base64
import gzip
import struct
import sys


def wstr(s):
    b = s.encode("utf8")
    return struct.pack(">H", len(b)) + b


def p_int(v):
    return struct.pack(">i", v)


def p_comp(entries):
    """entries: [(name, tag_id, payload)] -> compound payload (entries + TAG_End)."""
    out = bytearray()
    for name, tag_id, payload in entries:
        out += bytes([tag_id]) + wstr(name) + payload
    out += b"\x00"
    return bytes(out)


def p_list(elem_type, payloads):
    return bytes([elem_type]) + struct.pack(">i", len(payloads)) + b"".join(payloads)


def named_root(entries):
    return b"\x0a" + b"\x00\x00" + p_comp(entries)


def build(size, palette, blocks):
    pal_payloads = []
    for name, props in palette:
        entries = [("Name", 8, wstr(name))]
        if props:
            entries.append(("Properties", 10, p_comp([(k, 8, wstr(v)) for k, v in props.items()])))
        pal_payloads.append(p_comp(entries))
    blk_payloads = []
    for pos, state, nbt in blocks:
        entries = [("pos", 9, p_list(3, [p_int(v) for v in pos])), ("state", 3, p_int(state))]
        if isinstance(nbt, dict):
            # block entity NBT (jigsaw: pool/target/name/final_state/joint as strings)
            entries.append(("nbt", 10, p_comp([(k, 8, wstr(v)) for k, v in nbt.items()])))
        elif nbt:
            entries.append(("nbt", 10, p_comp([])))
        blk_payloads.append(p_comp(entries))
    root = [
        ("size", 9, p_list(3, [p_int(v) for v in size])),
        ("palette", 9, p_list(10, pal_payloads)),
        ("blocks", 9, p_list(10, blk_payloads)),
        ("entities", 9, p_list(10, [])),
        ("DataVersion", 3, p_int(4671)),
    ]
    return gzip.compress(named_root(root), mtime=0)


def main():
    test = build(
        [3, 2, 2],
        [("minecraft:stone", {}), ("minecraft:oak_stairs", {"facing": "north"}),
         ("minecraft:oak_log", {"axis": "x"}), ("minecraft:oak_stairs", {"facing": "east"})],
        [((0, 0, 0), 0, False), ((1, 0, 0), 1, False), ((2, 0, 0), 2, False),
         ((0, 1, 0), 0, False), ((1, 1, 0), 0, False), ((2, 1, 0), 3, False),
         ((0, 0, 1), 0, False), ((1, 0, 1), 0, False), ((2, 0, 1), 0, False)])
    bad = build(
        [2, 1, 1],
        [("minecraft:stone", {}), ("minecraft:no_such_block", {})],
        [((0, 0, 0), 0, False), ((1, 0, 0), 1, False)])
    print("PLACE_TEST_B64 = ('" + base64.b64encode(test).decode() + "')")
    print("PLACE_BAD_B64 = ('" + base64.b64encode(bad).decode() + "')")
    # Round 37 jigsaw fixtures (r19place:jig_*): deterministic 3x2x2 / 3x2x3 templates.
    # jig_start: stone(0), jigsaw[north_up](1), diamond_block(2); jigsaw at (1,0,0) with
    #   NBT pool=[child pool], target=r19place:attach, name=r19place:start,
    #   final_state=minecraft:gold_block, joint=rollable.
    # jig_child: jigsaw[south_up] at (1,0,2) (front south = opposite parent north),
    #   name=r19place:attach, final_state=air, joint=aligned; emerald_block at (1,0,1).
    # jig_start_east: same start but pool=r19place:jig_child_east_pool.
    # jig_child_east: jigsaw[east_up] at (2,0,1); after cw90 its front becomes south and
    #   its jigsaw lands at rotated (0,0,2); lapis_block at (0,0,0) -> rotated (1,0,0).
    start_nbt = {"pool": "r19place:jig_child_pool", "target": "r19place:attach",
                 "name": "r19place:start", "final_state": "minecraft:gold_block",
                 "joint": "rollable"}
    start_east_nbt = {"pool": "r19place:jig_child_east_pool", "target": "r19place:attach",
                      "name": "r19place:start", "final_state": "minecraft:gold_block",
                      "joint": "rollable"}
    child_nbt = {"pool": "minecraft:empty", "target": "minecraft:empty",
                 "name": "r19place:attach", "final_state": "minecraft:air",
                 "joint": "aligned"}
    jig_start = build(
        [3, 2, 2],
        [("minecraft:stone", {}), ("minecraft:jigsaw", {"orientation": "north_up"}),
         ("minecraft:diamond_block", {})],
        [((0, 0, 0), 0, False), ((1, 0, 0), 1, start_nbt), ((2, 0, 0), 2, False),
         ((1, 1, 0), 0, False)])
    jig_start_east = build(
        [3, 2, 2],
        [("minecraft:stone", {}), ("minecraft:jigsaw", {"orientation": "north_up"}),
         ("minecraft:diamond_block", {})],
        [((0, 0, 0), 0, False), ((1, 0, 0), 1, start_east_nbt), ((2, 0, 0), 2, False),
         ((1, 1, 0), 0, False)])
    jig_child = build(
        [3, 2, 3],
        [("minecraft:stone", {}), ("minecraft:jigsaw", {"orientation": "south_up"}),
         ("minecraft:emerald_block", {})],
        [((0, 0, 0), 0, False), ((2, 0, 0), 0, False), ((1, 0, 1), 2, False),
         ((1, 0, 2), 1, child_nbt), ((1, 1, 0), 0, False)])
    jig_child_east = build(
        [3, 2, 2],
        [("minecraft:stone", {}), ("minecraft:jigsaw", {"orientation": "east_up"}),
         ("minecraft:lapis_block", {})],
        [((0, 0, 0), 2, False), ((1, 0, 0), 0, False), ((2, 0, 0), 0, False),
         ((2, 0, 1), 1, child_nbt), ((0, 1, 0), 0, False)])
    print("JIG_START_B64 = ('" + base64.b64encode(jig_start).decode() + "')")
    print("JIG_START_EAST_B64 = ('" + base64.b64encode(jig_start_east).decode() + "')")
    print("JIG_CHILD_B64 = ('" + base64.b64encode(jig_child).decode() + "')")
    print("JIG_CHILD_EAST_B64 = ('" + base64.b64encode(jig_child_east).decode() + "')")
    return 0


if __name__ == "__main__":
    sys.exit(main())
