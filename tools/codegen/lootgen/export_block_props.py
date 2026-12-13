#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/lootgen/export_block_props.py
#
#  构建期数据导出：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象导出
#  “每个方块 + 每个 state 的行为属性”，产出
#  tools/codegen/lootgen/data/block_props.json。
#
#  每方块字段：
#    ignited        BlockState.ignitedByLava()     ← Paper Block#isBurnable 真源（方块常量）
#    hasCollision   BlockBehaviour.hasCollision    ← Paper Block#isCollidable 真源（方块常量）
#    dropsOverride  该方块类是否重写 getDrops      ← 容器/动态掉落，需要特殊语义
#    lootTable      jar 内掉落表路径（None = 无掉落表）
#    cls            方块实现类名（诊断/追溯）
#    stateMin/Max   Block.getId(state) 闭区间（逐块连续；与 blocks.json 的
#                   minStateId/maxStateId 必须一致——本脚本直接断言）
#    collision      state RLE："count:CLASS,..." CLASS ∈ E(空)/F(整格)/P(部分)
#    bounding       state RLE（BlockState.getShape，即 Paper Block#getBoundingBox 的源）
#    blocksMotion   state RLE："count:0/1,..."（Paper Block#isSolid 的源）
#
#  为什么是 NMS 探针而不是 JSON：见 probe/BlockPropsProbe.java 头注释。
#
#  用法（在仓库根）：
#    python tools/codegen/lootgen/export_block_props.py
#    python tools/codegen/lootgen/export_block_props.py --server-jar <path> --libraries <dir>
#    python tools/codegen/lootgen/export_block_props.py --check   # 只比对现有产物
#
#  依赖（本仓库既有约定）：_testserver/ 为本地测试服目录（.gitignore 排除），
#  其中 versions/1.21.11/paper-1.21.11.jar 为 Mojang 映射的 Paper 服务端 jar，
#  libraries/ 为其运行库。缺任何一个都会明确报错，绝不伪造数据。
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
PROBE_SRC = os.path.join(HERE, "probe", "BlockPropsProbe.java")
DEFAULT_SERVER_JAR = os.path.join(
    ROOT, "_testserver", "versions", "1.21.11", "paper-1.21.11.jar")
DEFAULT_LIBRARIES = os.path.join(ROOT, "_testserver", "libraries")
DEFAULT_OUT = os.path.join(HERE, "data", "block_props.json")
BLOCKS_JSON = os.path.join(ROOT, "reference", "mcdata", "blocks.json")
LOOT_JSON = os.path.join(ROOT, "reference", "mcdata", "loot_tables.json")

EXPECT_BLOCK_COUNT = 1166
EXPECT_STATE_COUNT = 29671
SCHEMA = "mcchajian-block-props-v2"
COLLISION_CLASSES = {"E", "F", "P"}
MOTION_CLASSES = {"0", "1"}


def die(msg: str) -> None:
    sys.stderr.write("[lootgen/probe] ERROR: %s\n" % msg)
    raise SystemExit(1)


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def library_jars(libraries_dir: str) -> list[str]:
    jars = []
    for dirpath, _dirnames, filenames in os.walk(libraries_dir):
        for name in filenames:
            if name.endswith(".jar"):
                jars.append(os.path.join(dirpath, name))
    jars.sort()
    return jars


def build_classpath(server_jar: str, libraries_dir: str, probe_classes: str) -> str:
    # 顺序至关重要：Paper 服务端 jar 内置了 pappered 的 `com.mojang.logging.LogUtils`
    # （含 getClassLogger），必须先于 libraries 里的同包类（否则 Bootstrap 抛
    # NoSuchMethodError）。这是本探针唯一的环境陷阱，已在 README 记录。
    parts = [probe_classes, os.path.abspath(server_jar)]
    parts.extend(library_jars(libraries_dir))
    return os.pathsep.join(parts)



