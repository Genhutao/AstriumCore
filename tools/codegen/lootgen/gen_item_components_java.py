#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/lootgen/gen_item_components_java.py
#
#  构建期生成器：把 reference/mcdata/item_components.json（NMS 探针导出的
#  「每个物品的原型默认 DataComponent 表」+「DataComponentType 注册表」）
#  编译成两份**生成物**（确定性：同输入两次运行逐字节一致）：
#
#   1) java/rt/src/com/mcchajian/rt/inventory/ItemComponentDefaultsData.java
#      —— 生成型常量表（物品名索引 + 每物品记录 blob + 字符串池）。
#         0 JNI / 0 反射 / 0 运行期 JSON 解析；解包逻辑在手写类
#         {@code com.mcchajian.rt.inventory.ItemComponentDefaults}。
#
#   2) java/rt/src/io/papermc/paper/datacomponent/DataComponentTypes.java
#      —— 96 个 paper-api 1.21.11 常量（签名保持 API 类型）+ 注册表 id 从导出值取；
#         另含 {@code BY_ID}（104 个注册类型，8 个 paper-api 未暴露的类型用内部实例）。
#
#  为什么要把值也编进二进制 blob 而不是运行期读 JSON：
#    运行期不解析 JSON（仓库既有约定：BlockBehaviorData 同口径），且每物品记录只
#    在首次访问时按需解码（12 条目/物品，线性扫描 <100 ns）。
#
#  用法（在仓库根）：
#    python tools/codegen/lootgen/gen_item_components_java.py
#    python tools/codegen/lootgen/gen_item_components_java.py --check  # 只比对产物
#
#  前置：先运行 export_item_components.py（本脚本对数据做严格 schema 校验）。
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
DATA_JSON = os.path.join(ROOT, "reference", "mcdata", "item_components.json")
DATA_OUT = os.path.join(ROOT, "java", "rt", "src", "com", "mcchajian", "rt",
                        "inventory", "ItemComponentDefaultsData.java")
TYPES_OUT = os.path.join(ROOT, "java", "rt", "src", "io", "papermc", "paper",
                         "datacomponent", "DataComponentTypes.java")

SCHEMA = "mcchajian-item-components-v1"
MC_VERSION = "1.21.11"
EXPECT_API_CONSTANTS = 96
EXPECT_REGISTRY_TYPES = 104
HEX_CHUNK = 24000           # 每个 hex 字面量字符数（< 65535 常量池上限，留余量）

# ---- 值种类（生成物与运行期 ItemComponentDefaults 必须逐值一致）----------
KIND_NONE = 0
KIND_INT = 1
KIND_FLOAT = 2
KIND_BOOL = 3
KIND_RARITY = 4
KIND_ITEM_NAME = 5
KIND_ITEM_MODEL = 6
KIND_KEY = 7
KIND_FOOD = 8
KIND_EMPTY_LORE = 9
KIND_EMPTY_ENCHANTMENTS = 10
KIND_EMPTY_TOOLTIP_DISPLAY = 11
KIND_USE_EFFECTS = 12
KIND_SWING_ANIMATION = 13
KIND_ENCHANTABLE = 14
KIND_MAP_COLOR = 15
KIND_OMINOUS_AMPLIFIER = 16
KIND_COUNT = 17

# 组件 key path → 值种类。未列出的组件 = 原型有值但运行期未实现该值对象
# （hasData/getDataTypes 仍为真实，getData 明确抛 UOE，不返回半对结果）。
KINDS = {
    "max_stack_size": KIND_INT,
    "max_damage": KIND_INT,
    "damage": KIND_INT,
    "repair_cost": KIND_INT,
    "minimum_attack_charge": KIND_FLOAT,
    "potion_duration_scale": KIND_FLOAT,
    "enchantment_glint_override": KIND_BOOL,
    "rarity": KIND_RARITY,
    "item_name": KIND_ITEM_NAME,
    "item_model": KIND_ITEM_MODEL,
    "break_sound": KIND_KEY,
    "food": KIND_FOOD,
    "lore": KIND_EMPTY_LORE,
    "enchantments": KIND_EMPTY_ENCHANTMENTS,
    "stored_enchantments": KIND_EMPTY_ENCHANTMENTS,
    "tooltip_display": KIND_EMPTY_TOOLTIP_DISPLAY,
    "use_effects": KIND_USE_EFFECTS,
    "swing_animation": KIND_SWING_ANIMATION,
    "enchantable": KIND_ENCHANTABLE,
    "map_color": KIND_MAP_COLOR,
    "ominous_bottle_amplifier": KIND_OMINOUS_AMPLIFIER,
}

