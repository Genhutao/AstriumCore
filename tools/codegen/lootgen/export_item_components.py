#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/lootgen/export_item_components.py
#
#  构建期数据导出：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象导出
#  「每个物品的原型默认 DataComponent 表」+「DataComponentType 注册表」，
#  产出 reference/mcdata/item_components.json。
#
#  数据语义（对齐 1.21.11 / Paper API）：
#    * 每个物品一条：ItemStack(item).getComponents() 的逐组件条目；
#    * 组件值 = 该 DataComponentType 自己的 codec 的 JSON 编码（vanilla 权威序列化）；
#    * 组件类型 id = BuiltInRegistries.DATA_COMPONENT_TYPE 的注册 id（不手写）。
#
#  为什么是 NMS 探针而不是客户端 JSON：见 probe/ItemComponentsProbe.java 头注释。
#  本文件是**唯一**的数据入口；运行期 Java 表由 gen_item_components_java.py 生成。
#
#  用法（在仓库根）：
#    python tools/codegen/lootgen/export_item_components.py
#    python tools/codegen/lootgen/export_item_components.py --server-jar <path> --libraries <dir>
#    python tools/codegen/lootgen/export_item_components.py --check   # 只比对现有产物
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
PROBE_SRC = os.path.join(HERE, "probe", "ItemComponentsProbe.java")
DEFAULT_SERVER_JAR = os.path.join(
    ROOT, "_testserver", "versions", "1.21.11", "paper-1.21.11.jar")
DEFAULT_LIBRARIES = os.path.join(ROOT, "_testserver", "libraries")
DEFAULT_OUT = os.path.join(ROOT, "reference", "mcdata", "item_components.json")
ITEMS_JSON = os.path.join(ROOT, "reference", "mcdata", "items.json")

MC_VERSION = "1.21.11"
SCHEMA = "mcchajian-item-components-v1"
EXPECT_ITEM_COUNT = 1505


def die(msg: str) -> None:
    sys.stderr.write("[lootgen/items] ERROR: %s\n" % msg)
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