def canonical_bsp_requests(loot: dict) -> list[dict]:
    """从 loot_tables.json 提取全部 `minecraft:block_state_property` 条件的
    (block, properties) 去重请求清单。

    两处调用方（本导出器 + gen_java.py）必须生成**逐项相同**的清单：
    递归遍历所有 dict/list、命中 condition 即登记，属性表用
    `json.dumps(sort_keys=True, separators=(',',':'))` 规范化，最后按
    (block, 规范化属性串) 升序排序。索引即运行期条件引用。
    """
    found = set()

    def walk(node):
        if isinstance(node, dict):
            if node.get("condition") == "minecraft:block_state_property":
                block = node.get("block")
                props = node.get("properties") or {}
                if not block:
                    die("block_state_property 缺 block 字段")
                found.add((block, json.dumps(props, sort_keys=True,
                                            separators=(",", ":"))))
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    walk(loot.get("tables") or {})

    def add_location(node):
        """location_check 的 predicate.block(blocks + state) 也是逐 state 真值需求
        （运行期对邻居 state 用同一张表判定）。"""
        pred = node.get("predicate") or {}
        bp = pred.get("block")
        if not isinstance(bp, dict):
            return
        blocks = bp.get("blocks")
        state = bp.get("state") or {}
        if isinstance(blocks, str):
            blist = [blocks]
        elif isinstance(blocks, list):
            blist = list(blocks)
        else:
            return
        for block in blist:
            found.add((block, json.dumps(state, sort_keys=True,
                                        separators=(",", ":"))))

    def walk2(node):
        if isinstance(node, dict):
            if node.get("condition") == "minecraft:location_check":
                add_location(node)
            for value in node.values():
                walk2(value)
        elif isinstance(node, list):
            for value in node:
                walk2(value)

    walk2(loot.get("tables") or {})

    out = []
    for block, props_json in sorted(found, key=lambda t: (t[0], t[1])):
        out.append({"block": block, "properties": json.loads(props_json)})
    return out