RARITY_ORDINALS = {"common": 0, "uncommon": 1, "rare": 2, "epic": 3}
SWING_TYPES = {"none": 0, "whack": 1, "stab": 2}

# paper-api 1.21.11 常量名 → 注册表 key path（96 个；其余 8 个注册类型 paper-api
# 未暴露为常量）。除 BLOCK_DATA 外全部按“大写 + '/'→'_'”机械对应（脚本会断言）。
API_CONSTANTS = [
    "MAX_STACK_SIZE", "MAX_DAMAGE", "DAMAGE", "UNBREAKABLE", "USE_EFFECTS",
    "CUSTOM_NAME", "MINIMUM_ATTACK_CHARGE", "DAMAGE_TYPE", "ITEM_NAME", "ITEM_MODEL",
    "LORE", "RARITY", "ENCHANTMENTS", "CAN_PLACE_ON", "CAN_BREAK",
    "ATTRIBUTE_MODIFIERS", "CUSTOM_MODEL_DATA", "TOOLTIP_DISPLAY", "REPAIR_COST",
    "ENCHANTMENT_GLINT_OVERRIDE", "INTANGIBLE_PROJECTILE", "FOOD", "CONSUMABLE",
    "USE_REMAINDER", "USE_COOLDOWN", "DAMAGE_RESISTANT", "TOOL", "WEAPON",
    "ENCHANTABLE", "EQUIPPABLE", "REPAIRABLE", "GLIDER", "TOOLTIP_STYLE",
    "DEATH_PROTECTION", "BLOCKS_ATTACKS", "PIERCING_WEAPON", "KINETIC_WEAPON",
    "ATTACK_RANGE", "SWING_ANIMATION", "STORED_ENCHANTMENTS", "DYED_COLOR",
    "MAP_COLOR", "MAP_ID", "MAP_DECORATIONS", "MAP_POST_PROCESSING",
    "CHARGED_PROJECTILES", "BUNDLE_CONTENTS", "POTION_CONTENTS",
    "POTION_DURATION_SCALE", "SUSPICIOUS_STEW_EFFECTS", "WRITABLE_BOOK_CONTENT",
    "WRITTEN_BOOK_CONTENT", "TRIM", "INSTRUMENT", "PROVIDES_TRIM_MATERIAL",
    "OMINOUS_BOTTLE_AMPLIFIER", "JUKEBOX_PLAYABLE", "PROVIDES_BANNER_PATTERNS",
    "RECIPES", "LODESTONE_TRACKER", "FIREWORK_EXPLOSION", "FIREWORKS", "PROFILE",
    "NOTE_BLOCK_SOUND", "BANNER_PATTERNS", "BASE_COLOR", "POT_DECORATIONS",
    "CONTAINER", "BLOCK_DATA", "CONTAINER_LOOT", "BREAK_SOUND", "VILLAGER_VARIANT",
    "WOLF_VARIANT", "WOLF_SOUND_VARIANT", "WOLF_COLLAR", "FOX_VARIANT",
    "SALMON_SIZE", "PARROT_VARIANT", "TROPICAL_FISH_PATTERN",
    "TROPICAL_FISH_BASE_COLOR", "TROPICAL_FISH_PATTERN_COLOR", "MOOSHROOM_VARIANT",
    "RABBIT_VARIANT", "PIG_VARIANT", "COW_VARIANT", "CHICKEN_VARIANT", "FROG_VARIANT",
    "HORSE_VARIANT", "PAINTING_VARIANT", "LLAMA_VARIANT", "AXOLOTL_VARIANT",
    "ZOMBIE_NAUTILUS_VARIANT", "CAT_VARIANT", "CAT_COLLAR", "SHEEP_COLOR",
    "SHULKER_COLOR",
]

