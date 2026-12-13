#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/lootgen/export_fire_props.py
#
#  构建期数据导出：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象导出
#  「每方块 可燃/点燃 真值」，产出 reference/mcdata/fire_props.json。
#
#  字段（逐方块，索引 = blocks.json 行号 = 方块注册序）：
#    ignited     BlockState.ignitedByLava()       → Paper BlockType#isFlammable 真源
#    igniteOdds  FireBlock.igniteOdds             → Paper BlockType#isBurnable 真源（>0 = true）
#    burnOdds    FireBlock.burnOdds               （诊断/追溯）
#
#  与 block_props.json 的 ignited 位交叉校验（两条独立导出路径必须逐块一致）。
#
#  用法（在仓库根）：
#    python tools/codegen/lootgen/export_fire_props.py
#    python tools/codegen/lootgen/export_fire_props.py --check
# ============================================================================
from __future__ import annotations

import argparse
import sys
import os
import json

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import export_item_components as base  # noqa: E402  （复用探针编译/classpath 约定）

ROOT = base.ROOT
PROBE_SRC = os.path.join(HERE, "probe", "FirePropsProbe.java")
DEFAULT_OUT = os.path.join(ROOT, "reference", "mcdata", "fire_props.json")
BLOCKS_JSON = os.path.join(ROOT, "reference", "mcdata", "blocks.json")
BLOCK_PROPS_JSON = os.path.join(HERE, "data", "block_props.json")

MC_VERSION = "1.21.11"
SCHEMA = "mcchajian-fire-props-v1"
EXPECT_BLOCK_COUNT = 1166


def die(msg: str) -> None:
    sys.stderr.write("[lootgen/fire] ERROR: %s\n" % msg)
    raise SystemExit(1)


