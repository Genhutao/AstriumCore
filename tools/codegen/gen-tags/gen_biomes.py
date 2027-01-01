#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# ============================================================================
#  tools/codegen/gen-tags/gen_biomes.py —— 从客户端 jar 导出生物群系定义
#                                           -> reference/mcdata/biomes.json
#
#  为什么需要这个生成器
#  --------------------
#  Configuration 阶段必须发 `minecraft:worldgen/biome` 注册表（协议 774），
#  区块包的 Biomes 段又用 **该注册表的线缆 id** 指代群系。之前 chunk_packet
#  里硬编码 plains=1、注册表只发 4 个群系 —— 真实存档里出现别的群系时，客户端
#  会显示 plains（插件看到真实值、客户端显示假值）。要让两边一致，必须：
#    1) 注册表发**全部**群系（65 个 vanilla 群系）；
#    2) 每个群系在无 core pack 时发**真实 NBT**（气候 + 特殊效果）。
#
#  数据来源（不是猜的）
#  --------------------
#  客户端 jar 内的原版 core datapack：
#    data/minecraft/worldgen/biome/<name>.json   （65 个文件，每个群系一个）
#  字段与 1.21.11 服务端反汇编的 Biome 网络 codec 一一对应
#  （paper-1.21.11.jar，Mojang 映射）：
#    Biome.NETWORK_CODEC = RecordCodecBuilder.create(group(
#        ClimateSettings.CODEC.forGetter(codec -> codec.climateSettings),
#        EnvironmentAttributeMap.NETWORK_CODEC.optionalFieldOf("attributes", EMPTY),
#        BiomeSpecialEffects.CODEC.fieldOf("effects")));
#    ClimateSettings = { has_precipitation(BOOL, 必填) /
#                        temperature(FLOAT, 必填) /
#                        temperature_modifier(可选, 默认 none) /
#                        downfall(FLOAT, 必填) }
#    BiomeSpecialEffects = { water_color(STRING_RGB_COLOR, 必填) /
#                            foliage_color / dry_foliage_color / grass_color /
#                            grass_color_modifier(可选) }
#
#  本产物只导出**网络 NBT 需要**的字段（其余 generation/spawn/attributes 字段
#  不随网络同步，客户端在 core pack 缺失时也不需要）。attributes 在 1.21.11
#  是可选字段（缺省 = EMPTY），本产物不导出（渲染用默认属性值）。
#
#  确定性
#  ------
#  输出按群系名排序、浮点保留 JSON 原始十进制（Python repr 最短往返）、
#  两次运行逐字节一致；--check 校验磁盘产物是否与重新生成结果一致。
#
#  用法
#  ----
#    python tools/codegen/gen-tags/gen_biomes.py
#    python tools/codegen/gen-tags/gen_biomes.py --check
#    python tools/codegen/gen-tags/gen_biomes.py --client-jar <path>
# ============================================================================
"""从客户端 jar 导出 65 个 vanilla 群系的网络 NBT 字段 -> reference/mcdata/biomes.json。"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
import zipfile
from collections import Counter

# 与 config_state.h / packet.h 保持一致的协议常量。
PROTOCOL_VERSION = 774
MINECRAFT_VERSION = "1.21.11"

BIOME_DIR = "data/minecraft/worldgen/biome/"
BIOME_SUFFIX = ".json"
EXPECTED_BIOME_COUNT = 65

DEFAULT_CLIENT_JAR = os.path.join(
    "build", "tmp", "mcclient", "install", "versions", MINECRAFT_VERSION,
    MINECRAFT_VERSION + ".jar"
)
DEFAULT_OUT = os.path.join("reference", "mcdata", "biomes.json")

# 特殊效果里**会随网络同步**的字段（顺序即本产物内的字段顺序）。
#   BiomeSpecialEffects.CODEC = { water_color(必填), foliage_color?, dry_foliage_color?,
#                                 grass_color?, grass_color_modifier? }
EFFECT_STRING_FIELDS = (
    "water_color",
    "foliage_color",
    "dry_foliage_color",
    "grass_color",
)
# STRING_RGB_COLOR = "#RRGGBB"（ExtraCodecs.STRING_RGB_COLOR）。
RGB_RE = re.compile(r"^#[0-9a-f]{6}$")
# BiomeSpecialEffects$GrassColorModifier.CODEC 的取值（枚举序列化为字符串）。
GRASS_COLOR_MODIFIERS = ("none", "swamp", "dark_forest")
# Biome$TemperatureModifier.CODEC 的取值（1.21.11 只有 frozen / none）。
TEMPERATURE_MODIFIERS = ("frozen",)


def sha256_file(path: str) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def fail(message: str) -> "NoReturn":  # type: ignore[name-defined]
    raise SystemExit("[gen-biomes] " + message)


def read_number(value: object, field: str, biome: str) -> float:
    """JSON 数值 -> float；int 也接受（转 float，输出保留十进制）。"""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        fail(f"{biome}: {field} 必须是数值（实际 {value!r}）")
    return float(value)


def read_effects(raw: object, biome: str) -> dict[str, str]:
    if not isinstance(raw, dict):
        fail(f"{biome}: effects 必须是 object（实际 {raw!r}）")
    effects: dict[str, str] = {}
    unknown = sorted(set(raw) - set(EFFECT_STRING_FIELDS) - {"grass_color_modifier"})
    if unknown:
        # 允许存在 mood_sound / ambient_sound / music 等客户端音效字段（不随网络 NBT
        # 同步，忽略即可），但这里仍要区分"未知的字符串字段"和已知忽略项。
        ignored = {
            "mood_sound", "additions_sound", "ambient_sound", "music",
            "particle", "sky_color", "fog_color",
        }
        surprise = [key for key in unknown if key not in ignored]
        if surprise:
            fail(f"{biome}: effects 里有未识别字段 {surprise}（需要更新本生成器）")
    for field in EFFECT_STRING_FIELDS:
        if field not in raw:
            continue
        value = raw[field]
        if not isinstance(value, str) or not RGB_RE.match(value):
            fail(f"{biome}: effects.{field} 必须是 '#RRGGBB'（实际 {value!r}）")
        effects[field] = value
    modifier = raw.get("grass_color_modifier")
    if modifier is not None:
        if not isinstance(modifier, str) or modifier not in GRASS_COLOR_MODIFIERS:
            fail(f"{biome}: effects.grass_color_modifier 非法（{modifier!r}）")
        if modifier != "none":
            effects["grass_color_modifier"] = modifier
    if "water_color" not in effects:
        # BiomeSpecialEffects.CODEC 里 water_color 是 fieldOf（必填）。
        fail(f"{biome}: effects.water_color 必填（present={raw.get('water_color')!r}）")
    return effects


def export_biome(name: str, doc: object) -> dict:
    if not isinstance(doc, dict):
        fail(f"{name}: 根必须是 object（实际 {type(doc).__name__}）")
    has_precipitation = doc.get("has_precipitation")
    if not isinstance(has_precipitation, bool):
        # 1.21.11 起用布尔 has_precipitation（旧的 precipitation 枚举已移除）。
        fail(f"{name}: has_precipitation 必须是 bool（实际 {has_precipitation!r}）")
    temperature = read_number(doc.get("temperature"), "temperature", name)
    downfall = read_number(doc.get("downfall"), "downfall", name)
    modifier = doc.get("temperature_modifier")
    if modifier is not None:
        if not isinstance(modifier, str) or modifier not in TEMPERATURE_MODIFIERS:
            fail(f"{name}: temperature_modifier 非法（{modifier!r}）")
    return {
        "name": name,
        "key": "minecraft:" + name,
        "has_precipitation": has_precipitation,
        "temperature": temperature,
        "temperature_modifier": modifier,
        "downfall": downfall,
        "effects": read_effects(doc.get("effects"), name),
    }


def build_document(client_jar: str) -> dict:
    with zipfile.ZipFile(client_jar) as jar:
        names = sorted(
            entry[len(BIOME_DIR):-len(BIOME_SUFFIX)]
            for entry in jar.namelist()
            if entry.startswith(BIOME_DIR) and entry.endswith(BIOME_SUFFIX)
        )
        if len(names) != EXPECTED_BIOME_COUNT:
            fail(
                f"{client_jar}: 群系 JSON 数量 {len(names)} != 期望的 {EXPECTED_BIOME_COUNT}"
            )
        biomes = []
        for name in names:
            path = BIOME_DIR + name + BIOME_SUFFIX
            try:
                raw = jar.read(path)
            except KeyError:  # pragma: no cover - names 来自同一 namelist
                fail(f"{client_jar}: 缺少 {path}")
            try:
                doc = json.loads(raw.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError) as exc:
                fail(f"{path}: JSON 解析失败：{exc}")
            biomes.append(export_biome(name, doc))

    # 自校验：名字唯一、效果字段覆盖情况可解释。
    if len({biome["name"] for biome in biomes}) != len(biomes):
        fail("群系名重复")
    try:
        source = os.path.relpath(client_jar)
    except ValueError:  # local client cache can live on another Windows volume
        source = os.path.basename(client_jar)
    return {
        "source": source.replace("\\", "/"),
        "jarSha256": sha256_file(client_jar),
        "minecraftVersion": MINECRAFT_VERSION,
        "protocol": PROTOCOL_VERSION,
        "count": len(biomes),
        "note": (
            "字段 = Biome.NETWORK_CODEC 需要的最小集合：ClimateSettings"
            "(has_precipitation/temperature/temperature_modifier/downfall) + "
            "BiomeSpecialEffects(effects)。attributes 是可选字段（缺省 EMPTY），"
            "generation/spawn 字段不随网络同步，均不导出。"
        ),
        "biomes": biomes,
    }


def render_json(document: dict) -> str:
    # 顶层字段顺序固定；biomes 已按名字排序；ensure_ascii=False 保留 key 原样（本产物全 ASCII）。
    ordered = {
        "source": document["source"],
        "jarSha256": document["jarSha256"],
        "minecraftVersion": document["minecraftVersion"],
        "protocol": document["protocol"],
        "count": document["count"],
        "note": document["note"],
        "biomes": document["biomes"],
    }
    text = json.dumps(ordered, indent=2, ensure_ascii=False, allow_nan=False)
    return text + "\n"


def render_native(document: dict) -> str:
    """Generate only the gameplay fields used by temperature and precipitation."""
    lines = [
        "// Generated by tools/codegen/gen-tags/gen_biomes.py --native.",
        f"// Java {MINECRAFT_VERSION}, protocol {PROTOCOL_VERSION}, source SHA-256 {document['jarSha256']}",
        "#pragma once", "", "#include <array>", "#include <string_view>", "",
        "namespace mc::climate {",
        "struct Biome {",
        "    std::string_view key;",
        "    float base, downfall;",
        "    bool precipitation, frozen;",
        "};",
        f"inline constexpr std::array<Biome,{len(document['biomes'])}> biomes{{{{",
    ]
    for row in document['biomes']:
        if not re.fullmatch(r'minecraft:[a-z_]+', row['key']):
            fail("unexpected biome key")
        rain = str(row['has_precipitation']).lower()
        frozen = str(row['temperature_modifier'] == 'frozen').lower()
        lines.append(f'    {{"{row["key"]}", {row["temperature"]}f, {row["downfall"]}f, {rain}, {frozen}}},')
    lines.extend(["}};", "} // namespace mc::climate", ""])
    return "\n".join(lines)


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="从客户端 jar 导出群系定义")
    parser.add_argument("--client-jar", default=DEFAULT_CLIENT_JAR, help="原版客户端 jar")
    parser.add_argument("--out", help="输出文件。默认按产物类型选择路径")
    parser.add_argument("--native", action="store_true", help="导出 native/gen/biome_climate.gen.h")
    parser.add_argument("--check", action="store_true", help="只校验磁盘产物是否与重新生成结果一致")
    args = parser.parse_args(argv)

    repo_root = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                             "..", "..", ".."))

    def resolve(path: str) -> str:
        return path if os.path.isabs(path) else os.path.join(repo_root, path)

    client_jar = resolve(args.client_jar)
    out_path = resolve(args.out or ("native/gen/biome_climate.gen.h" if args.native else DEFAULT_OUT))
    if not os.path.isfile(client_jar):
        fail(f"缺少客户端 jar：{client_jar}\n（可用 python build/tmp/mcclient/install_client.py 安装）")

    document = build_document(client_jar)
    text = render_native(document) if args.native else render_json(document)

    # 控制台报告（含字段覆盖统计，便于发现 jar 数据变化）。
    print("[gen-biomes] 输入")
    print(f"  client jar = {document['source']}")
    print(f"               sha256={document['jarSha256'][:16]}… "
          f"protocol={PROTOCOL_VERSION} minecraft={MINECRAFT_VERSION}")
    print(f"[gen-biomes] 导出 {len(document['biomes'])} 个群系")
    modifiers = Counter(
        biome["temperature_modifier"] for biome in document["biomes"]
    )
    effect_counts = Counter(
        field for biome in document["biomes"] for field in biome["effects"]
    )
    print(f"  temperature_modifier: " +
          ", ".join(f"{key or '(none)'}={value}" for key, value in sorted(modifiers.items(),
                                                                         key=lambda item: item[0] or "")))
    print(f"  effects 字段: " + ", ".join(f"{key}={value}" for key, value in sorted(effect_counts.items())))

    if args.check:
        try:
            with open(out_path, "r", encoding="utf-8", newline="") as handle:
                current = handle.read()
        except OSError:
            current = ""
        if current != text:
            print(f"[gen-biomes] CHECK FAILED: {os.path.relpath(out_path, repo_root)} "
                  f"与生成结果不一致，请重新运行生成器", file=sys.stderr)
            return 1
        print(f"[gen-biomes] CHECK OK: {os.path.relpath(out_path, repo_root)}")
        return 0

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(text)
    print(f"[gen-biomes] 写入 {os.path.relpath(out_path, repo_root)} ({len(text.encode('utf-8'))} B)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
