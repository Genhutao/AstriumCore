#!/usr/bin/env python3
# ============================================================================
#  tools/codegen/lootgen/export_item_block_alias.py
#
#  构建期导出：item → 放置得到的 block 别名表（权威来源 = Paper 1.21.11 的
#  NMS BlockItem 注册，经 ItemBlockAliasProbe 探针导出；不手写猜测）。
#
#  输出：
#    reference/mcdata/item_block_alias.json
#      { "schema": "mcchajian-item-block-alias-v1", "version": "1.21.11",
#        "source": "NMS probe ...", "aliases": [ {"item","block","blockStates"} ] }
#
#  用途：tools/regigen/gen_registry.py 把本表生成进 java BlockRegistry.java
#  （Material.ordinal → blockIndex 的"方块物品别名"回退），修真实 bug：
#  item minecraft:redstone（红石粉）放置应得到 minecraft:redstone_wire，但
#  Material.REDSTONE 不是 block material，旧映射返回 -1 → 放置被拒绝。
# ============================================================================
import json
import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
sys.path.insert(0, HERE)
import export_placement_rules as placement  # noqa: E402

PROBE_SRC = os.path.join(HERE, "probe", "ItemBlockAliasProbe.java")
OUT_JSON = os.path.join(ROOT, "reference", "mcdata", "item_block_alias.json")
SCHEMA = "mcchajian-item-block-alias-v1"


def die(msg):
    sys.stderr.write("[lootgen/item-alias] ERROR: %s\n" % msg)
    raise SystemExit(1)


def run_probe():
    if not os.path.isfile(PROBE_SRC):
        die("缺少探针源码：%s" % PROBE_SRC)
    work = tempfile.mkdtemp(prefix="mcchajian-item-alias-")
    try:
        cp = placement.build_classpath(placement.DEFAULT_SERVER_JAR,
                                       placement.DEFAULT_LIBRARIES, work)
        javac = os.environ.get("JAVAC") or shutil.which("javac")
        if not javac:
            die("找不到 javac（需 JDK 21）")
        proc = subprocess.run(
            [javac, "-proc:none", "-J-Duser.language=en", "-J-Duser.country=US",
             "-encoding", "UTF-8", "-cp", cp, "-d", work, PROBE_SRC],
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针编译失败：\n%s" % (proc.stderr or "")[-4000:])
        java = os.environ.get("JAVA") or shutil.which("java")
        if not java:
            die("找不到 java（需 JDK 21）")
        out_file = os.path.join(work, "alias.tsv")
        proc = subprocess.run(
            [java, "-Duser.language=en", "-cp", cp, "ItemBlockAliasProbe", out_file],
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针运行失败：\n%s\n%s" % ((proc.stdout or "")[-2000:],
                                          (proc.stderr or "")[-4000:]))
        with open(out_file, encoding="utf-8") as fh:
            return fh.read()
    finally:
        shutil.rmtree(work, ignore_errors=True)


def parse(text):
    version = "?"
    rows = []
    for line in text.splitlines():
        if not line or line.startswith("#"):
            if "version=" in line:
                version = line.split("version=", 1)[1].split()[0]
            continue
        parts = line.split("\t")
        if len(parts) < 3:
            continue
        item, block, states = parts[0], parts[1], parts[2]
        if item == block:
            continue  # 同名不需要别名
        rows.append({"item": item, "block": block, "blockStates": int(states)})
    rows.sort(key=lambda r: r["item"])
    return version, rows


def main():
    text = run_probe()
    version, rows = parse(text)
    data = {
        "schema": SCHEMA,
        "version": version,
        "source": ("NMS probe tools/codegen/lootgen/probe/ItemBlockAliasProbe.java："
                   "遍历 BuiltInRegistries.ITEM，对 instanceof BlockItem 取 "
                   "blockItem.getBlock() 的 registry name；Paper 1.21.11 服务端 jar。"
                   "只记录 itemName != blockName 的条目（同名条目不需要别名）。"),
        "aliases": rows,
    }
    placement.write_text(OUT_JSON, json.dumps(data, indent=2, ensure_ascii=False) + "\n")
    print("[lootgen/item-alias] version=%s aliases=%d -> %s"
          % (version, len(rows), OUT_JSON))
    for r in rows:
        print("  %-22s -> %-22s states=%d"
              % (r["item"], r["block"], r["blockStates"]))


if __name__ == "__main__":
    main()