# API 常量名 → 注册表 key path 的特殊映射（机械映射覆盖不到的唯一一个）。
SPECIAL_KEYS = {"BLOCK_DATA": "block_state"}

DECL_RE = re.compile(
    r"^\s*public static final (io\.papermc\.paper\.datacomponent\.DataComponentType"
    r"\.(?:Valued<[^;]+>|NonValued)) (\w+) = ")


def die(msg: str) -> None:
    sys.stderr.write("[lootgen/gen-items] ERROR: %s\n" % msg)
    raise SystemExit(1)


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def read_json() -> dict:
    if not os.path.isfile(DATA_JSON):
        die("缺少 %s；先运行 export_item_components.py" % DATA_JSON)
    with open(DATA_JSON, "rb") as fh:
        product = json.load(fh)
    if product.get("schema") != SCHEMA:
        die("数据 schema 不匹配：%r" % product.get("schema"))
    if product.get("source", {}).get("mcVersion") != MC_VERSION:
        die("数据 mcVersion 不是 %s" % MC_VERSION)
    return product


# ---------------------------------------------------------------------------
#  值编码（与运行期 ItemComponentDefaults 的解码逐字节对应）
# ---------------------------------------------------------------------------
class Writer:
    def __init__(self) -> None:
        self.buf = bytearray()

    def varint(self, value: int) -> None:
        if value < 0:
            die("varint 不允许负数：%d" % value)
        while True:
            b = value & 0x7F
            value >>= 7
            if value:
                self.buf.append(b | 0x80)
            else:
                self.buf.append(b)
                return

    def byte(self, value: int) -> None:
        if not 0 <= value <= 255:
            die("byte 越界：%d" % value)
        self.buf.append(value)

    def f32(self, value: float) -> None:
        self.buf += struct.pack(">f", value)