def run_probe(server_jar: str, libraries_dir: str) -> tuple[str, str]:
    if not os.path.isfile(server_jar):
        die("缺少服务端 jar：%s（本地 _testserver 未安装；见 README）" % server_jar)
    if not os.path.isdir(libraries_dir):
        die("缺少服务端运行库目录：%s" % libraries_dir)
    if not os.path.isfile(PROBE_SRC):
        die("缺少探针源码：%s" % PROBE_SRC)

    work = tempfile.mkdtemp(prefix="mcchajian-itemcomponents-")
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
        items_file = os.path.join(work, "items.tsv")
        types_file = os.path.join(work, "types.tsv")
        defaults_file = os.path.join(work, "defaults.tsv")
        proc = subprocess.run(
            [java, "-Duser.language=en", "-cp", cp,
             "ItemComponentsProbe", items_file, types_file, defaults_file],
            cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if proc.returncode != 0:
            die("探针执行失败（exit %d）：\n%s" % (proc.returncode, proc.stderr.strip()))
        for path in (items_file, types_file, defaults_file):
            if not os.path.isfile(path):
                die("探针未产出输出文件 %s（stdout=%r）" % (path, proc.stdout[-2000:]))
        with open(items_file, "r", encoding="utf-8", newline="") as fh:
            items_text = fh.read()
        with open(types_file, "r", encoding="utf-8", newline="") as fh:
            types_text = fh.read()
        with open(defaults_file, "r", encoding="utf-8", newline="") as fh:
            defaults_text = fh.read()
        return items_text, types_text, defaults_text
    finally:
        shutil.rmtree(work, ignore_errors=True)


def parse_header(text: str, tag: str) -> dict:
    lines = text.splitlines()
    if not lines or not lines[0].startswith("# "):
        die("探针输出缺少 header（首行 %r）" % (lines[0] if lines else ""))
    meta = {}
    for kv in lines[0][len("# "):].split():
        k, _, v = kv.partition("=")
        meta[k] = v
    if tag == "items":
        if meta.get("version") != MC_VERSION:
            die("探针版本 %r != %s" % (meta.get("version"), MC_VERSION))
        items = int(meta.get("items", "0"))
        types = int(meta.get("types", "0"))
        if items != EXPECT_ITEM_COUNT:
            die("探针物品数 %d != %d" % (items, EXPECT_ITEM_COUNT))
        if types <= 0:
            die("探针组件类型数非法：%d" % types)
        return {"version": meta["version"], "items": items, "types": types}
    if tag == "types":
        n = int(meta.get("types", "0"))
        if n <= 0:
            die("类型表 header 非法：%r" % lines[0])
        return {"types": n}
    die("未知 header tag %r" % tag)


def parse_types(text: str, meta: dict) -> list[dict]:
    lines = text.splitlines()
    if not lines or not lines[0].startswith("# types="):
        die("类型表缺少 header：%r" % (lines[0] if lines else ""))
    rows = []
    for ln in lines[1:]:
        cols = ln.split("\t")
        if len(cols) != 4:
            die("类型表行不是 4 列：%r" % ln)
        try:
            type_id = int(cols[0])
        except ValueError:
            die("类型表 id 非法：%r" % cols[0])
        if type_id != len(rows):
            die("组件类型 id 不连续：%d != %d" % (type_id, len(rows)))
        rows.append({
            "id": type_id,
            "key": cols[1],
            "valueClass": None if cols[2] == "-" else cols[2],
            "persistent": cols[3] == "1",
        })
    if len(rows) != meta["types"]:
        die("类型表行数 %d != header %d" % (len(rows), meta["types"]))
    return rows


def decode_value(text: str) -> object:
    """探针值列 -> JSON 值。'!' 前缀 = codec 编码失败（保留 toString 作诚实记录）。"""
    if text.startswith("!"):
        return {"$toString": text[1:]}
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        die("组件值不是合法 JSON：%r" % text[:200])


def parse_items(text: str, meta: dict, types: list[dict]) -> list[dict]:
    lines = text.splitlines()
    items = {}
    for ln in lines[1:]:
        cols = ln.split("\t")
        if len(cols) != 5:
            die("item 行不是 5 列：%r" % ln)
        try:
            item_id = int(cols[0])
            type_id = int(cols[2])
        except ValueError:
            die("item 行 id 非法：%r" % ln)
        if item_id >= meta["items"]:
            die("item id 越界：%d" % item_id)
        item = items.setdefault(item_id, {"id": item_id, "name": cols[1],
                                         "components": []})
        if item["name"] != cols[1]:
            die("item id %d 名字不一致：%r != %r" % (item_id, item["name"], cols[1]))
        if type_id == -1:
            # 0 组件物品占位行（type/key/value 为哨兵）。
            if cols[3] != "-" or cols[4] != "0":
                die("0 组件占位行格式非法：%r" % ln)
            continue
        if type_id >= len(types):
            die("组件 type id 越界：%d" % type_id)
        if types[type_id]["key"] != cols[3]:
            die("组件类型键不一致：%r != %r" % (types[type_id]["key"], cols[3]))
        item["components"].append({
            "id": type_id,
            "key": cols[3],
            "value": decode_value(cols[4]),
        })
    if len(items) != meta["items"]:
        die("item 行覆盖 %d != %d" % (len(items), meta["items"]))
    # NMS 的 DataComponentMap 迭代序是 hash 序（同一 jar 每次 JVM 可能不同），
    # 直接落盘会让产物非确定性（--check 随机失败、生成的 Java 表不可复现）。
    # 规范化：每物品组件按注册 type id 升序（注册序是权威且稳定的）。
    for item in items.values():
        item["components"].sort(key=lambda c: c["id"])
        assert len({c["id"] for c in item["components"]}) == len(item["components"]), \
            "item %d 出现重复组件 id" % item["id"]
    return [items[i] for i in range(meta["items"])]


def check_against_items_json(items: list[dict]) -> None:
    if not os.path.isfile(ITEMS_JSON):
        die("缺少 %s" % ITEMS_JSON)
    ref = json.load(open(ITEMS_JSON, "rb"))
    if len(ref) != EXPECT_ITEM_COUNT:
        die("items.json 条目数 %d != %d" % (len(ref), EXPECT_ITEM_COUNT))
    if [it["name"] for it in items] != [it["name"] for it in ref]:
        die("探针物品名序列与 items.json 不一致")
    if [it["id"] for it in items] != [it["id"] for it in ref]:
        die("探针物品 id 序列与 items.json 不一致")


def component_map(item: dict) -> dict:
    return {c["key"]: c["value"] for c in item["components"]}


def validate_known_values(items: list[dict]) -> None:
    """权威期望值自检（数字来自 Report §B1 的 NMS 实测 + 本仓库 items.json）。"""
    by_name = {it["name"]: it for it in items}

    def get(name: str, key: str):
        it = by_name.get(name)
        if it is None:
            die("items 里没有 %r" % name)
        cm = component_map(it)
        if key not in cm:
            die("%s 缺少原型组件 %s" % (name, key))
        return cm[key]

    stone = by_name["stone"]
    if len(stone["components"]) != 12:
        die("stone 原型组件数 %d != 12" % len(stone["components"]))
    if get("stone", "max_stack_size") != 64:
        die("stone.max_stack_size != 64：%r" % get("stone", "max_stack_size"))
    item_name = get("stone", "item_name")
    if not isinstance(item_name, dict) or item_name.get("translate") != "block.minecraft.stone":
        die("stone.item_name 不是 translation{block.minecraft.stone}：%r" % item_name)

    if get("diamond_sword", "max_damage") != 1561:
        die("diamond_sword.max_damage != 1561：%r"
            % get("diamond_sword", "max_damage"))
    if get("diamond_sword", "damage") != 0:
        die("diamond_sword.damage != 0：%r" % get("diamond_sword", "damage"))
    if get("diamond_sword", "max_stack_size") != 1:
        die("diamond_sword.max_stack_size != 1")

    food = get("apple", "food")
    if not isinstance(food, dict) or food.get("nutrition") != 4:
        die("apple.food 不是 nutrition=4：%r" % food)
    if get("ender_pearl", "max_stack_size") != 16:
        die("ender_pearl.max_stack_size != 16")

    # 与 items.json 的 maxDurability 交叉校验（84 条），防止把别的组件当耐久。
    ref = json.load(open(ITEMS_JSON, "rb"))
    dura = [it for it in ref if it.get("maxDurability") is not None]
    if len(dura) != 84:
        die("items.json maxDurability 条目 %d != 84" % len(dura))
    for it in dura:
        name = it["name"]
        if get(name, "max_damage") != it["maxDurability"]:
            die("%s.max_damage %r != items.json maxDurability %d"
                % (name, get(name, "max_damage"), it["maxDurability"]))


def parse_defaults(text: str) -> dict:
    """解析 defaults.tsv（NMS DEFAULT 常量；codec 的 {} 省略值在运行期需要真默认）。"""
    defaults: dict = {}
    for ln in text.splitlines():
        if ln.startswith("#") or not ln:
            continue
        cols = ln.split("\t")
        key = cols[0]
        if key == "use_effects" and len(cols) == 4:
            defaults["use_effects"] = {
                "canSprint": cols[1] == "1",
                "interactVibrations": cols[2] == "1",
                "speedMultiplier": float(cols[3]),
            }
        elif key == "swing_animation" and len(cols) == 3:
            defaults["swing_animation"] = {
                "type": cols[1],
                "duration": int(cols[2]),
            }
        elif key == "tooltip_display" and len(cols) == 3:
            defaults["tooltip_display"] = {
                "hideTooltip": cols[1] == "1",
                "hiddenComponents": int(cols[2]),
            }
        elif key == "item_lore" and len(cols) == 2:
            defaults["item_lore_lines"] = int(cols[1])
        elif key == "item_enchantments" and len(cols) == 2:
            defaults["item_enchantments_size"] = int(cols[1])
        else:
            die("defaults.tsv 行格式非法：%r" % ln)
    for required in ("use_effects", "swing_animation", "tooltip_display",
                     "item_lore_lines", "item_enchantments_size"):
        if required not in defaults:
            die("defaults.tsv 缺少 %r" % required)
    return defaults


def validate_defaults(defaults: dict) -> None:
    """空值组件的 NMS 默认语义必须与运行期空对象一致（否则生成器会造假）。"""
    if defaults["item_lore_lines"] != 0:
        die("ItemLore.EMPTY.lines 不是 0：%r" % defaults["item_lore_lines"])
    if defaults["item_enchantments_size"] != 0:
        die("ItemEnchantments.EMPTY.size 不是 0：%r"
            % defaults["item_enchantments_size"])
    td = defaults["tooltip_display"]
    if td["hideTooltip"] or td["hiddenComponents"] != 0:
        die("TooltipDisplay.DEFAULT 不是 (hide=false, hidden=0)：%r" % td)
    sw = defaults["swing_animation"]
    if sw["type"] not in ("none", "whack", "stab"):
        die("SwingAnimation.DEFAULT.type 非法：%r" % sw["type"])
    if sw["duration"] < 0:
        die("SwingAnimation.DEFAULT.duration 非法：%r" % sw["duration"])
    ue = defaults["use_effects"]
    if ue["speedMultiplier"] <= 0.0:
        die("UseEffects.DEFAULT.speedMultiplier 非法：%r" % ue["speedMultiplier"])


def stats_of(items: list[dict], types: list[dict]) -> dict:
    used = set()
    entries = 0
    for it in items:
        for c in it["components"]:
            used.add(c["id"])
            entries += 1
    return {
        "items": len(items),
        "componentTypes": len(types),
        "componentEntries": entries,
        "typesUsedByPrototypes": len(used),
        "itemsWithComponents": sum(1 for it in items if it["components"]),
        "itemsWithItemName": sum(
            1 for it in items if any(c["key"] == "item_name" for c in it["components"])),
        "itemsWithMaxDamage": sum(
            1 for it in items if any(c["key"] == "max_damage" for c in it["components"])),
        "itemsWithFood": sum(
            1 for it in items if any(c["key"] == "food" for c in it["components"])),
    }


def build_product(items: list[dict], types: list[dict], meta: dict,
                  defaults: dict, server_jar: str) -> dict:
    return {
        "schema": SCHEMA,
        "source": {
            "kind": "paper-server-nms-probe",
            "serverJar": os.path.basename(server_jar),
            "serverJarSha256": sha256_file(server_jar),
            "mcVersion": meta["version"],
            "probe": "tools/codegen/lootgen/probe/ItemComponentsProbe.java",
            "exporter": "tools/codegen/lootgen/export_item_components.py",
            "context": "ItemStack(item).getComponents()（原型默认组件表，无补丁）",
            "note": "组件 id 来自 BuiltInRegistries.DATA_COMPONENT_TYPE 注册序；"
                    "组件值是该 DataComponentType 自己 codec 的 JSON 编码（vanilla 权威）。"
                    "以 {\"$toString\": ...} 表示 codec 无法编码的值（诚实记录，不伪造）。",
        },
        "stats": stats_of(items, types),
        "valueDefaults": defaults,
        "componentTypes": types,
        "items": items,
    }


def write_product(product: dict, out_path: str) -> None:
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    text = json.dumps(product, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    with open(out_path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(
        description="导出 1.21.11 每个物品的原型默认 DataComponent 表（NMS 探针）")
    ap.add_argument("--server-jar", default=DEFAULT_SERVER_JAR)
    ap.add_argument("--libraries", default=DEFAULT_LIBRARIES)
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--check", action="store_true",
                    help="不重新导出，只校验现有产物与探针数据一致")
    args = ap.parse_args(argv)

    items_text, types_text, defaults_text = run_probe(args.server_jar, args.libraries)
    meta = parse_header(items_text, "items")
    types = parse_types(types_text, parse_header(types_text, "types"))
    defaults = parse_defaults(defaults_text)
    validate_defaults(defaults)
    items = parse_items(items_text, meta, types)
    check_against_items_json(items)
    validate_known_values(items)
    product = build_product(items, types, meta, defaults, args.server_jar)

    if args.check:
        if not os.path.isfile(args.out):
            die("现有产物不存在：%s" % args.out)
        existing = json.load(open(args.out, "rb"))
        if existing.get("schema") != SCHEMA:
            die("产物 schema 不匹配：%r" % existing.get("schema"))
        if existing.get("items") != items:
            die("产物 items 与探针数据不一致（请重新运行本脚本）")
        if existing.get("componentTypes") != types:
            die("产物 componentTypes 与探针数据不一致")
        if existing.get("valueDefaults") != defaults:
            die("产物 valueDefaults 与探针数据不一致")
        if existing.get("source", {}).get("serverJarSha256") != \
                product["source"]["serverJarSha256"]:
            die("产物记录的 jar sha256 与服务端 jar 不一致")
        print("[lootgen/items] check OK: %s"
              % json.dumps(product["stats"], sort_keys=True))
        return 0

    write_product(product, args.out)
    print("[lootgen/items] wrote %s" % args.out)
    print("[lootgen/items] stats=%s" % json.dumps(product["stats"], sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
