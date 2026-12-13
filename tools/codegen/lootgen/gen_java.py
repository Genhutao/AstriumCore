#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/lootgen/gen_java.py
#
#  构建期生成器：把两份权威数据编译成 Java 侧 0-JNI 常量表
#  （java/rt/src/org/bukkit/block/BlockBehaviorData.java）。
#
#  输入：
#    reference/mcdata/loot_tables.json          原版掉落表（export_loot.py）
#    tools/codegen/lootgen/data/block_props.json NMS 逐方块/逐 state 属性
#                                               （export_block_props.py）
#    reference/mcdata/blocks.json                方块名 ↔ state 区间（P3a 注册表输入）
#    java/rt/src/org/bukkit/Material.java        枚举常量（物品名 → Material 校验）
#    java/rt/src/com/mcchajian/rt/BlockRegistry.java  MATERIALS（blockIndex 顺序校验）
#
#  产物：
#    java/rt/src/org/bukkit/block/BlockBehaviorData.java（已入库、禁止手改）
#
#  ── 掉落表编译语义（与 vanilla 1.21.11 对齐，逐条注明）──────────────────
#  支持的：
#    * 掉落表 type=minecraft:block；pool rolls 恒 1.0（全量核对）、bonus_rolls 恒 0.0；
#    * entry：minecraft:item / minecraft:alternatives（first-match，pre-order 展平）；
#    * condition：survives_explosion→真；match_tool→**假**（工具影响明确否决，
#      等于“无工具”语义）；random_chance→RNG；table_bonus→RNG(chances[0])（附魔等级 0）；
#      any_of/all_of/inverted；entity_properties（空 predicate）→实体在场；
#    * function：set_count（含 add、constant/uniform）、apply_bonus（等级 0 = 原值，
#      ore_drops/uniform_bonus_count/binomial 三式在等级 0 均为原值，已逐式核对字节码）、
#      limit_count（IntRange 语义：仅 min / 仅 max / 两端 clamp）、explosion_decay（无爆炸，
#      原值）、copy_components（**本运行时无方块实体模型** → 无组件可复制，按无 BE 语义）；
#    * function 自身的 conditions（如 slab 的 type=double）同样编译。
#  明确否决（整块掉落抛 UOE 并写清原因，绝不返回半对结果）：
#    * block_state_property / location_check（需要逐 state 属性/邻居上下文系统）；
#    * copy_state（需要逐 state 属性系统）；
#    * minecraft:dynamic（需要方块实体内容）；
#    * 依赖方块实体内容的 getDrops 重写（moving_piston）。
#  已知边界（写在代码注释，不编造）：
#    * 本运行时没有 world RNG，随机判定用 ThreadLocalRandom（**分布一致、序列非世界种子**）；
#    * 无 BlockEntity 数据模型，容器类 copy_components/copy_state 不会带出组件；
#    * count<=0 不产出物品（vanilla 会向列表塞 0 数量/空气堆；对“掉落内容”等价）；
#    * 工具影响（精准采集/时运/正确工具门槛/剪刀）明确否决 → 一律按“无工具”求值。
#  ── 性能形态 ──────────────────────────────────────────────────────────────
#    * 确定性方块 → STATIC 配方表（一次数组读 + ItemStack 分配，零条件求值）；
#    * 含随机/实体条件的方块 → 扁平的 池/组/叶/函数 数组 + 后缀条件表达式 + long 位栈求值；
#    * 每 state 的碰撞/描边分类与 blocksMotion 以 2/1 bit 位平面压缩（0 JNI、0 分配）。
# ============================================================================
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
LOOT_JSON = os.path.join(ROOT, "reference", "mcdata", "loot_tables.json")
BLOCK_PROPS_JSON = os.path.join(HERE, "data", "block_props.json")
BLOCKS_JSON = os.path.join(ROOT, "reference", "mcdata", "blocks.json")
REPLACEABLE_JSON = os.path.join(ROOT, "reference", "mcdata", "block_replaceable.json")
MATERIAL_JAVA = os.path.join(ROOT, "java", "rt", "src", "org", "bukkit", "Material.java")
BLOCK_REGISTRY_JAVA = os.path.join(
    ROOT, "java", "rt", "src", "com", "mcchajian", "rt", "BlockRegistry.java")
OUT_JAVA = os.path.join(ROOT, "java", "rt", "src", "org", "bukkit", "block",
                       "BlockBehaviorData.java")

EXPECT_BLOCK_COUNT = 1166
EXPECT_STATE_COUNT = 29671
EXPECT_TABLE_COUNT = 1083

# ---- 状态分类编码（与运行期 BlockBehavior 的常量一致）----
CLASS_EMPTY, CLASS_FULL, CLASS_PARTIAL = 0, 1, 2
CLASS_CODES = {"E": CLASS_EMPTY, "F": CLASS_FULL, "P": CLASS_PARTIAL}

# ---- 掉落种类编码 ----
LOOT_EMPTY, LOOT_STATIC, LOOT_PROGRAM, LOOT_UNSUPPORTED = 0, 1, 2, 3

# ---- 条件后缀表达式 opcode（与运行期一致）----
OP_RANDOM, OP_ENTITY, OP_NOT, OP_AND, OP_OR, OP_STATE, OP_LOCATION = 0, 1, 2, 3, 4, 5, 6

# ---- 函数 opcode ----
FN_SET_REPLACE, FN_SET_ADD, FN_LIMIT_MIN, FN_LIMIT_MAX, FN_LIMIT_BOTH, \
    FN_SET_REPLACE_BINOMIAL, FN_SET_ADD_BINOMIAL = 0, 1, 2, 3, 4, 5, 6

# block_state_property 条件请求（(block, properties) → 逐 state 真值）
_BSP_INDEX: dict[tuple[str, str], int] = {}


class Unsupported(Exception):
    """该方块的掉落表需要本运行时明确否决的语义 → 整块抛 UOE。"""


def die(msg: str) -> None:
    sys.stderr.write("[lootgen/gen] ERROR: %s\n" % msg)
    raise SystemExit(1)


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


# ============================================================================
#  数据加载与一致性校验
# ============================================================================
def load_json(path: str):
    if not os.path.isfile(path):
        die("缺少输入：%s" % path)
    try:
        return json.load(open(path, "rb"))
    except Exception as exc:  # noqa: BLE001
        die("解析 %s 失败：%s" % (path, exc))


def parse_material_constants() -> list[str]:
    text = open(MATERIAL_JAVA, encoding="utf-8").read()
    marker = "public enum Material implements"
    if marker not in text:
        die("Material.java 找不到枚举声明标记")
    body = text.split(marker, 1)[1]
    brace = body.find("{")
    if brace < 0:
        die("Material.java 枚举声明后找不到 '{'")
    body = body[brace + 1:].split(";", 1)[0]
    consts = []
    for token in body.replace("\n", " ").split(","):
        token = token.strip()
        if not token:
            continue
        if not re.fullmatch(r"[A-Z0-9_]+", token):
            die("Material 枚举常量非法：%r" % token)
        consts.append(token)
    if len(consts) < 1000:
        die("Material 常量数异常：%d" % len(consts))
    return consts


def parse_block_registry_materials() -> list[str]:
    text = open(BLOCK_REGISTRY_JAVA, encoding="utf-8").read()
    marker = "private static final Material[] MATERIALS = {"
    if marker not in text:
        die("BlockRegistry.java 找不到 MATERIALS 表")
    body = text.split(marker, 1)[1].split("};", 1)[0]
    refs = re.findall(r"Material\.([A-Z0-9_]+)", body)
    if len(refs) != EXPECT_BLOCK_COUNT:
        die("BlockRegistry.MATERIALS 项数 %d != %d" % (len(refs), EXPECT_BLOCK_COUNT))
    return refs


def load_blocks() -> tuple[list[str], dict[str, dict]]:
    blocks = load_json(BLOCKS_JSON)
    if not isinstance(blocks, list) or len(blocks) != EXPECT_BLOCK_COUNT:
        die("blocks.json 不是 %d 项的 list" % EXPECT_BLOCK_COUNT)
    # blockIndex = **name 排序**（与 tools/regigen/gen_registry.py 完全一致）
    sorted_names = sorted(b["name"] for b in blocks)
    by_name = {b["name"]: b for b in blocks}
    return sorted_names, by_name


