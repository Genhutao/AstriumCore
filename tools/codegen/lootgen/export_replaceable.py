#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/lootgen/export_replaceable.py
#
#  构建期数据导出：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象导出
#  「每个 block-state 是否可被放置替换」（canBeReplaced 的无参版本 + 上下文版本），
#  产出三件确定性产物：
#
#    1) reference/mcdata/block_replaceable.json     数据/证据（新建）
#    2) native/gen/block_replaceable.gen.cpp        C++ 逐 state 位平面（native 放置校验用）
#    3) （Java 侧位平面由 gen_java.py 读本 JSON 生成，见 STATE_REPLACEABLE）
#
#  权威（铁律第四条：从 NMS 导出，不猜）：
#    · 无参 `BlockState.canBeReplaced()` = Bukkit `Block#isReplaceable()` 的逐字节实现
#      （javap 实测 CraftBlock#isReplaceable → getNMS().canBeReplaced()Z）；
#    · 带上下文 `canBeReplaced(BlockPlaceContext)` = vanilla `BlockPlaceContext.canPlace()`
#      的权威谓词；11 个方块类重写它用于「同类方块合并」，其余回落无参版本。
#
#  用法（仓库根）：
#    python tools/codegen/lootgen/export_replaceable.py
#    python tools/codegen/lootgen/export_replaceable.py --server-jar <path> --libraries <dir>
#    python tools/codegen/lootgen/export_replaceable.py --check   （只比对现有产物）
#
#  依赖：_testserver/versions/1.21.11/paper-1.21.11.jar + _testserver/libraries
#  （与 export_block_props.py / export_placement_rules.py 同一约定；缺任何
#   一个都明确报错，绝不伪造数据）。
# ============================================================================
from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
PROBE_DIR = os.path.join(HERE, "probe")
PROBE_SRC = os.path.join(PROBE_DIR, "ReplaceableProbe.java")
SUPPORT_SRC = os.path.join(PROBE_DIR, "PlacementProbe.java")  # 复用 FakeLevel（同一空气世界）
DEFAULT_SERVER_JAR = os.path.join(
    ROOT, "_testserver", "versions", "1.21.11", "paper-1.21.11.jar")
DEFAULT_LIBRARIES = os.path.join(ROOT, "_testserver", "libraries")
BLOCKS_JSON = os.path.join(ROOT, "reference", "mcdata", "blocks.json")
OUT_JSON = os.path.join(ROOT, "reference", "mcdata", "block_replaceable.json")
OUT_CPP = os.path.join(ROOT, "native", "gen", "block_replaceable.gen.cpp")

SCHEMA = "mcchajian-block-replaceable-v1"
EXPECT_BLOCK_COUNT = 1166
EXPECT_STATE_COUNT = 29671


def die(msg: str) -> None:
    sys.stderr.write("[lootgen/replaceable] ERROR: %s\n" % msg)
    raise SystemExit(1)


def library_jars(libraries_dir: str) -> list[str]:
    jars = []
    for dirpath, _dirnames, filenames in os.walk(libraries_dir):
        for name in filenames:
            if name.endswith(".jar"):
                jars.append(os.path.join(dirpath, name))
    jars.sort()
    return jars


def build_classpath(server_jar: str, libraries_dir: str, probe_classes: str) -> str:
    # 顺序至关重要：Paper 服务端 jar 内置 patched com.mojang.logging.LogUtils，
    # 必须先于 libraries 里的同包类（否则 Bootstrap 抛 NoSuchMethodError）。
    parts = [probe_classes, os.path.abspath(server_jar)]
    parts.extend(library_jars(libraries_dir))
    return os.pathsep.join(parts)