def component_value(kind: int, value, strings: list[str],
                    defaults: dict, ctx: str):
    """把 JSON 值按 kind 编码成字节（返回 (payload_bytes_fn) 供 Writer 调用）。"""
    w = Writer()
    if kind == KIND_NONE:
        return w
    if kind == KIND_INT:
        if not isinstance(value, int) or isinstance(value, bool):
            die("%s：期望整数，实际 %r" % (ctx, value))
        if value < 0:
            die("%s：整数为负 %d" % (ctx, value))
        w.varint(value)
    elif kind == KIND_ENCHANTABLE:
        if not isinstance(value, dict) or not isinstance(value.get("value"), int) or \
                isinstance(value.get("value"), bool) or value["value"] < 0:
            die("%s：enchantable 值不是 {\"value\": int}：%r" % (ctx, value))
        w.varint(value["value"])
    elif kind == KIND_FLOAT:
        if not isinstance(value, (int, float)) or isinstance(value, bool):
            die("%s：期望浮点，实际 %r" % (ctx, value))
        w.f32(float(value))
    elif kind == KIND_BOOL:
        if not isinstance(value, bool):
            die("%s：期望布尔，实际 %r" % (ctx, value))
        w.byte(1 if value else 0)
    elif kind == KIND_RARITY:
        if value not in RARITY_ORDINALS:
            die("%s：稀有度 %r 不在 %r" % (ctx, value, sorted(RARITY_ORDINALS)))
        w.byte(RARITY_ORDINALS[value])
    elif kind in (KIND_ITEM_NAME, KIND_ITEM_MODEL):
        # item_name/item_model 由物品名派生（生成器已逐项断言可派生）→ 无 payload。
        pass
    elif kind == KIND_KEY:
        if not isinstance(value, dict) or not isinstance(value.get("sound_id"), str):
            die("%s：break_sound 值不是 {\"sound_id\": ...}：%r" % (ctx, value))
        key = value["sound_id"]
        if key not in strings:
            strings.append(key)
        w.varint(strings.index(key))
    elif kind == KIND_FOOD:
        if not isinstance(value, dict):
            die("%s：food 值不是对象：%r" % (ctx, value))
        nutrition = value.get("nutrition")
        saturation = value.get("saturation")
        always = value.get("can_always_eat", False)
        if not isinstance(nutrition, int) or isinstance(nutrition, bool) or nutrition < 0:
            die("%s：food.nutrition 非法：%r" % (ctx, nutrition))
        if not isinstance(saturation, (int, float)) or isinstance(saturation, bool):
            die("%s：food.saturation 非法：%r" % (ctx, saturation))
        if not isinstance(always, bool):
            die("%s：food.can_always_eat 非法：%r" % (ctx, always))
        w.varint(nutrition)
        w.f32(float(saturation))
        w.byte(1 if always else 0)
    elif kind in (KIND_EMPTY_LORE, KIND_EMPTY_ENCHANTMENTS,
                  KIND_EMPTY_TOOLTIP_DISPLAY):
        if value not in ({}, []):
            die("%s：原型值不是空默认（%r）；生成器不支持非空值，改 kind 或明确否决"
                % (ctx, value))
    elif kind == KIND_USE_EFFECTS:
        d = defaults["use_effects"]
        if not isinstance(value, dict):
            die("%s：use_effects 值不是对象：%r" % (ctx, value))
        can_sprint = value.get("can_sprint", d["canSprint"])
        vib = value.get("interact_vibrations", d["interactVibrations"])
        speed = value.get("speed_multiplier", d["speedMultiplier"])
        if not isinstance(can_sprint, bool) or not isinstance(vib, bool):
            die("%s：use_effects 布尔字段非法：%r" % (ctx, value))
        if not isinstance(speed, (int, float)) or isinstance(speed, bool) or speed <= 0:
            die("%s：use_effects.speed_multiplier 非法：%r" % (ctx, speed))
        w.byte(1 if can_sprint else 0)
        w.byte(1 if vib else 0)
        w.f32(float(speed))
    elif kind == KIND_SWING_ANIMATION:
        d = defaults["swing_animation"]
        if not isinstance(value, dict):
            die("%s：swing_animation 值不是对象：%r" % (ctx, value))
        stype = value.get("type", d["type"])
        duration = value.get("duration", d["duration"])
        if stype not in SWING_TYPES:
            die("%s：swing_animation.type 非法：%r" % (ctx, stype))
        if not isinstance(duration, int) or isinstance(duration, bool) or duration < 0:
            die("%s：swing_animation.duration 非法：%r" % (ctx, duration))
        w.byte(SWING_TYPES[stype])
        w.varint(duration)
    elif kind == KIND_MAP_COLOR:
        if not isinstance(value, int) or isinstance(value, bool) or not (
                0 <= value <= 0xFFFFFF):
            die("%s：map_color 非法（须 0..0xFFFFFF int）：%r" % (ctx, value))
        w.varint(value)
    elif kind == KIND_OMINOUS_AMPLIFIER:
        if not isinstance(value, int) or isinstance(value, bool) or value < 0:
            die("%s：ominous_bottle_amplifier 非法：%r" % (ctx, value))
        w.varint(value)
    else:
        die("未知 kind %d（%s）" % (kind, ctx))
    return w


def name_prefix(translate: str) -> int:
    """item_name 翻译键前缀：1 = block.minecraft.<name>，0 = item.minecraft.<name>。"""
    if translate.startswith("block.minecraft."):
        return 1
    if translate.startswith("item.minecraft."):
        return 0
    die("item_name 翻译键前缀未知：%r" % translate)