def run_probe() -> str:
    work = base.tempfile.mkdtemp(prefix="mcchajian-fireprops-")
    try:
        cp = base.build_classpath(base.DEFAULT_SERVER_JAR, base.DEFAULT_LIBRARIES, work)
        javac = os.environ.get("JAVAC") or base.shutil.which("javac")
        if not javac:
            die("找不到 javac（需 JDK 21；scripts/env.ps1 会设置 JAVA_HOME）")
        proc = base.subprocess.run(
            [javac, "-proc:none", "-encoding", "UTF-8", "-cp", cp, "-d", work,
             PROBE_SRC],
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针编译失败（exit %d）：\n%s" % (proc.returncode, proc.stderr.strip()))
        java = os.environ.get("JAVA") or base.shutil.which("java")
        if not java:
            die("找不到 java（需 JDK 21）")
        out_file = os.path.join(work, "fire_props.tsv")
        proc = base.subprocess.run(
            [java, "-Duser.language=en", "-cp", cp, "FirePropsProbe", out_file],
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针执行失败（exit %d）：\n%s" % (proc.returncode, proc.stderr.strip()))
        if not os.path.isfile(out_file):
            die("探针未产出 %s（stdout=%r）" % (out_file, proc.stdout[-2000:]))
        with open(out_file, "r", encoding="utf-8", newline="") as fh:
            return fh.read()
    finally:
        base.shutil.rmtree(work, ignore_errors=True)


def parse(text: str) -> tuple[list[dict], dict]:
    lines = text.splitlines()
    if not lines or not lines[0].startswith("# version="):
        die("探针输出缺少 header（首行 %r）" % (lines[0] if lines else ""))
    meta = {}
    for kv in lines[0][len("# "):].split():
        k, _, v = kv.partition("=")
        meta[k] = v
    if meta.get("version") != MC_VERSION:
        die("探针版本 %r != %s" % (meta.get("version"), MC_VERSION))
    blocks_n = int(meta.get("blocks", "0"))
    if blocks_n != EXPECT_BLOCK_COUNT:
        die("探针方块数 %d != %d" % (blocks_n, EXPECT_BLOCK_COUNT))
    rows = []
    for ln in lines[1:]:
        cols = ln.split("\t")
        if len(cols) != 3:
            die("探针行不是 3 列：%r" % ln)
        try:
            ignited = int(cols[1])
            ignite_odds = int(cols[2])
        except ValueError:
            die("探针行数值非法：%r" % ln)
        if ignited not in (0, 1):
            die("ignited 非 0/1：%r" % ln)
        if ignite_odds < 0:
            die("igniteOdds 为负：%r" % ln)
        rows.append({
            "name": cols[0],
            "ignited": ignited == 1,
            "igniteOdds": ignite_odds,
        })
    if len(rows) != blocks_n:
        die("方块行数 %d != header %d" % (len(rows), blocks_n))
    return rows, {"version": meta["version"], "blocks": blocks_n}


def cross_check(rows: list[dict]) -> None:
    if not os.path.isfile(BLOCKS_JSON):
        die("缺少 %s" % BLOCKS_JSON)
    blocks = json.load(open(BLOCKS_JSON, "rb"))
    if len(blocks) != EXPECT_BLOCK_COUNT:
        die("blocks.json 方块数 %d != %d" % (len(blocks), EXPECT_BLOCK_COUNT))
    if [r["name"] for r in rows] != [b["name"] for b in blocks]:
        die("探针方块名顺序与 blocks.json 不一致")
    if not os.path.isfile(BLOCK_PROPS_JSON):
        die("缺少 %s" % BLOCK_PROPS_JSON)
    props = json.load(open(BLOCK_PROPS_JSON, "rb"))
    if props.get("schema") != "mcchajian-block-props-v2":
        die("block_props schema 不匹配：%r" % props.get("schema"))
    mismatched = 0
    for r in rows:
        p = props["blocks"].get(r["name"])
        if p is None:
            die("block_props 缺少方块 %r" % r["name"])
        if p["ignited"] != r["ignited"]:
            mismatched += 1
    if mismatched != 0:
        die("ignited 与 block_props.json 有 %d 处不一致（两条导出路径矛盾）" % mismatched)


def stats_of(rows: list[dict]) -> dict:
    burnable = sum(1 for r in rows if r["igniteOdds"] > 0)
    flammable = sum(1 for r in rows if r["ignited"])
    only_ignited = sum(1 for r in rows if r["ignited"] and r["igniteOdds"] <= 0)
    only_odds = sum(1 for r in rows if not r["ignited"] and r["igniteOdds"] > 0)
    return {
        "blocks": len(rows),
        "flammable": flammable,
        "burnable": burnable,
        "onlyFlammable": only_ignited,
        "onlyBurnable": only_odds,
    }


def write_product(product: dict, out_path: str) -> None:
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    text = json.dumps(product, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    with open(out_path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description="导出 1.21.11 方块燃烧/点燃真值 -> fire_props.json")
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args(argv)

    text = run_probe()
    rows, meta = parse(text)
    cross_check(rows)
    product = {
        "schema": SCHEMA,
        "source": {
            "kind": "paper-server-nms-probe",
            "serverJar": os.path.basename(base.DEFAULT_SERVER_JAR),
            "serverJarSha256": base.sha256_file(base.DEFAULT_SERVER_JAR),
            "mcVersion": meta["version"],
            "probe": "tools/codegen/lootgen/probe/FirePropsProbe.java",
            "note": "ignited = BlockState.ignitedByLava()（Paper isFlammable）；"
                    "igniteOdds = FireBlock.igniteOdds（Paper isBurnable，>0=true）。",
        },
        "stats": stats_of(rows),
        "blocks": rows,
    }

    if args.check:
        if not os.path.isfile(args.out):
            die("现有产物不存在：%s" % args.out)
        existing = json.load(open(args.out, "rb"))
        if existing.get("schema") != SCHEMA:
            die("产物 schema 不匹配：%r" % existing.get("schema"))
        if existing.get("blocks") != rows:
            die("产物与探针数据不一致（请重新运行本脚本）")
        print("[lootgen/fire] check OK: %s"
              % json.dumps(product["stats"], sort_keys=True))
        return 0

    write_product(product, args.out)
    print("[lootgen/fire] wrote %s" % args.out)
    print("[lootgen/fire] stats=%s" % json.dumps(product["stats"], sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
