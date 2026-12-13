#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/lootgen/export_loot.py
#
#  构建期数据导出：从 Minecraft 1.21.11 客户端 jar 的**原版数据包**导出
#  方块掉落表（loot table），产出 reference/mcdata/loot_tables.json。
#
#  数据真源（不是猜的、也不是社区二手数据）：
#    data/minecraft/loot_table/blocks/<name>.json   —— 客户端 jar 内含的原版 loot table
#  方块 ↔ 掉落表键的**权威映射**来自 tools/codegen/lootgen/data/block_props.json
#  （NMS `Block.getLootTable()`；墙上的火把/告示牌共用基础方块的表、少数方块无表），
#  不能用方块名反推。
#
#  产物内容：
#    source      客户端 jar 的 sha256 / 版本
#    stats       表数、方块覆盖、条目/条件/函数分类计数
#    tables      { lootTableKey: 规范化原版 JSON }（键 = `blocks/<name>`）
#    blockTables { 方块名: lootTableKey | null }（来自 NMS 权威映射）
#
#  规范化规则（逐字节确定性）：
#    * JSON 键按字典序排序（对象），数组顺序保持原版语义顺序（entries/children/
#      conditions/functions 的顺序是语义的一部分，绝不排序）；
#    * 2 空格缩进、LF 行尾、UTF-8、文件末尾一个换行；
#    * 表按 lootTableKey 排序；
#    * 不删改任何字段（未实现的语义在生成器/运行期明确否决，不在这里静默丢弃）。
#
#  用法（在仓库根）：
#    python tools/codegen/lootgen/export_loot.py
#    python tools/codegen/lootgen/export_loot.py --client-jar <path> --out <path>
#    python tools/codegen/lootgen/export_loot.py --check
# ============================================================================
from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
DEFAULT_CLIENT_JAR = os.path.join(
    ROOT, "build", "tmp", "mcclient", "install", "versions", "1.21.11", "1.21.11.jar")
FALLBACK_CLIENT_JAR = os.path.join(
    ROOT, "_testserver", "cache", "client_1.21.11.jar")
BLOCK_PROPS = os.path.join(HERE, "data", "block_props.json")
DEFAULT_OUT = os.path.join(ROOT, "reference", "mcdata", "loot_tables.json")

SCHEMA = "mcchajian-loot-tables-v1"
BLOCK_TABLE_PREFIX = "data/minecraft/loot_table/blocks/"
MC_VERSION = "1.21.11"

# 期望值：与 1.21.11 客户端 jar 对齐的构建期指纹（不一致即 fail-fast，
# 防止换版本后静默生成错误产物）。
EXPECT_BLOCK_COUNT = 1166
EXPECT_TABLE_COUNT = 1083


def die(msg: str) -> None:
    sys.stderr.write("[lootgen/loot] ERROR: %s\n" % msg)
    raise SystemExit(1)


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def resolve_client_jar(explicit: str | None) -> str:
    if explicit:
        if not os.path.isfile(explicit):
            die("客户端 jar 不存在：%s" % explicit)
        return explicit
    for cand in (DEFAULT_CLIENT_JAR, FALLBACK_CLIENT_JAR):
        if os.path.isfile(cand):
            return cand
    die("找不到客户端 jar；请用 --client-jar 指定（默认查找：%s / %s）"
        % (DEFAULT_CLIENT_JAR, FALLBACK_CLIENT_JAR))


def load_block_props() -> dict:
    if not os.path.isfile(BLOCK_PROPS):
        die("缺少 %s；先运行 export_block_props.py" % BLOCK_PROPS)
    data = json.load(open(BLOCK_PROPS, "rb"))
    if data.get("schema") != "mcchajian-block-props-v2":
        die("block_props.json schema 不匹配：%r" % data.get("schema"))
    blocks = data.get("blocks") or {}
    if len(blocks) != EXPECT_BLOCK_COUNT:
        die("block_props.json 方块数 %d != %d" % (len(blocks), EXPECT_BLOCK_COUNT))
    return blocks


def read_tables(jar_path: str) -> dict[str, dict]:
    tables: dict[str, dict] = {}
    try:
        with zipfile.ZipFile(jar_path) as z:
            for info in z.infolist():
                name = info.filename
                if not name.startswith(BLOCK_TABLE_PREFIX) or not name.endswith(".json"):
                    continue
                key = name[len(BLOCK_TABLE_PREFIX):-len(".json")]
                try:
                    raw = json.loads(z.read(name))
                except Exception as exc:  # noqa: BLE001
                    die("解析 %s 失败：%s" % (name, exc))
                if not isinstance(raw, dict):
                    die("%s 不是 JSON 对象" % name)
                if raw.get("type") != "minecraft:block":
                    die("%s type=%r != minecraft:block" % (name, raw.get("type")))
                tables[key] = raw
    except zipfile.BadZipFile as exc:
        die("客户端 jar 损坏：%s" % exc)
    return tables