def load_inputs() -> tuple[dict, dict, list[str], dict[str, dict]]:
    loot = load_json(LOOT_JSON)
    props = load_json(BLOCK_PROPS_JSON)
    if loot.get("schema") != "mcchajian-loot-tables-v1":
        die("loot_tables.json schema 不匹配：%r" % loot.get("schema"))
    if props.get("schema") != "mcchajian-block-props-v2":
        die("block_props.json schema 不匹配：%r" % props.get("schema"))
    block_props = props.get("blocks") or {}
    if len(block_props) != EXPECT_BLOCK_COUNT:
        die("block_props 方块数 %d != %d" % (len(block_props), EXPECT_BLOCK_COUNT))
    tables = loot.get("tables") or {}
    if len(tables) != EXPECT_TABLE_COUNT:
        die("loot_tables 掉落表数 %d != %d" % (len(tables), EXPECT_TABLE_COUNT))
    mapping = loot.get("blockTables") or {}
    sorted_names, by_name = load_blocks()
    if set(sorted_names) != set(block_props):
        die("blocks.json 与 block_props.json 方块名集合不一致")
    if set(sorted_names) != set(mapping):
        die("blocks.json 与 loot_tables.blockTables 方块名集合不一致")
    return loot, props, sorted_names, by_name


def canonical_bsp_requests(loot: dict) -> list[dict]:
    """从 loot_tables.json 提取全部 `minecraft:block_state_property` 条件的
    (block, properties) 去重清单（与 export_block_props.py 逐项相同）。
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


def validate_block_index_order(sorted_names: list[str],
                               registry_materials: list[str]) -> None:
    mine = [n.upper() for n in sorted_names]
    if mine != registry_materials:
        # blockIndex 顺序错位会让所有按 blockIndex 索引的表整体错位，必须 fail-fast
        for i, (a, b) in enumerate(zip(mine, registry_materials)):
            if a != b:
                die("blockIndex 顺序不一致 @%d：blocks.json=%r registry=%r" % (i, a, b))
        die("blockIndex 顺序不一致（长度 %d vs %d）" % (len(mine), len(registry_materials)))


# ============================================================================
#  范围/数值 provider 归一化（vanilla 语义：NumberProvider#getInt = Math.round(float)）
# ============================================================================
def prov_const(value) -> int:
    """ConstantValue 的 getInt = Math.round(getFloat())；JSON 直接给数也是 ConstantValue。"""
    if isinstance(value, bool):
        die("数值 provider 不可是 bool：%r" % value)
    if isinstance(value, (int, float)):
        return int(round(float(value)))
    if isinstance(value, dict):
        typ = value.get("type")
        if typ in ("minecraft:constant", "minecraft:noise"):  # noise 不支持
            if typ == "minecraft:noise":
                raise Unsupported("number provider minecraft:noise（噪声/随机源未实现）")
            return prov_const(value.get("value", 0.0))
        raise Unsupported("number provider %r（未实现）" % typ)
    raise Unsupported("number provider %r（未实现）" % (value,))


def count_provider(value) -> dict:
    """set_count 的 count provider 归一化（逐种对照 vanilla getInt/getFloat 字节码）。"""
    if isinstance(value, dict) and value.get("type") == "minecraft:uniform":
        lo = prov_const(value.get("min"))
        hi = prov_const(value.get("max"))
        if hi < lo:
            raise Unsupported("uniform count 区间倒序 %d..%d" % (lo, hi))
        # vanilla UniformGenerator.getInt = Mth.nextInt(min.getInt, max.getInt)，
        # 两端 ConstantValue 的 getInt = Math.round → 与 prov_const 一致。
        return {"kind": "uniform", "a": lo, "b": hi}
    if isinstance(value, dict) and value.get("type") == "minecraft:binomial":
        # vanilla BinomialDistributionGenerator.getInt：
        #   n = nProvider.getInt()；p = pProvider.getFloat()；
        #   count = 0; for i<n: if random.nextFloat()<p: count++  （三次试验的伯努利和）
        n = prov_const(value.get("n"))
        p = float(value.get("p", 0.0))
        return {"kind": "binomial", "a": n, "p": p}
    return {"kind": "const", "a": prov_const(value), "b": 0}


# ============================================================================
#  掉落表编译
# ============================================================================
TRUE = ("T",)
FALSE = ("F",)
UNSUP = ("U",)


def is_true(e) -> bool:
    return e is TRUE or e == TRUE


def is_false(e) -> bool:
    return e is FALSE or e == FALSE


def is_unsup(e) -> bool:
    return e is not None and e[0] == "U"


def unsup_reason(e) -> str:
    return e[1] if e[0] == "U" and len(e) > 1 else "unsupported"


def find_unsupported(e) -> str | None:
    if e is None:
        return None
    if e[0] == "U":
        return unsup_reason(e)
    if e[0] == "N":
        return find_unsupported(e[1])
    if e[0] in ("A", "O", "N"):
        for child in e[1]:
            r = find_unsupported(child)
            if r:
                return r
    return None


def mk_and(a, b):
    """AND 组合并折叠常量。"""
    if is_false(a) or is_false(b):
        return FALSE
    if is_true(a):
        return b
    if is_true(b):
        return a
    if a == b:
        return a
    items = []
    for e in (a, b):
        if e[0] == "A":
            items.extend(e[1])
        else:
            items.append(e)
    # 折叠掉重复项（无副作用：条件表达式不含 RNG 状态语义差异？RNG 判定独立，
    # 但重复求值会多消耗随机数——为保持“与 vanilla 相同的调用次数”不做去重）
    return ("A", items)


def and_conds(conds: list) -> tuple:
    out = TRUE
    for c in conds:
        out = mk_and(out, cond_of(c))
    return out


def cond_of(c: dict) -> tuple:
    kind = c.get("condition")
    if kind == "minecraft:survives_explosion":
        # getDrops 没有爆炸上下文（Bukkit Block#getDrops 语义），恒真
        return TRUE
    if kind == "minecraft:match_tool":
        # 工具影响明确否决：getDrops() 无工具、getDrops(tool)/getDrops(tool,entity)
        # 一律按“无工具/无附魔”求值 → match_tool 恒假（精准采集/剪刀/正确工具都不进入）
        return FALSE
    if kind == "minecraft:random_chance":
        chance = float(c.get("chance", 0.0))
        if chance >= 1.0:
            return TRUE
        if chance <= 0.0:
            return FALSE
        return ("R", chance)
    if kind == "minecraft:table_bonus":
        chances = c.get("chances") or []
        if not chances:
            raise Unsupported("table_bonus 缺 chances")
        # 附魔等级 0（无附魔/工具影响否决）→ chances[0]
        chance = float(chances[0])
        if chance >= 1.0:
            return TRUE
        if chance <= 0.0:
            return FALSE
        return ("R", chance)
    if kind in ("minecraft:any_of", "minecraft:all_of"):
        terms = [cond_of(t) for t in (c.get("terms") or [])]
        if kind == "minecraft:any_of":
            if any(is_true(t) for t in terms):
                return TRUE
            terms = [t for t in terms if not is_false(t)]
            if not terms:
                return FALSE
            if len(terms) == 1:
                return terms[0]
            return ("O", terms)
        if any(is_false(t) for t in terms):
            return FALSE
        terms = [t for t in terms if not is_true(t)]
        if not terms:
            return TRUE
        if len(terms) == 1:
            return terms[0]
        return ("A", terms)
    if kind == "minecraft:inverted":
        term = cond_of(c.get("term") or {})
        if is_true(term):
            return FALSE
        if is_false(term):
            return TRUE
        if term[0] == "N":
            return term[1]
        return ("N", term)
    if kind == "minecraft:entity_properties":
        pred = c.get("predicate") or {}
        if not pred:
            # 空 predicate = 任意实体 → 等价于“实体参数在场”（Bukkit getDrops(tool, entity)）
            return ("E",)
        raise Unsupported("entity_properties 非空 predicate（需要实体属性系统）")
    if kind == "minecraft:block_state_property":
        block = c.get("block")
        props = c.get("properties") or {}
        if not block:
            raise Unsupported("block_state_property 缺 block 字段")
        key = (block, json.dumps(props, sort_keys=True, separators=(",", ":")))
        idx = _BSP_INDEX.get(key)
        if idx is None:
            raise Unsupported("block_state_property 请求未在 NMS 真值表中：%r" % (key,))
        # ('S', idx)：运行期 = (目标方块 == 当前方块) && 当前 state 的真值位
        return ("S", idx)
    if kind == "minecraft:location_check":
        # vanilla LocationCheck：读取 offset 处邻居 state，predicate.block 判定
        # 方块集合 + state 属性。我们的 NMS 探针已导出每个 (block, properties)
        # 组合的逐 state 真值 → 这里只需解析成“邻居 state 命中某些真值表”。
        dx = int(c.get("offsetX", 0))
        dy = int(c.get("offsetY", 0))
        dz = int(c.get("offsetZ", 0))
        pred = c.get("predicate") or {}
        extra = sorted(set(pred) - {"block"})
        if extra:
            raise Unsupported("location_check predicate 含 %r（未实现）" % extra)
        bp = pred.get("block")
        if bp is None:
            # 只要求“该位置有方块”（任意方块）→ 运行期由 neighbor provider 决定
            return ("L", dx, dy, dz, ())
        if not isinstance(bp, dict):
            raise Unsupported("location_check block predicate 非法")
        blocks = bp.get("blocks")
        if isinstance(blocks, str):
            blist = [blocks]
        elif isinstance(blocks, list):
            blist = list(blocks)
        else:
            raise Unsupported("location_check block predicate 缺 blocks（tag/集合未实现）")
        state = bp.get("state") or {}
        reqs = []
        for block in blist:
            key = (block, json.dumps(state, sort_keys=True, separators=(",", ":")))
            idx = _BSP_INDEX.get(key)
            if idx is None:
                raise Unsupported(
                    "location_check 需要 (block,state) 真值未导出：%r" % (key,))
            reqs.append(idx)
        return ("L", dx, dy, dz, tuple(reqs))
    raise Unsupported("条件 %r（未实现）" % kind)


def compile_functions(fns: list) -> list[dict]:
    """把 item/entry 的 functions 编译成顺序执行的函数程序；不可支持即抛 Unsupported。"""
    prog = []
    for f in fns or []:
        cond = and_conds(f.get("conditions") or [])
        if is_false(cond):
            continue  # 条件恒假 → 该函数永不执行
        r = find_unsupported(cond)
        if r:
            raise Unsupported("function 条件：%s" % r)
        kind = f.get("function")
        if kind == "minecraft:set_count":
            has_add = bool(f.get("add", False))
            spec = count_provider(f.get("count"))
            p = float(spec.get("p", 0.0))
            if spec["kind"] == "binomial":
                op = FN_SET_ADD_BINOMIAL if has_add else FN_SET_REPLACE_BINOMIAL
            else:
                op = FN_SET_ADD if has_add else FN_SET_REPLACE
            prog.append({"op": op, "cond": cond, "a": spec.get("a", 0),
                         "b": spec.get("b", 0), "p": p,
                         "uniform": spec["kind"] == "uniform",
                         "binomial": spec["kind"] == "binomial"})
        elif kind == "minecraft:apply_bonus":
            # 附魔等级 0：ore_drops 直接返回原值；uniform_bonus_count 的
            # nextInt(bonusMul*0+1)=0；binomial 的 0 轮 → 三者均为原值（已核对字节码）。
            prog.append({"op": None, "cond": cond, "noop": "apply_bonus(level=0)"})
        elif kind == "minecraft:explosion_decay":
            # 无爆炸上下文（getDrops 语义）→ 原值
            prog.append({"op": None, "cond": cond, "noop": "explosion_decay"})
        elif kind == "minecraft:copy_components":
            # 本运行时无方块实体数据模型（世界模型只有 state）→ 无组件可复制。
            # 这是“按本运行时数据模型求值”，不是编造组件；容器/告示牌等方块
            # 在没有 BlockEntity 的世界里本就无自定义组件。
            prog.append({"op": None, "cond": cond, "noop": "copy_components(no block-entity model)"})
        elif kind == "minecraft:limit_count":
            limit = f.get("limit") or {}
            has_min = "min" in limit
            has_max = "max" in limit
            if not has_min and not has_max:
                prog.append({"op": None, "cond": cond, "noop": "limit_count(identity)"})
                continue
            lo = prov_const(limit["min"]) if has_min else 0
            hi = prov_const(limit["max"]) if has_max else 0
            if has_min and has_max:
                op = FN_LIMIT_BOTH
            elif has_min:
                op = FN_LIMIT_MIN
            else:
                op = FN_LIMIT_MAX
            prog.append({"op": op, "cond": cond, "a": lo, "b": hi, "uniform": False})
        elif kind == "minecraft:copy_state":
            raise Unsupported("copy_state（需要逐 state 属性系统）")
        else:
            raise Unsupported("function %r（未实现）" % kind)
    return prog


def compile_entries(entry: dict, gate) -> list[dict]:
    """把一个 entry（可能是 alternatives 树）展平为**按 first-match 顺序**的候选叶表。

    vanilla AlternativesEntry = 子项按声明顺序 `.or()`（先成功者胜），且
    alternatives 可嵌套 → 先序遍历展平后的候选顺序与 vanilla 完全一致。
    """
    combined = mk_and(gate, and_conds(entry.get("conditions") or []))
    if is_false(combined):
        return []
    r = find_unsupported(combined)
    if r:
        raise Unsupported(r)
    typ = entry.get("type")
    if typ == "minecraft:item":
        name = entry.get("name")
        if not name:
            raise Unsupported("item entry 缺 name")
        fns = compile_functions(entry.get("functions") or [])
        return [{"material": name, "cond": combined, "fns": fns}]
    if typ == "minecraft:alternatives":
        out = []
        for child in entry.get("children") or []:
            out.extend(compile_entries(child, combined))
        return out
    if typ == "minecraft:dynamic":
        raise Unsupported("minecraft:dynamic 掉落（需要方块实体/动态内容）")
    if typ == "minecraft:empty":
        return []
    raise Unsupported("entry type %r（未实现）" % typ)


def compile_table(table: dict) -> dict:
    # 顶层 functions 作用于该表产出的每个物品；1.21.11 全量只有 explosion_decay
    # （无爆炸上下文 → 原值），其余一律明确否决。
    for f in table.get("functions") or []:
        kind = f.get("function")
        if kind == "minecraft:explosion_decay":
            continue
        raise Unsupported("表级 function %r（未实现）" % kind)
    pools = []
    for pool in table.get("pools") or []:
        rolls = pool.get("rolls", 1.0)
        if not (isinstance(rolls, (int, float)) and float(rolls) == 1.0):
            raise Unsupported("pool rolls != 1.0（需要多次 roll 语义）")
        bonus = pool.get("bonus_rolls", 0.0)
        if not (isinstance(bonus, (int, float)) and float(bonus) == 0.0):
            raise Unsupported("pool bonus_rolls != 0.0（需要附魔 bonus roll 语义）")
        pool_cond = and_conds(pool.get("conditions") or [])
        if is_false(pool_cond):
            continue
        r = find_unsupported(pool_cond)
        if r:
            raise Unsupported(r)
        groups = []
        for entry in pool.get("entries") or []:
            cands = compile_entries(entry, TRUE)
            live = []
            for leaf in cands:
                lc = leaf["cond"]
                if is_false(lc):
                    continue
                r = find_unsupported(lc)
                if r:
                    raise Unsupported(r)
                live.append(leaf)
                if is_true(lc):
                    break  # 该候选恒命中 → 同组后续候选不可达（vanilla first-match）
            if live:
                groups.append(live)
        if groups:
            pools.append({"cond": pool_cond, "groups": groups})
    return {"pools": pools}


def expr_has_location(e) -> bool:
    """条件表达式是否引用邻居 state（location_check）→ 方块需要 neighbor provider。"""
    if e is None:
        return False
    if e[0] == "L":
        return True
    if e[0] == "N":
        return expr_has_location(e[1])
    if e[0] in ("A", "O"):
        return any(expr_has_location(child) for child in e[1])
    return False


def compiled_has_location(compiled: dict) -> bool:
    for pool in compiled["pools"]:
        if expr_has_location(pool["cond"]):
            return True
        for group in pool["groups"]:
            for leaf in group:
                if expr_has_location(leaf["cond"]):
                    return True
                for op in leaf["fns"]:
                    if expr_has_location(op["cond"]):
                        return True
    return False


def count_is_random(fns: list) -> bool:
    """set_count 使用 uniform/binomial provider → 数量不确定（走程序路径）。"""
    return any(op.get("op") in (FN_SET_REPLACE, FN_SET_ADD,
                                FN_SET_REPLACE_BINOMIAL, FN_SET_ADD_BINOMIAL)
               and (op.get("uniform") or op.get("binomial")) for op in fns)


def all_conds_true(fns: list) -> bool:
    return all(is_true(op["cond"]) for op in fns)


def static_recipe(compiled: dict) -> list[tuple[str, int]] | None:
    """确定性（无 RNG/实体依赖）→ 返回 [(itemName, count)]；否则 None（走程序路径）。"""
    for pool in compiled["pools"]:
        if not is_true(pool["cond"]):
            return None
        for group in pool["groups"]:
            if len(group) != 1 or not is_true(group[0]["cond"]):
                return None
    items = []
    for pool in compiled["pools"]:
        for group in pool["groups"]:
            leaf = group[0]
            fns = leaf["fns"]
            if not all_conds_true(fns) or count_is_random(fns):
                return None
            count = 1
            for op in fns:
                k = op["op"]
                if k == FN_SET_REPLACE:
                    count = op["a"]
                elif k == FN_SET_ADD:
                    count += op["a"]
                elif k == FN_LIMIT_MIN:
                    count = max(op["a"], count)
                elif k == FN_LIMIT_MAX:
                    count = min(op["b"], count)
                elif k == FN_LIMIT_BOTH:
                    count = max(op["a"], min(op["b"], count))
            items.append((leaf["material"], count))
    return items


# ============================================================================
#  Java 产物生成
# ============================================================================
def read_rle(text: str, allowed: set[str]) -> list[tuple[int, str]]:
    out = []
    for token in text.split(","):
        count_s, _, value = token.partition(":")
        if not count_s or value not in allowed:
            die("RLE token 非法：%r" % token)
        out.append((int(count_s), value))
    return out


def expand_states(rle: list[tuple[int, str]], length: int) -> list[str]:
    out = []
    for count, value in rle:
        out.extend([value] * count)
    if len(out) != length:
        die("RLE 展开长度 %d != %d" % (len(out), length))
    return out


def bits_pack_bytes(values: list[int], bits: int) -> bytearray:
    """把 0..2^bits-1 的整数序列打包进位平面（低位在低 bit，state 连续）。"""
    per = 8 // bits
    out = bytearray((len(values) + per - 1) // per)
    mask = (1 << bits) - 1
    for i, v in enumerate(values):
        out[i // per] |= (v & mask) << ((i % per) * bits)
    return out


def bits_pack_bools(values: list[bool]) -> bytearray:
    out = bytearray((len(values) + 7) // 8)
    for i, v in enumerate(values):
        if v:
            out[i // 8] |= 1 << (i % 8)
    return out


class Flat:
    """扁平数组构造器（把每块的池/组/叶/函数切片展开成全局数组）。"""

    def __init__(self) -> None:
        self.pool_start = {}
        self.pool_group_start: list[int] = []
        self.pool_group_end: list[int] = []
        self.pool_cond: list[tuple[int, int]] = []
        self.group_leaf_start: list[int] = []
        self.group_leaf_end: list[int] = []
        self.leaf_mat: list[int] = []
        self.leaf_cond: list[tuple[int, int]] = []
        self.leaf_fn_start: list[int] = []
        self.leaf_fn_end: list[int] = []
        self.fn_op: list[int] = []
        self.fn_a: list[int] = []
        self.fn_b: list[int] = []
        self.fn_uniform: list[int] = []
        self.fn_p: list[float] = []
        self.fn_cond: list[tuple[int, int]] = []
        self.loc_dx: list[int] = []
        self.loc_dy: list[int] = []
        self.loc_dz: list[int] = []
        self.loc_req_start: list[int] = []
        self.loc_req_count: list[int] = []
        self.loc_reqs: list[int] = []
        self.cond_code: list[int] = []
        self.cond_arg: list[int] = []
        self.chances: list[float] = []
        self._chance_idx: dict[float, int] = {}

    def expr(self, e) -> tuple[int, int]:
        """把条件表达式编译成后缀序列，返回 (off, len)；恒真 → 空程序（evalCond 返回真）。"""
        if is_true(e):
            return len(self.cond_code), 0
        if is_false(e):
            die("条件表达式泄漏恒假（编译期折叠有 bug）")
        start = len(self.cond_code)
        self._emit(e)
        return start, len(self.cond_code) - start

    def _emit(self, e) -> None:
        k = e[0]
        if k == "R":
            chance = float(e[1])
            idx = self._chance_idx.get(chance)
            if idx is None:
                idx = len(self.chances)
                self._chance_idx[chance] = idx
                self.chances.append(chance)
            self.cond_code.append(OP_RANDOM)
            self.cond_arg.append(idx)
            return
        if k == "E":
            self.cond_code.append(OP_ENTITY)
            self.cond_arg.append(0)
            return
        if k == "N":
            self._emit(e[1])
            self.cond_code.append(OP_NOT)
            self.cond_arg.append(0)
            return
        if k in ("A", "O"):
            for child in e[1]:
                self._emit(child)
            self.cond_code.append(OP_AND if k == "A" else OP_OR)
            self.cond_arg.append(len(e[1]))
            return
        if k == "S":
            self.cond_code.append(OP_STATE)
            self.cond_arg.append(int(e[1]))
            return
        if k == "L":
            idx = len(self.loc_dx)
            self.loc_dx.append(int(e[1]))
            self.loc_dy.append(int(e[2]))
            self.loc_dz.append(int(e[3]))
            self.loc_req_start.append(len(self.loc_reqs))
            reqs = e[4]
            self.loc_req_count.append(len(reqs))
            for r in reqs:
                self.loc_reqs.append(int(r))
            self.cond_code.append(OP_LOCATION)
            self.cond_arg.append(idx)
            return
        if k in ("T", "F"):
            # 恒真/恒假在编译期已折叠；走到这里说明遗漏 → fail-fast
            die("条件表达式泄漏常量 %r（编译期折叠有 bug）" % (e,))
        die("未知条件表达式 %r" % (e,))

    def program(self, block_index: int, compiled: dict) -> None:
        """把一块的程序写入扁平数组，pool_start[blockIndex] = 当前 pool 下标。"""
        self.pool_start[block_index] = len(self.pool_group_start)
        for pool in compiled["pools"]:
            self.pool_group_start.append(len(self.group_leaf_start))
            self.pool_cond.append(self.expr(pool["cond"]))
            for group in pool["groups"]:
                self.group_leaf_start.append(len(self.leaf_mat))
                for leaf in group:
                    self.leaf_mat.append(leaf["mat_index"])
                    self.leaf_cond.append(self.expr(leaf["cond"]))
                    self.leaf_fn_start.append(len(self.fn_op))
                    for op in leaf["fns"]:
                        if op["op"] is None:
                            continue  # noop 函数不产生运行期指令
                        self.fn_op.append(op["op"])
                        self.fn_a.append(op["a"])
                        self.fn_b.append(op["b"])
                        self.fn_uniform.append(1 if op["uniform"] else 0)
                        self.fn_p.append(float(op.get("p", 0.0)))
                        self.fn_cond.append(self.expr(op["cond"]))
                    self.leaf_fn_end.append(len(self.fn_op))
                self.group_leaf_end.append(len(self.leaf_mat))
            self.pool_group_end.append(len(self.group_leaf_start))
        self.pool_start[block_index + 1] = len(self.pool_group_start)


def _hex_bytes(data: bytes) -> str:
    return "".join("%02x" % b for b in data)


def _hex_shorts(data: list[int]) -> str:
    parts = []
    for v in data:
        v = int(v) & 0xFFFF
        parts.append("%04x" % v)
    return "".join(parts)


def _hex_ints(data: list[int]) -> str:
    parts = []
    for v in data:
        v = int(v) & 0xFFFFFFFF
        parts.append("%08x" % v)
    return "".join(parts)


def _wrap_hex(s: str, per_line: int = 96) -> str:
    """把十六进制串拆成 Java 字符串字面量拼接（每段 < 65535，且行不过长）。"""
    chunks = [s[i:i + per_line] for i in range(0, len(s), per_line)]
    return " +\n        ".join('"%s"' % c for c in chunks)


def java_byte_array(name: str, data: bytearray, comment: str) -> str:
    """生成 byte[]。

    >100 字节的数组以**十六进制字符串常量**编码、类初始化时线性解码：
    直接写 byte[] 字面量时 JVM <clinit> 每元素约 4–6 字节字节码，7418 字节的
    state 位平面 × 2 会让单方法超过 64KB（javac "code too large"）；
    字符串常量只占常量池，<clinit> 成本 ~O(数组数)。
    """
    if len(data) > 100:
        return ("    /** %s（%d 字节，十六进制常量 + 类初始化解码）。 */\n"
                "    static final byte[] %s = hexToBytes(\n        %s);\n"
                % (comment, len(data), name, _wrap_hex(_hex_bytes(bytes(data)))))
    body = []
    for i in range(0, len(data), 16):
        chunk = data[i:i + 16]
        body.append("        " + ", ".join("(byte)0x%02X" % b for b in chunk) + ",")
    return ("    /** %s（%d 字节，位平面打包）。 */\n"
            "    static final byte[] %s = {\n%s\n    };\n"
            % (comment, len(data), name, "\n".join(body)))


def java_short_array(name: str, data: list[int], comment: str, per_line: int = 12) -> str:
    if len(data) > 100:
        return ("    /** %s（%d 项，十六进制常量 + 类初始化解码为 short[]）。 */\n"
                "    static final short[] %s = hexToShorts(\n        %s);\n"
                % (comment, len(data), name, _wrap_hex(_hex_shorts(data))))
    body = []
    for i in range(0, len(data), per_line):
        chunk = data[i:i + per_line]
        body.append("        " + ", ".join(str(int(v)) for v in chunk) + ",")
    return ("    /** %s（%d 项）。 */\n"
            "    static final short[] %s = {\n%s\n    };\n"
            % (comment, len(data), name, "\n".join(body)))


def java_int_array(name: str, data: list[int], comment: str, per_line: int = 12) -> str:
    if len(data) > 60:
        return ("    /** %s（%d 项，十六进制常量 + 类初始化解码为 int[]）。 */\n"
                "    static final int[] %s = hexToInts(\n        %s);\n"
                % (comment, len(data), name, _wrap_hex(_hex_ints(data))))
    body = []
    for i in range(0, len(data), per_line):
        chunk = data[i:i + per_line]
        body.append("        " + ", ".join(str(int(v)) for v in chunk) + ",")
    return ("    /** %s（%d 项）。 */\n"
            "    static final int[] %s = {\n%s\n    };\n"
            % (comment, len(data), name, "\n".join(body)))


def java_float_array(name: str, data: list[float], comment: str, per_line: int = 6) -> str:
    # 用 Float.intBitsToFloat(0x........) 精确还原 float32 位模式（避免十进制字面量
    # 在 Java 里被解析成 double 后又丢精度的歧义）；CHANCES 只有个位数项，字面量成本可忽略。
    body = []
    for i in range(0, len(data), per_line):
        chunk = data[i:i + per_line]
        body.append("        " + ", ".join(
            "Float.intBitsToFloat(0x%08X)" % struct.unpack("<I", struct.pack("<f", float(v)))[0]
            for v in chunk) + ",")
    return ("    /** %s（%d 项）。 */\n"
            "    static final float[] %s = {\n%s\n    };\n" % (comment, len(data), name, "\n".join(body)))


def build_java(product: dict) -> str:
    header = product["header"]
    arrays: list[str] = []

    arrays.append(java_byte_array(
        "BLOCK_FLAGS", product["block_flags"],
        "blockIndex → 位标志：bit0 = ignitedByLava（Paper isBurnable），bit1 = hasCollision"))
    arrays.append(java_byte_array(
        "STATE_COLLISION", product["state_collision"],
        "state → 2 bit 碰撞形状分类（0=EMPTY 1=FULL_BLOCK 2=PARTIAL/UOE）"))
    arrays.append(java_byte_array(
        "STATE_BOUNDING", product["state_bounding"],
        "state → 2 bit 描边形状分类（BlockState.getShape → Paper getBoundingBox）"))
    arrays.append(java_byte_array(
        "STATE_MOTION", product["state_motion"],
        "state → 1 bit BlockState.blocksMotion（Paper isSolid）"))
    arrays.append(java_byte_array(
        "STATE_REPLACEABLE", product["state_replaceable"],
        "state → 1 bit BlockState.canBeReplaced()（Paper Block#isReplaceable 的逐字节实现）"))
    arrays.append(java_byte_array(
        "LOOT_KIND", product["loot_kind"],
        "blockIndex → 掉落种类（0=空 1=STATIC 2=PROGRAM 3=UNSUPPORTED）"))
    arrays.append(java_short_array(
        "LOOT_REASON_INDEX", product["loot_reason_index"],
        "blockIndex → LOOT_REASONS 下标（仅 UNSUPPORTED）"))
    arrays.append(java_short_array(
        "STATIC_START", product["static_start"],
        "blockIndex → STATIC_* 切片起点（长度 BLOCK_COUNT+1，末位哨兵）"))
    arrays.append(java_short_array(
        "STATIC_MAT", product["static_mat"],
        "STATIC 配方 → DROP_MATERIALS 下标"))
    arrays.append(java_short_array(
        "STATIC_COUNT", product["static_count"],
        "STATIC 配方 → 数量"))
    arrays.append(java_short_array(
        "PROG_POOL_START", product["prog_pool_start"],
        "blockIndex → 掉落程序池切片起点（末位哨兵）"))
    arrays.append(java_int_array(
        "POOL_GROUP_START", product["pool_group_start"],
        "pool → group 切片起点"))
    arrays.append(java_int_array(
        "POOL_GROUP_END", product["pool_group_end"],
        "pool → group 切片终点（独占）"))
    arrays.append(java_int_array(
        "GROUP_LEAF_START", product["group_leaf_start"],
        "group → leaf 切片起点"))
    arrays.append(java_int_array(
        "GROUP_LEAF_END", product["group_leaf_end"],
        "group → leaf 切片终点（独占）"))
    arrays.append(java_short_array(
        "LEAF_MAT", product["leaf_mat"],
        "leaf → DROP_MATERIALS 下标"))
    arrays.append(java_int_array(
        "LEAF_FN_START", product["leaf_fn_start"],
        "leaf → 函数程序切片起点"))
    arrays.append(java_int_array(
        "LEAF_FN_END", product["leaf_fn_end"],
        "leaf → 函数程序切片终点（独占）"))
    arrays.append(java_byte_array(
        "FN_OP", bytearray(product["fn_op"]),
        "函数 opcode（0=set替换 1=set累加 2=limit仅min 3=limit仅max 4=limit两端）"))
    arrays.append(java_short_array(
        "FN_A", product["fn_a"],
        "函数参数 A（set 下界 / limit min）"))
    arrays.append(java_short_array(
        "FN_B", product["fn_b"],
        "函数参数 B（set 上界 / limit max）"))
    arrays.append(java_short_array(
        "FN_UNIFORM", product["fn_uniform"],
        "函数参数：1 = uniform（闭区间 [A,B]），0 = 常量/二项"))
    arrays.append(java_float_array(
        "FN_P", product["fn_p"],
        "函数参数：二项分佈成功概率 p（vanilla BinomialDistributionGenerator 的 getFloat）"))
    arrays.append(java_short_array(
        "REQ_BLOCK", product["req_block"],
        "block_state_property 请求 → 目标方块 blockIndex"))
    arrays.append(java_int_array(
        "REQ_STATE_MIN", product["req_state_min"],
        "block_state_property 请求 → 目标方块 stateMin（真值位序列起点）"))
    arrays.append(java_int_array(
        "REQ_STATE_COUNT", product["req_state_count"],
        "block_state_property 请求 → 目标方块 state 数"))
    arrays.append(java_int_array(
        "REQ_BITS_START", product["req_bits_start"],
        "block_state_property 请求 → REQ_BITS 字节起点"))
    arrays.append(java_int_array(
        "REQ_BITS_BYTES", product["req_bits_bytes"],
        "block_state_property 请求 → REQ_BITS 字节数"))
    arrays.append(java_byte_array(
        "REQ_BITS", product["req_bits"],
        "block_state_property 逐 state 真值位平面（每个请求字节对齐）"))
    arrays.append(java_byte_array(
        "LOC_DX", bytearray(v & 0xFF for v in product["loc_dx"]),
        "location_check 条件 → 邻居 offsetX（byte，-128..127）"))
    arrays.append(java_byte_array(
        "LOC_DY", bytearray(v & 0xFF for v in product["loc_dy"]),
        "location_check 条件 → 邻居 offsetY"))
    arrays.append(java_byte_array(
        "LOC_DZ", bytearray(v & 0xFF for v in product["loc_dz"]),
        "location_check 条件 → 邻居 offsetZ"))
    arrays.append(java_short_array(
        "LOC_REQ_START", product["loc_req_start"],
        "location_check 条件 → LOC_REQS 切片起点"))
    arrays.append(java_short_array(
        "LOC_REQ_COUNT", product["loc_req_count"],
        "location_check 条件 → 目标 (block,state) 真值表个数（OR 关系）"))
    arrays.append(java_short_array(
        "LOC_REQS", product["loc_reqs"],
        "location_check 条件 → 目标 (block,state) 真值表下标（REQ_* 的索引）"))
    arrays.append(java_short_array(
        "POOL_COND_START", [x[0] for x in product["pool_cond"]],
        "pool → 条件表达式起点"))
    arrays.append(java_short_array(
        "POOL_COND_LEN", [x[1] for x in product["pool_cond"]],
        "pool → 条件表达式长度"))
    arrays.append(java_short_array(
        "LEAF_COND_START", [x[0] for x in product["leaf_cond"]],
        "leaf → 条件表达式起点"))
    arrays.append(java_short_array(
        "LEAF_COND_LEN", [x[1] for x in product["leaf_cond"]],
        "leaf → 条件表达式长度"))
    arrays.append(java_short_array(
        "FN_COND_START", [x[0] for x in product["fn_cond"]],
        "function → 条件表达式起点（恒真函数条件不产生指令）"))
    arrays.append(java_short_array(
        "FN_COND_LEN", [x[1] for x in product["fn_cond"]],
        "function → 条件表达式长度"))
    arrays.append(java_byte_array(
        "COND_CODE", bytearray(product["cond_code"]),
        "条件后缀表达式 opcode（0=RANDOM 1=ENTITY 2=NOT 3=AND(n) 4=OR(n)）"))
    if product["cond_arg"]:
        arrays.append(java_int_array(
            "COND_ARG", product["cond_arg"],
            "条件后缀表达式操作数（RANDOM→机会下标；AND/OR→项数）"))
    else:
        arrays.append("    static final int[] COND_ARG = new int[0];\n")
    arrays.append(java_float_array(
        "CHANCES", product["chances"],
        "随机条件概率（nextFloat() < CHANCES[i]）"))

    materials = "\n".join("        Material.%s," % m for m in product["drop_materials"])
    reasons = "\n".join('        "%s",' % r.replace("\\", "\\\\").replace('"', '\\"')
                        for r in product["loot_reasons"])

    return """%s
