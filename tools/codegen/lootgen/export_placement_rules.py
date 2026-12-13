#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/lootgen/export_placement_rules.py
#
#  构建期数据导出：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象导出
#  「物品 × 点击面 × 玩家 yaw → 放置得到的 BlockState」权威映射，产出
#
#    1) reference/mcdata/placement_rules.json          （数据/证据）
#    2) java/rt/src/com/mcchajian/rt/inventory/PlacementStateTable.java
#                                                       （运行期查表，生成文件勿手改）
#
#  数据来源 = tools/codegen/lootgen/probe/PlacementProbe.java：
#  真实调用 NMS Block.getStateForPlacement / StandingAndWallBlockItem 的
#  “最近看向方向 + canSurvive”选 state 逻辑（见探针头注释的诚实声明）。
#  绝不用手写猜测表（铁律第四条）。
#
#  用法（在仓库根）：
#    python tools/codegen/lootgen/export_placement_rules.py
#    python tools/codegen/lootgen/export_placement_rules.py --server-jar <path> --libraries <dir>
#    python tools/codegen/lootgen/export_placement_rules.py --check   （只比对现有产物）
#
#  依赖：_testserver/versions/1.21.11/paper-1.21.11.jar + _testserver/libraries
#  （与 export_block_props.py 同一约定；缺任何一个明确报错，绝不伪造数据）。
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
PROBE_SRC = os.path.join(HERE, "probe", "PlacementProbe.java")
DEFAULT_SERVER_JAR = os.path.join(
    ROOT, "_testserver", "versions", "1.21.11", "paper-1.21.11.jar")
DEFAULT_LIBRARIES = os.path.join(ROOT, "_testserver", "libraries")
OUT_JSON = os.path.join(ROOT, "reference", "mcdata", "placement_rules.json")
OUT_JAVA = os.path.join(
    ROOT, "java", "rt", "src", "com", "mcchajian", "rt", "inventory",
    "PlacementStateTable.java")

SCHEMA = "mcchajian-placement-rules-v1"
FACES = ["down", "up", "north", "south", "west", "east"]
YAW_BUCKETS = [0, 90, 180, 270]


def die(msg: str) -> None:
    sys.stderr.write("[lootgen/placement] ERROR: %s\n" % msg)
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
    # 顺序至关重要：Paper 服务端 jar 内置 pappered 的 com.mojang.logging.LogUtils，
    # 必须先于 libraries 里的同包类（否则 Bootstrap 抛 NoSuchMethodError）。
    parts = [probe_classes, os.path.abspath(server_jar)]
    parts.extend(library_jars(libraries_dir))
    return os.pathsep.join(parts)


def run_probe(server_jar: str, libraries_dir: str) -> str:
    if not os.path.isfile(server_jar):
        die("缺少服务端 jar：%s（本地 _testserver 未安装；见 README）" % server_jar)
    if not os.path.isdir(libraries_dir):
        die("缺少服务端运行库目录：%s" % libraries_dir)
    if not os.path.isfile(PROBE_SRC):
        die("缺少探针源码：%s" % PROBE_SRC)

    work = tempfile.mkdtemp(prefix="mcchajian-placement-")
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
        out_file = os.path.join(work, "placement_raw.tsv")
        proc = subprocess.run(
            [java, "-Duser.language=en", "-cp", cp, "PlacementProbe", out_file],
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针运行失败（exit %d）：\n%s\n%s"
                % (proc.returncode, (proc.stdout or "")[-4000:], (proc.stderr or "")[-4000:]))
        with open(out_file, encoding="utf-8") as fh:
            return fh.read()
    finally:
        shutil.rmtree(work, ignore_errors=True)


def parse_tsv(text: str) -> tuple[list[dict], int]:
    rows = []
    errors = []
    version = "?"
    for line in text.split("\n"):
        if not line or line.startswith("#"):
            if "version=" in line:
                version = line.split("version=", 1)[1].split()[0]
            continue
        cols = line.split("\t")
        if len(cols) != 6:
            continue
        item, face, yaw, state_id, block, props = cols
        rows.append({
            "item": item,
            "face": int(face),
            "yaw": int(yaw),
            "state": int(state_id),
            "block": block,
            "props": props,
        })
    return rows, errors, version


