"""Run isolated runtime tests and compare public geometry with the local Paper API."""
from __future__ import annotations

import argparse
import gzip
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
PROBES = HERE / "geometry"
TESTS = (
    "inventory.EnderChestSelfTest", "inventory.InventoryFrameSelfTest",
    "inventory.ContainerContentsSelfTest", "inventory.BookSelfTest",
    "inventory.PersistentDataSelfTest", "inventory.ItemStackBytesSelfTest",
    "inventory.ItemMetaSelfTest", "inventory.AnvilRulesSelfTest",
    "inventory.GrindstoneRulesSelfTest", "command.CommandQueueSelfTest",
    "recipe.NamespacedKeySelfTest", "boss.BossSelfTest", "chat.ChatSelfTest",
    "chat.MessageSelfTest", "command.CommandSelfTest", "command.TabTrimSelfTest",
    "plugin.ResourcePackSelfTest", "scheduler.SchedulerSelfTest",
    "scoreboard.ScoreboardSelfTest", "permission.PermissionSelfTest",
)


def native_parity(compiler, work, oracle, rays, support):
    source = PROBES / "collision_parity.cpp"
    include = ROOT / "native/include"
    binary = work / ("collision_parity.exe" if os.name == "nt" else "collision_parity")
    if Path(compiler).stem.lower() in ("cl", "clang-cl"):
        cmd = [compiler, "/nologo", "/std:c++20", "/O2", "/EHsc", "/W4", "/WX", "/utf-8",
               "/I" + str(include), "/Fe" + str(binary), str(source)]
    else:
        cmd = [compiler, "-std=c++20", "-O2", "-ffp-contract=off", "-I", str(include),
               "-o", str(binary), str(source)]
    subprocess.run(cmd, cwd=work, timeout=120, check=True)
    files = []
    for item in (oracle, rays):
        raw = item.with_suffix(".raw")
        with gzip.open(item, "rb") as src, raw.open("wb") as dest:
            shutil.copyfileobj(src, dest)
        files.append(str(raw))
    subprocess.run([str(binary), *files, str(support)], cwd=work, timeout=120, check=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--classes", type=Path, default=ROOT / "java/rt/build/classes")
    ap.add_argument("--demo", type=Path, default=ROOT / "java/demo/build/classes")
    ap.add_argument("--dependencies", type=Path, default=ROOT / "tools/codegen/deps-cp.txt")
    ap.add_argument("--java", default="java")
    ap.add_argument("--paper-server", type=Path, help="Also regenerate and replay mapped 1.21.11 server data")
    ap.add_argument("--geometry-only", action="store_true")
    ap.add_argument("--native-geometry", metavar="CXX",
                    help="C++20 compiler in the current environment (e.g. cl), requires --paper-server")
    args = ap.parse_args()
    if args.native_geometry and not args.paper_server:
        ap.error("--native-geometry requires --paper-server")
    subprocess.run([sys.executable, "-B", str(ROOT / "tools/codegen/geometry/collision_index.py"),
                    "--check"], check=True)
    java = shutil.which(args.java)
    if not java:
        ap.error(f"Missing Java executable {args.java}")
    javac = shutil.which("javac", path=str(Path(java).parent)) or shutil.which("javac")
    if not javac:
        ap.error("A full JDK 21 or newer is required")
    deps = args.dependencies.read_text(encoding="utf-8-sig").strip().strip('"')
    dep_paths = [Path(p) if Path(p).is_absolute() else (ROOT / p).resolve()
                 for p in deps.split(os.pathsep) if p]
    if not dep_paths or not args.classes.is_dir():
        ap.error("Run code generation and build the runtime first")
    env = {k: v for k, v in os.environ.items() if not k.startswith("MCCHAJIAN_")}
    with tempfile.TemporaryDirectory(prefix="astrium-runtime-") as name:
        work = Path(name)
        ref = work / "ref"
        runtime = work / "runtime"
        ref.mkdir()
        runtime.mkdir()
        api_path = os.pathsep.join(map(str, dep_paths))
        (work / "deps.txt").write_text(api_path, encoding="utf8")
        runtime_path = os.pathsep.join(map(str, [runtime, ref, args.classes.resolve(),
                                                  args.demo.resolve(), *dep_paths]))
        for kind, cp in (("api", os.pathsep.join([str(ref), api_path])), ("rt", runtime_path)):
            (work / (kind + ".args")).write_text(
                '-classpath "' + cp.replace("\\", "/") + '"\n', encoding="utf8")

        def run(command, timeout=180):
            result = subprocess.run(command, cwd=work, env=env, timeout=timeout,
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                    text=True, encoding="utf8", errors="replace")
            if result.returncode:
                print(result.stdout[-4500:], flush=True)
                raise subprocess.CalledProcessError(result.returncode, command)
            return result.stdout.strip()

        def compile_tests(out, cp, *files):
            run([javac, "-proc:none", "-J-XX:ActiveProcessorCount=2", "--release", "21",
                 "-encoding", "UTF-8", "@" + cp + ".args", "-d", str(out),
                 *[str(PROBES / (f + ".java")) for f in files]])

        def launch(cls, *values, cp="rt"):
            output = run([java, "-Xmx512m", "-XX:ActiveProcessorCount=2", "-Dfile.encoding=UTF-8",
                          "@" + cp + ".args", cls, *map(str, values)])
            if not output:
                raise AssertionError("No test result from " + cls)
            print(cls.split(".")[-1], output.splitlines()[-1], flush=True)
            return output

        if not args.geometry_only:
            for test in TESTS:
                launch("com.mcchajian.rt." + test)

        # Compile both against Paper alone and put Astrium first only at runtime.
        compile_tests(ref, "api", "BoxParity", "EntityParity")
        boxes = launch("BoxParity", cp="api")
        if launch("BoxParity") != boxes:
            raise AssertionError("Bounding box comparison failed")
        entities = launch("EntityParity", cp="api")
        if launch("EntityParity", "runtime").splitlines()[0] != entities:
            raise AssertionError("Entity type comparison failed")
        compile_tests(runtime, "rt", "IteratorParity", "ShapeParity", "RayParity", "AttributeParity", "SupportParity")
        launch("IteratorParity", "@deps.txt")
        if args.paper_server:
            support = work / "support.bin"
            oracle, rays, attributes = (work / (s + ".bin") for s in ("oracle", "rays", "attributes"))
            subprocess.run([sys.executable, "-B", str(ROOT / "tools/codegen/geometry/generate.py"),
                            "--server", str(args.paper_server.resolve()), "--check",
                            "--support-oracle", str(support),
                            "--oracle", str(oracle), "--rays", str(rays), "--attributes", str(attributes)],
                           cwd=work, env=env, timeout=900, check=True)
            launch("com.mcchajian.rt.bukkit.ShapeParity", oracle)
            launch("com.mcchajian.rt.bukkit.RayParity", rays)
            launch("com.mcchajian.rt.bukkit.AttributeParity", attributes)
            launch("com.mcchajian.rt.bukkit.SupportParity", support)
            if args.native_geometry:
                native_parity(args.native_geometry, work, oracle, rays, support)
    print("PASS runtime self-tests and Paper parity")


if __name__ == "__main__":
    main()