package org.bukkit.block;

import org.bukkit.Material;

/**
 * 方块行为引擎的**生成型常量表**（P1-03）。
 *
 * <p><b>本文件由 {@code tools/codegen/lootgen/gen_java.py} 生成，请勿手改。</b>
 * 数据来源与语义见文件头（重建命令见 {@code tools/codegen/lootgen/README.md}）。
 * 表格全部是静态 final 数组：0 JNI、0 反射、0 运行期解析，只读共享。
 *
 * <p>索引约定：
 * <ul>
 *   <li>{@code blockIndex} = 注册表方块下标（{@code blocks.json} 的 name 排序，
 *       与 {@code com.mcchajian.rt.BlockRegistry.MATERIALS} 逐项校验一致）；</li>
 *   <li>{@code state} = 1.21.11 全局 state id（0..29670，与 blocks.json 的
 *       minStateId/maxStateId 区间逐块校验一致）。</li>
 * </ul>
 *
 * <p>位平面打包：2 bit/state（碰撞/描边分类）、1 bit/state（blocksMotion）、
 * 1 bit/state（canBeReplaced，Paper isReplaceable）、8 bit/block（ignited/hasCollision）。
 * 解包逻辑在 {@link BlockBehavior}。
 */
final class BlockBehaviorData {

