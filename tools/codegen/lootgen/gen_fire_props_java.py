#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/lootgen/gen_fire_props_java.py
#
#  构建期生成器：reference/mcdata/fire_props.json（NMS 探针导出）
#    → java/rt/src/com/mcchajian/rt/inventory/FirePropsData.java（生成物，勿手改）
#
#  生成一张逐方块的 2 bit 位平面（索引 = blocks.json 行号 = 方块注册序）：
#    bit0 = ignitedByLava（= Paper BlockType#isFlammable 真源）
#    bit1 = FireBlock.igniteOdds > 0（= Paper BlockType#isBurnable 真源）
#  求值逻辑在手写类 com.mcchajian.rt.inventory.FireProps。
#
#  用法（在仓库根）：
#    python tools/codegen/lootgen/gen_fire_props_java.py
#    python tools/codegen/lootgen/gen_fire_props_java.py --check
# ============================================================================
from __future__ import annotations

import argparse
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
DATA_JSON = os.path.join(ROOT, "reference", "mcdata", "fire_props.json")
OUT = os.path.join(ROOT, "java", "rt", "src", "com", "mcchajian", "rt",
                   "inventory", "FirePropsData.java")
SCHEMA = "mcchajian-fire-props-v1"
MC_VERSION = "1.21.11"
EXPECT_BLOCK_COUNT = 1166


def die(msg: str) -> None:
    sys.stderr.write("[lootgen/gen-fire] ERROR: %s\n" % msg)
    raise SystemExit(1)


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description="生成 FirePropsData.java")
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args(argv)

    if not os.path.isfile(DATA_JSON):
        die("缺少 %s；先运行 export_fire_props.py" % DATA_JSON)
    product = json.load(open(DATA_JSON, "rb"))
    if product.get("schema") != SCHEMA:
        die("数据 schema 不匹配：%r" % product.get("schema"))
    if product.get("source", {}).get("mcVersion") != MC_VERSION:
        die("数据 mcVersion 不是 %s" % MC_VERSION)
    rows = product["blocks"]
    if len(rows) != EXPECT_BLOCK_COUNT:
        die("方块数 %d != %d" % (len(rows), EXPECT_BLOCK_COUNT))

    flags = bytearray(len(rows))
    for i, row in enumerate(rows):
        if row["ignited"]:
            flags[i] |= 1
        if row["igniteOdds"] > 0:
            flags[i] |= 2
    hex_text = bytes(flags).hex()
    chunks = [hex_text[i:i + 30000] for i in range(0, len(hex_text), 30000)]
    lines = ",\n".join('            "%s"' % c for c in chunks)
    stats = product["stats"]

    text = '''// ============================================================================
//  com.mcchajian.rt.inventory.FirePropsData —— **生成物，请勿手改**
//
//  生成器：tools/codegen/lootgen/gen_fire_props_java.py
//  数据真源：reference/mcdata/fire_props.json（NMS 探针
//  tools/codegen/lootgen/probe/FirePropsProbe.java，Paper %(mc)s 服务端）
//
//  逐方块 2 bit（索引 = blocks.json 行号 = BuiltInRegistries.BLOCK 注册序）：
//    bit0 = BlockState.ignitedByLava()      → Paper BlockType#isFlammable
//    bit1 = FireBlock.igniteOdds > 0        → Paper BlockType#isBurnable
//  统计 %(stats)s
//  注：1.21.11 上这两张表**不相同** %(diff)s 个方块只在一侧 —— 分别导出，绝不合并。
// ============================================================================
package com.mcchajian.rt.inventory;

final class FirePropsData {

    /** 方块数（= blocks.json 条目数 / 注册表方块数）。 */
    static final int BLOCK_COUNT = %(count)d;

    /** blockIndex → 2 bit（bit0 ignitedByLava / bit1 igniteOdds>0），hex 解码。 */
    private static final byte[] FLAGS = hexToBytes(
%(chunks)s);

    static {
        if (FLAGS.length != BLOCK_COUNT) {
            throw new IllegalStateException(
                    "FirePropsData: FLAGS=" + FLAGS.length + " != BLOCK_COUNT=" + BLOCK_COUNT);
        }
    }

    private FirePropsData() {
    }

    static byte[] flags() {
        return FLAGS;
    }

    private static byte[] hexToBytes(final String... chunks) {
        int total = 0;
        for (final String chunk : chunks) {
            total += chunk.length();
        }
        final byte[] out = new byte[total / 2];
        int pos = 0;
        for (final String chunk : chunks) {
            for (int i = 0; i < chunk.length(); i += 2) {
                final int hi = digit(chunk.charAt(i));
                final int lo = digit(chunk.charAt(i + 1));
                out[pos++] = (byte) ((hi << 4) | lo);
            }
        }
        return out;
    }

    private static int digit(final char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        throw new IllegalStateException("非法 hex 字符：" + c);
    }
}
''' % {
        "mc": MC_VERSION,
        "stats": json.dumps(stats, sort_keys=True),
        "diff": stats["onlyFlammable"] + stats["onlyBurnable"],
        "count": len(rows),
        "chunks": lines,
    }

    old = None
    if os.path.isfile(OUT):
        with open(OUT, "r", encoding="utf-8", newline="\n") as fh:
            old = fh.read()
    if old == text:
        print("[lootgen/gen-fire] up to date: %s" % OUT)
        return 0
    if args.check:
        die("产物与数据不一致（需重新生成）：%s" % OUT)
    tmp = OUT + ".tmp"
    with open(tmp, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)
    os.replace(tmp, OUT)
    print("[lootgen/gen-fire] wrote %s" % OUT)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