def build_data(rows: list[dict], version: str) -> dict:
    items: dict[str, dict] = {}
    for r in sorted(rows, key=lambda x: (x["item"], x["face"], x["yaw"])):
        entry = items.setdefault(r["item"], {
            "item": "minecraft:%s" % r["item"],
            "states": {"face_" + f: [0, 0, 0, 0] for f in FACES},
            "placeable": 0,
            "evidence": {},
        })
        face_name = FACES[r["face"]]
        bucket = YAW_BUCKETS.index(r["yaw"]) if r["yaw"] in YAW_BUCKETS else None
        if bucket is None:
            die("unexpected yaw %d" % r["yaw"])
        cell = entry["states"].setdefault("face_" + face_name, [0, 0, 0, 0])
        cell[bucket] = r["state"]
        if r["state"] > 0:
            entry["placeable"] += 1
        ev = entry["evidence"].setdefault("face_" + face_name, {})
        if r["state"] > 0:
            ev["state_%d" % r["yaw"]] = {
                "stateId": r["state"],
                "block": "minecraft:%s" % r["block"],
                "properties": r["props"] if r["props"] != "-" else {},
            }
    return {
        "schema": SCHEMA,
        "version": version,
        "source": "NMS probe tools/codegen/lootgen/probe/PlacementProbe.java "
                  "(Block.getStateForPlacement / StandingAndWallBlockItem 最近看向方向"
                  " + canSurvive)，Paper 1.21.11 server jar",
        "world_context": "空气世界：只有被点击方块是实心 STONE（= 玩家站在方块旁对着"
                         "它某个面放置）；不含 Bukkit BlockCanBuildEvent / 实体碰撞检查"
                         "（它们只决定允许/取消，不改变 state 选择）",
        "note": "-1 = 该面/该角度 vanilla 放置失败（不可放置，不伪造）；"
                "未出现在本表里的物品 = 没有面/朝向变体或未导出，运行期回退 defaultState",
        "faces": FACES,
        "yaw_buckets": YAW_BUCKETS,
        "yaw_bucket_rule": "bucket = (floor(yaw/90 + 0.5)) & 3（= Direction.fromYRot 的"
                           "分桶，与 NMS 一致）",
        "items": items,
    }


def java_string_literal(s: str) -> str:
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"') + '"'