# ---------------------------------------------------------------------------
#  数据表生成
# ---------------------------------------------------------------------------
def build_tables(product: dict):
    types = product["componentTypes"]
    if len(types) != EXPECT_REGISTRY_TYPES:
        die("组件类型数 %d != %d" % (len(types), EXPECT_REGISTRY_TYPES))
    key_of = {t["id"]: t["key"] for t in types}
    for i, t in enumerate(types):
        if t["id"] != i:
            die("组件类型 id 不连续：%d != %d" % (t["id"], i))

    items = product["items"]
    strings: list[str] = []
    starts: list[int] = []
    blob = bytearray()

    for it in items:
        starts.append(len(blob))
        name = it["name"]
        rec = Writer()
        flags = 0
        entries = it["components"]

        # 每个物品必须满足的派生规则（否则生成器拒绝造假）。
        for c in entries:
            key = c["key"]
            kind = KINDS.get(key, KIND_NONE)
            ctx = "%s/%s" % (name, key)
            if kind == KIND_ITEM_NAME:
                translate = c["value"].get("translate") if isinstance(
                    c["value"], dict) else None
                if translate is None:
                    die("%s：item_name 值不是 translation：%r" % (ctx, c["value"]))
                if translate not in ("block.minecraft." + name,
                                     "item.minecraft." + name):
                    die("%s：item_name 翻译键 %r 无法由物品名派生" % (ctx, translate))
                flags |= name_prefix(translate)
            elif kind == KIND_ITEM_MODEL:
                if c["value"] != "minecraft:" + name:
                    die("%s：item_model %r 无法由物品名派生" % (ctx, c["value"]))

        rec.byte(flags)
        rec.varint(len(entries))
        for c in entries:
            key = c["key"]
            kind = KINDS.get(key, KIND_NONE)
            ctx = "%s/%s" % (name, key)
            rec.byte(c["id"])
            rec.byte(kind)
            payload = component_value(kind, c["value"], strings,
                                      product["valueDefaults"], ctx)
            rec.buf += payload.buf
        blob += rec.buf

    starts.append(len(blob))

    # 物品名索引：Material.name()（大写）→ 物品下标（二分查找 + 反查表）。
    names = [it["name"].upper() for it in items]
    if len(set(names)) != len(names):
        die("物品名重复（无法二分）")
    order = sorted(range(len(names)), key=lambda i: names[i])
    sorted_names = [names[i] for i in order]
    # 排序排名 → 注册表物品下标（运行期二分命中 rank 后反查；不是 item→rank）。
    name_ordinal = order

    stats = product["stats"]
    return {
        "names": sorted_names,
        "name_ordinal": name_ordinal,
        "starts": starts,
        "blob": bytes(blob),
        "strings": strings,
        "stats": stats,
        "source_sha": sha256_file(DATA_JSON),
        "server_jar_sha": product["source"]["serverJarSha256"],
        "defaults": product["valueDefaults"],
    }


def hex_chunks(data: bytes) -> list[str]:
    text = data.hex()
    return [text[i:i + HEX_CHUNK] for i in range(0, len(text), HEX_CHUNK)]


def int_chunks(values: list[int]) -> list[str]:
    w = Writer()
    for v in values:
        w.buf += struct.pack(">i", v)
    return hex_chunks(bytes(w.buf))


def literal_array(chunks: list[str], indent: str = "            ") -> str:
    """hex 字面量数组（hexToBytes(String...) 参数；每块 < 常量池上限）。"""
    lines = [indent + '"%s"' % c for c in chunks]
    return ",\n".join(lines)


