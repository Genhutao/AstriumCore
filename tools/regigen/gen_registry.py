#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Block registry generator (P3a-1, contract: docs/contracts/registry-v1.md).

Reads reference/mcdata/blocks.json (a JSON *list*, one entry per block) and
emits two deterministic products:

  * C++  : native/gen/block_registry.gen.cpp  (implements mcchajian/registry/api.h)
  * Java : java/rt/src/com/mcchajian/rt/BlockRegistry.java

The generator is a *build-time* tool; it never runs in the product. Output is
byte-for-byte deterministic: blocks are sorted by `name`, all numeric literals
are emitted in a fixed format, and line endings are always '\n'.

Run:
  python tools/regigen/gen_registry.py \
      --blocks reference/mcdata/blocks.json \
      --out-cpp native/gen/block_registry.gen.cpp \
      --out-java java/rt/src/com/mcchajian/rt/BlockRegistry.java
"""

import argparse
import hashlib
import json
import math
import os
import struct
import sys

# ---------------------------------------------------------------------------
#  Contract constants (docs/contracts/registry-v1.md §1)
# ---------------------------------------------------------------------------
EXPECT_BLOCK_COUNT = 1166
EXPECT_STATE_COUNT = 29671

# attrs flags bit layout (mirrors native/include/mcchajian/registry/api.h)
FLAG_TRANSPARENT = 1 << 0
FLAG_SOLID = 1 << 1
FLAG_DIGGABLE = 1 << 2


def die(msg):
    sys.stderr.write("[gen-registry] ERROR: %s\n" % msg)
    raise SystemExit(1)


def load_item_alias(path, repo_root):
    """读取 item_block_alias.json；缺失时返回空表（生成不含别名，但构建仍可在窗口
    期完成；产物里 itemAliasCount()==0 是显式可诊断的降级，不是静默猜测）。"""
    if not path or not os.path.isfile(path):
        return None, "", "", 0
    import hashlib
    raw = open(path, "rb").read()
    sha = hashlib.sha256(raw).hexdigest()
    data = json.loads(raw.decode("utf-8"))
    if data.get("schema") != "mcchajian-item-block-alias-v1":
        die("item_block_alias.json schema 不符：%r" % data.get("schema"))
    aliases = data.get("aliases") or []
    try:
        rel = os.path.relpath(path, repo_root).replace("\\", "/")
    except ValueError:
        rel = path
    return aliases, rel, sha, len(aliases)


def load_blocks(path):
    with open(path, "rb") as fh:
        raw = fh.read()
    sha = hashlib.sha256(raw).hexdigest()
    try:
        data = json.loads(raw.decode("utf-8"))
    except Exception as exc:  # noqa: BLE001
        die("cannot parse %s: %s" % (path, exc))
    if not isinstance(data, list):
        die("blocks.json must be a JSON list, got %s" % type(data).__name__)
    return data, sha


def validate_and_index(data):
    """Validate the frozen invariants and build the name-sorted tables."""
    if len(data) != EXPECT_BLOCK_COUNT:
        die("block count %d != expected %d" % (len(data), EXPECT_BLOCK_COUNT))

    names = set()
    for b in data:
        for field in ("name", "minStateId", "maxStateId", "defaultState",
                      "transparent", "diggable", "emitLight", "filterLight",
                      "hardness", "boundingBox"):
            if field not in b:
                die("block %r missing field %r" % (b.get("name"), field))
        n = b["name"]
        if n in names:
            die("duplicate block name %r" % n)
        names.add(n)

    # Blocks must tile [0, state_count) contiguously.
    by_state = sorted(data, key=lambda b: b["minStateId"])
    expect = 0
    for b in by_state:
        if b["minStateId"] != expect:
            die("state gap before %r: minStateId=%d expected %d"
                % (b["name"], b["minStateId"], expect))
        if b["maxStateId"] < b["minStateId"]:
            die("block %r has maxStateId < minStateId" % b["name"])
        if not (b["minStateId"] <= b["defaultState"] <= b["maxStateId"]):
            die("block %r defaultState outside [min,max]" % b["name"])
        expect = b["maxStateId"] + 1

    if expect != EXPECT_STATE_COUNT:
        die("state count %d != expected %d" % (expect, EXPECT_STATE_COUNT))

    # Name-sorted order defines the block index (binary-searchable names[]).
    ordered = sorted(data, key=lambda b: b["name"])

    state_to_block = [0] * EXPECT_STATE_COUNT
    seen = [False] * EXPECT_STATE_COUNT
    for bi, b in enumerate(ordered):
        if bi > 0xFFFF:
            die("block index %d does not fit in u16" % bi)
        for s in range(b["minStateId"], b["maxStateId"] + 1):
            if seen[s]:
                die("state %d claimed twice" % s)
            seen[s] = True
            state_to_block[s] = bi
    if not all(seen):
        die("state coverage incomplete")

    air_index = next((i for i, b in enumerate(ordered) if b["name"] == "air"), None)
    if air_index is None:
        die("no 'air' block present")

    entries = []
    for b in ordered:
        flags = 0
        if bool(b["transparent"]):
            flags |= FLAG_TRANSPARENT
        if str(b.get("boundingBox", "empty")) != "empty":
            flags |= FLAG_SOLID
        if bool(b["diggable"]):
            flags |= FLAG_DIGGABLE
        emit = int(b["emitLight"]) & 0xFF
        filt = int(b["filterLight"]) & 0xFF
        light = emit | (filt << 8)
        # hardness stored as raw IEEE-754 float32 bits (12-byte attrs slot).
        hardness_bits = struct.unpack("<I", struct.pack("<f", float(b["hardness"])))[0]
        # --- P3b: property descriptors in blocks.json declaration order ---
        # Value order defines the index digit for each property.  For `bool` the
        # source has no `values` array; the frozen state layout uses ["true",
        # "false"] (true -> 0, false -> 1).  This is the only ordering that
        # reproduces blocks.json `defaultState` for e.g. oak_fence (all-false
        # default == min + 31) and brown_mushroom_block (all-true default == min).
        props = []
        for s in b.get("states", []) or []:
            pname = s["name"]
            if "num_values" not in s:
                die("block %r state %r missing num_values" % (b["name"], pname))
            nv = int(s["num_values"])
            stype = s.get("type", "")
            if "values" in s and s["values"] is not None:
                values = [str(v) for v in s["values"]]
            elif stype == "bool":
                values = ["true", "false"]
            else:
                die("block %r state %r type %r has no values"
                    % (b["name"], pname, stype))
            if nv <= 0:
                die("block %r state %r has num_values=%d" % (b["name"], pname, nv))
            if len(values) != nv:
                die("block %r state %r: %d values != num_values %d"
                    % (b["name"], pname, len(values), nv))
            props.append({"name": pname, "num_values": nv, "values": values})
        entries.append({
            "name": b["name"],
            "min": int(b["minStateId"]),
            "max": int(b["maxStateId"]),
            "default": int(b["defaultState"]),
            "flags": flags,
            "light": light,
            "hardness_bits": hardness_bits,
            "emit": emit,
            "filter": filt,
            "hardness": float(b["hardness"]),
            "props": props,
        })

    return ordered, entries, state_to_block, air_index


def header_comment(source_rel, sha):
    return (
        "// ============================================================================\n"
        "//  AUTO-GENERATED FILE - DO NOT EDIT BY HAND.\n"
        "//  Source     : %s\n"
        "//  SHA256     : %s\n"
        "//  Generator  : tools/regigen/gen_registry.py\n"
        "//  Contract   : docs/contracts/registry-v1.md (frozen)\n"
        "// ============================================================================\n"
        % (source_rel, sha)
    )


def wrap_numbers(values, per_line, indent, formatter):
    lines = []
    for i in range(0, len(values), per_line):
        chunk = values[i:i + per_line]
        lines.append(indent + ", ".join(formatter(v) for v in chunk) + ",")
    return "\n".join(lines)


def _cstr(s):
    """Quote a string as a C++ string literal (deterministic, minimal escapes)."""
    bs = chr(92)
    return '"' + s.replace(bs, bs + bs).replace('"', bs + '"') + '"'


def build_prop_tables(entries):
    """Flatten per-block property descriptors into compact, deterministic pools.

    Returns (prop_names, value_names, gen_props, value_idx, block_props) where
      prop_names  : sorted distinct property names
      value_names : sorted distinct value strings
      gen_props   : [(name_idx, num_values, value_base)] per (block, property)
      value_idx   : pool indices, one per value
      block_props : [(prop_base, prop_count)] per block (name-sorted order)
    """
    prop_names = sorted({p["name"] for e in entries for p in e["props"]})
    value_names = sorted({v for e in entries for p in e["props"] for v in p["values"]})
    pn_idx = {n: i for i, n in enumerate(prop_names)}
    vn_idx = {v: i for i, v in enumerate(value_names)}
    gen_props = []
    value_idx = []
    block_props = []
    for e in entries:
        block_props.append((len(gen_props), len(e["props"])))
        for p in e["props"]:
            gen_props.append((pn_idx[p["name"]], p["num_values"], len(value_idx)))
            for v in p["values"]:
                value_idx.append(vn_idx[v])
    return prop_names, value_names, gen_props, value_idx, block_props


def emit_props_cpp(entries):
    """Return the appended (P3b) C++ lines: property tables + accessor helpers."""
    prop_names, value_names, gen_props, value_idx, block_props = build_prop_tables(entries)
    out = []
    out.append("")
    out.append("// ============================================================================")
    out.append("//  P3b: property descriptor tables (appended by gen_registry.py).")
    out.append("//  Properties are in blocks.json declaration order; the first declared")
    out.append("//  property is the most significant digit of the per-block state index:")
    out.append("//      idx = 0; for p in props: idx = idx * p.num_values + v(p)")
    out.append("//  bool value order is [\"true\", \"false\"] (true -> 0, false -> 1).")
    out.append("// ============================================================================")
    out.append("namespace {")
    out.append("")
    out.append("// Distinct property names (sorted).")
    out.append("const char* const kPropNames[] = {")
    for i in range(0, len(prop_names), 8):
        chunk = prop_names[i:i + 8]
        out.append("    " + ", ".join(_cstr(v) for v in chunk) + ",")
    out.append("};")
    out.append("")
    out.append("// Distinct property value strings (sorted).")
    out.append("const char* const kPropValueNames[] = {")
    for i in range(0, len(value_names), 8):
        chunk = value_names[i:i + 8]
        out.append("    " + ", ".join(_cstr(v) for v in chunk) + ",")
    out.append("};")
    out.append("")
    out.append("// One record per (block, property).")
    out.append("struct GenProp { uint32_t name_idx; uint32_t num_values; uint32_t value_base; };")
    out.append("constexpr GenProp kGenProps[%du] = {" % len(gen_props))
    for (ni, nv, vb) in gen_props:
        out.append("    { %uu, %uu, %uu }," % (ni, nv, vb))
    out.append("};")
    out.append("")
    out.append("// Value indices into kPropValueNames[] (per property, in value order).")
    out.append("constexpr uint32_t kGenPropValueIdx[%du] = {" % len(value_idx))
    out.append(wrap_numbers(value_idx, 16, "    ", lambda v: "%uu" % v))
    out.append("};")
    out.append("")
    out.append("// Per-block (name-sorted) slice into kGenProps[].")
    out.append("struct GenBlockProps { uint32_t prop_base; uint32_t prop_count; };")
    out.append("constexpr GenBlockProps kGenBlockProps[kBlockCount] = {")
    for (pb, pc) in block_props:
        out.append("    { %uu, %uu }," % (pb, pc))
    out.append("};")
    out.append("")
    out.append("} // namespace")
    out.append("")
    out.append('extern "C" {')
    out.append("uint32_t mc_reg_gen_prop_count(uint32_t block_index) {")
    out.append("    return block_index < kBlockCount ? kGenBlockProps[block_index].prop_count : 0u;")
    out.append("}")
    out.append("")
    out.append("int mc_reg_gen_prop_at(uint32_t block_index, uint32_t i,")
    out.append("                       const char** name, uint32_t* num_values) {")
    out.append("    if (block_index >= kBlockCount || name == nullptr || num_values == nullptr) {")
    out.append("        return -1;")
    out.append("    }")
    out.append("    const GenBlockProps& bp = kGenBlockProps[block_index];")
    out.append("    if (i >= bp.prop_count) {")
    out.append("        return -1;")
    out.append("    }")
    out.append("    const GenProp& p = kGenProps[bp.prop_base + i];")
    out.append("    *name = kPropNames[p.name_idx];")
    out.append("    *num_values = p.num_values;")
    out.append("    return 0;")
    out.append("}")
    out.append("")
    out.append("const char* mc_reg_gen_prop_value_name(uint32_t block_index,")
    out.append("                                        uint32_t prop_index,")
    out.append("                                        uint32_t value_index) {")
    out.append("    if (block_index >= kBlockCount) {")
    out.append("        return nullptr;")
    out.append("    }")
    out.append("    const GenBlockProps& bp = kGenBlockProps[block_index];")
    out.append("    if (prop_index >= bp.prop_count) {")
    out.append("        return nullptr;")
    out.append("    }")
    out.append("    const GenProp& p = kGenProps[bp.prop_base + prop_index];")
    out.append("    if (value_index >= p.num_values) {")
    out.append("        return nullptr;")
    out.append("    }")
    out.append("    return kPropValueNames[kGenPropValueIdx[p.value_base + value_index]];")
    out.append("}")
    out.append('} // extern "C"')
    out.append("")
    return out


def emit_cpp(source_rel, sha, entries, state_to_block, air_index):
    n = len(entries)
    out = []
    out.append(header_comment(source_rel, sha))
    out.append("")
    out.append('#include "mcchajian/registry/api.h"')
    out.append("")
    out.append("#include <cstdint>")
    out.append("#include <cstring>")
    out.append("")
    out.append("namespace {")
    out.append("")
    out.append("constexpr uint32_t kBlockCount = %du;" % n)
    out.append("constexpr uint32_t kStateCount = %du;" % len(state_to_block))
    out.append("constexpr uint32_t kAirBlockIndex = %du;" % air_index)
    out.append("")
    out.append("// names[] sorted by name (enables binary search in mc_reg_find_block).")
    out.append("const char* const kNames[kBlockCount] = {")
    for e in entries:
        out.append('    "%s",' % e["name"])
    out.append("};")
    out.append("")
    out.append("// ranges[]: min/max/default per block, same index order as kNames.")
    out.append("struct Range { uint32_t min_state; uint32_t max_state; uint32_t default_state; };")
    out.append("constexpr Range kRanges[kBlockCount] = {")
    for e in entries:
        out.append("    { %uu, %uu, %uu }, // %s"
                    % (e["min"], e["max"], e["default"], e["name"]))
    out.append("};")
    out.append("")
    out.append("// attrs[] (12 B): flags | light(emit low 8, filter bits 8..15) | hardness bits.")
    out.append("struct Attrs { uint32_t flags; uint32_t light; uint32_t hardness_bits; };")
    out.append("constexpr Attrs kAttrs[kBlockCount] = {")
    for e in entries:
        out.append("    { %uu, %uu, 0x%08Xu }, // %s"
                    % (e["flags"], e["light"], e["hardness_bits"], e["name"]))
    out.append("};")
    out.append("")
    out.append("// state_to_block[]: expanded u16 table, one entry per state id (no runtime search).")
    out.append("constexpr uint16_t kStateToBlock[kStateCount] = {")
    out.append(wrap_numbers(state_to_block, 24, "    ", lambda v: "%du" % v))
    out.append("};")
    out.append("")
    out.append("} // namespace")
    out.append("")
    out.append('extern "C" {')
    out.append("")
    out.append("uint32_t mc_reg_block_count(void) { return kBlockCount; }")
    out.append("uint32_t mc_reg_state_count(void) { return kStateCount; }")
    out.append("")
    out.append("const char* mc_reg_block_name(uint32_t block_index) {")
    out.append('    return block_index < kBlockCount ? kNames[block_index] : "";')
    out.append("}")
    out.append("")
    out.append("int32_t mc_reg_find_block(const char* name) {")
    out.append("    if (name == nullptr) {")
    out.append("        return -1;")
    out.append("    }")
    out.append("    uint32_t lo = 0;")
    out.append("    uint32_t hi = kBlockCount;")
    out.append("    while (lo < hi) {")
    out.append("        const uint32_t mid = lo + (hi - lo) / 2u;")
    out.append("        const int cmp = std::strcmp(kNames[mid], name);")
    out.append("        if (cmp < 0) {")
    out.append("            lo = mid + 1u;")
    out.append("        } else if (cmp > 0) {")
    out.append("            hi = mid;")
    out.append("        } else {")
    out.append("            return static_cast<int32_t>(mid);")
    out.append("        }")
    out.append("    }")
    out.append("    return -1;")
    out.append("}")
    out.append("")
    for name, field in (("mc_reg_block_min_state", "min_state"),
                        ("mc_reg_block_max_state", "max_state"),
                        ("mc_reg_block_default_state", "default_state")):
        out.append("uint32_t %s(uint32_t block_index) {" % name)
        out.append("    return block_index < kBlockCount ? kRanges[block_index].%s : 0u;"
                   % field)
        out.append("}")
        out.append("")
    out.append("uint32_t mc_reg_block_of_state(uint32_t state_id) {")
    out.append("    return state_id < kStateCount ? static_cast<uint32_t>(kStateToBlock[state_id])")
    out.append("                                    : kAirBlockIndex;")
    out.append("}")
    out.append("")
    out.append("uint32_t mc_reg_flags(uint32_t block_index) {")
    out.append("    return block_index < kBlockCount ? kAttrs[block_index].flags : 0u;")
    out.append("}")
    out.append("")
    out.append("uint32_t mc_reg_light_emit(uint32_t block_index) {")
    out.append("    return block_index < kBlockCount ? (kAttrs[block_index].light & 0xFFu) : 0u;")
    out.append("}")
    out.append("")
    out.append("uint32_t mc_reg_filter_light(uint32_t block_index) {")
    out.append("    return block_index < kBlockCount ? ((kAttrs[block_index].light >> 8) & 0xFFu) : 0u;")
    out.append("}")
    out.append("")
    # ---- A 类接线（task-120）：属性表直读 + 通用属性访问器 ----
    # 12 B 记录（flags/light/hardness_bits）由本生成器写入 kAttrs[]，此前只有
    # flags/light 逐项访问器；hardness 连 C++ accessor 都没有。这里暴露表基址
    # （供宿主经 MCCHAJIAN_REG_ATTRS 交给 Java 0 JNI 直读）与一个逐项访问器
    # （供 regstate.cpp 实现 mc_reg_hardness()）。布局冻结见 api.h。
    out.append("const mc_reg_attrs* mc_reg_attrs_table(void) {")
    out.append("    return reinterpret_cast<const mc_reg_attrs*>(kAttrs);")
    out.append("}")
    out.append("")
    out.append("int mc_reg_gen_attrs(uint32_t block_index, uint32_t* flags,")
    out.append("                     uint32_t* light, uint32_t* hardness_bits) {")
    out.append("    if (block_index >= kBlockCount || flags == nullptr || light == nullptr ||")
    out.append("        hardness_bits == nullptr) {")
    out.append("        return -1;")
    out.append("    }")
    out.append("    const Attrs& a = kAttrs[block_index];")
    out.append("    *flags = a.flags;")
    out.append("    *light = a.light;")
    out.append("    *hardness_bits = a.hardness_bits;")
    out.append("    return 0;")
    out.append("}")
    out.append("")
    out.append("} // extern \"C\"")
    out.append("")
    out.extend(emit_props_cpp(entries))
    return "\n".join(out)


# ----------------------------------------------------------------------------
# 第4轮 A-1/A-2：Java 侧改为“薄镜像”。数据全部在 C++：运行时由宿主经环境变量
# MCCHAJIAN_REG_TABLE 提供 state→blockIndex 表（u16×29671），MCCHAJIAN_DEFAULT_STATE
# 提供 blockIndex→defaultState 表（u16×1166），Java 用 Unsafe 直读（0 JNI）。
# 故 Java 产物与 blocks.json 内容无关，是确定性模板——不再内嵌名字表/区间表/属性表
# /二分。C++ 产物逻辑完全不变。
#
# P1（修 A-5 + algoA#9）：
#   - defaultState 改直读 C++ 默认表（**不是** minState：1166 里 626 个 default != min，
#     如 grass_block min=8/default=9）；
#   - findBlock(name) 与 stateOfMaterial(Material) 各用启动期建一次的索引（O(1)），
#     不再每次全扫 29671 项（改前 5,461 ns/次、20,744 B/次）。
#
# 第 7 轮 P1（契约 docs/contracts/registry-mirror-v1.md v1.1）：
#   - 删常驻名字表 NAME_SLOT（short[4096] = 8,216 B，外部调用方 0）与最小 state 表
#     Mins.TABLE（short[1166] = 2,355 B，0 调用方）；名字解析改 Material.valueOf →
#     ORD_TO_BLOCK（O(1)、0 常驻副本、非法名回 -1）；
#   - ~~重新引入紧凑读缓存~~：第 7 轮实测**否决**——同 JVM 对照下直读 0.609 ns 反而
#     快于 59 KiB 缓存的 0.718–0.959 ns（多一个分支 + 多一条竞争 cache line 的数组），
#     故最终**不加任何 state→Material 常驻缓存**，热路径直接
#     `MATERIALS[getShort(TABLE_BASE + state*2)]`（两条依赖 load、单分支）。
#     常驻派生结构仅 MATERIALS(4,664 B) + ORD_TO_BLOCK(2,332 B) ≈ 7 KiB。
#
# 启动性能 P0（本轮）：
#   - MATERIALS 改为**生成期常量表**（按 blocks.json 的 name 序直接写 1,166 个
#     Material.<NAME> 引用；与旧实现"反射 BlockType.getDeclaredFields + 小写名
#     TimSort + 1,166×Material.valueOf"的结果逐项相同）。反射扫描、TimSort、
#     正则 Pattern 与 valueOf 全部消失，也不再触发 BlockType 枚举初始化；
#     生成器同时做一次"blocks.json name ↔ Material 常量"一致性校验（缺失即构建期
#     报错，绝不产出编译不过的表）。
#   - ORD_TO_BLOCK 仍由 MATERIALS 反建（1,166 次 ordinal 直读 ≈0.1 ms），不反射、
#     不 valueOf，结果与旧实现逐字节相同。
# ----------------------------------------------------------------------------
JAVA_THIN_SOURCE = r'''// ============================================================================
//  本文件由 tools/regigen/gen_registry.py 生成（薄镜像模板），请勿手改。
//  注册表镜像（第 4 轮 A-1/A-2 + P1 修 A-5/algoA#9 + 第 7 轮 P1 紧凑读缓存）；
//  契约 docs/contracts/registry-mirror-v1.md v1.1
//
//  唯一真源在 C++，宿主在 JVM 创建前把两张只读表地址写入环境变量（十进制字符串）：
//    MCCHAJIAN_REG_TABLE     → u16[29671]：state → blockIndex
//    MCCHAJIAN_DEFAULT_STATE → u16[1166] ：blockIndex → default state（**真实默认组合**）
//  Java 侧用 UnsafeAccess.getShort(base + i*2) 直读，读路径 0 次 JNI、0 字节分配。
//
//  索引（启动期各建一次，之后 O(1)、无分配）：
//    MATERIALS    blockIndex → Material（**生成期常量表**：blocks.json name 序 =
//                 注册表 blockIndex 序；生成器直接写 Material.<NAME> 常量引用，
//                 不再反射 BlockType 字段/排序/valueOf）
//    ORD_TO_BLOCK Material.ordinal → blockIndex（short[]，-1 = 不在注册表；由
//                 MATERIALS 反建，0 反射、0 valueOf）
//  state → Material 的热路径**不加缓存**：直接 MATERIALS[getShort(TABLE_BASE+state*2)]
//  （第 7 轮实测：0.609 ns，优于 59 KiB 惰性缓存的 0.718–0.959 ns）。
//
//  第 7 轮 P1 起**不再有**常驻名字表/最小 state 表：名字解析交给 L2
//  {@code Material.valueOf}（枚举内建静态表）再经 ORD_TO_BLOCK 直取；min ≠ default，
//  故 minState 反建表整体删除（契约 registry-mirror-v1.1 §4）。
//
//  环境变量缺失时**可判定地降级**（抛清晰异常），绝不返回猜测值。
//
//  G3（本轮，真实 bug 修复）：新增 **方块物品别名表**（BlockItem：item 名 != block 名，
//  如 minecraft:redstone→minecraft:redstone_wire）。权威来源 @ITEM_ALIAS_DOC@。
//  blockIndexOf 仅在"直接映射不存在"时回退别名表，既有 block material 逐项不变。
// ============================================================================
package com.mcchajian.rt;

import java.util.Arrays;
import java.util.Locale;

import org.bukkit.Material;

public final class BlockRegistry {

    /**
     * 生成期数据指纹：状态总数（= blocks.json 的 state 覆盖数）。
     *
     * <p>R3（P1，修审查 B7/Q5）：**不再**把 29671 当运行期硬编码上限 —— 真正的运行期
     * 真源是 MCLAYOUT 清单的 {@code REGTABLE.capacity}（见 {@link #STATE_COUNT}）；
     * 本常量只用于"生成期数据 ↔ 运行期清单"的双向校验（fail-fast）。
     */
    private static final int GEN_EXPECT_STATE_COUNT = @GEN_STATE_COUNT@;
    /** 生成期数据指纹：方块总数（= blocks.json 条目数）；作用同上。 */
    private static final int GEN_EXPECT_BLOCK_COUNT = @GEN_BLOCK_COUNT@;

    /**
     * 状态总数：运行期从 MCLAYOUT 清单 {@code REGTABLE.capacity} 读取（单一真源）；
     * 清单缺失时回退生成期指纹（旧硬编码 fallback 保留一版过渡）。
     */
    public static final int STATE_COUNT =
            ShmLayout.capacityOr(ShmLayout.REGTABLE, GEN_EXPECT_STATE_COUNT);
    /**
     * 方块总数：运行期从 MCLAYOUT 清单 {@code DEFAULTSTATE.capacity} 读取；
     * 清单缺失时回退生成期指纹。
     */
    public static final int BLOCK_COUNT =
            ShmLayout.capacityOr(ShmLayout.DEFAULTSTATE, GEN_EXPECT_BLOCK_COUNT);
    /** air 在名字序下的 blockIndex（C++ mc_reg_block_of_state_exact 越界同值）。 */
    private static final int AIR_BLOCK_INDEX = 19;

    /** C++ state 表基址（0 = 环境变量缺失）。 */
    private static final long TABLE_BASE = readEnvBase("MCCHAJIAN_REG_TABLE");
    /** C++ default state 表基址（0 = 环境变量缺失）。 */
    private static final long DEFAULT_BASE = readEnvBase("MCCHAJIAN_DEFAULT_STATE");
    /**
     * blockIndex → Material（**生成期常量表**：顺序 = blocks.json 的 name 序 =
     * 注册表 blockIndex 序）。
     *
     * <p>与旧实现"反射 {@code BlockType.getDeclaredFields()} + 1,166 名小写
     * TimSort + 1,166×{@code Material.valueOf}"的结果**逐项相同**，但启动期只剩
     * 数组常量赋值：0 反射、0 排序、0 {@code valueOf}，也不再触发
     * {@code BlockType} 枚举初始化（省下 ≈30–70 ms 启动时间）。
     */
    private static final Material[] MATERIALS = {
@MATERIALS_TABLE@
    };
    /** Material.ordinal → blockIndex（类初始化时由 {@link #MATERIALS} 反建；-1 = 不在注册表）。 */
    private static final short[] ORD_TO_BLOCK = buildOrdToBlock();

    // ------------------------------------------------------------------
    //  G3（真实 bug 修复，append-only）：**方块物品别名**。
    //
    //  为什么需要：BlockItem 的 item 注册名不一定等于它放置出的 block 注册名，例如
    //  item minecraft:redstone（红石粉）放置得到 minecraft:redstone_wire。旧实现
    //  只有 "Material.ordinal → blocks.json 的 block 名" 一张表，Material.REDSTONE
    //  不是 block material（无对应 block 条目）→ blockIndexOf 返回 -1 →
    //  InventoryBridge.placeHeldBlock 把红石粉判成"非方块不可放置"。
    //
    //  权威来源（铁律第四条）：reference/mcdata/item_block_alias.json，由 NMS 探针
    //  tools/codegen/lootgen/probe/ItemBlockAliasProbe.java 遍历
    //  BuiltInRegistries.ITEM 的 instanceof BlockItem 导出（Paper 1.21.11）。
    //  只记录 itemName != blockName 的条目；同名条目不需要别名。
    //
    //  影响面（诚实声明）：blockIndexOf 在"直接映射不存在"时才回退别名表 ——
    //  既有 block material 的返回值逐项不变；只是 14 个 BlockItem 物品材料
    //  （REDSTONE/STRING/WHEAT_SEEDS/...) 从 -1 变成其真实方块索引。
    //  这也会让 Material.isBlock() 对这 14 项返回 true（Bukkit 语义偏差，但
    //  与"它们确实是可放置方块物品"的 vanilla 事实一致）。
    // ------------------------------------------------------------------
    /** 别名表 item 名（Material 枚举名）。 */
    private static final String[] ITEM_ALIAS_NAMES = {
@ITEM_ALIAS_NAMES@
    };
    /** 别名表 Material（与 ITEM_ALIAS_NAMES 一一对应）。 */
    private static final Material[] ITEM_ALIAS_MATERIALS = {
@ITEM_ALIAS_MATERIALS@
    };
    /** 别名表目标 blockIndex（与 ITEM_ALIAS_MATERIALS 一一对应，blocks.json name 序）。 */
    private static final short[] ITEM_ALIAS_BLOCKS = {
@ITEM_ALIAS_BLOCKS@
    };
    /** Material.ordinal → 别名 blockIndex（-1 = 无别名）；类初始化时反建，O(1)。 */
    private static final short[] ORD_TO_BLOCK_ALIAS = buildOrdToAlias();
    static {
        // R3（P1，修审查 B7/Q5）：类加载期做"生成期数据指纹 ↔ 运行期 MCLAYOUT 清单"
        // 双向校验（fail-fast）。清单存在时，任一区 capacity/bytes 被篡改或与生成期
        // 注册表漂移 -> 直接抛 IllegalStateException，绝不按错误的容量静默越界读。
        ShmLayout.requireCapacity(ShmLayout.REGTABLE, GEN_EXPECT_STATE_COUNT, "state→blockIndex");
        ShmLayout.requireCapacity(ShmLayout.DEFAULTSTATE, GEN_EXPECT_BLOCK_COUNT, "blockIndex→defaultState");
        ShmLayout.requireU16TableBytes(ShmLayout.REGTABLE, GEN_EXPECT_STATE_COUNT);
        ShmLayout.requireU16TableBytes(ShmLayout.DEFAULTSTATE, GEN_EXPECT_BLOCK_COUNT);
        if (STATE_COUNT != GEN_EXPECT_STATE_COUNT || BLOCK_COUNT != GEN_EXPECT_BLOCK_COUNT) {
            throw new IllegalStateException("MCLAYOUT 容量 " + STATE_COUNT + "/" + BLOCK_COUNT
                    + " 与生成期注册表 " + GEN_EXPECT_STATE_COUNT + "/" + GEN_EXPECT_BLOCK_COUNT
                    + " 不一致（清单被篡改或版本漂移）");
        }
        // 类加载期就校验两张 C++ 表可用（fail-fast），把校验从每条读路径上摘掉。
        requireTable();
        requireDefaultTable();
    }

    private BlockRegistry() {
    }

    private static long readEnvBase(final String var) {
        final String raw = System.getenv(var);
        if (raw == null || raw.trim().isEmpty()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /** state 表不可用时抛清晰异常（可判定降级，不静默给错值）。 */
    private static void requireTable() {
        if (TABLE_BASE == 0L) {
            throw new IllegalStateException(
                    "MCCHAJIAN_REG_TABLE 未设置：注册表 state 表不可用。"
                    + " 需由宿主在 JVM 创建前导出 C++ mc_reg_state_table() 地址（十进制）。");
        }
        if (!UnsafeAccess.available()) {
            throw new IllegalStateException(
                    "sun.misc.Unsafe 不可用：无法 0-JNI 直读注册表 state 表。");
        }
    }

    /** default state 表不可用时抛清晰异常（A-5：绝不退化为 minState 猜值）。 */
    private static void requireDefaultTable() {
        if (DEFAULT_BASE == 0L) {
            throw new IllegalStateException(
                    "MCCHAJIAN_DEFAULT_STATE 未设置：默认 state 表不可用。"
                    + " 需由宿主在 JVM 创建前导出 C++ mc_reg_default_state_table() 地址（十进制）。");
        }
        if (!UnsafeAccess.available()) {
            throw new IllegalStateException(
                    "sun.misc.Unsafe 不可用：无法 0-JNI 直读注册表 default state 表。");
        }
    }

    /** 一次性构建 Material.ordinal → blockIndex（-1 = 不在注册表；之后 O(1)、无分配）。 */
    private static short[] buildOrdToBlock() {
        final short[] out = new short[Material.values().length];
        Arrays.fill(out, (short) -1);
        for (int i = 0; i < MATERIALS.length; i++) {
            out[MATERIALS[i].ordinal()] = (short) i;
        }
        return out;
    }

    /** 一次性构建 Material.ordinal → 别名 blockIndex（-1 = 无别名；之后 O(1)、无分配）。 */
    private static short[] buildOrdToAlias() {
        final short[] out = new short[Material.values().length];
        Arrays.fill(out, (short) -1);
        for (int i = 0; i < ITEM_ALIAS_MATERIALS.length; i++) {
            out[ITEM_ALIAS_MATERIALS[i].ordinal()] = ITEM_ALIAS_BLOCKS[i];
        }
        return out;
    }

    /** state → blockIndex（0 JNI 直读；越界回 air）。 */
    public static int blockOfState(int state) {
        if (state < 0 || state >= STATE_COUNT) {
            return AIR_BLOCK_INDEX;
        }
        requireTable();
        return UnsafeAccess.getShort(TABLE_BASE + ((long) state << 1)) & 0xFFFF;
    }

    /** blockIndex → Material；越界回 {@link Material#AIR}。 */
    public static Material materialOf(int blockIndex) {
        if (blockIndex < 0 || blockIndex >= MATERIALS.length) {
            return Material.AIR;
        }
        return MATERIALS[blockIndex];
    }

    /**
     * state → Material：**无缓存直读**（第 7 轮实测最优形态）。
     *
     * <p>热路径 = 一次边界分支 + 一次 u16 表 load + 一次 {@code MATERIALS} 依赖 load，
     * **0 JNI、0 分配、0 常驻缓存**。实测 0.609 ns/op，优于 59 KiB 惰性缓存的
     * 0.718–0.959 ns（缓存版多一个 {@code != 0} 分支，且第三个数组与热数据争 cache line）。
     * 表可用性在类加载期由静态块 {@code requireTable()} 保证，故此处不必重复校验。
     * 越界 state 恒回 {@link Material#AIR}。
     */
    public static Material materialOfState(final int state) {
        if (state < 0 || state >= STATE_COUNT) {
            return Material.AIR;
        }
        return MATERIALS[UnsafeAccess.getShort(TABLE_BASE + ((long) state << 1)) & 0xFFFF];
    }

    /** 注册表方块名（小写）；越界回 ""。 */
    public static String blockName(int blockIndex) {
        if (blockIndex < 0 || blockIndex >= MATERIALS.length) {
            return "";
        }
        return MATERIALS[blockIndex].name().toLowerCase(Locale.ROOT);
    }

    /** state → 方块名（保留旧 API）。 */
    public static String nameOfState(int state) {
        return blockName(blockOfState(state));
    }

    /**
     * 名字（{@code Material} 枚举名，精确大小写） → blockIndex；未知 -1。
     *
     * <p>第 7 轮 P1：**删除**常驻名表（{@code short[4096]} 开放寻址，8,216 B）。名字解析直接交给 L2
     * {@code Material.valueOf}（枚举内建静态表，0 常驻副本），再经 {@link #ORD_TO_BLOCK}
     * 一次数组直取；非法名（枚举里不存在）回 -1。O(1)、0 分配、0 JNI。
     */
    public static int findBlock(final String name) {
        if (name == null || name.isEmpty()) {
            return -1;
        }
        final Material material;
        try {
            material = Material.valueOf(name);
        } catch (IllegalArgumentException notFound) {
            return -1;
        }
        return blockIndexOf(material);
    }

    /**
     * Material → blockIndex（ordinal 直取一次性数组）；未知材料 -1。
     *
     * <p>G3：直接映射不存在时回退**方块物品别名表**（见 {@link #ITEM_ALIAS_MATERIALS}）——
     * 这是"红石粉放不下去"的真实 bug 修复点；既有 block material 的返回值逐项不变。
     */
    public static int blockIndexOf(final Material material) {
        final int direct = blockIndexOfDirect(material);
        if (direct >= 0) {
            return direct;
        }
        return blockIndexOfItemAlias(material);
    }

    /** 直接映射（blocks.json 的 block 名表）；无则 -1。语义与 G3 之前的 blockIndexOf 完全一致。 */
    public static int blockIndexOfDirect(final Material material) {
        if (material == null) {
            return -1;
        }
        final int ord = material.ordinal();
        if (ord < 0 || ord >= ORD_TO_BLOCK.length) {
            return -1;
        }
        return ORD_TO_BLOCK[ord];
    }

    /** 方块物品别名映射（BlockItem：item 名 != block 名时）；无别名 -1。 */
    public static int blockIndexOfItemAlias(final Material material) {
        if (material == null) {
            return -1;
        }
        final int ord = material.ordinal();
        if (ord < 0 || ord >= ORD_TO_BLOCK_ALIAS.length) {
            return -1;
        }
        return ORD_TO_BLOCK_ALIAS[ord];
    }

    /** 别名条目数（诊断；0 = 生成期没有 item_block_alias.json）。 */
    public static int itemAliasCount() {
        return ITEM_ALIAS_MATERIALS.length;
    }

    /**
     * blockIndex → <b>默认</b> state（直读 C++ default state 表，0 JNI）。
     *
     * <p>A-5 契约：{@code blocks.json} 中同一方块的默认 state 并不总等于其最小 state
     * ——1166 个方块里 626 个不同（如 {@code grass_block}：min=8、default=9）。故本值
     * **不能**由 state→blockIndex 表反推，也**不得**退化为 {@code minState}。表由
     * C++ {@code mc_reg_block_default_state(block)} 逐块填充，宿主经环境变量
     * {@code MCCHAJIAN_DEFAULT_STATE} 交出地址；缺失时抛清晰异常（不猜值）。
     */
    public static int defaultState(final int blockIndex) {
        if (blockIndex < 0 || blockIndex >= BLOCK_COUNT) {
            return 0;
        }
        requireDefaultTable();
        return UnsafeAccess.getShort(DEFAULT_BASE + ((long) blockIndex << 1)) & 0xFFFF;
    }

    /** Material → 默认 state；未知材料回 0（air）。O(1)，无分配。 */
    public static int stateOfMaterial(final Material material) {
        final int idx = blockIndexOf(material);
        return (idx >= 0) ? defaultState(idx) : 0;
    }

    public static int airBlockIndex() {
        return AIR_BLOCK_INDEX;
    }

    /** 诊断：Java 侧是否拿到 C++ 表（供自检/日志）。 */
    public static boolean hasTable() {
        return TABLE_BASE != 0L && UnsafeAccess.available();
    }

    /** 诊断：Java 侧是否拿到 C++ default state 表（供自检/日志）。 */
    public static boolean hasDefaultTable() {
        return DEFAULT_BASE != 0L && UnsafeAccess.available();
    }

    /** 诊断：C++ 表基址。 */
    public static long tableBase() {
        return TABLE_BASE;
    }

    /** 诊断：C++ default state 表基址。 */
    public static long defaultTableBase() {
        return DEFAULT_BASE;
    }

    // 自检（默认关闭；设 MCCHAJIAN_REG_SELFTEST=1 时在类初始化打印到 stderr）：
    // 对 Java 直读到的表计算 FNV（应与 C++ --reg-table 的 fnv 相同），并抽验 sample 状态。
    static {
        if (System.getenv("MCCHAJIAN_REG_SELFTEST") != null) {
            selfTest();
        }
    }

    private static void selfTest() {
        if (!hasTable()) {
            System.err.println("[regselftest] table unavailable");
            return;
        }
        long fnv = 0xcbf29ce484222325L;
        for (int s = 0; s < STATE_COUNT; s++) {
            final int b = UnsafeAccess.getShort(TABLE_BASE + ((long) s << 1)) & 0xFFFF;
            fnv ^= b;
            fnv *= 0x100000001b3L;
        }
        System.err.printf("[regselftest] base=0x%X fnv=0x%016X len=%d%n",
                TABLE_BASE, fnv, STATE_COUNT);
        final int g = blockIndexOf(Material.GRASS_BLOCK);
        System.err.printf("[regselftest] default base=0x%X len=%d grass_block=%d%n",
                DEFAULT_BASE, BLOCK_COUNT, (g >= 0 && hasDefaultTable()) ? defaultState(g) : -1);
        final int[] probe = {0, 10, 29670};
        for (final int st : probe) {
            final int bi = blockOfState(st);
            System.err.printf("[regselftest] state=%d blockIndex=%d name=%s%n", st, bi, blockName(bi));
        }
    }
}
'''


def load_material_constants(repo_root):
    """Read the generated Material enum's constant names (build-time consistency check).

    The Material enum is produced by the API generator (tools/codegen), not by this
    script; blocks.json only knows block names.  To emit a compile-time
    ``Material[]`` table we must be sure every block name has a matching Material
    constant.  Returns a set of constant names, or None when the file is absent
    (the check is then skipped; javac will still fail loudly on a bad name).
    """
    path = os.path.join(repo_root, "tools", "codegen", "gen-api", "org", "bukkit",
                        "Material.java")
    if not os.path.isfile(path):
        return None
    with open(path, "rb") as fh:
        text = fh.read().decode("utf-8", errors="replace")
    for line in text.splitlines():
        stripped = line.strip()
        if (line.startswith("    ") and not line.startswith("     ")
                and stripped.endswith(";") and stripped[:1].isupper()):
            body = stripped[:-1]
            consts = [c.strip() for c in body.split(",")]
            if len(consts) < 100:
                continue
            ok = all(c[:1].isupper() and all(ch.isalnum() or ch == "_" for ch in c)
                     for c in consts)
            if ok:
                return set(consts)
    return None


def emit_materials_table(entries, material_constants):
    """Emit the compile-time ``MATERIALS`` initializer (name-sorted == blockIndex order)."""
    refs = []
    for e in entries:
        name = e["name"]
        if not name[:1].isalpha() or not all(ch.isalnum() or ch == "_" for ch in name):
            die("block name %r cannot be mapped to a Java identifier" % name)
        const = name.upper()
        if material_constants is not None and const not in material_constants:
            die("block %r has no org.bukkit.Material constant %s "
                "(blocks.json drifted from the gen-api Material.java)"
                % (name, const))
        refs.append("Material." + const)
    lines = []
    for i in range(0, len(refs), 4):
        lines.append("        " + ", ".join(refs[i:i + 4]) + ",")
    return "\n".join(lines)


def emit_item_alias_table(aliases, entries, material_constants):
    """Emit the three Java initializers of the BlockItem alias table."""
    name_refs = []
    mat_refs = []
    block_refs = []
    block_index = {e["name"]: i for i, e in enumerate(entries)}
    for a in aliases:
        item = a["item"]
        block = a["block"]
        if block not in block_index:
            die("item alias %r -> block %r 不在 blocks.json" % (item, block))
        const = item.upper()
        if material_constants is not None and const not in material_constants:
            die("item alias %r 没有 org.bukkit.Material 常量 %s" % (item, const))
        name_refs.append("\"%s\"" % const)
        mat_refs.append("Material." + const)
        block_refs.append(str(block_index[block]))
    def wrap(items, per_line=4):
        lines = []
        for i in range(0, len(items), per_line):
            lines.append("        " + ", ".join(items[i:i + per_line]) + ",")
        return "\n".join(lines) if lines else "        "
    return wrap(name_refs), wrap(mat_refs), wrap(block_refs)


def emit_java(package, cls, source_rel, sha, entries, state_order, air_index,
              material_constants=None, aliases=None, alias_source="", alias_sha="",
              alias_count=0):
    # 薄镜像模板 + 两处生成期数据指纹（state/block 总数）+ 生成期 MATERIALS 常量表。
    # MATERIALS 由 blocks.json 的 name 序直接写成 Material.<NAME> 引用，与旧实现
    # "反射 BlockType 字段 + 小写名排序 + valueOf" 的结果逐项相同（启动期零反射/零排序）。
    state_count = sum(int(e["max"]) - int(e["min"]) + 1 for e in entries)
    block_count = len(entries)
    src = JAVA_THIN_SOURCE
    src = src.replace("@GEN_STATE_COUNT@", str(state_count))
    src = src.replace("@GEN_BLOCK_COUNT@", str(block_count))
    names, mats, blocks = emit_item_alias_table(aliases or [], entries, material_constants)
    src = src.replace("@MATERIALS_TABLE@", emit_materials_table(entries, material_constants))
    src = src.replace("@ITEM_ALIAS_NAMES@", names)
    src = src.replace("@ITEM_ALIAS_MATERIALS@", mats)
    src = src.replace("@ITEM_ALIAS_BLOCKS@", blocks)
    doc = "%s（sha256=%s，%d 条）" % (alias_source or "无别名表", alias_sha or "-",
                                     alias_count)
    src = src.replace("@ITEM_ALIAS_DOC@", doc)
    return src


def write_text(path, text):
    d = os.path.dirname(os.path.abspath(path))
    if d and not os.path.isdir(d):
        os.makedirs(d, exist_ok=True)
    data = text.encode("utf-8")
    with open(path, "wb") as fh:
        fh.write(data)


def main(argv=None):
    here = os.path.dirname(os.path.abspath(__file__))
    repo_root = os.path.dirname(os.path.dirname(here))

    ap = argparse.ArgumentParser(description="Generate block registry (C++ + Java).")
    ap.add_argument("--blocks", default=os.path.join(repo_root, "reference", "mcdata", "blocks.json"))
    ap.add_argument("--out-cpp", default=os.path.join(repo_root, "native", "gen", "block_registry.gen.cpp"))
    ap.add_argument("--out-java", default=os.path.join(repo_root, "java", "rt", "src", "com", "mcchajian", "rt", "BlockRegistry.java"))
    ap.add_argument("--item-alias", default=os.path.join(repo_root, "reference", "mcdata", "item_block_alias.json"),
                    help="BlockItem 别名表（reference/mcdata/item_block_alias.json）")
    ap.add_argument("--source-label", default=None,
                    help="Label of the data source in the header comment (default: repo-relative).")
    args = ap.parse_args(argv)

    data, sha = load_blocks(args.blocks)
    ordered, entries, state_to_block, air_index = validate_and_index(data)

    if args.source_label:
        source_rel = args.source_label
    else:
        try:
            source_rel = os.path.relpath(args.blocks, repo_root).replace("\\", "/")
        except ValueError:
            source_rel = args.blocks

    cpp = emit_cpp(source_rel, sha, entries, state_to_block, air_index)
    state_order = sorted(range(len(entries)), key=lambda i: entries[i]["min"])
    material_constants = load_material_constants(repo_root)
    aliases, alias_rel, alias_sha, alias_count = load_item_alias(args.item_alias, repo_root)
    java = emit_java("com.mcchajian.rt", "BlockRegistry", source_rel, sha, entries,
                     state_order, air_index, material_constants=material_constants,
                     aliases=aliases, alias_source=alias_rel, alias_sha=alias_sha,
                     alias_count=alias_count)

    write_text(args.out_cpp, cpp)
    write_text(args.out_java, java)

    sys.stdout.write("[gen-registry] blocks=%d states=%d air_index=%d\n"
                     % (len(entries), len(state_to_block), air_index))
    sys.stdout.write("[gen-registry] material-consts=%s\n"
                     % ("checked(%d)" % len(material_constants)
                        if material_constants is not None else "unchecked"))
    sys.stdout.write("[gen-registry] sha256=%s\n" % sha)
    sys.stdout.write("[gen-registry] item-aliases=%d (%s)\n"
                     % (alias_count, alias_rel or "none"))
    sys.stdout.write("[gen-registry] cpp =%s\n" % args.out_cpp)
    sys.stdout.write("[gen-registry] java=%s\n" % args.out_java)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