    static final int BLOCK_COUNT = %d;
    static final int STATE_COUNT = %d;

%s
    /** 方块掉落物材质（去重后按 Material 名升序，供 STATIC/LEAF 下标引用）。 */
    static final Material[] DROP_MATERIALS = {
%s
    };

    /** 不支持掉落的方块 → 明确否决原因（中文，点名缺什么）。 */
    static final String[] LOOT_REASONS = {
%s
    };

    // ---- 十六进制常量解码器（大数组专用；类初始化一次，见各数组注释）----

    private static int hexDigit(final char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        throw new IllegalStateException("非法十六进制字符：" + c);
    }

    private static byte[] hexToBytes(final String text) {
        final int n = text.length() >> 1;
        final byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) ((hexDigit(text.charAt(i << 1)) << 4)
                    | hexDigit(text.charAt((i << 1) + 1)));
        }
        return out;
    }

    private static short[] hexToShorts(final String text) {
        final int n = text.length() >> 2;
        final short[] out = new short[n];
        for (int i = 0; i < n; i++) {
            final int p = i << 2;
            out[i] = (short) ((hexDigit(text.charAt(p)) << 12)
                    | (hexDigit(text.charAt(p + 1)) << 8)
                    | (hexDigit(text.charAt(p + 2)) << 4)
                    | hexDigit(text.charAt(p + 3)));
        }
        return out;
    }

    private static int[] hexToInts(final String text) {
        final int n = text.length() >> 3;
        final int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            final int p = i << 3;
            int v = 0;
            for (int k = 0; k < 8; k++) {
                v = (v << 4) | hexDigit(text.charAt(p + k));
            }
            out[i] = v;
        }
        return out;
    }

    private BlockBehaviorData() {
    }
}
""" % (header, EXPECT_BLOCK_COUNT, EXPECT_STATE_COUNT, "\n".join(arrays),
       materials, reasons)


# ============================================================================
#  主流程
# ============================================================================
def build_product() -> dict:
    global _BSP_INDEX
    loot, props_data, sorted_names, _by_name = load_inputs()
    block_props = props_data["blocks"]
    replaceable = load_json(REPLACEABLE_JSON)
    if replaceable.get("schema") != "mcchajian-block-replaceable-v1":
        die("block_replaceable.json schema 不匹配：%r" % replaceable.get("schema"))
    replaceable_blocks = replaceable.get("blocks") or {}
    if set(replaceable_blocks) != set(sorted_names):
        die("block_replaceable.json 与 blocks.json 方块名集合不一致")
    material_consts = parse_material_constants()
    registry_materials = parse_block_registry_materials()
    validate_block_index_order(sorted_names, registry_materials)

    # ---- block_state_property 逐 state 真值表 → REQ_* 数组 ----
    # 清单由 loot_tables.json 递归提取（与 export_block_props.py 同一规则），
    # 真值由 NMS 探针对每个 (block, properties) 请求逐 state 计算。
    requests = canonical_bsp_requests(loot)
    probe_requests = props_data.get("bspRequests") or []
    if len(probe_requests) != len(requests):
        die("bspRequests 数量 %d != 条件请求数 %d"
            % (len(probe_requests), len(requests)))
    _BSP_INDEX = {}
    req_block: list[int] = []
    req_state_min: list[int] = []
    req_state_count: list[int] = []
    req_bits_start: list[int] = []
    req_bits_bytes: list[int] = []
    req_bits = bytearray()
    for idx, (req, truth) in enumerate(zip(requests, probe_requests)):
        if req["block"] != truth.get("block") or \
                req["properties"] != truth.get("properties"):
            die("bspRequests 第 %d 项与 loot_tables 条件不一致：%r vs %r"
                % (idx, truth, req))
        target = req["block"].split(":")[-1]
        if target not in block_props:
            die("bsp 目标方块 %r 不在方块表" % req["block"])
        props = block_props[target]
        expect_count = props["stateMax"] - props["stateMin"] + 1
        if truth.get("stateMin") != props["stateMin"]:
            die("bsp 第 %d 项 stateMin 不一致" % idx)
        if truth.get("stateCount") != expect_count:
            die("bsp 第 %d 项 stateCount %d != %d"
                % (idx, truth.get("stateCount"), expect_count))
        bits = expand_states(read_rle(truth["rle"], {"0", "1"}), expect_count)
        packed = bits_pack_bools([v == "1" for v in bits])
        req_block.append(sorted_names.index(target))
        req_state_min.append(props["stateMin"])
        req_state_count.append(expect_count)
        req_bits_start.append(len(req_bits))
        req_bits_bytes.append(len(packed))
        req_bits.extend(packed)
        key = (req["block"], json.dumps(req["properties"], sort_keys=True,
                                        separators=(",", ":")))
        _BSP_INDEX[key] = idx
    if len(req_bits) != sum(req_bits_bytes):
        die("内部错误：REQ_BITS 长度不一致")

    material_set = set(material_consts)
    tables = loot["tables"]
    block_tables = loot["blockTables"]

    stats = {
        "blocks": len(sorted_names),
        "static": 0, "program": 0, "empty": 0, "unsupported": 0,
        "tablesUsed": 0, "pools": 0, "groups": 0, "leaves": 0, "functions": 0,
        "unsupportedReasons": {},
    }

    def note_reason(reason: str) -> None:
        stats["unsupportedReasons"][reason] = \
            stats["unsupportedReasons"].get(reason, 0) + 1

    # ---- 逐方块 ----
    used_items: set[str] = set()
    loot_kind = [LOOT_EMPTY] * EXPECT_BLOCK_COUNT
    loot_reason_index = [0] * EXPECT_BLOCK_COUNT
    loot_reasons: list[str] = []
    static_start = [0] * (EXPECT_BLOCK_COUNT + 1)
    static_mat: list[int] = []
    static_count: list[int] = []
    flat = Flat()
    flat.pool_start[0] = 0

    def register_item(item_name: str) -> None:
        """校验掉落物品名 → Material 常量存在，并登记到去重集合。"""
        if not item_name.startswith("minecraft:"):
            die("非 vanilla 物品名：%r" % item_name)
        const = item_name.split(":")[-1].upper()
        if const not in material_set:
            die("物品 %r 找不到 Material.%s（Material.java 枚举缺常量）"
                % (item_name, const))
        used_items.add(item_name)

    compiled_by_block: dict[str, dict] = {}
    override_special = {
        "net.minecraft.world.level.block.LiquidBlock": "empty",
        "net.minecraft.world.level.block.piston.MovingPistonBlock": "unsupported:moving_piston 掉落依赖 PistonMovingBlockEntity（本运行时无方块实体模型）",
        "net.minecraft.world.level.block.DecoratedPotBlock": "unsupported:minecraft:dynamic 掉落（陶片图案，需要方块实体内容）",
    }

    for block_index, name in enumerate(sorted_names):
        props = block_props[name]
        loot_key = block_tables[name]
        special = None
        if props["dropsOverride"]:
            special = override_special.get(props["cls"])
            if special is None and props["cls"] not in (
                    "net.minecraft.world.level.block.ShulkerBoxBlock",
                    "net.minecraft.world.level.block.BeehiveBlock"):
                die("未知的 getDrops 重写类 %r（方块 %s）需要人工审阅" % (props["cls"], name))
        if loot_key is None:
            if special is not None and special.startswith("unsupported:"):
                loot_kind[block_index] = LOOT_UNSUPPORTED
                reason = special[len("unsupported:"):]
                if reason not in loot_reasons:
                    loot_reasons.append(reason)
                loot_reason_index[block_index] = loot_reasons.index(reason)
                stats["unsupported"] += 1
                note_reason(reason)
            else:
                loot_kind[block_index] = LOOT_EMPTY
                stats["empty"] += 1
            static_start[block_index + 1] = len(static_mat)
            flat.pool_start[block_index + 1] = len(flat.pool_group_start)
            continue
        if special is not None and special.startswith("unsupported:"):
            loot_kind[block_index] = LOOT_UNSUPPORTED
            reason = special[len("unsupported:"):]
            if reason not in loot_reasons:
                loot_reasons.append(reason)
            loot_reason_index[block_index] = loot_reasons.index(reason)
            stats["unsupported"] += 1
            note_reason(reason)
            static_start[block_index + 1] = len(static_mat)
            flat.pool_start[block_index + 1] = len(flat.pool_group_start)
            continue
        if special == "empty":
            loot_kind[block_index] = LOOT_EMPTY
            stats["empty"] += 1
            static_start[block_index + 1] = len(static_mat)
            flat.pool_start[block_index + 1] = len(flat.pool_group_start)
            continue
        try:
            compiled = compile_table(tables[loot_key])
        except Unsupported as exc:
            loot_kind[block_index] = LOOT_UNSUPPORTED
            reason = str(exc)
            if reason not in loot_reasons:
                loot_reasons.append(reason)
            loot_reason_index[block_index] = loot_reasons.index(reason)
            stats["unsupported"] += 1
            note_reason(reason)
            static_start[block_index + 1] = len(static_mat)
            flat.pool_start[block_index + 1] = len(flat.pool_group_start)
            continue
        stats["tablesUsed"] += 1
        # 登记掉落材质（缺失 Material 常量即 fail-fast）
        def collect(node):
            for pool in node["pools"]:
                stats["pools"] += 1
                for group in pool["groups"]:
                    stats["groups"] += 1
                    for leaf in group:
                        stats["leaves"] += 1
                        register_item(leaf["material"])
                        for op in leaf["fns"]:
                            stats["functions"] += 1
        collect(compiled)
        compiled_by_block[name] = compiled

    # ---- 材质去重 + 按 Material 常量名升序重排（确定性下标）----
    sorted_items = sorted(used_items, key=lambda n: n.split(":")[-1].upper())
    drop_materials = {item: i for i, item in enumerate(sorted_items)}

    def mat_of(item_name: str) -> int:
        return drop_materials[item_name]

    # ---- 第二遍：写 STATIC / PROGRAM ----
    for block_index, name in enumerate(sorted_names):
        if name not in compiled_by_block:
            # 已在第一遍定案为 EMPTY / UNSUPPORTED（含 22 个无掉落表方块与 12 个否决）
            static_start[block_index + 1] = len(static_mat)
            flat.pool_start[block_index + 1] = len(flat.pool_group_start)
            continue
        compiled = compiled_by_block[name]
        recipe = static_recipe(compiled)
        if recipe is not None:
            loot_kind[block_index] = LOOT_STATIC
            stats["static"] += 1
            for item_name, count in recipe:
                if count <= 0:
                    # vanilla 会把 0 数量/空气堆塞进结果列表；本运行时按“无掉落”处理
                    # （见文件头“已知边界”），不伪造 0 数量物品。
                    continue
                static_mat.append(mat_of(item_name))
                static_count.append(count)
            static_start[block_index + 1] = len(static_mat)
            # 程序数组也要推进哨兵，保持 blockIndex 切片对齐
            flat.pool_start[block_index + 1] = len(flat.pool_group_start)
        else:
            loot_kind[block_index] = LOOT_PROGRAM
            stats["program"] += 1
            for pool in compiled["pools"]:
                for group in pool["groups"]:
                    for leaf in group:
                        leaf["mat_index"] = mat_of(leaf["material"])
            flat.program(block_index, compiled)
            static_start[block_index + 1] = len(static_mat)
    # 末位哨兵已由 flat.program 写入；对最后一个块若走 static 分支需补
    if len(flat.pool_start) < EXPECT_BLOCK_COUNT + 1:
        die("内部错误：PROG_POOL_START 哨兵缺失（%d）" % len(flat.pool_start))

    # ---- 逐 state 分类 ----
    # state id 是**注册表顺序**（blocks.json 文件序），与 blockIndex（name 排序）不同！
    # 故这里按 stateMin 升序遍历，逐块校验区间无缝覆盖 [0,29671)。
    state_collision: list[int] = [0] * EXPECT_STATE_COUNT
    state_bounding: list[int] = [0] * EXPECT_STATE_COUNT
    state_motion: list[bool] = [False] * EXPECT_STATE_COUNT
    state_replaceable: list[bool] = [False] * EXPECT_STATE_COUNT
    seen = 0
    state_order = sorted(sorted_names, key=lambda n: block_props[n]["stateMin"])
    for name in state_order:
        props = block_props[name]
        smin = props["stateMin"]
        if smin != seen:
            die("%s stateMin=%d 与游标 %d 不连续（探测数据/顺序不一致）" % (name, smin, seen))
        length = props["stateMax"] - smin + 1
        coll = expand_states(read_rle(props["collision"], {"E", "F", "P"}), length)
        bound = expand_states(read_rle(props["bounding"], {"E", "F", "P"}), length)
        motion = expand_states(read_rle(props["blocksMotion"], {"0", "1"}), length)
        for i in range(length):
            state_collision[smin + i] = CLASS_CODES[coll[i]]
            state_bounding[smin + i] = CLASS_CODES[bound[i]]
            state_motion[smin + i] = motion[i] == "1"
        seen += length
    if seen != EXPECT_STATE_COUNT:
        die("state 覆盖 %d != %d" % (seen, EXPECT_STATE_COUNT))

    # ---- 逐方块位标志（ignited / hasCollision / needsNeighbor(location_check)）----
    block_flags: list[int] = [0] * EXPECT_BLOCK_COUNT
    for block_index, name in enumerate(sorted_names):
        props = block_props[name]
        flags = 0
        if props["ignited"]:
            flags |= 1
        if props["hasCollision"]:
            flags |= 2
        compiled = compiled_by_block.get(name)
        if compiled is not None and compiled_has_location(compiled):
            flags |= 4
        block_flags[block_index] = flags

    # ---- canBeReplaced 位平面（NMS 探针导出的无参版本，逐 state）----
    for name in sorted_names:
        entry = replaceable_blocks[name]
        expect_min = block_props[name]["stateMin"]
        expect_count = block_props[name]["stateMax"] - expect_min + 1
        if entry.get("stateMin") != expect_min:
            die("%s replaceable stateMin %r != %d"
                % (name, entry.get("stateMin"), expect_min))
        bits = expand_states(read_rle(entry["replaceable"], {"0", "1"}),
                             expect_count)
        for i, v in enumerate(bits):
            state_replaceable[expect_min + i] = v == "1"

    # ---- 组装 ----
    header = build_header(loot, stats, sorted_names, len(drop_materials))
    product = {
        "header": header,
        "block_flags": bits_pack_bytes(block_flags, 8),
        "state_collision": bits_pack_bytes(state_collision, 2),
        "state_bounding": bits_pack_bytes(state_bounding, 2),
        "state_motion": bits_pack_bools(state_motion),
        "state_replaceable": bits_pack_bools(state_replaceable),
        "loot_kind": bytearray(loot_kind),
        "loot_reason_index": loot_reason_index,
        "static_start": static_start,
        "static_mat": static_mat,
        "static_count": static_count,
        "prog_pool_start": [flat.pool_start.get(i, 0) for i in range(EXPECT_BLOCK_COUNT + 1)],
        "pool_group_start": flat.pool_group_start,
        "pool_group_end": flat.pool_group_end,
        "group_leaf_start": flat.group_leaf_start,
        "group_leaf_end": flat.group_leaf_end,
        "leaf_mat": flat.leaf_mat,
        "leaf_fn_start": flat.leaf_fn_start,
        "leaf_fn_end": flat.leaf_fn_end,
        "fn_op": flat.fn_op,
        "fn_a": flat.fn_a,
        "fn_b": flat.fn_b,
        "fn_uniform": flat.fn_uniform,
        "fn_p": flat.fn_p,
        "pool_cond": flat.pool_cond,
        "leaf_cond": flat.leaf_cond,
        "fn_cond": flat.fn_cond,
        "cond_code": flat.cond_code,
        "cond_arg": flat.cond_arg,
        "chances": flat.chances,
        "drop_materials": [item.split(":")[-1].upper() for item in sorted_items],
        "loc_dx": flat.loc_dx,
        "loc_dy": flat.loc_dy,
        "loc_dz": flat.loc_dz,
        "loc_req_start": flat.loc_req_start,
        "loc_req_count": flat.loc_req_count,
        "loc_reqs": flat.loc_reqs,
        "req_block": req_block,
        "req_state_min": req_state_min,
        "req_state_count": req_state_count,
        "req_bits_start": req_bits_start,
        "req_bits_bytes": req_bits_bytes,
        "req_bits": req_bits,
        "loot_reasons": loot_reasons,
        "stats": stats,
        "sources": {
            "lootTablesSha256": sha256_file(LOOT_JSON),
            "blockPropsSha256": sha256_file(BLOCK_PROPS_JSON),
            "blockReplaceableSha256": sha256_file(REPLACEABLE_JSON),
            "blocksSha256": sha256_file(BLOCKS_JSON),
            "materialSha256": sha256_file(MATERIAL_JAVA),
            "blockRegistrySha256": sha256_file(BLOCK_REGISTRY_JAVA),
        },
    }
    # 完整性自检：各切片终点必须与全局数组长度一致
    check_flat(product)
    return product


def check_flat(product: dict) -> None:
    n = EXPECT_BLOCK_COUNT
    for name in ("static_start", "prog_pool_start"):
        arr = product[name]
        if len(arr) != n + 1:
            die("%s 长度 %d != %d" % (name, len(arr), n + 1))
    if product["static_start"][n] != len(product["static_mat"]):
        die("STATIC_START 末位哨兵 %d != STATIC_MAT 长度 %d"
            % (product["static_start"][n], len(product["static_mat"])))
    if len(product["static_mat"]) != len(product["static_count"]):
        die("STATIC_MAT/COUNT 长度不一致")
    if product["prog_pool_start"][n] != len(product["pool_group_start"]):
        die("PROG_POOL_START 末位哨兵 %d != pool 数 %d"
            % (product["prog_pool_start"][n], len(product["pool_group_start"])))
    for arr_name, end_name in (("pool_group_start", "pool_group_end"),
                               ("group_leaf_start", "group_leaf_end"),
                               ("leaf_fn_start", "leaf_fn_end")):
        if len(product[arr_name]) != len(product[end_name]):
            die("%s/%s 长度不一致" % (arr_name, end_name))
    if product["pool_group_end"] and product["pool_group_end"][-1] != len(product["group_leaf_start"]):
        die("POOL_GROUP_END 末位 != group 数")
    if product["group_leaf_end"] and product["group_leaf_end"][-1] != len(product["leaf_mat"]):
        die("GROUP_LEAF_END 末位 != leaf 数")
    if product["leaf_fn_end"] and product["leaf_fn_end"][-1] != len(product["fn_op"]):
        die("LEAF_FN_END 末位 != 函数指令数")
    for k in ("leaf_mat", "leaf_fn_start", "leaf_fn_end"):
        if len(product[k]) != len(product["leaf_mat"]):
            die("%s 长度 %d != leaf 数 %d" % (k, len(product[k]), len(product["leaf_mat"])))
    if len(product["fn_op"]) != len(product["fn_a"]) or \
            len(product["fn_op"]) != len(product["fn_b"]) or \
            len(product["fn_op"]) != len(product["fn_uniform"]) or \
            len(product["fn_op"]) != len(product["fn_p"]) or \
            len(product["fn_op"]) != len(product["fn_cond"]):
        die("函数数组长度不一致")
    loc_n = len(product["loc_dx"])
    for k in ("loc_dy", "loc_dz", "loc_req_start", "loc_req_count"):
        if len(product[k]) != loc_n:
            die("%s 长度 %d != location 条件数 %d" % (k, len(product[k]), loc_n))
    if len(product["loc_reqs"]) != (product["loc_req_count"][-1] +
                                    product["loc_req_start"][-1]
                                    if loc_n else 0):
        die("LOC_REQS 长度与切片不符")
    req_n = len(product["req_block"])
    for k in ("req_state_min", "req_state_count", "req_bits_start", "req_bits_bytes"):
        if len(product[k]) != req_n:
            die("%s 长度 %d != 请求数 %d" % (k, len(product[k]), req_n))
    if len(product["req_bits"]) != sum(product["req_bits_bytes"]):
        die("REQ_BITS 长度 %d != 各请求字节数之和" % len(product["req_bits"]))
    for arr_name, idx_name in (("pool_cond", "pool_group_start"),
                               ("leaf_cond", "leaf_mat"),
                               ("fn_cond", "fn_op")):
        if len(product[arr_name]) != len(product[idx_name]):
            die("%s 长度 %d != %s 长度 %d"
                % (arr_name, len(product[arr_name]), idx_name,
                   len(product[idx_name])))
    if product["cond_arg"] and len(product["cond_arg"]) != len(product["cond_code"]):
        die("COND_ARG 与 COND_CODE 长度不一致")


def build_header(loot: dict, stats: dict, sorted_names: list[str], material_count: int) -> str:
    src = loot["source"]
    feature = loot["stats"]["features"]
    reason_lines = []
    for reason, count in sorted(stats["unsupportedReasons"].items()):
        reason_lines.append("//    * %s：%d 块" % (reason, count))
    return """// ============================================================================