def emit_data_java(t: dict) -> str:
    stats = t["stats"]
    defaults = t["defaults"]
    names = t["names"]
    name_lines = []
    for i in range(0, len(names), 8):
        row = names[i:i + 8]
        name_lines.append("            " + ", ".join('"%s"' % n for n in row) + ",")
    name_block = "\n".join(name_lines)
    ordinal_hex = literal_array(hex_chunks(
        b"".join(struct.pack(">h", v) for v in t["name_ordinal"])), "            ")
    start_bytes = b"".join(struct.pack(">i", v) for v in t["starts"])
    start_hex = literal_array(hex_chunks(start_bytes), "            ")
    blob_hex = literal_array(hex_chunks(t["blob"]), "            ")
    pool_lines = []
    for s in t["strings"]:
        pool_lines.append('            "%s",' % s.replace("\\", "\\\\").replace('"', '\\"'))
    pool_block = "\n".join(pool_lines) if pool_lines else "            // （无字符串值）"
    return '''// ============================================================================
//  com.mcchajian.rt.inventory.ItemComponentDefaultsData —— **生成物，请勿手改**
//
//  生成器：tools/codegen/lootgen/gen_item_components_java.py
//  数据真源：reference/mcdata/item_components.json（sha256=%(source_sha)s）
//  NMS 探针：tools/codegen/lootgen/probe/ItemComponentsProbe.java（Paper %(mc)s 服务端）
//
//  ── 数据统计 %(stats)s ────────────────────────────────────────────────────
//    物品 %(items)d 个；原型组件条目 %(entries)d 条；组件类型 %(types)d 个；
//    原型有 item_name 的物品 %(with_name)d 个；有 max_damage 的 %(with_durability)d 个；
//    有 food 的 %(with_food)d 个。
//  注：无物品形态的 Material（LAVA/FIRE/...）没有此表项 → 调用方按“无原型”处理。
//
//  每物品记录（blob，按 ITEM_START 切分）：
//    u8 flags（bit0 = item_name 前缀是 block.minecraft.*）
//    varint 条目数
//    每条目：u8 组件 id + u8 值种类 + 按种类的 payload（见
//            ItemComponentDefaults.KIND_*；解码逻辑全在手写类里，本文件只存数据）。
//
//  解码约定：整数 VarInt（非负）、f32 大端、字符串 = STRING_POOL 下标。
//  本文件是静态 final 常量表：0 JNI、0 反射、0 运行期 JSON 解析。
// ============================================================================
package com.mcchajian.rt.inventory;

final class ItemComponentDefaultsData {

    /** 物品数（= BuiltInRegistries.ITEM 注册数 / items.json 条目数）。 */
    static final int ITEM_COUNT = %(items)d;

    /** 物品名（Material.name() 精确大写），按字典序升序（二分查找）。 */
    private static final String[] NAMES = {
%(names)s
    };

    /** NAMES[i] 对应的注册表物品下标（大端 i16 扁平表，hex 解码）。 */
    private static final byte[] NAME_ORDINAL = hexToBytes(
%(ordinal_hex)s);

    /** 物品下标 → blob 起始字节（ITEM_COUNT+1 个大端 i32；hex 解码）。 */
    private static final byte[] ITEM_START_BYTES = hexToBytes(
%(start_hex)s);

    /** 全部物品的原型默认组件记录（见文件头格式说明）。 */
    private static final byte[] ITEM_BLOB = hexToBytes(
%(blob_hex)s);

    /** 字符串池（目前只有 break_sound 的 sound_id；组件值里的 Key 从这里取）。 */
    private static final String[] STRING_POOL = {
%(pool_block)s
    };

    static {
        if (ITEM_COUNT != NAMES.length) {
            throw new IllegalExceptionForGeneratedData(
                    "ItemComponentDefaultsData: ITEM_COUNT=" + ITEM_COUNT
                            + " != NAMES.length=" + NAMES.length);
        }
    }

    private ItemComponentDefaultsData() {
    }

    private static final class IllegalExceptionForGeneratedData
            extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        IllegalExceptionForGeneratedData(final String message) {
            super(message);
        }
    }

    /** 名字表（供 ItemComponentDefaults 二分查找）。 */
    static String[] names() {
        return NAMES;
    }

    /** 名字排名 → 物品下标（i16 大端）。 */
    static byte[] nameOrdinalBytes() {
        return NAME_ORDINAL;
    }

    /** 物品下标 → blob 起始（i32 大端）。 */
    static byte[] itemStartBytes() {
        return ITEM_START_BYTES;
    }

    /** 原型组件记录 blob。 */
    static byte[] itemBlob() {
        return ITEM_BLOB;
    }

    /** 字符串池。 */
    static String[] stringPool() {
        return STRING_POOL;
    }

    // ---- hex 解码（生成物的数据全部以 <65535 字符的 hex 字面量分块存放）----

    private static byte[] hexToBytes(final String... chunks) {
        int total = 0;
        for (final String chunk : chunks) {
            total += chunk.length();
        }
        if ((total & 1) != 0) {
            throw new IllegalExceptionForGeneratedData("hex 总长度不是偶数：" + total);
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
        throw new IllegalExceptionForGeneratedData("非法 hex 字符：" + c);
    }
}
''' % {
        "source_sha": t["source_sha"],
        "mc": MC_VERSION,
        "stats": json.dumps(stats, sort_keys=True),
        "items": stats["items"],
        "entries": stats["componentEntries"],
        "types": stats["componentTypes"],
        "with_name": stats["itemsWithItemName"],
        "with_durability": stats["itemsWithMaxDamage"],
        "with_food": stats["itemsWithFood"],
        "names": name_block,
        "ordinal_hex": ordinal_hex,
        "start_hex": start_hex,
        "blob_hex": blob_hex,
        "pool_block": pool_block,
    }