def run_probe(server_jar: str, libraries_dir: str,
              bsp_requests: list[dict] | None = None) -> tuple[str, str | None]:
    if not os.path.isfile(server_jar):
        die("缺少服务端 jar：%s（本地 _testserver 未安装；见 README）" % server_jar)
    if not os.path.isdir(libraries_dir):
        die("缺少服务端运行库目录：%s" % libraries_dir)
    if not os.path.isfile(PROBE_SRC):
        die("缺少探针源码：%s" % PROBE_SRC)

    work = tempfile.mkdtemp(prefix="mcchajian-blockprops-")
    try:
        cp = build_classpath(server_jar, libraries_dir, work)
        javac = os.environ.get("JAVAC") or shutil.which("javac")
        if not javac:
            die("找不到 javac（需 JDK 21；scripts/env.ps1 会设置 JAVA_HOME）")
        proc = subprocess.run(
            [javac, "-proc:none", "-J-Duser.language=en", "-J-Duser.country=US",
             "-encoding", "UTF-8", "-cp", cp, "-d", work, PROBE_SRC],
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针编译失败（exit %d）：\n%s" % (proc.returncode, proc.stderr.strip()))

        java = os.environ.get("JAVA") or shutil.which("java")
        if not java:
            die("找不到 java（需 JDK 21）")
        out_file = os.path.join(work, "block_props.tsv")
        bsp_req_file = os.path.join(work, "bsp_requests.tsv")
        bsp_out_file = os.path.join(work, "bsp_truth.tsv")
        probe_args = [java, "-Duser.language=en", "-cp", cp, "BlockPropsProbe", out_file]
        if bsp_requests is not None:
            rows = []
            for req in bsp_requests:
                cols = [req["block"]]
                for k in sorted(req["properties"]):
                    cols.append("%s=%s" % (k, req["properties"][k]))
                rows.append("\t".join(cols))
            with open(bsp_req_file, "w", encoding="utf-8", newline="\n") as fh:
                fh.write("\n".join(rows) + ("\n" if rows else ""))
            probe_args += [bsp_req_file, bsp_out_file]
        proc = subprocess.run(
            probe_args,
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针执行失败（exit %d）：\n%s" % (proc.returncode, proc.stderr.strip()))
        if not os.path.isfile(out_file):
            die("探针未产出 %s（stdout=%r）" % (out_file, proc.stdout[-2000:]))
        with open(out_file, "r", encoding="utf-8", newline="") as fh:
            text = fh.read()
        bsp_text = None
        if bsp_requests is not None:
            if not os.path.isfile(bsp_out_file):
                die("探针未产出 %s（stdout=%r）" % (bsp_out_file, proc.stdout[-2000:]))
            with open(bsp_out_file, "r", encoding="utf-8", newline="") as fh:
                bsp_text = fh.read()
        return text, bsp_text
    finally:
        shutil.rmtree(work, ignore_errors=True)


def parse_rle(text: str, allowed: set[str]) -> list[tuple[int, str]]:
    """解析 "count:value,count:value,..."；返回 [(count, value)]（未合并）。"""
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


def parse(text: str) -> tuple[dict, dict]:
    lines = text.splitlines()
    if not lines or not lines[0].startswith("# version="):
        die("探针输出缺少 header（首行 %r）" % (lines[0] if lines else ""))
    header = lines[0][len("# "):]
    meta = {}
    for kv in header.split():
        k, _, v = kv.partition("=")
        meta[k] = v
    version = meta.get("version", "?")
    declared_blocks = int(meta.get("blocks", "0"))
    declared_states = int(meta.get("states", "0"))
    if version != "1.21.11":
        die("探针版本 %r != 1.21.11" % version)
    if declared_blocks != EXPECT_BLOCK_COUNT:
        die("探针方块数 %d != %d" % (declared_blocks, EXPECT_BLOCK_COUNT))
    if declared_states != EXPECT_STATE_COUNT:
        die("探针 state 数 %d != %d" % (declared_states, EXPECT_STATE_COUNT))

    rows = {}
    for ln in lines[1:]:
        cols = ln.split("\t")
        if len(cols) != 11:
            die("探针行不是 11 列：%r" % ln)
        (name, ignited, has_collision, drops_override, loot_table, cls,
         state_min, state_max, collision, bounding, motion) = cols
        if name in rows:
            die("重复方块：%s" % name)
        try:
            smin = int(state_min)
            smax = int(state_max)
        except ValueError:
            die("%s state 区间非法" % name)
        if smax < smin:
            die("%s state 区间倒序" % name)
        rows[name] = {
            "ignited": ignited == "1",
            "hasCollision": has_collision == "1",
            "dropsOverride": drops_override == "1",
            "lootTable": None if loot_table == "-" else loot_table,
            "cls": cls,
            "stateMin": smin,
            "stateMax": smax,
            "collision": collision,
            "bounding": bounding,
            "blocksMotion": motion,
        }
    return rows, {"version": version, "blocks": declared_blocks,
                  "states": declared_states}


def validate_against_blocks_json(rows: dict, meta: dict) -> None:
    if not os.path.isfile(BLOCKS_JSON):
        die("缺少 %s（regigen 的输入，用于校验方块名/state 区间）" % BLOCKS_JSON)
    blocks = json.load(open(BLOCKS_JSON, "rb"))
    if len(blocks) != EXPECT_BLOCK_COUNT:
        die("blocks.json 方块数 %d != %d" % (len(blocks), EXPECT_BLOCK_COUNT))
    names = {b["name"] for b in blocks}
    if set(rows) != names:
        die("方块名集合不匹配：missing=%r extra=%r"
            % (sorted(names - set(rows))[:10], sorted(set(rows) - names)[:10]))

    # 逐块校验 state 区间与 RLE 长度；全局校验区间无缝覆盖 [0,29671)。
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
        length = r["stateMax"] - r["stateMin"] + 1
        for field, allowed in (("collision", COLLISION_CLASSES),
                               ("bounding", COLLISION_CLASSES),
                               ("blocksMotion", MOTION_CLASSES)):
            rle = parse_rle(r[field], allowed)
            total = sum(c for c, _ in rle)
            if total != length:
                die("%s %s RLE 总数 %d != state 数 %d" % (name, field, total, length))
            # 确定性/规范性：相邻段必须不同值（生成器按此合并）
            for i in range(1, len(rle)):
                if rle[i][1] == rle[i - 1][1]:
                    die("%s %s RLE 相邻段同值（未合并）" % (name, field))
    if expect_next != EXPECT_STATE_COUNT:
        die("state 覆盖到 %d != %d" % (expect_next, EXPECT_STATE_COUNT))



def parse_bsp(bsp_text: str, requests: list[dict],
              rows: dict) -> list[dict]:
    """解析探针第二输出（逐 state 真值 RLE）并与请求/方块 state 区间交叉校验。"""
    lines = bsp_text.splitlines()
    if not lines or not lines[0].startswith("# bsp="):
        die("bsp 输出缺少 header：%r" % (lines[0] if lines else ""))
    declared = int(lines[0][len("# bsp="):])
    if declared != len(requests):
        die("bsp header=%d != 请求数 %d" % (declared, len(requests)))
    truth: list[dict] = []
    for ln in lines[1:]:
        cols = ln.split("\t")
        if len(cols) != 3:
            die("bsp 行不是 3 列：%r" % ln)
        idx = int(cols[0])
        count = int(cols[1])
        if idx != len(truth):
            die("bsp 索引不连续：%d != %d" % (idx, len(truth)))
        req = requests[idx]
        block_name = req["block"].split(":")[-1]
        props = rows.get(block_name)
        if props is None:
            die("bsp 请求目标方块 %r 不在 block_props 中" % req["block"])
        expect = props["stateMax"] - props["stateMin"] + 1
        if count != expect:
            die("bsp 请求 %d state 数 %d != 目标方块 %d" % (idx, count, expect))
        rle = parse_rle(cols[2], {"0", "1"})
        if sum(c for c, _ in rle) != count:
            die("bsp 请求 %d RLE 总数 != state 数" % idx)
        for i in range(1, len(rle)):
            if rle[i][1] == rle[i - 1][1]:
                die("bsp 请求 %d RLE 相邻段同值（未合并）" % idx)
        truth.append({
            "block": req["block"],
            "properties": req["properties"],
            "stateMin": props["stateMin"],
            "stateCount": count,
            "rle": cols[2],
        })
    return truth


def stats_of(rows: dict, bsp_requests: list[dict] | None = None) -> dict:
    out = {
        "blocks": len(rows),
        "states": sum(r["stateMax"] - r["stateMin"] + 1 for r in rows.values()),
        "ignited": sum(1 for r in rows.values() if r["ignited"]),
        "hasCollision": sum(1 for r in rows.values() if r["hasCollision"]),
        "dropsOverride": sum(1 for r in rows.values() if r["dropsOverride"]),
        "withLootTable": sum(1 for r in rows.values() if r["lootTable"]),
    }
    out["bspRequests"] = len(bsp_requests) if bsp_requests is not None else 0
    for field, prefix, allowed in (("collision", "collisionState", COLLISION_CLASSES),
                                   ("bounding", "boundingState", COLLISION_CLASSES),
                                   ("blocksMotion", "motionState", MOTION_CLASSES)):
        counts = {v: 0 for v in allowed}
        for r in rows.values():
            for c, v in parse_rle(r[field], allowed):
                counts[v] += c
        for v in allowed:
            out["%s%s" % (prefix, v)] = counts[v]
    return out


def build_product(rows: dict, meta: dict, server_jar: str,
                  bsp_requests: list[dict]) -> dict:
    return {
        "schema": SCHEMA,
        "source": {
            "kind": "paper-server-nms-probe",
            "serverJar": os.path.basename(server_jar),
            "serverJarSha256": sha256_file(server_jar),
            "mcVersion": meta["version"],
            "probe": "tools/codegen/lootgen/probe/BlockPropsProbe.java",
            "context": "EmptyBlockGetter + CollisionContext.empty()（无邻居上下文）",
            "note": "ignitedByLava/hasCollision/blocksMotion/getCollisionShape/getShape/"
                    "getLootTable/getDrops override 全部取自 NMS 真实对象，逐 state。",
        },
        "stats": stats_of(rows, bsp_requests),
        "bspRequests": bsp_requests,
        "blocks": rows,
    }


def write_product(product: dict, out_path: str) -> None:
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    text = json.dumps(product, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    with open(out_path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(
        description="导出 1.21.11 方块/state 行为属性（NMS 探针）-> block_props.json")
    ap.add_argument("--server-jar", default=DEFAULT_SERVER_JAR)
    ap.add_argument("--libraries", default=DEFAULT_LIBRARIES)
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--check", action="store_true",
                    help="不重新导出，只校验现有产物与探针数据一致")
    args = ap.parse_args(argv)

    if not os.path.isfile(LOOT_JSON):
        die("缺少 %s；先运行 export_loot.py" % LOOT_JSON)
    loot = json.load(open(LOOT_JSON, "rb"))
    requests = canonical_bsp_requests(loot)
    text, bsp_text = run_probe(args.server_jar, args.libraries, requests)
    rows, meta = parse(text)
    validate_against_blocks_json(rows, meta)
    bsp_requests = parse_bsp(bsp_text, requests, rows) if bsp_text is not None else []
    if len(bsp_requests) != len(requests):
        die("bsp 请求数不一致 %d != %d" % (len(bsp_requests), len(requests)))
    product = build_product(rows, meta, args.server_jar, bsp_requests)

    if args.check:
        if not os.path.isfile(args.out):
            die("现有产物不存在：%s" % args.out)
        existing = json.load(open(args.out, "rb"))
        if existing.get("schema") != SCHEMA:
            die("产物 schema 不匹配：%r" % existing.get("schema"))
        if existing.get("blocks") != rows:
            die("产物与探针数据不一致（请重新运行本脚本）")
        if existing.get("bspRequests") != bsp_requests:
            die("产物的 block_state_property 真值表与数据源不一致")
        print("[lootgen/probe] check OK: %s" % json.dumps(product["stats"], sort_keys=True))
        return 0

    write_product(product, args.out)
    print("[lootgen/probe] wrote %s" % args.out)
    print("[lootgen/probe] stats=%s" % json.dumps(product["stats"], sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