def validate_mapping(tables: dict[str, dict], block_props: dict) -> dict[str, str | None]:
    mapping: dict[str, str | None] = {}
    referenced: set[str] = set()
    for block_name, props in block_props.items():
        loot = props.get("lootTable")
        if loot is None:
            mapping[block_name] = None
            continue
        if not loot.startswith(BLOCK_TABLE_PREFIX):
            die("%s 的 lootTable=%r 不在 %s 下" % (block_name, loot, BLOCK_TABLE_PREFIX))
        key = loot[len(BLOCK_TABLE_PREFIX):-len(".json")]
        if key not in tables:
            die("%s 引用的掉落表 %r 不在客户端 jar 里" % (block_name, key))
        mapping[block_name] = key
        referenced.add(key)
    extra = sorted(set(tables) - referenced)
    if extra:
        # 客户端 jar 的表若没有被任何方块引用，说明 block_props 或 jar 对不上，
        # 属于数据源不一致，必须 fail-fast（不静默丢弃）。
        die("客户端 jar 有 %d 张掉落表未被任何方块引用（例：%r）"
            % (len(extra), extra[:5]))
    return mapping


def count_features(tables: dict[str, dict]) -> dict:
    """统计条目/条件/函数类型（只做诊断，不影响产物语义）。"""
    from collections import Counter
    entry_types: Counter = Counter()
    conditions: Counter = Counter()
    functions: Counter = Counter()

    def walk_entry(e: dict) -> None:
        entry_types[str(e.get("type"))] += 1
        for c in e.get("conditions", []):
            conditions[str(c.get("condition"))] += 1
        for f in e.get("functions", []):
            functions[str(f.get("function"))] += 1
        for child in e.get("children", []):
            walk_entry(child)

    for table in tables.values():
        for f in table.get("functions", []):
            functions[str(f.get("function"))] += 1
        for pool in table.get("pools", []):
            for c in pool.get("conditions", []):
                conditions[str(c.get("condition"))] += 1
            for e in pool.get("entries", []):
                walk_entry(e)
    return {
        "entryTypes": dict(sorted(entry_types.items())),
        "conditions": dict(sorted(conditions.items())),
        "functions": dict(sorted(functions.items())),
    }


def build_product(jar_path: str, tables: dict[str, dict],
                  mapping: dict[str, str | None]) -> dict:
    with_missing = sum(1 for v in mapping.values() if v is None)
    return {
        "schema": SCHEMA,
        "source": {
            "kind": "vanilla-client-jar-datapack",
            "clientJar": os.path.basename(jar_path),
            "clientJarSha256": sha256_file(jar_path),
            "mcVersion": MC_VERSION,
            "pathPrefix": BLOCK_TABLE_PREFIX,
            "tableKey": "`blocks/<name>`（不含 data/minecraft/loot_table/ 前缀与 .json）",
            "blockMappingSource": "tools/codegen/lootgen/data/block_props.json"
                                   "（NMS Block.getLootTable 权威映射）",
        },
        "stats": {
            "tables": len(tables),
            "blocks": len(mapping),
            "blocksWithTable": len(mapping) - with_missing,
            "blocksWithoutTable": with_missing,
            "features": count_features(tables),
        },
        # 表按 key 排序（保留 entries/children/conditions/functions 的原始顺序）
        "tables": {k: tables[k] for k in sorted(tables)},
        "blockTables": {k: mapping[k] for k in sorted(mapping)},
    }


def write_product(product: dict, out_path: str) -> None:
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    text = json.dumps(product, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    with open(out_path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(
        description="导出 1.21.11 原版方块掉落表 -> reference/mcdata/loot_tables.json")
    ap.add_argument("--client-jar", default=None)
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--check", action="store_true",
                    help="不重新导出，只校验现有产物与数据源一致")
    args = ap.parse_args(argv)

    jar_path = resolve_client_jar(args.client_jar)
    block_props = load_block_props()
    tables = read_tables(jar_path)
    if len(tables) != EXPECT_TABLE_COUNT:
        die("客户端 jar 掉落表数 %d != %d（版本不符？）" % (len(tables), EXPECT_TABLE_COUNT))
    mapping = validate_mapping(tables, block_props)
    product = build_product(jar_path, tables, mapping)

    if args.check:
        if not os.path.isfile(args.out):
            die("现有产物不存在：%s" % args.out)
        existing = json.load(open(args.out, "rb"))
        if existing.get("schema") != SCHEMA:
            die("产物 schema 不匹配：%r" % existing.get("schema"))
        if existing.get("tables") != product["tables"]:
            die("产物掉落表与客户端 jar 不一致（请重新运行本脚本）")
        if existing.get("blockTables") != product["blockTables"]:
            die("产物方块映射与 block_props.json 不一致（请重新运行本脚本）")
        print("[lootgen/loot] check OK: %d tables, %d blocks"
              % (len(tables), len(mapping)))
        return 0

    write_product(product, args.out)
    print("[lootgen/loot] wrote %s" % args.out)
    print("[lootgen/loot] stats=%s" % json.dumps(product["stats"], sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