# ---------------------------------------------------------------------------
#  DataComponentTypes 生成
# ---------------------------------------------------------------------------
def read_api_declarations() -> list[tuple[str, str]]:
    """从现有 DataComponentTypes.java 读 96 个 API 常量签名（类型 + 常量名）。"""
    if not os.path.isfile(TYPES_OUT):
        die("缺少现有 %s（paper-api 常量签名源）" % TYPES_OUT)
    decls = []
    with open(TYPES_OUT, "r", encoding="utf-8", newline="\n") as fh:
        for ln in fh:
            m = DECL_RE.match(ln)
            if m:
                decls.append((m.group(1), m.group(2)))
    if len(decls) != EXPECT_API_CONSTANTS:
        die("DataComponentTypes 常量数 %d != %d（paper-api 1.21.11 契约）"
            % (len(decls), EXPECT_API_CONSTANTS))
    names = [d[1] for d in decls]
    if sorted(names) != sorted(API_CONSTANTS):
        die("DataComponentTypes 常量名与 paper-api 1.21.11 不一致：missing=%r extra=%r"
            % (sorted(set(API_CONSTANTS) - set(names)),
               sorted(set(names) - set(API_CONSTANTS))))
    return decls


def map_api_keys(types: list[dict]) -> dict[str, dict]:
    by_key = {t["key"]: t for t in types}
    key_map: dict[str, dict] = {}
    for name in API_CONSTANTS:
        if name in SPECIAL_KEYS:
            key = SPECIAL_KEYS[name]
        else:
            key = name.lower()
        if key not in by_key:
            # 实体变体类的 key 含 '/'，常量名 = 大写 + '/'→'_' 的反向。
            matches = [k for k in by_key if k.upper().replace("/", "_") == name]
            if len(matches) != 1:
                die("API 常量 %s 找不到唯一注册表 key（猜不到 %r）" % (name, key))
            key = matches[0]
        key_map[name] = by_key[key]
    return key_map