//  org.bukkit.block.BlockBehaviorData —— **生成物，请勿手改**
//
//  生成器：tools/codegen/lootgen/gen_java.py（确定性：同输入两次运行逐字节一致）
//  掉落表：%s sha256=%s
//  方块属性：tools/codegen/lootgen/data/block_props.json（NMS 探针，逐 state）
//  方块/state 区间：reference/mcdata/blocks.json
//
//  ── 方块统计（%d 块）────────────────────────────────────────────────────
//    STATIC（确定性配方）      %d
//    PROGRAM（含随机/实体条件）%d
//    EMPTY（确定无掉落）        %d
//    UNSUPPORTED（明确否决）    %d
//  掉落表条目分类：%s
//  条件分类：%s
//  函数分类：%s
//  材质去重后 %d 个。
//
//  ── UNSUPPORTED 原因明细 ──────────────────────────────────────────────
%s
//  注：match_tool（精准采集/剪刀/正确工具）与附魔等级（时运）**明确否决**：
//      一律按“无工具、无附魔”求值（Paper 的 getDrops(tool) 会因非正确工具返回空，
//      本运行时不做工具门槛——这是 P1-03 的明确边界，写在这里而不是伪造）。
// ============================================================================
""" % (src.get("clientJar", "?"), src.get("clientJarSha256", "?"),
       stats["blocks"], stats["static"], stats["program"], stats["empty"],
       stats["unsupported"], json.dumps(feature["entryTypes"], sort_keys=True),
       json.dumps(feature["conditions"], sort_keys=True),
       json.dumps(feature["functions"], sort_keys=True), material_count,
       "\n".join(reason_lines))


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description="生成 BlockBehaviorData.java")
    ap.add_argument("--out", default=OUT_JAVA)
    ap.add_argument("--check", action="store_true",
                    help="不写文件，只校验现有产物与重新生成的结果逐字节一致")
    args = ap.parse_args(argv)

    product = build_product()
    text = build_java(product)
    stats = product["stats"]
    print("[lootgen/gen] stats: blocks=%d static=%d program=%d empty=%d unsupported=%d"
          % (stats["blocks"], stats["static"], stats["program"],
             stats["empty"], stats["unsupported"]))
    print("[lootgen/gen] pools=%d groups=%d leaves=%d functions=%d condOps=%d"
          % (stats["pools"], stats["groups"], stats["leaves"],
             stats["functions"], len(product["cond_code"])))
    unsupported = sorted(stats["unsupportedReasons"].items(), key=lambda kv: -kv[1])
    for reason, count in unsupported:
        print("[lootgen/gen]   unsupported × %-4d %s" % (count, reason))

    if args.check:
        if not os.path.isfile(args.out):
            die("现有产物不存在：%s" % args.out)
        existing = open(args.out, encoding="utf-8").read()
        if existing != text:
            die("产物与重新生成的结果不一致（请重新运行 gen_java.py）")
        print("[lootgen/gen] check OK（逐字节一致）")
        return 0

    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    with open(args.out, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)
    print("[lootgen/gen] wrote %s" % args.out)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
