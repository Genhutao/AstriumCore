#!/usr/bin/env python3
# ============================================================================
#  gen-vanilla-recipes.py —— 从 1.21.11 原版 jar 导出全部配方（权威数据，不猜）
#
#  产物（全部可重复生成，逐字节稳定）：
#    1) reference/mcdata/recipes/*.json        1470 个原版配方 JSON（与 jar 内逐字节一致）
#    2) reference/mcdata/recipes.bin           单块数据（zlib 压缩的条目流，供构建 embed）
#    3) native/gen/vanilla_recipes_blob.cpp    C++ 字节数组（CMake 自动纳入 bridge 构建）
#
#  blob 格式（解压后，小端；宿主 mc_datapack_recipes_load_vanilla 一次读入）：
#    u32 magic = 0x4D435242 ("MCRB")
#    u32 count
#    重复 count 次：
#      u32 name_len + name(ASCII 相对路径 data/minecraft/recipe/<x>.json)
#      u32 json_len + json(原始 UTF-8 字节)
#
#  数据源优先客户端 jar（build/tmp/mcclient/.../1.21.11.jar），其次服务端
#  paper-1.21.11.jar；两者 data/minecraft/recipe/*.json 数量一致（1470）。
#
#  用法：python tools/codegen/gen-vanilla-recipes.py [--jar <路径>] [--expect 1470]
# ============================================================================
import argparse
import os
import struct
import sys
import zipfile
import zlib

MAGIC = 0x4D435242  # "MCRB"
RECIPE_PREFIX = "data/minecraft/recipe/"
RECIPE_SUFFIX = ".json"
EXPECTED = 1470

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
JAR_CANDIDATES = [
    os.path.join(REPO, "build", "tmp", "mcclient", "install", "versions", "1.21.11", "1.21.11.jar"),
    os.path.join(REPO, "_testserver", "versions", "1.21.11", "paper-1.21.11.jar"),
]
OUT_JSON_DIR = os.path.join(REPO, "reference", "mcdata", "recipes")
OUT_BLOB = os.path.join(REPO, "reference", "mcdata", "recipes.bin")
OUT_CPP = os.path.join(REPO, "native", "gen", "vanilla_recipes_blob.cpp")


def find_jar(explicit):
    if explicit:
        if not os.path.isfile(explicit):
            raise SystemExit("jar 不存在: " + explicit)
        return explicit
    for candidate in JAR_CANDIDATES:
        if os.path.isfile(candidate):
            return candidate
    raise SystemExit("找不到 1.21.11 jar；候选路径都不存在: " + str(JAR_CANDIDATES))


def collect_entries(jar):
    with zipfile.ZipFile(jar) as z:
        names = sorted(
            n for n in z.namelist()
            if n.startswith(RECIPE_PREFIX) and n.endswith(RECIPE_SUFFIX)
        )
        if not names:
            raise SystemExit("jar 内没有 " + RECIPE_PREFIX + "*.json: " + jar)
        entries = []
        for name in names:
            rel = name[len(RECIPE_PREFIX):-len(RECIPE_SUFFIX)]
            if not rel or "/" in rel:
                raise SystemExit("非扁平配方路径（本导出器只接受 data/minecraft/recipe/<x>.json）: " + name)
            entries.append((name, z.read(name)))
        return entries


def export_json(entries):
    os.makedirs(OUT_JSON_DIR, exist_ok=True)
    # 目录完全由本脚本拥有：先清掉旧 *.json，保证「文件数 == 1470」不是历史残留。
    for old in os.listdir(OUT_JSON_DIR):
        if old.endswith(RECIPE_SUFFIX):
            os.remove(os.path.join(OUT_JSON_DIR, old))
    for name, data in entries:
        path = os.path.join(OUT_JSON_DIR, os.path.basename(name))
        with open(path, "wb") as f:
            f.write(data)
    files = [f for f in os.listdir(OUT_JSON_DIR) if f.endswith(RECIPE_SUFFIX)]
    if len(files) != len(entries):
        raise SystemExit("导出文件数不符: %d != %d" % (len(files), len(entries)))
    return files


def build_blob(entries):
    buf = bytearray()
    buf += struct.pack("<II", MAGIC, len(entries))
    for name, data in entries:
        name_bytes = name.encode("ascii")
        buf += struct.pack("<I", len(name_bytes))
        buf += name_bytes
        buf += struct.pack("<I", len(data))
        buf += data
    plain = bytes(buf)
    return plain, zlib.compress(plain, 9)


def write_cpp(compressed, plain):
    out_dir = os.path.dirname(OUT_CPP)
    os.makedirs(out_dir, exist_ok=True)
    lines = []
    lines.append("// ============================================================================")
    lines.append("//  本文件由 tools/codegen/gen-vanilla-recipes.py 生成，请勿手改。")
    lines.append("//  数据源：1.21.11 原版 jar 的 data/minecraft/recipe/*.json（逐字节导出）。")
    lines.append("//  内容：zlib 压缩的条目流（magic/count/name/json），宿主启动时一次解压解析。")
    lines.append("//  重新生成：python tools/codegen/gen-vanilla-recipes.py")
    lines.append("// ============================================================================")
    lines.append("")
    lines.append("extern const unsigned long long kVanillaRecipesPlainBytes = %dull;" % len(plain))
    lines.append("extern const unsigned long long kVanillaRecipesDeflateBytes = %dull;"
                 % len(compressed))
    lines.append("")
    lines.append("extern const unsigned char kVanillaRecipesDeflate[%d] = {" % len(compressed))
    row = []
    for i, value in enumerate(compressed):
        row.append("0x%02x," % value)
        if (i + 1) % 16 == 0:
            lines.append("    " + "".join(row))
            row = []
    if row:
        lines.append("    " + "".join(row))
    lines.append("};")
    lines.append("")
    with open(OUT_CPP, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--jar", default=None, help="原版 jar 路径（默认自动选客户端/服务端 jar）")
    parser.add_argument("--expect", type=int, default=EXPECTED, help="期望配方数量（默认 1470）")
    args = parser.parse_args()

    jar = find_jar(args.jar)
    entries = collect_entries(jar)
    count = len(entries)
    if count != args.expect:
        raise SystemExit("配方数量不符: %d != 期望 %d（拒绝导出错误数据）" % (count, args.expect))

    files = export_json(entries)
    plain, compressed = build_blob(entries)
    with open(OUT_BLOB, "wb") as f:
        f.write(compressed)
    write_cpp(compressed, plain)

    # 判据：两个关键配方必须在（且顺序无关）
    names = [os.path.basename(n) for n, _ in entries]
    for required in ("crafting_table.json", "stick.json"):
        if required not in names:
            raise SystemExit("缺少关键配方: " + required)

    print("[recipes-gen] jar      = %s" % jar)
    print("[recipes-gen] files    = %d -> %s" % (len(files), os.path.relpath(OUT_JSON_DIR, REPO)))
    print("[recipes-gen] blob     = %d B (plain %d B, ratio %.2fx) -> %s"
          % (len(compressed), len(plain), len(plain) / float(len(compressed)),
             os.path.relpath(OUT_BLOB, REPO)))
    print("[recipes-gen] cpp      = %d B -> %s"
          % (os.path.getsize(OUT_CPP), os.path.relpath(OUT_CPP, REPO)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
