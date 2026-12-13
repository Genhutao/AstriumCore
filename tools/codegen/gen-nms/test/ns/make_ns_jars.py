#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""P2-03 端到端 fixture 打包：intermediary / SRG 命名的模组 jar。

编译两个 fixture 模组并把它们打进真实 Fabric 模组布局（fabric.mod.json + mixin 配置 + class）：

  * nsmod.jar  : 引用 net.minecraft.class_328（intermediary 命名）+ 对同名目标的 mixin
  * srgmod.jar : 引用 net.minecraft.src.C_328_（SRG 命名），无 mixin

用法（仓库根目录）：
    python tools/codegen/gen-nms/test/ns/make_ns_jars.py
"""
import io
import os
import shutil
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
GEN = os.path.abspath(os.path.join(HERE, "..", ".."))
REPO = os.path.abspath(os.path.join(GEN, "..", "..", ".."))
BUILD = os.path.join(GEN, "build", "tmp", "ns-e2e")
SRC = os.path.join(HERE, "src")
SRC_SRG = os.path.join(HERE, "src-srg")
SRC_STUBS = os.path.join(HERE, "src-stubs")
SRC_API = os.path.join(HERE, "src-api")
SRC_DUMP = os.path.join(HERE, "dump")
RT_CLASSES = os.path.join(REPO, "java", "rt", "build", "classes")
INTER_CLASSES = os.path.join(GEN, "classes-real-intermediary")
SRG_CLASSES = os.path.join(GEN, "classes-real-srg")

FABRIC_MOD_JSON = """{
  "schemaVersion": 1,
  "id": "%(id)s",
  "version": "1.0.0",
  "name": "%(name)s",
  "description": "P2-03 namespace fixture (%(ns)s names)",
  "environment": "*",
  "entrypoints": {"main": ["%(entry)s"]},
  "mixins": %(mixins)s,
  "depends": {"fabricloader": ">=0.15.0", "minecraft": "~1.21.11"}
}
"""


def javac(sources, out_dir, classpath):
    os.makedirs(out_dir, exist_ok=True)
    cp = ";".join(classpath)
    args = ["javac", "-J-Duser.language=en", "-J-Duser.country=US", "-encoding", "UTF-8",
            "-proc:none", "-nowarn", "-cp", cp, "-d", out_dir] + sources
    proc = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if proc.returncode != 0:
        print(proc.stdout.decode("utf-8", "replace"))
        raise SystemExit("javac failed for %s" % out_dir)
    return proc.stdout.decode("utf-8", "replace")


def collect_java(root):
    out = []
    for dirpath, _dirnames, filenames in os.walk(root):
        for name in sorted(filenames):
            if name.endswith(".java"):
                out.append(os.path.join(dirpath, name))
    return out


def run(cmd, what):
    proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    out = proc.stdout.decode("utf-8", "replace")
    if proc.returncode != 0:
        print(out)
        raise SystemExit("%s failed (exit %d)" % (what, proc.returncode))
    return out


def find_asm():
    for dirpath, _dirnames, _filenames in os.walk(os.path.join(REPO, "_testserver", "libraries")):
        pass
    for root, _dirnames, filenames in os.walk(os.path.join(REPO, "_testserver", "libraries", "org", "ow2", "asm")):
        for name in filenames:
            if name.startswith("asm-") and name.endswith(".jar") and "tree" not in name:
                return os.path.join(root, name)
    raise SystemExit("ASM jar not found under _testserver/libraries/org/ow2/asm")


def collect_classes(root, exclude_prefix=None):
    out = []
    for dirpath, _dirnames, filenames in os.walk(root):
        for name in sorted(filenames):
            if name.endswith(".class"):
                full = os.path.join(dirpath, name)
                arc = os.path.relpath(full, root).replace(os.sep, "/")
                if exclude_prefix is not None and arc.startswith(exclude_prefix):
                    continue
                out.append((arc, full))
    return out


def write_jar(path, entries):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as zf:
        for arc, payload in entries:
            if isinstance(payload, bytes):
                zf.writestr(arc, payload)
            else:
                zf.write(payload, arc)


def main():
    for required, what in ((RT_CLASSES, "java/rt/build/classes (run scripts/build-java-rt.ps1)"),
                           (INTER_CLASSES, "classes-real-intermediary (run build-ns-classes.ps1)"),
                           (SRG_CLASSES, "classes-real-srg (run build-ns-classes.ps1)")):
        if not os.path.isdir(required):
            raise SystemExit("missing %s: %s" % (what, required))

    if os.path.isdir(BUILD):
        shutil.rmtree(BUILD)
    os.makedirs(BUILD)

    # ---- nsmod (intermediary) -------------------------------------------------
    inter_src = collect_java(SRC)
    inter_out = os.path.join(BUILD, "nsmod-classes")
    stubs_out = os.path.join(BUILD, "stubs-classes")
    javac(collect_java(SRC_STUBS), stubs_out, [RT_CLASSES])
    javac(inter_src, inter_out, [RT_CLASSES, stubs_out, INTER_CLASSES])
    mixins_json = """{
  "required": true,
  "package": "com.example.nsmod.mixin",
  "compatibilityLevel": "JAVA_21",
  "mixins": ["MixinTreeNodePositionIntermediary"],
  "injectors": {"defaultRequire": 1}
}
"""
    entries = collect_classes(inter_out, exclude_prefix="net/fabricmc/")
    entries.append(("fabric.mod.json", (FABRIC_MOD_JSON % {
        "id": "nsmod", "name": "NS Mod", "ns": "intermediary",
        "entry": "com.example.nsmod.NsMod", "mixins": '["nsmod.mixins.json"]',
    }).encode("utf-8")))
    entries.append(("nsmod.mixins.json", mixins_json.encode("utf-8")))
    inter_dir = os.path.join(BUILD, "scenario-intermediary")
    write_jar(os.path.join(inter_dir, "nsmod.jar"), entries)

    # ---- apimod (Fabric API 最小面, P2-02) -------------------------------------
    asm = find_asm()
    dump_out = os.path.join(BUILD, "dump-classes")
    run(["javac", "-J-Duser.language=en", "-encoding", "UTF-8", "-proc:none",
         "-cp", ";".join([RT_CLASSES, asm, stubs_out]), "-d", dump_out,
         os.path.join(SRC_DUMP, "com", "mcchajian", "rt", "mod", "DumpFabricApi.java")],
        "javac dump")
    api_dir = os.path.join(BUILD, "fabric-api-dump")
    run(["java", "-cp", ";".join([RT_CLASSES, dump_out, asm]),
         "com.mcchajian.rt.mod.DumpFabricApi", api_dir], "dump Fabric API classes")
    api_out = os.path.join(BUILD, "apimod-classes")
    # 编译期还需要 1.21.5 真实 intermediary client jar：Fabric API 发行 jar 的描述符引用的是
    # 1.21.5 的 real intermediary 名（class_2960 等），本仓库的 1.21.11 派生树 id 与它不同
    # （版本差异，见交付记录）。fixture 只用两边名字都稳定的 MinecraftServer / class_2248。
    real_intermediary_jar = ("E:/MC/PCL/.minecraft/versions/1.21.5-Fabric_0.16.13/"
                             ".fabric/remappedJars/minecraft-1.21.5-0.16.13/client-intermediary.jar")
    compile_cp = [RT_CLASSES, stubs_out, api_dir]
    if os.path.isfile(real_intermediary_jar):
        compile_cp.append(real_intermediary_jar)
    javac(collect_java(SRC_API), api_out, compile_cp)
    entries = collect_classes(api_out, exclude_prefix="net/fabricmc/")
    entries.append(("fabric.mod.json", (FABRIC_MOD_JSON % {
        "id": "apimod", "name": "API Mod", "ns": "intermediary",
        "entry": "com.example.apimod.ApiMod", "mixins": "[]",
    }).encode("utf-8")))
    write_jar(os.path.join(BUILD, "scenario-fabricapi", "apimod.jar"), entries)

    # ---- srgmod (SRG) ---------------------------------------------------------
    srg_src = collect_java(SRC_SRG)
    srg_out = os.path.join(BUILD, "srgmod-classes")
    javac(srg_src, srg_out, [RT_CLASSES, stubs_out, SRG_CLASSES])
    entries = collect_classes(srg_out, exclude_prefix="net/fabricmc/")
    entries.append(("fabric.mod.json", (FABRIC_MOD_JSON % {
        "id": "srgmod", "name": "SRG Mod", "ns": "srg",
        "entry": "com.example.srgmod.SrgMod", "mixins": "[]",
    }).encode("utf-8")))
    write_jar(os.path.join(BUILD, "scenario-srg", "srgmod.jar"), entries)

    # ---- both in one directory (namespace isolation) --------------------------
    both_dir = os.path.join(BUILD, "scenario-both")
    os.makedirs(both_dir)
    shutil.copyfile(os.path.join(inter_dir, "nsmod.jar"), os.path.join(both_dir, "nsmod.jar"))
    shutil.copyfile(os.path.join(BUILD, "scenario-srg", "srgmod.jar"),
                    os.path.join(both_dir, "srgmod.jar"))

    print("[harness] nsmod.jar      %d entries" % len(collect_classes(inter_out)))
    print("[harness] srgmod.jar     %d entries" % len(collect_classes(srg_out)))
    print("[harness] apimod.jar     %d entries (Fabric API dump %d classes)"
          % (len(collect_classes(api_out)), len(collect_classes(api_dir))))
    print("[harness] scenarios: scenario-intermediary scenario-srg scenario-both scenario-fabricapi")
    return 0


if __name__ == "__main__":
    sys.exit(main())
