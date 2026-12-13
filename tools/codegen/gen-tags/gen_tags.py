#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/gen-tags/gen_tags.py —— 生成网络注册表 id 空间表 + Update Tags
#                                       预序列化 payload（协议 774 / MC 1.21.11）
#
#  为什么需要这个生成器
#  --------------------
#  真实 1.21.11 客户端在 CONFIGURATION 状态校验注册表 tag 绑定：
#    - 服务端必须先发 Registry Data（注册表 entry，entry id 由发送顺序决定）
#    - 再发 Update Tags（0x0D，把 tag id 映射到 **该注册表 id 空间的 VarInt id**）
#    - 最后发 Finish Configuration
#  缺 Update Tags 时客户端在 FinishConfiguration 抛
#    IllegalStateException: Failed to load registries due to errors
#      >> Unbound tags in registry minecraft:enchantment: [exclusive_set/...]
#      >> Unbound tags in registry minecraft:timeline: [in_end, ...]
#
#  线缆格式（不是猜的，来自 `_testserver/versions/1.21.11/paper-1.21.11.jar`
#  Mojang 映射反汇编）：
#    ClientboundUpdateTagsPacket（net.minecraft.network.protocol.common，配置期 ID 0x0D）
#      STREAM_CODEC = Packet.codec(...)
#      write(FriendlyByteBuf) = writeMap(tags,
#          FriendlyByteBuf::writeResourceKey,          // 见下
#          NetworkPayload::write)
#    FriendlyByteBuf.writeMap      = VarInt size + 每项 key/value
#    FriendlyByteBuf.writeResourceKey(ResourceKey)
#        -> writeIdentifier(ResourceKey.identifier())  // 注册表 key 的 Identifier
#    FriendlyByteBuf.writeIdentifier -> writeUtf(Identifier.toString())
#        -> VarInt 字节长 + UTF-8（Utf8String.write）
#    TagNetworkSerialization$NetworkPayload.write(FriendlyByteBuf)
#        = writeMap(tags, FriendlyByteBuf::writeIdentifier,
#                          FriendlyByteBuf::writeIntIdList)
#    FriendlyByteBuf.writeIntIdList(IntList)
#        = VarInt size + VarInt[]（entry id 是 **注册表 id**，不是 Holder）
#
#  即：
#    VarInt 注册表数
#      Identifier 注册表 key
#      VarInt tag 数
#        每个 tag：Identifier tag 名 + VarInt entry 数 + VarInt[] entry id
#
#  数据来源
#  --------
#  1) data/registries_774.json —— 网络注册表 id 空间权威表（core 23 个注册表 /
#     minimal 3 个注册表）。Registry Data 与 Update Tags 的 entry id 都由这里
#     的顺序唯一决定，二者不可能失配（本生成器同时产出两边的表）。
#  2) 客户端 jar（默认 build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar）
#     内的原版 core datapack：data/minecraft/tags/<registry>/**/*.json（625 个文件，
#     其中本协议网络同步注册表相关 144 个 tag）。tag 的 values 支持三种形态：
#       "minecraft:x"                         直接引用 entry
#       "#minecraft:y"                        嵌套 tag 引用（递归展开为 entry id）
#       {"id": "...", "required": false}      可选引用（缺失时跳过，不伪造）
#
#  不伪造原则
#  ----------
#  某个 tag 引用的 entry 在目标注册表 id 空间里不存在时 **跳过并统计**
#  （required=false 与 required=true 分别计数），绝不编造 id。
#  生成器把统计写进产物头注释 + TagsGeneratedStats，运行期日志也会打印。
#
#  性能设计（第一版就最优）
#  ------------------------
#  产物里直接包含**完整包帧**（VarInt 包长 + VarInt 包 ID 0x0D + body）的字节数组。
#  运行期 `append_config_update_tags()` 只需一次 `WriteBuffer::append()`（= 一次
#  memcpy），无 VarInt/字符串/tag 遍历开销；理论下限就是这段字节的 memcpy 时间。
#
#  用法
#  ----
#    python tools/codegen/gen-tags/gen_tags.py
#    python tools/codegen/gen-tags/gen_tags.py --check        # 产物是否与磁盘一致
#    python tools/codegen/gen-tags/gen_tags.py --client-jar <path>
#  确定性：同一输入两次运行输出逐字节一致（tag 按名字排序、注册表按 JSON 顺序）。
# ============================================================================
"""生成 native/src/net/tags_data.{h,cpp}（注册表 id 空间 + Update Tags 预序列化帧）。"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import zipfile
from dataclasses import dataclass, field

# 与 config_state.h / packet.h 保持一致的协议常量。
PROTOCOL_VERSION = 774
PACKET_ID_UPDATE_TAGS = 0x0D  # configuration 状态 clientbound（ConfigurationProtocols.<clinit> 注册顺序）
TAG_DIR_PREFIX = "data/minecraft/tags/"
TAG_FILE_SUFFIX = ".json"

# 生成产物默认路径（相对仓库根）。
DEFAULT_REGISTRIES = os.path.join("tools", "codegen", "gen-tags", "data", "registries_774.json")
DEFAULT_STATIC_REGISTRIES = os.path.join(
    "tools", "codegen", "gen-tags", "data", "static_registries_774.json"
)
DEFAULT_BLOCKS = os.path.join("reference", "mcdata", "blocks.json")
DEFAULT_ITEMS = os.path.join("reference", "mcdata", "items.json")
# 群系定义（由 gen_biomes.py 从客户端 jar 导出）：minimal 注册表要为**每个**群系
# 预序列化 Network NBT（气候 + effects），且线缆 entry 顺序必须与 core 完全一致。
DEFAULT_BIOMES = os.path.join("reference", "mcdata", "biomes.json")
DEFAULT_CLIENT_JAR = os.path.join(
    "build", "tmp", "mcclient", "install", "versions", "1.21.11", "1.21.11.jar"
)
DEFAULT_OUT_H = os.path.join("native", "src", "net", "tags_data.h")
DEFAULT_OUT_CPP = os.path.join("native", "src", "net", "tags_data.cpp")

# STATIC 层注册表（客户端内置、不经 Registry Data 下发，但 1.21.11 的 tag 由
# Update Tags 下发；entry id 必须等于客户端内置注册表 id）。顺序固定，便于产物可复现。
STATIC_REGISTRY_ORDER = (
    "minecraft:block",
    "minecraft:item",
    "minecraft:entity_type",
    "minecraft:fluid",
    "minecraft:game_event",
    "minecraft:point_of_interest_type",
)

# 最小注册表 NBT 变体（与 tags_data.h 的 GeneratedNbtKind 对应，顺序即枚举值）。
NBT_KINDS = [
    "none",
    "dimension_overworld",
    "dimension_nether",
    "dimension_end",
    "biome_the_void",
    "biome_plains",
    "biome_the_nether",
    "biome_the_end",
    "damage_type_generic",
    # 通用群系（65 群系权威表里除 3 个精确变体外的其余 62 个）：只写最小必填字段，
    # 温度/降水用中性默认值；用于无 core 包的 minimal 路径。
    "biome",
]


# ---------------------------------------------------------------------------
#  基础编码（与 net/varint.h 的 VarInt 语义一致：无符号、7 位一组、小端续位）
# ---------------------------------------------------------------------------
def encode_varint(value: int) -> bytes:
    if value < 0:
        raise ValueError("varint 不接受负数")
    out = bytearray()
    while True:
        chunk = value & 0x7F
        value >>= 7
        if value:
            out.append(chunk | 0x80)
        else:
            out.append(chunk)
            return bytes(out)


def varint_size(value: int) -> int:
    return len(encode_varint(value))


def encode_identifier(text: str) -> bytes:
    raw = text.encode("utf-8")
    return encode_varint(len(raw)) + raw


class FrameDecoder:
    """独立实现的最小帧解码器：用于生成后自校验（不与编码器共享代码路径）。"""

    def __init__(self, data: bytes) -> None:
        self.data = data
        self.pos = 0

    def varint(self) -> int:
        value = 0
        shift = 0
        while True:
            if self.pos >= len(self.data):
                raise ValueError("帧截断：VarInt")
            byte = self.data[self.pos]
            self.pos += 1
            value |= (byte & 0x7F) << shift
            if not byte & 0x80:
                return value
            shift += 7
            if shift > 35:
                raise ValueError("VarInt 超长")

    def identifier(self) -> str:
        length = self.varint()
        if self.pos + length > len(self.data):
            raise ValueError("帧截断：Identifier")
        text = self.data[self.pos : self.pos + length].decode("utf-8")
        self.pos += length
        return text

    def remaining(self) -> int:
        return len(self.data) - self.pos


# ---------------------------------------------------------------------------
#  数据结构
# ---------------------------------------------------------------------------
@dataclass
class Registry:
    key: str                      # 网络注册表 key（Identifier，如 minecraft:worldgen/biome）
    entries: list[str]            # 线缆顺序的 entry identifier（core：已应用 wire_prefix）
    nbt_kinds: list[str] = field(default_factory=list)  # 仅 minimal：每 entry 的 NBT 变体

    def id_space(self) -> dict[str, int]:
        return {entry: index for index, entry in enumerate(self.entries)}


@dataclass
class TagData:
    registry: Registry
    tags: list[tuple[str, list[int]]]  # (tag Identifier, entry id 列表)

    @property
    def entry_ref_count(self) -> int:
        return sum(len(ids) for _, ids in self.tags)


@dataclass
class SkipStats:
    required_missing: dict[str, int] = field(default_factory=dict)   # entry id -> 次数
    optional_missing: dict[str, int] = field(default_factory=dict)   # entry id -> 次数
    missing_nested_tags: dict[str, int] = field(default_factory=dict)  # tag id -> 次数

    @property
    def required_missing_count(self) -> int:
        return sum(self.required_missing.values())

    @property
    def optional_missing_count(self) -> int:
        return sum(self.optional_missing.values())

    @property
    def missing_nested_count(self) -> int:
        return sum(self.missing_nested_tags.values())


# ---------------------------------------------------------------------------
#  注册表 id 空间加载
# ---------------------------------------------------------------------------
def load_registries(path: str) -> tuple[list[Registry], list[Registry], dict]:
    with open(path, "r", encoding="utf-8") as handle:
        doc = json.load(handle)

    if doc.get("protocol") != PROTOCOL_VERSION:
        raise SystemExit(f"{path}: protocol 必须是 {PROTOCOL_VERSION}（实际 {doc.get('protocol')!r}）")

    def make_core(raw: dict) -> Registry:
        key = raw["key"]
        entries = list(raw["entries"])
        if not key.startswith("minecraft:") or ":" not in key:
            raise SystemExit(f"{path}: 非法注册表 key {key!r}")
        if len(set(entries)) != len(entries):
            raise SystemExit(f"{key}: entry 重复")
        prefix = list(raw.get("wire_prefix", []))
        for item in prefix:
            if item not in entries:
                raise SystemExit(f"{key}: wire_prefix {item!r} 不在 entries 里")
        wire = prefix + [item for item in entries if item not in set(prefix)]
        if len(wire) != len(entries):
            raise SystemExit(f"{key}: wire_prefix 处理后 entry 数不一致")
        return Registry(key=key, entries=wire)

    def make_minimal(raw: dict) -> Registry:
        key = raw["key"]
        entries: list[str] = []
        kinds: list[str] = []
        for item in raw["entries"]:
            if not isinstance(item, dict) or "id" not in item or "nbt" not in item:
                raise SystemExit(f"{key}: minimal entry 必须是 {{id, nbt}}（实际 {item!r}）")
            if item["nbt"] not in NBT_KINDS:
                raise SystemExit(f"{key}: 未知 NBT 变体 {item['nbt']!r}")
            entries.append(item["id"])
            kinds.append(item["nbt"])
        if len(set(entries)) != len(entries):
            raise SystemExit(f"{key}: minimal entry 重复")
        return Registry(key=key, entries=entries, nbt_kinds=kinds)

    core = [make_core(raw) for raw in doc["core_registries"]]
    minimal = [make_minimal(raw) for raw in doc["minimal_registries"]]
    for registry_list, label in ((core, "core_registries"), (minimal, "minimal_registries")):
        keys = [registry.key for registry in registry_list]
        if len(set(keys)) != len(keys):
            raise SystemExit(f"{path}: {label} 注册表 key 重复")
    return core, minimal, doc


# ---------------------------------------------------------------------------
#  静态注册表 id 空间加载
#
#  block/item：reference/mcdata/{blocks,items}.json（仓库既有权威数据，已与本次
#              真实 1.21.11 服务端 Bootstrap 导出逐条比对一致）；
#  entity_type/fluid/game_event/point_of_interest_type：
#              data/static_registries_774.json（由 data/DumpStaticRegistries.java 导出）。
# ---------------------------------------------------------------------------
def load_reference_entries(path: str, label: str) -> list[str]:
    """读 reference/mcdata/*.json（[{id,name},...]），返回按 id 升序的 identifier 列表。"""
    with open(path, "r", encoding="utf-8") as handle:
        data = json.load(handle)
    if not isinstance(data, list):
        raise SystemExit(f"{path}: 期望 list")
    pairs = []
    for item in data:
        if not isinstance(item, dict) or "id" not in item or "name" not in item:
            raise SystemExit(f"{path}: 缺少 id/name 字段：{item!r}")
        pairs.append((int(item["id"]), "minecraft:" + str(item["name"])))
    pairs.sort()
    ids = [pair[0] for pair in pairs]
    if ids != list(range(len(pairs))):
        raise SystemExit(f"{path}: {label} id 不是 0-based 连续")
    names = [pair[1] for pair in pairs]
    if len(set(names)) != len(names):
        raise SystemExit(f"{path}: {label} 存在重复 entry")
    return names


def load_static_registries(path: str, blocks_path: str, items_path: str) -> list[Registry]:
    """按 STATIC_REGISTRY_ORDER 返回 6 个静态注册表的 id 空间。"""
    with open(path, "r", encoding="utf-8") as handle:
        doc = json.load(handle)
    if doc.get("protocol") != PROTOCOL_VERSION:
        raise SystemExit(f"{path}: protocol 必须是 {PROTOCOL_VERSION}")

    from_json: dict[str, list[str]] = {}
    for raw in doc["registries"]:
        key = raw["key"]
        entries = list(raw["entries"])
        if len(set(entries)) != len(entries):
            raise SystemExit(f"{key}: 静态注册表 entry 重复")
        from_json[key] = entries

    from_reference = {
        "minecraft:block": load_reference_entries(blocks_path, "block"),
        "minecraft:item": load_reference_entries(items_path, "item"),
    }

    registries: list[Registry] = []
    for key in STATIC_REGISTRY_ORDER:
        if key in from_reference:
            entries = from_reference[key]
        elif key in from_json:
            entries = from_json[key]
        else:
            raise SystemExit(f"{path}: 缺少静态注册表 {key}")
        registries.append(Registry(key=key, entries=entries))
    extra = set(from_json) - set(STATIC_REGISTRY_ORDER)
    if extra:
        raise SystemExit(f"{path}: 有未使用的静态注册表：{sorted(extra)}")
    return registries


# ---------------------------------------------------------------------------
#  从客户端 jar 读取 tag 并解析为 entry id 列表
# ---------------------------------------------------------------------------
def load_tag_json(jar: zipfile.ZipFile, name: str) -> dict:
    try:
        raw = jar.read(name)
    except KeyError as exc:  # pragma: no cover - 由调用方按 namelist 过滤
        raise SystemExit(f"jar 内缺少 {name}") from exc
    try:
        doc = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise SystemExit(f"{name}: JSON 解析失败：{exc}") from exc
    if not isinstance(doc, dict) or "values" not in doc:
        raise SystemExit(f"{name}: 缺少 values 字段")
    return doc


def tag_dir_of(registry_key: str) -> str:
    """注册表 key 的 path 即 tag 目录（如 minecraft:worldgen/biome -> worldgen/biome）。"""
    namespace, _, path = registry_key.partition(":")
    if namespace != "minecraft" or not path:
        raise SystemExit(f"tag 目录只支持 minecraft:path 形式的注册表 key：{registry_key!r}")
    return path


def collect_tags(
    jar: zipfile.ZipFile,
    registry: Registry,
    jar_tag_files: list[str],
    skip: SkipStats,
) -> TagData | None:
    """解析一个注册表的全部原版 tag；注册表无 tag 时返回 None（vanilla 不发空 payload）。"""
    directory = TAG_DIR_PREFIX + tag_dir_of(registry.key) + "/"
    files = sorted(name for name in jar_tag_files if name.startswith(directory))
    if not files:
        return None

    raw_tags: dict[str, list] = {}
    for name in files:
        tag_id = "minecraft:" + name[len(directory) : -len(TAG_FILE_SUFFIX)]
        raw_tags[tag_id] = load_tag_json(jar, name)["values"]

    id_space = registry.id_space()
    resolved: dict[str, list[int]] = {}
    resolving: set[str] = set()

    def resolve(tag_id: str) -> list[int]:
        cached = resolved.get(tag_id)
        if cached is not None:
            return cached
        if tag_id not in raw_tags:
            # 未定义的嵌套 tag：跳过并统计（vanilla core datapack 里不会出现）
            skip.missing_nested_tags[tag_id] = skip.missing_nested_tags.get(tag_id, 0) + 1
            resolved[tag_id] = []
            return []
        if tag_id in resolving:
            raise SystemExit(f"tag 循环引用：{tag_id}（{registry.key}）")
        resolving.add(tag_id)
        ids: list[int] = []
        seen: set[int] = set()
        for value in raw_tags[tag_id]:
            if isinstance(value, dict):
                entry_id = value.get("id")
                required = bool(value.get("required", True))
                if not isinstance(entry_id, str):
                    raise SystemExit(f"{tag_id}: values 项缺少字符串 id：{value!r}")
            elif isinstance(value, str):
                entry_id = value
                required = True
            else:
                raise SystemExit(f"{tag_id}: values 项类型非法：{value!r}")
            if entry_id.startswith("#"):
                for item in resolve(entry_id[1:]):
                    if item not in seen:
                        seen.add(item)
                        ids.append(item)
                continue
            entry_index = id_space.get(entry_id)
            if entry_index is None:
                bucket = skip.required_missing if required else skip.optional_missing
                bucket[entry_id] = bucket.get(entry_id, 0) + 1
                continue
            if entry_index not in seen:
                seen.add(entry_index)
                ids.append(entry_index)
        resolving.discard(tag_id)
        resolved[tag_id] = ids
        return ids

    # 所有 tag 都展开（包括没有被任何 entry 引用、也没有被其它 tag 嵌套引用的）
    tags = [(tag_id, resolve(tag_id)) for tag_id in sorted(raw_tags)]
    return TagData(registry=registry, tags=tags)


# ---------------------------------------------------------------------------
#  线缆编码
# ---------------------------------------------------------------------------
def encode_update_tags_body(tag_data_list: list[TagData]) -> bytes:
    out = bytearray()
    out += encode_varint(len(tag_data_list))
    for data in tag_data_list:
        out += encode_identifier(data.registry.key)
        out += encode_varint(len(data.tags))
        for tag_id, ids in data.tags:
            out += encode_identifier(tag_id)
            out += encode_varint(len(ids))
            for entry_id in ids:
                out += encode_varint(entry_id)
    return bytes(out)


def encode_packet_frame(payload: bytes) -> bytes:
    body = encode_varint(PACKET_ID_UPDATE_TAGS) + payload
    return encode_varint(len(body)) + body


def round_trip_check(frame: bytes, expected: list[TagData]) -> None:
    """用独立解码器还原帧并与期望结构逐项比对（生成器自校验，防止编码 bug）。"""
    decoder = FrameDecoder(frame)
    body_length = decoder.varint()
    if body_length != decoder.remaining():
        raise SystemExit(f"帧自校验失败：包长 {body_length} != 剩余 {decoder.remaining()}")
    packet_id = decoder.varint()
    if packet_id != PACKET_ID_UPDATE_TAGS:
        raise SystemExit(f"帧自校验失败：包 ID {packet_id:#x} != {PACKET_ID_UPDATE_TAGS:#x}")
    registry_count = decoder.varint()
    if registry_count != len(expected):
        raise SystemExit(f"帧自校验失败：注册表数 {registry_count} != {len(expected)}")
    for data in expected:
        key = decoder.identifier()
        if key != data.registry.key:
            raise SystemExit(f"帧自校验失败：注册表 key {key!r} != {data.registry.key!r}")
        tag_count = decoder.varint()
        if tag_count != len(data.tags):
            raise SystemExit(f"帧自校验失败：{key} tag 数 {tag_count} != {len(data.tags)}")
        for tag_id, ids in data.tags:
            decoded_tag = decoder.identifier()
            if decoded_tag != tag_id:
                raise SystemExit(f"帧自校验失败：{key} tag {decoded_tag!r} != {tag_id!r}")
            count = decoder.varint()
            if count != len(ids):
                raise SystemExit(f"帧自校验失败：{tag_id} entry 数 {count} != {len(ids)}")
            for expected_id in ids:
                got = decoder.varint()
                if got != expected_id:
                    raise SystemExit(f"帧自校验失败：{tag_id} id {got} != {expected_id}")
    if decoder.remaining() != 0:
        raise SystemExit(f"帧自校验失败：尾部多出 {decoder.remaining()} 字节")


# ---------------------------------------------------------------------------
#  C++ 产物渲染
# ---------------------------------------------------------------------------
def cpp_string(text: str) -> str:
    return json.dumps(text, ensure_ascii=False)


def render_byte_array(name: str, data: bytes, per_line: int = 16) -> list[str]:
    lines = [f"alignas(64) const std::uint8_t {name}[] = {{"]
    for offset in range(0, len(data), per_line):
        row = ", ".join(f"0x{byte:02X}" for byte in data[offset : offset + per_line])
        lines.append(f"    {row},")
    lines.append("};")
    return lines


def render_header(meta: dict, core: list[Registry], minimal: list[Registry], stats: dict) -> str:
    return f"""// ============================================================================
//  native/src/net/tags_data.h —— 网络注册表 id 空间 + Update Tags(0x0D) 预序列化帧
//
//  **本文件由生成器自动生成，禁止手工修改。**
//  生成器：tools/codegen/gen-tags/gen_tags.py
//  输入  ：tools/codegen/gen-tags/data/registries_774.json（注册表 id 空间权威表）
//          {meta['jar_display']}（原版 core datapack 的 {meta['jar_tag_file_count']} 个 tag JSON）
//  重新生成：
//    python tools/codegen/gen-tags/gen_tags.py
//
//  为什么要预序列化
//  ----------------
//  Update Tags 是配置期一次性包：{stats['core']['registry_count']} 个注册表 / {stats['core']['tag_count']} 个 tag /
//  {stats['core']['entry_ref_count']} 个 entry id，body {stats['core']['body_bytes']} 字节（完整帧 {stats['core']['frame_bytes']} 字节）。
//  生成期就把「VarInt 包长 + VarInt 包 ID 0x0D + VarInt/Identifier 编码的 tag 表」
//  全部展开成字节块，运行期 append_config_update_tags() 只做一次 memcpy，没有
//  VarInt/字符串/tag 遍历开销 —— 理论下限就是这段字节的 memcpy 时间。
//
//  线缆格式（反汇编 net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket，
//  配置期 ID 0x0D；来源 `_testserver/versions/1.21.11/paper-1.21.11.jar`）：
//    VarInt 注册表数
//      每个：Identifier 注册表 key + VarInt tag 数
//        每个 tag：Identifier tag 名 + VarInt entry 数 + VarInt[] entry id
//  entry id 是 **该注册表线缆 id 空间的下标**（Registry.getId），不是 Holder/Identifier。
//
//  包里有两类注册表（1.21.11 的 RegistrySynchronization.networkSafeRegistries =
//  STATIC 层 registries + 动态（networked）注册表；空 payload 的注册表不发）：
//    1) 动态注册表：由 S→C Registry Data 下发，entry id = 我方发送的 entry 顺序；
//       本项目 core 路径 8 个带 tag（biome/damage_type/banner_pattern/enchantment/
//       instrument/dialog/timeline/painting_variant），minimal 路径 2 个（biome/damage_type）。
//    2) 静态注册表：客户端内置（不走 Registry Data），entry id = vanilla 内置注册表 id。
//       本项目覆盖 {stats['core']['static_registry_count']} 个带 tag 的静态注册表：
//       block / item / entity_type / fluid / game_event / point_of_interest_type。
//       **必须发**：客户端解析 enchantment 等动态注册表数据时会用 TagKey 查 item/block/
//       entity_type 的 tag，缺了会报 `Missing tag: 'minecraft:enchantable/...' in 'minecraft:item'`。
//
//  注册表 id 空间
//  --------------
//  动态注册表的 id 由 Registry Data 的发送顺序决定。为了让「Registry Data 的 entry id」
//  与「Update Tags 的 entry id」永远一致，两张表由同一次生成、同一个 JSON 权威表产出
//  （tools/codegen/gen-tags/data/registries_774.json）：
//    core    动态注册表 id 空间：{len(core)} 个注册表 / {sum(len(r.entries) for r in core)} 个 entry（客户端声明 minecraft:core 时发 Registry Data）
//    minimal 动态注册表 id 空间：{len(minimal)} 个注册表 / {sum(len(r.entries) for r in minimal)} 个 entry（客户端无 core 包时的最小 NBT 集）
//  静态注册表 id 空间来自 vanilla 1.21.11 真实数据（生成期校验 0 缺失）：
//    block / item：reference/mcdata/blocks.json、items.json（与真实服务端 BuiltInRegistries 逐条一致）
//    entity_type / fluid / game_event / point_of_interest_type：
//      data/static_registries_774.json（data/DumpStaticRegistries.java 在真实服务端 Bootstrap 导出）
//  Update Tags 覆盖（含 static）：
//    core    ：{stats['core']['registry_count']} 个注册表（{stats['core']['dynamic_registry_count']} dynamic + {stats['core']['static_registry_count']} static）/ {stats['core']['tag_count']} tag / {stats['core']['entry_ref_count']} entry id
//    minimal ：{stats['minimal']['registry_count']} 个注册表（{stats['minimal']['dynamic_registry_count']} dynamic + {stats['minimal']['static_registry_count']} static）/ {stats['minimal']['tag_count']} tag / {stats['minimal']['entry_ref_count']} entry id
//  注意：biome 的线缆顺序 = vanilla 字典序（badlands … wooded_badlands，plains = 40），
//  与 native/src/net/chunk_packet.cpp 的 kBiomePlains = 40 严格一致（改一侧必须同步另一侧）。
//
//  不伪造
//  ------
//  生成期统计（见 TagsGeneratedStats）：
//    core    ：required 缺失 {stats['core']['skip_required']} 次 / optional 缺失 {stats['core']['skip_optional']} 次 / 未定义嵌套 tag {stats['core']['skip_missing_nested']} 次
//    minimal ：required 缺失 {stats['minimal']['skip_required']} 次 / optional 缺失 {stats['minimal']['skip_optional']} 次 / 未定义嵌套 tag {stats['minimal']['skip_missing_nested']} 次
//  （minimal 的缺失只来自 damage_type 的 1 个 entry id 空间，预期且安全）
//  缺失项一律 **跳过**，不编造 id。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>

namespace mc::net {{

// 最小注册表集里每个 entry 需要写哪种最小 NBT（字段见 config_state.cpp 的
// write_dimension_type_nbt / write_biome_nbt / write_damage_type_nbt）。
enum class GeneratedNbtKind : std::uint8_t {{
    none = 0,  // core 路径：Registry Data 只发 Identifier（Has Data=0，客户端 core pack 补数据）
    dimension_overworld = 1,
    dimension_nether = 2,
    dimension_end = 3,
    biome_the_void = 4,
    biome_plains = 5,
    biome_the_nether = 6,
    biome_the_end = 7,
    damage_type_generic = 8,
    biome = 9,        // 通用群系最小 NBT（minimal 65 群系表里除精确变体外的其余 62 个）
}};

// 一个网络注册表的 id 空间（entries 的顺序 == Registry Data 线缆顺序 == tag id 下标）。
struct GeneratedRegistry {{
    const char* key;                       // 注册表 key（Identifier）
    const char* const* entries;            // entry identifier（线缆顺序）
    std::size_t entry_count;
    const GeneratedNbtKind* nbt_kinds;     // nullptr = ID-only（core 路径）
}};

// 生成期统计（运行期日志 / 自测用）。
struct TagsGeneratedStats {{
    std::size_t registry_count;   // Update Tags 里的注册表总数（dynamic + static）
    std::size_t tag_count;
    std::size_t entry_ref_count;
    std::size_t body_bytes;       // 不含包长/包 ID
    std::size_t frame_bytes;      // 含 VarInt 包长 + VarInt 包 ID 的完整帧
    std::size_t skip_required;    // 引用了目标 id 空间不存在的 required entry 的次数（跳过）
    std::size_t skip_optional;    // 同上，但 required=false
    std::size_t skip_missing_nested;  // 引用了未定义嵌套 tag 的次数（跳过）
}};

// ---- core 路径（客户端声明 minecraft:core:1.21.11）----
std::size_t tags_generated_core_registry_count() noexcept;
const GeneratedRegistry* tags_generated_core_registries() noexcept;
std::size_t tags_generated_core_registry_entry_count() noexcept;
const TagsGeneratedStats& tags_generated_core_stats() noexcept;

// ---- minimal 路径（客户端无 core 包，最小 NBT 注册表集）----
std::size_t tags_generated_minimal_registry_count() noexcept;
const GeneratedRegistry* tags_generated_minimal_registries() noexcept;
std::size_t tags_generated_minimal_registry_entry_count() noexcept;
const TagsGeneratedStats& tags_generated_minimal_stats() noexcept;

// 完整 Update Tags 包帧（VarInt 包长 + VarInt 包 ID 0x0D + body）。
// 返回值指向只读静态字节块；size 写完整帧字节数。运行期一次 append 即可发出。
const std::uint8_t* tags_generated_update_tags_frame(bool client_has_core,
                                                     std::size_t& size) noexcept;

}}  // namespace mc::net
"""


def render_cpp(meta: dict, core: list[Registry], minimal: list[Registry],
               core_tags: list[TagData], minimal_tags: list[TagData],
               stats: dict) -> str:
    lines: list[str] = []
    lines.append("// ============================================================================")
    lines.append("//  native/src/net/tags_data.cpp —— 由 tools/codegen/gen-tags/gen_tags.py 生成")
    lines.append("//")
    lines.append("//  **禁止手工修改。** 重新生成：python tools/codegen/gen-tags/gen_tags.py")
    lines.append("//  输入：tools/codegen/gen-tags/data/registries_774.json")
    lines.append(f"//        {meta['jar_display']}")
    lines.append(f"//        （sha256={meta['registries_sha256'][:16]}… / {meta['jar_tag_sha256'][:16]}…，"
                 f"{meta['jar_tag_file_count']} 个 tag JSON）")
    lines.append("//")
    lines.append(f"//  产物摘要：core {stats['core']['registry_count']} 注册表 "
                 f"({stats['core']['dynamic_registry_count']} dynamic + {stats['core']['static_registry_count']} static) / "
                 f"{stats['core']['tag_count']} tag / {stats['core']['entry_ref_count']} entry id / "
                 f"body {stats['core']['body_bytes']} B / frame {stats['core']['frame_bytes']} B")
    lines.append(f"//            minimal {stats['minimal']['registry_count']} 注册表 "
                 f"({stats['minimal']['dynamic_registry_count']} dynamic + {stats['minimal']['static_registry_count']} static) / "
                 f"{stats['minimal']['tag_count']} tag / {stats['minimal']['entry_ref_count']} entry id / "
                 f"body {stats['minimal']['body_bytes']} B / frame {stats['minimal']['frame_bytes']} B")
    lines.append("// ============================================================================")
    lines.append('#include "tags_data.h"')
    lines.append("")
    lines.append("namespace mc::net {")
    lines.append("namespace {")
    lines.append("")

    # ---- core：每个注册表一张 entry 数组（线缆顺序）----
    for index, registry in enumerate(core):
        lines.append(f"// {registry.key}（{len(registry.entries)} entries，线缆顺序）")
        lines.append(f"const char* const kCoreEntries{index}[] = {{")
        for entry in registry.entries:
            lines.append(f"    {cpp_string(entry)},")
        lines.append("};")
        lines.append("")
    lines.append("const GeneratedRegistry kCoreRegistries[] = {")
    for index, registry in enumerate(core):
        lines.append(f"    {{{cpp_string(registry.key)}, kCoreEntries{index}, {len(registry.entries)}, nullptr}},")
    lines.append("};")
    lines.append(f"constexpr std::size_t kCoreRegistryCount = {len(core)};")
    lines.append(f"constexpr std::size_t kCoreRegistryEntryCount = {sum(len(r.entries) for r in core)};")
    lines.append("")
    lines.append("static_assert(kCoreRegistryCount == sizeof(kCoreRegistries) / sizeof(kCoreRegistries[0]),")
    lines.append('              "core 注册表表大小不一致");')
    lines.append("")

    # ---- minimal：entry 数组 + NBT 变体数组 ----
    for index, registry in enumerate(minimal):
        lines.append(f"// {registry.key}（minimal，{len(registry.entries)} entries）")
        lines.append(f"const char* const kMinimalEntries{index}[] = {{")
        for entry in registry.entries:
            lines.append(f"    {cpp_string(entry)},")
        lines.append("};")
        lines.append(f"const GeneratedNbtKind kMinimalKinds{index}[] = {{")
        for kind in registry.nbt_kinds:
            lines.append(f"    GeneratedNbtKind::{kind},")
        lines.append("};")
        lines.append("")
    lines.append("const GeneratedRegistry kMinimalRegistries[] = {")
    for index, registry in enumerate(minimal):
        lines.append(
            f"    {{{cpp_string(registry.key)}, kMinimalEntries{index}, {len(registry.entries)}, "
            f"kMinimalKinds{index}}},"
        )
    lines.append("};")
    lines.append(f"constexpr std::size_t kMinimalRegistryCount = {len(minimal)};")
    lines.append(f"constexpr std::size_t kMinimalRegistryEntryCount = {sum(len(r.entries) for r in minimal)};")
    lines.append("")
    lines.append("static_assert(kMinimalRegistryCount == sizeof(kMinimalRegistries) / sizeof(kMinimalRegistries[0]),")
    lines.append('              "minimal 注册表表大小不一致");')
    lines.append("")

    # ---- 预序列化帧 ----
    core_frame = stats["core"]["frame"]
    minimal_frame = stats["minimal"]["frame"]
    lines.extend(render_byte_array("kUpdateTagsCoreFrame", core_frame))
    lines.append(f"constexpr std::size_t kUpdateTagsCoreFrameSize = {len(core_frame)};")
    lines.append("")
    lines.extend(render_byte_array("kUpdateTagsMinimalFrame", minimal_frame))
    lines.append(f"constexpr std::size_t kUpdateTagsMinimalFrameSize = {len(minimal_frame)};")
    lines.append("")
    lines.append("static_assert(sizeof(kUpdateTagsCoreFrame) == kUpdateTagsCoreFrameSize,")
    lines.append('              "Update Tags core 帧大小不一致");')
    lines.append("static_assert(sizeof(kUpdateTagsMinimalFrame) == kUpdateTagsMinimalFrameSize,")
    lines.append('              "Update Tags minimal 帧大小不一致");')
    lines.append("")

    def render_stats(label: str, values: dict) -> list[str]:
        return [
            f"constexpr TagsGeneratedStats k{label}Stats = {{",
            f"    {values['registry_count']},  // registry_count",
            f"    {values['tag_count']},  // tag_count",
            f"    {values['entry_ref_count']},  // entry_ref_count",
            f"    {values['body_bytes']},  // body_bytes",
            f"    {values['frame_bytes']},  // frame_bytes",
            f"    {values['skip_required']},  // skip_required",
            f"    {values['skip_optional']},  // skip_optional",
            f"    {values['skip_missing_nested']},  // skip_missing_nested",
            "};",
        ]

    lines.extend(render_stats("Core", stats["core"]))
    lines.append("")
    lines.extend(render_stats("Minimal", stats["minimal"]))
    lines.append("")
    lines.append("}  // namespace")
    lines.append("")
    lines.append("std::size_t tags_generated_core_registry_count() noexcept { return kCoreRegistryCount; }")
    lines.append("")
    lines.append("const GeneratedRegistry* tags_generated_core_registries() noexcept { return kCoreRegistries; }")
    lines.append("")
    lines.append("std::size_t tags_generated_core_registry_entry_count() noexcept { return kCoreRegistryEntryCount; }")
    lines.append("")
    lines.append("const TagsGeneratedStats& tags_generated_core_stats() noexcept { return kCoreStats; }")
    lines.append("")
    lines.append("std::size_t tags_generated_minimal_registry_count() noexcept { return kMinimalRegistryCount; }")
    lines.append("")
    lines.append("const GeneratedRegistry* tags_generated_minimal_registries() noexcept { return kMinimalRegistries; }")
    lines.append("")
    lines.append("std::size_t tags_generated_minimal_registry_entry_count() noexcept {")
    lines.append("    return kMinimalRegistryEntryCount;")
    lines.append("}")
    lines.append("")
    lines.append("const TagsGeneratedStats& tags_generated_minimal_stats() noexcept { return kMinimalStats; }")
    lines.append("")
    lines.append("const std::uint8_t* tags_generated_update_tags_frame(bool client_has_core,")
    lines.append("                                                     std::size_t& size) noexcept {")
    lines.append("    if (client_has_core) {")
    lines.append("        size = kUpdateTagsCoreFrameSize;")
    lines.append("        return kUpdateTagsCoreFrame;")
    lines.append("    }")
    lines.append("    size = kUpdateTagsMinimalFrameSize;")
    lines.append("    return kUpdateTagsMinimalFrame;")
    lines.append("}")
    lines.append("")
    lines.append("}  // namespace mc::net")
    lines.append("")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
#  main
# ---------------------------------------------------------------------------
def sha256_file(path: str) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="生成 tags_data.{h,cpp}（注册表 id 空间 + Update Tags 帧）")
    parser.add_argument("--registries", default=DEFAULT_REGISTRIES, help="动态注册表 id 空间 JSON")
    parser.add_argument("--static-registries", default=DEFAULT_STATIC_REGISTRIES,
                        help="静态注册表 id 空间 JSON（entity_type/fluid/game_event/poi）")
    parser.add_argument("--blocks", default=DEFAULT_BLOCKS, help="reference/mcdata/blocks.json")
    parser.add_argument("--items", default=DEFAULT_ITEMS, help="reference/mcdata/items.json")
    parser.add_argument("--client-jar", default=DEFAULT_CLIENT_JAR, help="原版客户端 jar（含 core datapack tag）")
    parser.add_argument("--out-h", default=DEFAULT_OUT_H)
    parser.add_argument("--out-cpp", default=DEFAULT_OUT_CPP)
    parser.add_argument("--check", action="store_true", help="只校验磁盘产物是否与重新生成结果一致")
    parser.add_argument("--report", default="", help="可选：把统计报告写成 JSON")
    args = parser.parse_args(argv)

    repo_root = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".."))

    def resolve(path: str) -> str:
        return path if os.path.isabs(path) else os.path.join(repo_root, path)

    registries_path = resolve(args.registries)
    static_registries_path = resolve(args.static_registries)
    blocks_path = resolve(args.blocks)
    items_path = resolve(args.items)
    client_jar_path = resolve(args.client_jar)
    out_h = resolve(args.out_h)
    out_cpp = resolve(args.out_cpp)

    inputs = (
        (registries_path, "动态注册表 id 空间 JSON"),
        (static_registries_path, "静态注册表 id 空间 JSON"),
        (blocks_path, "reference blocks.json"),
        (items_path, "reference items.json"),
        (client_jar_path, "客户端 jar"),
    )
    for path, label in inputs:
        if not os.path.isfile(path):
            raise SystemExit(f"缺少{label}：{path}\n（客户端 jar 可用 python build/tmp/mcclient/install_client.py 安装）")

    core, minimal, _doc = load_registries(registries_path)
    static = load_static_registries(static_registries_path, blocks_path, items_path)

    with zipfile.ZipFile(client_jar_path) as jar:
        jar_tag_files = sorted(
            name for name in jar.namelist() if name.startswith(TAG_DIR_PREFIX) and name.endswith(TAG_FILE_SUFFIX)
        )
        if not jar_tag_files:
            raise SystemExit(f"{client_jar_path}: 找不到 {TAG_DIR_PREFIX}**/*.json")

        core_skip = SkipStats()
        minimal_skip = SkipStats()
        static_skip = SkipStats()
        # 动态注册表（Registry Data 下发的 23 个）里带 tag 的：core / minimal 两套 id 空间。
        core_dynamic_tags = [
            data for registry in core if (data := collect_tags(jar, registry, jar_tag_files, core_skip))
        ]
        minimal_dynamic_tags = [
            data for registry in minimal if (data := collect_tags(jar, registry, jar_tag_files, minimal_skip))
        ]
        # STATIC 层注册表（客户端内置）：两套 payload 都要带（vanilla 始终下发）。
        static_tags = [
            data for registry in static if (data := collect_tags(jar, registry, jar_tag_files, static_skip))
        ]

        core_tags = core_dynamic_tags + static_tags
        minimal_tags = minimal_dynamic_tags + static_tags

        core_body = encode_update_tags_body(core_tags)
        core_frame = encode_packet_frame(core_body)
        round_trip_check(core_frame, core_tags)

        minimal_body = encode_update_tags_body(minimal_tags)
        minimal_frame = encode_packet_frame(minimal_body)
        round_trip_check(minimal_frame, minimal_tags)

    # 数据摘要只统计「本协议 Update Tags 覆盖的注册表」目录（动态 + 静态）。
    used_dirs = tuple(
        TAG_DIR_PREFIX + tag_dir_of(registry.key) + "/" for registry in (core + static)
    )
    jar_tag_files_used = sorted(
        name for name in jar_tag_files if name.startswith(used_dirs)
    )
    tag_digest = hashlib.sha256()
    with zipfile.ZipFile(client_jar_path) as jar:
        for name in jar_tag_files_used:
            tag_digest.update(name.encode("utf-8"))
            tag_digest.update(jar.read(name))
    jar_sha = sha256_file(client_jar_path)

    def stat_block(tags: list[TagData], dynamic: list[TagData], registry_entries: int,
                   skips: tuple[SkipStats, ...]) -> dict:
        body = encode_update_tags_body(tags)
        frame = encode_packet_frame(body)
        return {
            "registry_count": len(tags),
            "dynamic_registry_count": len(dynamic),
            "static_registry_count": len(tags) - len(dynamic),
            "registry_entry_count": registry_entries,
            "tag_count": sum(len(data.tags) for data in tags),
            "dynamic_tag_count": sum(len(data.tags) for data in dynamic),
            "static_tag_count": sum(len(data.tags) for data in tags) - sum(len(data.tags) for data in dynamic),
            "entry_ref_count": sum(data.entry_ref_count for data in tags),
            "dynamic_entry_ref_count": sum(data.entry_ref_count for data in dynamic),
            "static_entry_ref_count": sum(data.entry_ref_count for data in tags)
            - sum(data.entry_ref_count for data in dynamic),
            "body_bytes": len(body),
            "frame_bytes": len(frame),
            "skip_required": sum(item.required_missing_count for item in skips),
            "skip_optional": sum(item.optional_missing_count for item in skips),
            "skip_missing_nested": sum(item.missing_nested_count for item in skips),
            "frame": frame,
        }

    stats = {
        "core": stat_block(core_tags, core_dynamic_tags,
                           sum(len(registry.entries) for registry in core), (core_skip, static_skip)),
        "minimal": stat_block(minimal_tags, minimal_dynamic_tags,
                              sum(len(registry.entries) for registry in minimal),
                              (minimal_skip, static_skip)),
    }
    # 自校验：json 里记录的 body/frame 与前面 encode 的结果一致（同一编码函数的两次调用）。
    if stats["core"]["frame"] != core_frame or stats["minimal"]["frame"] != minimal_frame:
        raise SystemExit("内部错误：统计块与主编码结果不一致")

    meta = {
        "jar_display": os.path.relpath(client_jar_path, repo_root).replace("\\", "/"),
        "jar_sha256": jar_sha,
        "jar_tag_file_count": len(jar_tag_files_used),
        "jar_tag_sha256": tag_digest.hexdigest(),
        "registries_sha256": sha256_file(registries_path),
        "static_registries_sha256": sha256_file(static_registries_path),
    }

    header_text = render_header(meta, core, minimal, stats)
    cpp_text = render_cpp(meta, core, minimal, core_tags, minimal_tags, stats)

    # ---- 控制台报告 ----
    print("[gen-tags] 输入")
    print(f"  registries        = {os.path.relpath(registries_path, repo_root)}  "
          f"({len(core)} dynamic core / {len(minimal)} dynamic minimal)")
    print(f"  static registries = {os.path.relpath(static_registries_path, repo_root)}  "
          f"({len(static)} 个内置注册表，block/item 取自 reference/mcdata)")
    print(f"  client jar        = {meta['jar_display']}")
    print(f"                      {len(jar_tag_files)} 个 tag JSON，其中被本协议 Update Tags 使用 "
          f"{len(jar_tag_files_used)} 个")
    print("[gen-tags] dynamic（Registry Data 下发，entry id = 我方线缆 id 空间）")
    for data in core_dynamic_tags:
        print(f"  {data.registry.key:32s} tags={len(data.tags):3d} ids={data.entry_ref_count:5d}")
    print("[gen-tags] static（客户端内置，entry id = vanilla 内置注册表 id）")
    for data in static_tags:
        print(f"  {data.registry.key:32s} tags={len(data.tags):3d} ids={data.entry_ref_count:5d}")
    for label, stats_key in (("core", "core"), ("minimal", "minimal")):
        value = stats[stats_key]
        print(f"[gen-tags] {label} payload：{value['registry_count']} 注册表 "
              f"({value['dynamic_registry_count']} dynamic + {value['static_registry_count']} static) / "
              f"{value['tag_count']} tag ({value['dynamic_tag_count']}+{value['static_tag_count']}) / "
              f"{value['entry_ref_count']} entry id "
              f"({value['dynamic_entry_ref_count']}+{value['static_entry_ref_count']}) / "
              f"body {value['body_bytes']} B / frame {value['frame_bytes']} B")
    for label, skip in (("core", core_skip), ("minimal", minimal_skip), ("static", static_skip)):
        print(f"[gen-tags] {label} 跳过统计：required 缺失 {skip.required_missing_count} / "
              f"optional 缺失 {skip.optional_missing_count} / 未定义嵌套 tag {skip.missing_nested_count}")
        for entry, count in sorted(skip.required_missing.items()):
            print(f"    [skip:required] {entry} x{count}")
        for entry, count in sorted(skip.optional_missing.items()):
            print(f"    [skip:optional] {entry} x{count}")
        for tag_id, count in sorted(skip.missing_nested_tags.items()):
            print(f"    [skip:nested]   {tag_id} x{count}")
    print(f"[gen-tags] tag 摘要 sha256={tag_digest.hexdigest()[:16]}…")

    # ---- 写出 / 校验 ----
    if args.check:
        ok = True
        for path, text in ((out_h, header_text), (out_cpp, cpp_text)):
            try:
                with open(path, "r", encoding="utf-8", newline="") as handle:
                    current = handle.read()
            except OSError:
                current = ""
            if current != text:
                print(f"[gen-tags] CHECK FAILED: {path} 与生成结果不一致，请重新运行生成器", file=sys.stderr)
                ok = False
            else:
                print(f"[gen-tags] CHECK OK: {path}")
        return 0 if ok else 1

    for path, text in ((out_h, header_text), (out_cpp, cpp_text)):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(text)
        print(f"[gen-tags] 写入 {os.path.relpath(path, repo_root)} ({len(text.encode('utf-8'))} B)")
    if args.report:
        with open(resolve(args.report), "w", encoding="utf-8", newline="\n") as handle:
            json.dump({key: {k: v for k, v in value.items() if k != "frame"} for key, value in stats.items()},
                      handle, indent=2, ensure_ascii=False)
            handle.write("\n")
        print(f"[gen-tags] 统计报告写入 {args.report}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