def run_probe(server_jar: str, libraries_dir: str) -> str:
    if not os.path.isfile(server_jar):
        die("缺少服务端 jar：%s（本地 _testserver 未安装；见 README）" % server_jar)
    if not os.path.isdir(libraries_dir):
        die("缺少服务端运行库目录：%s" % libraries_dir)
    for src in (PROBE_SRC, SUPPORT_SRC):
        if not os.path.isfile(src):
            die("缺少探针源码：%s" % src)

    work = tempfile.mkdtemp(prefix="mcchajian-replaceable-")
    try:
        cp = build_classpath(server_jar, libraries_dir, work)
        javac = os.environ.get("JAVAC") or shutil.which("javac")
        if not javac:
            die("找不到 javac（需 JDK 21；scripts/env.ps1 会设置 JAVA_HOME）")
        # 两个源一起编译：ReplaceableProbe 复用 PlacementProbe.FakeLevel（同包）。
        proc = subprocess.run(
            [javac, "-proc:none", "-J-Duser.language=en", "-J-Duser.country=US",
             "-encoding", "UTF-8", "-cp", cp, "-d", work, SUPPORT_SRC, PROBE_SRC],
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针编译失败（exit %d）：\n%s" % (proc.returncode, proc.stderr.strip()))

        java = os.environ.get("JAVA") or shutil.which("java")
        if not java:
            die("找不到 java（需 JDK 21）")
        out_file = os.path.join(work, "replaceable.tsv")
        proc = subprocess.run(
            [java, "-Duser.language=en", "-cp", cp, "ReplaceableProbe", out_file],
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针运行失败（exit %d）：\n%s\n%s"
                % (proc.returncode, (proc.stdout or "")[-4000:], (proc.stderr or "")[-4000:]))
        with open(out_file, encoding="utf-8", newline="") as fh:
            return fh.read()
    finally:
        shutil.rmtree(work, ignore_errors=True)


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def parse_rle(text: str, allowed: set[str]) -> list[tuple[int, str]]:
    if not text:
        die("空 RLE")
    out = []
    for token in text.split(","):
        parts = token.split(":")
        if len(parts) != 2:
            die("RLE token 非法：%r（整串 %r）" % (token, text))
        try:
            count = int(parts[0])
        except ValueError:
            die("RLE count 非法：%r" % token)
        if count <= 0:
            die("RLE count 非正：%r" % token)
        if parts[1] not in allowed:
            die("RLE value 非法：%r（允许 %r）" % (token, allowed))
        out.append((count, parts[1]))
    return out


def expand_rle(text: str, allowed: set[str]) -> list[str]:
    rle = parse_rle(text, allowed)
    for i in range(1, len(rle)):
        if rle[i][1] == rle[i - 1][1]:
            die("RLE 相邻段同值（未合并）：%r" % text)
    return [v for count, v in rle for _ in range(count)]


def parse(text: str) -> tuple[dict, dict, list[dict], list[dict], list[dict]]:
    lines = text.splitlines()
    if not lines or not lines[0].startswith("# version="):
        die("探针输出缺少 header（首行 %r）" % (lines[0] if lines else ""))
    header = {}
    for kv in lines[0][len("# "):].split():
        k, _, v = kv.partition("=")
        header[k] = v
    if header.get("version") != "1.21.11":
        die("探针版本 %r != 1.21.11" % header.get("version"))
    if int(header.get("blocks", "0")) != EXPECT_BLOCK_COUNT:
        die("探针方块数 %s != %d" % (header.get("blocks"), EXPECT_BLOCK_COUNT))
    if int(header.get("states", "0")) != EXPECT_STATE_COUNT:
        die("探针 state 数 %s != %d" % (header.get("states"), EXPECT_STATE_COUNT))

    rows: dict[str, dict] = {}
    ovr: list[dict] = []
    cross: list[dict] = []
    data_lines = 0
    for ln in lines[1:]:
        if ln.startswith("# OVR "):
            parts = ln.split()
            if len(parts) != 4:
                die("OVR 行非法：%r" % ln)
            ovr.append({"block": parts[2], "cls": parts[3]})
            continue
        if ln.startswith("# INCONSIST "):
            cross.append(ln)
            continue
        if ln.startswith("#"):
            continue
        cols = ln.split("\t")
        if len(cols) != 6:
            die("探针行不是 6 列：%r" % ln)
        name, smin, smax, base_rle, ctx_rle, foreign_rle = cols
        if name in rows:
            die("重复方块：%s" % name)
        try:
            smin_i = int(smin)
            smax_i = int(smax)
        except ValueError:
            die("%s state 区间非法" % name)
        if smax_i < smin_i:
            die("%s state 区间倒序" % name)
        n = smax_i - smin_i + 1
        base = expand_rle(base_rle, {"0", "1"})
        ctx = expand_rle(ctx_rle, {str(m) for m in range(64)})
        foreign = expand_rle(foreign_rle, {str(m) for m in range(64)})
        if len(base) != n or len(ctx) != n or len(foreign) != n:
            die("%s RLE 长度 %d/%d/%d != state 数 %d"
                % (name, len(base), len(ctx), len(foreign), n))
        rows[name] = {
            "stateMin": smin_i,
            "stateMax": smax_i,
            "base": base_rle,
            "ctxSelf": ctx_rle,
            "ctxForeign": foreign_rle,
            "baseBits": base,
            "selfBits": ctx,
            "foreignBits": foreign,
        }
        data_lines += 1
    if data_lines != EXPECT_BLOCK_COUNT:
        die("数据行 %d != %d" % (data_lines, EXPECT_BLOCK_COUNT))
    stats = {k: int(v) for k, v in header.items() if k not in ("version",)}
    return stats, rows, ovr, cross, [ln for ln in lines if ln.startswith("# INCONSIST ")]


def validate_against_blocks_json(rows: dict) -> None:
    if not os.path.isfile(BLOCKS_JSON):
        die("缺少 %s（regigen 的输入，用于校验方块名/state 区间）" % BLOCKS_JSON)
    blocks = json.load(open(BLOCKS_JSON, "rb"))
    if len(blocks) != EXPECT_BLOCK_COUNT:
        die("blocks.json 方块数 %d != %d" % (len(blocks), EXPECT_BLOCK_COUNT))
    names = {b["name"] for b in blocks}
    if set(rows) != names:
        die("方块名集合不匹配：missing=%r extra=%r"
            % (sorted(names - set(rows))[:10], sorted(set(rows) - names)[:10]))
    expect_next = 0
    for b in blocks:
        name = b["name"]
        r = rows[name]
        if r["stateMin"] != b["minStateId"] or r["stateMax"] != b["maxStateId"]:
            die("%s state 区间 %d..%d != blocks.json %d..%d"
                % (name, r["stateMin"], r["stateMax"],
                   b["minStateId"], b["maxStateId"]))
        if r["stateMin"] != expect_next:
            die("%s stateMin=%d 与上一块 stateMax+1=%d 不连续"
                % (name, r["stateMin"], expect_next))
        expect_next = r["stateMax"] + 1
    if expect_next != EXPECT_STATE_COUNT:
        die("state 覆盖到 %d != %d" % (expect_next, EXPECT_STATE_COUNT))


def recompute_stats(rows: dict, ovr: list[dict], cross: list[str]) -> dict:
    base_blocks = sorted(n for n, r in rows.items() if "1" in r["baseBits"])
    ctx_blocks = sorted(n for n, r in rows.items()
                        if any(int(m) != 0 for m in r["selfBits"]))
    foreign_blocks = sorted(n for n, r in rows.items()
                            if any(int(m) != 0 for m in r["foreignBits"]))
    ctx_only = sorted(set(ctx_blocks) - set(base_blocks))
    foreign_only = sorted(set(foreign_blocks) - set(base_blocks))
    base_states = sum(r["baseBits"].count("1") for r in rows.values())
    ctx_states = sum(1 for r in rows.values() for m in r["selfBits"] if int(m) != 0)
    foreign_states = sum(1 for r in rows.values()
                         for m in r["foreignBits"] if int(m) != 0)
    return {
        "blocks": len(rows),
        "states": sum(r["stateMax"] - r["stateMin"] + 1 for r in rows.values()),
        "baseBlocks": len(base_blocks),
        "baseStates": base_states,
        "contextBlocks": len(ctx_blocks),
        "contextStates": ctx_states,
        "contextOnlyBlocks": len(ctx_only),
        "foreignBlocks": len(foreign_blocks),
        "foreignStates": foreign_states,
        "foreignOnlyBlocks": len(foreign_only),
        "overrideBlocks": len(ovr),
        "overrideClasses": len({o["cls"] for o in ovr}),
        "inconsistentForeign": len(cross),
        "baseReplaceableBlocks": base_blocks,
        "contextOnlyReplaceableBlocks": ctx_only,
        "contextReplaceableBlocks": ctx_blocks,
        "foreignReplaceableBlocks": foreign_blocks,
    }


def build_product(rows: dict, stats: dict, ovr: list[dict], cross: list[str],
                  server_jar: str) -> dict:
    # 只保留 ctxMask 非零/重写类的方块明细（JSON 体积可控且证据完整）。
    override_names = {o["block"] for o in ovr}
    override_blocks = []
    for name in sorted(override_names):
        r = rows[name]
        override_blocks.append({
            "name": name,
            "cls": next(o["cls"] for o in ovr if o["block"] == name),
            "stateMin": r["stateMin"],
            "stateMax": r["stateMax"],
            "base": r["base"],
            "ctxSelf": r["ctxSelf"],
            "ctxForeign": r["ctxForeign"],
        })
    return {
        "schema": SCHEMA,
        "version": "1.21.11",
        "source": {
            "kind": "paper-server-nms-probe",
            "serverJar": os.path.basename(server_jar),
            "serverJarSha256": sha256_file(server_jar),
            "probe": "tools/codegen/lootgen/probe/ReplaceableProbe.java",
            "context": ("无参 canBeReplaced()（= Bukkit Block#isReplaceable 的逐字节实现）"
                        " + canBeReplaced(BlockPlaceContext)（FakeLevel: P 处返回被测 state、"
                        "item=本方块物品、clickedFace=0..5、player=null 与 vanilla at() 同构）"),
            "note": ("native 放置校验使用无参版本（= CraftBlock#isReplaceable）；"
                     "context 版本只用于「同类方块合并」（slab/snow/candle/... 11 类），"
                     "本运行时的放置流水线未实现合并后的 state 计算，故显式拒绝——"
                     "宁可拒绝合并，也不写错误 state。"),
        },
        "stats": stats,
        "contextOverrideBlocks": override_blocks,
        "inconsistentForeign": cross,
        "blocks": {
            name: {"stateMin": r["stateMin"], "stateMax": r["stateMax"],
                   "replaceable": r["base"]}
            for name, r in rows.items()
        },
    }


def write_product(product: dict) -> None:
    os.makedirs(os.path.dirname(OUT_JSON), exist_ok=True)
    text = json.dumps(product, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    with open(OUT_JSON, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


def cpp_hex_bits(bits: list[str], byte_count: int) -> str:
    """bit i = byte[i>>3] 的 bit (i&7)；返回大端十六进制串。"""
    assert len(bits) == byte_count * 8, "位平面长度 != 字节数*8（构建期 assert）"
    out = bytearray(byte_count)
    for i, v in enumerate(bits):
        if v == "1":
            out[i >> 3] |= 1 << (i & 7)
    return "".join("%02x" % b for b in out)


def hex_literal(hexstr: str, indent: str = "    ") -> list[str]:
    lines = []
    chunk = 96
    for i in range(0, len(hexstr), chunk):
        piece = hexstr[i:i + chunk]
        lines.append(indent + "\"%s\"" % piece + (";" if i + chunk >= len(hexstr) else ""))
    return lines


def write_cpp(rows: dict) -> None:
    n = EXPECT_STATE_COUNT
    bytes_count = (n + 7) // 8
    padded = bytes_count * 8
    ctx_bytes = (n * 6 + 7) // 8
    ctx_padded = ctx_bytes * 8
    base_bits = ["0"] * padded
    self_bits = ["0"] * ctx_padded      # bit index = state * 6 + face
    foreign_bits = ["0"] * ctx_padded
    for name, r in rows.items():
        expected = r["stateMax"] - r["stateMin"] + 1
        state_min_hint = name
        assert len(r["baseBits"]) == expected, "RLE 长度 != state 数（构建期 assert）"
        assert len(r["selfBits"]) == expected, "RLE 长度 != state 数（构建期 assert）"
        assert len(r["foreignBits"]) == expected, "RLE 长度 != state 数（构建期 assert）"
        base = r["stateMin"]
        for i in range(expected):
            base_bits[base + i] = r["baseBits"][i]
            self_mask = int(r["selfBits"][i])
            foreign_mask = int(r["foreignBits"][i])
            if self_mask < 0 or self_mask > 63 or foreign_mask < 0 or foreign_mask > 63:
                die("%s state %d mask 越界（构建期 assert）" % (state_min_hint, i))
            for face in range(6):
                if (self_mask >> face) & 1:
                    self_bits[(base + i) * 6 + face] = "1"
                if (foreign_mask >> face) & 1:
                    foreign_bits[(base + i) * 6 + face] = "1"
    if base_bits.count("1") == 0:
        die("base 位平面全 0（导出失败）")

    hex_base = cpp_hex_bits(base_bits, bytes_count)
    hex_self = cpp_hex_bits(self_bits, ctx_bytes)
    hex_foreign = cpp_hex_bits(foreign_bits, ctx_bytes)
    assert len(hex_base) == bytes_count * 2
    assert len(hex_self) == ctx_bytes * 2
    assert len(hex_foreign) == ctx_bytes * 2

    body = []
    body.append("// ============================================================================")
    body.append("//  native/gen/block_replaceable.gen.cpp")
    body.append("//")
    body.append("//  生成物（禁止手改）：tools/codegen/lootgen/export_replaceable.py")
    body.append("//  数据真源：Paper 1.21.11 NMS 探针 tools/codegen/lootgen/probe/ReplaceableProbe.java")
    body.append("//    · base      = BlockState.canBeReplaced()（无参）=> Bukkit Block#isReplaceable")
    body.append("//    · ctxSelf   = canBeReplaced(BlockPlaceContext)，item=本方块物品（同类合并）")
    body.append("//    · ctxForeign= canBeReplaced(BlockPlaceContext)，item=STONE（外来方块替换，")
    body.append("//                  如 sculk_vein/glow_lichen 可被任意方块替换）")
    body.append("//  位平面：base = 1 bit/state；ctxSelf / ctxForeign = 6 bit/state（face 0..5），")
    body.append("//  下标 = state * 6 + face（与 Direction.get3DDataValue() 同序）。")
    body.append("// ============================================================================")
    body.append("#include <cstddef>")
    body.append("#include <cstdint>")
    body.append("")
    body.append("namespace {")
    body.append("")
    body.append("constexpr std::uint32_t kStateCount = %du;" % n)
    body.append("constexpr std::size_t kByteCount = %du;" % bytes_count)
    body.append("constexpr std::size_t kCtxByteCount = %du;" % ctx_bytes)
    body.append("")
    body.append("// 位平面（十六进制，按字节大端书写；bit i = bytes[i >> 3] 的 (i & 7) 位）。")
    body.append("constexpr char kBaseHex[] =")
    body.extend(hex_literal(hex_base))
    body.append("")
    body.append("constexpr char kSelfHex[] =")
    body.extend(hex_literal(hex_self))
    body.append("")
    body.append("constexpr char kForeignHex[] =")
    body.extend(hex_literal(hex_foreign))
    body.append("")
    body.append("unsigned nibble(char ch) {")
    body.append("    return (ch >= '0' && ch <= '9')")
    body.append("               ? static_cast<unsigned>(ch - '0')")
    body.append("               : static_cast<unsigned>(ch - 'a' + 10);")
    body.append("}")
    body.append("")
    body.append("struct Tables {")
    body.append("    unsigned char base[kByteCount];")
    body.append("    unsigned char self[kCtxByteCount];")
    body.append("    unsigned char foreign[kCtxByteCount];")
    body.append("    Tables() : base{}, self{}, foreign{} {")
    body.append("        for (std::size_t i = 0; i < kByteCount; ++i) {")
    body.append("            const std::size_t at = i * 2;")
    body.append("            base[i] = static_cast<unsigned char>(")
    body.append("                (nibble(kBaseHex[at]) << 4) | nibble(kBaseHex[at + 1]));")
    body.append("        }")
    body.append("        for (std::size_t i = 0; i < kCtxByteCount; ++i) {")
    body.append("            const std::size_t at = i * 2;")
    body.append("            self[i] = static_cast<unsigned char>(")
    body.append("                (nibble(kSelfHex[at]) << 4) | nibble(kSelfHex[at + 1]));")
    body.append("            foreign[i] = static_cast<unsigned char>(")
    body.append("                (nibble(kForeignHex[at]) << 4) | nibble(kForeignHex[at + 1]));")
    body.append("        }")
    body.append("    }")
    body.append("};")
    body.append("")
    body.append("const Tables& tables() {")
    body.append("    static const Tables instance;")
    body.append("    return instance;")
    body.append("}")
    body.append("")
    body.append("} // namespace")
    body.append("")
    body.append("// 无参 canBeReplaced()（= Bukkit Block#isReplaceable）：1 = 可替换。")
    body.append("extern \"C\" int mc_reg_gen_state_replaceable(std::uint32_t state) {")
    body.append("    if (state >= kStateCount) {")
    body.append("        return 0;")
    body.append("    }")
    body.append("    return (tables().base[state >> 3] >> (state & 7u)) & 1;")
    body.append("}")
    body.append("")
    body.append("// canBeReplaced(context)，item = 本方块物品：face 位（0=DOWN..5=EAST）为 1 表示可被")
    body.append("// 「同类方块合并」替换（slab/snow/candle/...；无此类语义的方块恒 0）。")
    body.append("extern \"C\" int mc_reg_gen_state_ctx_self(std::uint32_t state, std::uint32_t face) {")
    body.append("    if (state >= kStateCount || face >= 6u) {")
    body.append("        return 0;")
    body.append("    }")
    body.append("    const std::uint32_t bit = state * 6u + face;")
    body.append("    return (tables().self[bit >> 3] >> (bit & 7u)) & 1;")
    body.append("}")
    body.append("")
    body.append("// canBeReplaced(context)，item = 外来方块（STONE 代表）：face 位为 1 表示任意方块")
    body.append("// 可直接替换（multiface 家族的 sculk_vein/glow_lichen 等）。")
    body.append("extern \"C\" int mc_reg_gen_state_ctx_foreign(std::uint32_t state, std::uint32_t face) {")
    body.append("    if (state >= kStateCount || face >= 6u) {")
    body.append("        return 0;")
    body.append("    }")
    body.append("    const std::uint32_t bit = state * 6u + face;")
    body.append("    return (tables().foreign[bit >> 3] >> (bit & 7u)) & 1;")
    body.append("}")
    body.append("")
    os.makedirs(os.path.dirname(OUT_CPP), exist_ok=True)
    with open(OUT_CPP, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\n".join(body))


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(
        description="导出 1.21.11 canBeReplaced（无参 + 上下文）-> block_replaceable.json")
    ap.add_argument("--server-jar", default=DEFAULT_SERVER_JAR)
    ap.add_argument("--libraries", default=DEFAULT_LIBRARIES)
    ap.add_argument("--check", action="store_true",
                    help="不重新导出，只校验现有 JSON 与探针数据一致")
    args = ap.parse_args(argv)

    text = run_probe(args.server_jar, args.libraries)
    stats, rows, ovr, _ignored, cross = parse(text)
    validate_against_blocks_json(rows)
    derived = recompute_stats(rows, ovr, cross)
    for key in ("blocks", "states", "baseBlocks", "baseStates",
                "contextBlocks", "contextStates", "foreignBlocks", "foreignStates",
                "overrideBlocks", "overrideClasses", "inconsistentForeign"):
        if derived[key] != stats.get(key):
            die("stats %s 探针=%s 重算=%s" % (key, stats.get(key), derived[key]))
    merged = dict(stats)
    for key in ("contextOnlyBlocks", "foreignOnlyBlocks", "baseReplaceableBlocks",
                "contextOnlyReplaceableBlocks", "contextReplaceableBlocks",
                "foreignReplaceableBlocks"):
        merged[key] = derived[key]
    product = build_product(rows, merged, ovr, cross, args.server_jar)

    if args.check:
        if not os.path.isfile(OUT_JSON):
            die("现有产物不存在：%s" % OUT_JSON)
        existing = json.load(open(OUT_JSON, "rb"))
        if existing.get("schema") != SCHEMA:
            die("产物 schema 不匹配：%r" % existing.get("schema"))
        if existing.get("blocks") != product["blocks"]:
            die("现有 JSON 的 blocks 与探针数据不一致（请重新运行本脚本）")
        print("[lootgen/replaceable] check OK: %s"
              % json.dumps(product["stats"], sort_keys=True))
        return 0

    write_product(product)
    write_cpp(rows)
    print("[lootgen/replaceable] wrote %s" % OUT_JSON)
    print("[lootgen/replaceable] wrote %s" % OUT_CPP)
    print("[lootgen/replaceable] stats=%s"
          % json.dumps(product["stats"], sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