def emit_types_java(decls: list[tuple[str, str]], key_map: dict[str, dict],
                    types: list[dict], source_sha: str) -> str:
    lines = []
    for decl_type, name in decls:
        info = key_map[name]
        key_path = info["key"]
        type_id = info["id"]
        persistent = "true" if info["persistent"] else "false"
        if decl_type.endswith("NonValued"):
            lines.append("    public static final %s %s = "
                         "new com.mcchajian.rt.inventory.ComponentTypeImpl.NonValued"
                         "(\"%s\", %d, %s);"
                         % (decl_type, name, key_path, type_id, persistent))
        else:
            generic = decl_type[decl_type.index("<") + 1:-1]
            lines.append("    public static final %s %s = "
                         "new com.mcchajian.rt.inventory.ComponentTypeImpl.Valued"
                         "<%s>(\"%s\", %d, %s);"
                         % (decl_type, name, generic, key_path, type_id, persistent))

    assigned = "\n".join(
        "        BY_ID[%d] = %s;" % (key_map[n]["id"], n) for n in API_CONSTANTS)
    hidden_lines = []
    for info in types:
        if info["id"] in {key_map[n]["id"] for n in API_CONSTANTS}:
            continue
        hidden_lines.append(
            "        BY_ID[%d] = new com.mcchajian.rt.inventory.ComponentTypeImpl"
            ".Valued<java.lang.Object>(\"%s\", %d, %s);"
            % (info["id"], info["key"], info["id"],
               "true" if info["persistent"] else "false"))
    if len(hidden_lines) != EXPECT_REGISTRY_TYPES - EXPECT_API_CONSTANTS:
        die("paper-api 未暴露的注册类型数 %d != %d"
            % (len(hidden_lines), EXPECT_REGISTRY_TYPES - EXPECT_API_CONSTANTS))

    return '''// ============================================================================
//  io.papermc.paper.datacomponent.DataComponentTypes —— **生成物，请勿手改**
//
//  生成器：tools/codegen/lootgen/gen_item_components_java.py
//  数据真源：reference/mcdata/item_components.json（sha256=%(source_sha)s，
//  NMS 探针从 BuiltInRegistries.DATA_COMPONENT_TYPE 导出；**注册 id 不是手写的**）。
//
//  96 个 paper-api 1.21.11 公开常量：类型签名保持 paper-api 契约，id/persistent 取
//  真实注册表值（全部非 null —— 插件读 type 不再 IAE，未实现的值编码在
//  ItemStack#getData 抛“原型值对象未实现”UOE，而不是静默 null）。
//  另 8 个注册类型 paper-api 未暴露常量（custom_data/creative_slot_lock/
//  debug_stick_state/entity_data/bucket_entity_data/block_entity_data/bees/lock），
//  以内部实例写入 BY_ID —— Paper 的 getDataTypes() 同样会含这些内部类型。
// ============================================================================
package io.papermc.paper.datacomponent;

public final class DataComponentTypes {

%(constants)s

    /** 注册表 id → 组件类型（104 个；缺失即生成器 bug，构造期断言）。 */
    private static final DataComponentType[] BY_ID =
            new DataComponentType[%(type_count)d];

    static {
%(by_id)s
%(hidden)s
        for (int i = 0; i < BY_ID.length; ++i) {
            if (BY_ID[i] == null) {
                throw new IllegalStateException(
                        "DataComponentTypes.BY_ID[" + i + "] 未填充（注册表导出不完整）");
            }
        }
    }

    /** 注册表 id → 组件类型；越界返回 {@code null}（调用方按“无此组件”处理）。 */
    public static DataComponentType byId(final int id) {
        return (id >= 0 && id < BY_ID.length) ? BY_ID[id] : null;
    }

    /** 注册表组件类型总数（1.21.11 = 104）。 */
    public static int registrySize() {
        return BY_ID.length;
    }

    private DataComponentTypes() {
    }
}
''' % {
        "source_sha": source_sha,
        "constants": "\n".join(lines),
        "by_id": assigned,
        "hidden": "\n".join(hidden_lines),
        "type_count": EXPECT_REGISTRY_TYPES,
    }


# ---------------------------------------------------------------------------
def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(
        description="生成 ItemComponentDefaultsData.java + DataComponentTypes.java")
    ap.add_argument("--check", action="store_true",
                    help="不重写文件，只校验现有产物与数据一致")
    args = ap.parse_args(argv)

    product = read_json()
    decls = read_api_declarations()
    key_map = map_api_keys(product["componentTypes"])
    tables = build_tables(product)
    data_java = emit_data_java(tables)
    types_java = emit_types_java(decls, key_map, product["componentTypes"],
                                 tables["source_sha"])

    outputs = [(DATA_OUT, data_java), (TYPES_OUT, types_java)]
    changed = 0
    for path, text in outputs:
        old = None
        if os.path.isfile(path):
            with open(path, "r", encoding="utf-8", newline="\n") as fh:
                old = fh.read()
        if old == text:
            continue
        if args.check:
            die("产物与数据不一致（需重新生成）：%s" % path)
        changed += 1
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(text)
        os.replace(tmp, path)

    if args.check:
        print("[lootgen/gen-items] check OK: %s" % json.dumps(
            {"items": tables["stats"]["items"],
             "entries": tables["stats"]["componentEntries"],
             "blobBytes": len(tables["blob"]),
             "stringPool": len(tables["strings"])}, sort_keys=True))
        return 0
    print("[lootgen/gen-items] wrote %d file(s), blob=%d bytes, strings=%d"
          % (changed, len(tables["blob"]), len(tables["strings"])))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