def render_java(data: dict) -> str:
    items = data["items"]
    names = sorted(items)
    states = []
    bases = []
    for name in names:
        bases.append(len(states))
        entry = items[name]
        for face in FACES:
            cell = entry["states"]["face_" + face]
            states.extend(int(x) for x in cell)
    bases.append(len(states))

    lines: list[str] = []
    lines.append("// ============================================================================")
    lines.append("//  本文件由 tools/codegen/lootgen/export_placement_rules.py 生成（勿手改）。")
    lines.append("//  放置规则真源：reference/mcdata/placement_rules.json（NMS 探针导出，")
    lines.append("//  paper-1.21.11 真实 Block.getStateForPlacement + StandingAndWallBlockItem")
    lines.append("//  的“最近看向方向 + canSurvive”选 state 逻辑）。")
    lines.append("//")
    lines.append("//  表语义（每个物品 6 面 × 4 个 yaw 分桶）：")
    lines.append("//    > 0 = 放置得到的权威 stateId（来自 NMS，不猜）")
    lines.append("//    -1  = 该面/该角度 vanilla 放置失败（明确不可放置，不伪造）")
    lines.append("//     0  = 该物品**没有**精确规则（未导出/无面变体）-> 调用方回退 defaultState")
    lines.append("//")
    lines.append("//  yaw 分桶与 Direction.fromYRot 一致：")
    lines.append("//    bucket = (floor(yaw / 90 + 0.5)) & 3")
    lines.append("// ============================================================================")
    lines.append("package com.mcchajian.rt.inventory;")
    lines.append("")
    lines.append("import java.util.Locale;")
    lines.append("")
    lines.append("import org.bukkit.Material;")
    lines.append("")
    lines.append("public final class PlacementStateTable {")
    lines.append("")
    lines.append("    /** 该物品没有精确放置规则（调用方回退 defaultState，并记诊断）。 */")
    lines.append("    public static final int NO_RULE = 0;")
    lines.append("    /** 该面/该角度 vanilla 放置失败（明确不可放置，不伪造）。 */")
    lines.append("    public static final int NOT_PLACEABLE = -1;")
    lines.append("    /** 面数（Direction.get3DDataValue 顺序：0=DOWN 1=UP 2=NORTH 3=SOUTH 4=WEST 5=EAST）。 */")
    lines.append("    public static final int FACES = %d;" % len(FACES))
    lines.append("    /** 每个面的 yaw 分桶数。 */")
    lines.append("    public static final int YAW_BUCKETS = %d;" % len(YAW_BUCKETS))
    lines.append("")
    lines.append("    /** 物品表项数（= placement_rules.json 的 items 数）。 */")
    lines.append("    public static final int ITEM_COUNT = %d;" % len(names))
    lines.append("")
    lines.append("    /** 物品名（Material.name() 精确大写），按字典序升序（二分查找）。 */")
    lines.append("    private static final String[] NAMES = {")
    for i in range(0, len(names), 6):
        chunk = ", ".join(java_string_literal(n.upper()) for n in names[i:i + 6])
        lines.append("            " + chunk + ("," if i + 6 < len(names) else ""))
    lines.append("    };")
    lines.append("")
    lines.append("    /** NAMES[i] 的 states 起点（bases[ITEM_COUNT] = STATES.length）。 */")
    lines.append("    private static final int[] BASES = {")
    for i in range(0, len(bases), 12):
        chunk = ", ".join(str(x) for x in bases[i:i + 12])
        lines.append("            " + chunk + ("," if i + 12 < len(bases) else ""))
    lines.append("    };")
    lines.append("")
    lines.append("    /** 扁平 state 表：每物品 FACES*YAW_BUCKETS 个格。 */")
    lines.append("    private static final int[] STATES = {")
    for i in range(0, len(states), 12):
        chunk = ", ".join(str(x) for x in states[i:i + 12])
        lines.append("            " + chunk + ("," if i + 12 < len(states) else ""))
    lines.append("    };")
    lines.append("")
    lines.append("    /** 未精确规则回退次数（诊断；默认输出不变，不刷日志）。 */")
    lines.append("    private static volatile long fallbackCount;")
    lines.append("    /** vanilla 明确不可放置的拒绝次数（诊断）。 */")
    lines.append("    private static volatile long notPlaceableCount;")
    lines.append("")
    lines.append("    private PlacementStateTable() {")
    lines.append("    }")
    lines.append("")
    lines.append("    /**")
    lines.append("     * 查放置规则。")
    lines.append("     *")
    lines.append("     * @param material   主手物品材料")
    lines.append("     * @param clickedFace 点击面（Direction.get3DDataValue：0..5）")
    lines.append("     * @param yawBucket   玩家 yaw 分桶（0..3，见类头）")
    lines.append("     * @return &gt;0 权威 stateId；{@link #NOT_PLACEABLE} 不可放置；")
    lines.append("     *         {@link #NO_RULE} 无精确规则（调用方回退 defaultState）")
    lines.append("     */")
    lines.append("    public static int stateFor(final Material material, final int clickedFace,")
    lines.append("                               final int yawBucket) {")
    lines.append("        if (material == null || clickedFace < 0 || clickedFace >= FACES")
    lines.append("                || yawBucket < 0 || yawBucket >= YAW_BUCKETS) {")
    lines.append("            return NO_RULE;")
    lines.append("        }")
    lines.append("        final int idx = indexOf(material.name());")
    lines.append("        if (idx < 0) {")
    lines.append("            return NO_RULE;")
    lines.append("        }")
    lines.append("        return STATES[BASES[idx] + clickedFace * YAW_BUCKETS + yawBucket];")
    lines.append("    }")
    lines.append("")
    lines.append("    /** 该材料是否在精确规则表里。 */")
    lines.append("    public static boolean hasRules(final Material material) {")
    lines.append("        return material != null && indexOf(material.name()) >= 0;")
    lines.append("    }")
    lines.append("")
    lines.append("    /** Material.name() → 表项下标（不存在 -1）；二分，0 分配。 */")
    lines.append("    private static int indexOf(final String key) {")
    lines.append("        int lo = 0;")
    lines.append("        int hi = NAMES.length - 1;")
    lines.append("        while (lo <= hi) {")
    lines.append("            final int mid = (lo + hi) >>> 1;")
    lines.append("            final int cmp = NAMES[mid].compareTo(key);")
    lines.append("            if (cmp < 0) {")
    lines.append("                lo = mid + 1;")
    lines.append("            } else if (cmp > 0) {")
    lines.append("                hi = mid - 1;")
    lines.append("            } else {")
    lines.append("                return mid;")
    lines.append("            }")
    lines.append("        }")
    lines.append("        return -1;")
    lines.append("    }")
    lines.append("")
    lines.append("    /** 记一次“没有精确规则 -> defaultState”回退（诊断用）。 */")
    lines.append("    public static void noteFallback() {")
    lines.append("        ++fallbackCount;")
    lines.append("    }")
    lines.append("")
    lines.append("    /** 记一次“vanilla 明确不可放置”的拒绝（诊断用）。 */")
    lines.append("    public static void noteNotPlaceable() {")
    lines.append("        ++notPlaceableCount;")
    lines.append("    }")
    lines.append("")
    lines.append("    /** 未精确规则回退累计次数（诊断/自检；不影响默认输出）。 */")
    lines.append("    public static long fallbackCount() {")
    lines.append("        return fallbackCount;")
    lines.append("    }")
    lines.append("")
    lines.append("    /** vanilla 明确不可放置的拒绝累计次数（诊断/自检）。 */")
    lines.append("    public static long notPlaceableCount() {")
    lines.append("        return notPlaceableCount;")
    lines.append("    }")
    lines.append("")
    lines.append("    /** yaw → 分桶（与 Direction.fromYRot 一致：floor(yaw/90+0.5) & 3）。 */")
    lines.append("    public static int yawBucket(final float yaw) {")
    lines.append("        return ((int) Math.floor(yaw / 90.0F + 0.5F)) & 3;")
    lines.append("    }")
    lines.append("")
    lines.append("    /** 表项名（诊断；越界 \"\"）。 */")
    lines.append("    public static String nameOf(final int index) {")
    lines.append("        return (index >= 0 && index < NAMES.length)")
    lines.append("                ? NAMES[index].toLowerCase(Locale.ROOT) : \"\";")
    lines.append("    }")
    lines.append("}")
    return "\n".join(lines) + "\n"


def file_sha256(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def write_text(path: str, text: str) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


def main() -> int:
    ap = argparse.ArgumentParser(description="导出 NMS 放置规则（placement_rules.json + Java 查表）")
    ap.add_argument("--server-jar", default=DEFAULT_SERVER_JAR)
    ap.add_argument("--libraries", default=DEFAULT_LIBRARIES)
    ap.add_argument("--check", action="store_true", help="只比对现有产物（不写文件）")
    args = ap.parse_args()

    raw = run_probe(os.path.abspath(args.server_jar), os.path.abspath(args.libraries))
    rows, _errors, version = parse_tsv(raw)
    data = build_data(rows, version)
    item_count = len(data["items"])
    if item_count < 10:
        die("导出物品数 %d < 10（判据要求 >=10）" % item_count)

    json_text = json.dumps(data, indent=2, ensure_ascii=False, sort_keys=False) + "\n"
    java_text = render_java(data)

    if args.check:
        ok = True
        for path, expected in ((OUT_JSON, json_text), (OUT_JAVA, java_text)):
            if not os.path.isfile(path):
                print("[lootgen/placement] MISSING %s" % path)
                ok = False
                continue
            with open(path, encoding="utf-8") as fh:
                actual = fh.read()
            if actual != expected:
                print("[lootgen/placement] STALE %s" % path)
                ok = False
            else:
                print("[lootgen/placement] OK %s" % path)
        print("RESULT: %s" % ("PASS" if ok else "FAIL"))
        return 0 if ok else 1

    write_text(OUT_JSON, json_text)
    write_text(OUT_JAVA, java_text)
    print("[lootgen/placement] items=%d (%s)" % (item_count, ", ".join(sorted(data["items"]))))
    print("[lootgen/placement] wrote %s (%d bytes)"
          % (OUT_JSON, os.path.getsize(OUT_JSON)))
    print("[lootgen/placement] wrote %s (%d bytes)"
          % (OUT_JAVA, os.path.getsize(OUT_JAVA)))
    print("[lootgen/placement] sha256 json=%s java=%s"
          % (file_sha256(OUT_JSON), file_sha256(OUT_JAVA)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
