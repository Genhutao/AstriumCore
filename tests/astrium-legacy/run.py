#!/usr/bin/env python3
"""Run Astrium's 1.12.2 agent tests with the staged vanilla libraries and a Java 8 runtime."""

import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = Path(__file__).resolve().parent


def run(command, cwd, markers=()):
    result = subprocess.run(command, cwd=cwd, capture_output=True, encoding="utf-8",
                            errors="replace", timeout=60)
    output = result.stdout + result.stderr
    if result.returncode or any(marker not in output for marker in markers):
        raise AssertionError(f"Command failed or missed expected output ({result.returncode}):\n{output}")
    if markers:
        print("\n".join(markers))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client", required=True, type=Path, help="official 1.12.2 client archive")
    parser.add_argument("--libraries", required=True, type=Path, help="staged 1.12.2 libraries directory")
    parser.add_argument("--asm", required=True, type=Path, help="ASM core JAR")
    parser.add_argument("--java8", required=True, type=Path, help="Java 8 executable")
    parser.add_argument("--javac", default="javac", help="JDK 21+ compiler executable")
    args = parser.parse_args()
    client, libraries, asm, java = (path.resolve(strict=True)
                                    for path in (args.client, args.libraries, args.asm, args.java8))
    dependencies = sorted(p for p in libraries.rglob("*.jar") if "-natives-" not in p.name)
    with tempfile.TemporaryDirectory(prefix="astrium-legacy-test-") as tmp:
        work = Path(tmp)
        agent = work / "agent.jar"
        run([str(java), "-version"], work, ('version "1.8.',))
        run([sys.executable, str(ROOT / "java/client/build-agent.py"), "--asm", str(asm),
             "--output", str(agent), "--javac", args.javac], work)

        def compile_fixture(source, target):
            run([args.javac, "--release", "8", "-encoding", "UTF-8", "-cp", os.pathsep.join(map(str, (agent, asm))),
                 "-d", str(target), str(FIXTURES / source)], work)

        archive, smoke, addon, mods = (work / name for name in ("archive", "smoke", "addon", "mods"))
        compile_fixture("LegacyArchive.java", archive)
        compile_fixture("VersionSelection.java", archive)
        compile_fixture("LegacySmoke.java", smoke)
        compile_fixture("LegacyAddon.java", addon)
        mods.mkdir()
        with zipfile.ZipFile(mods / "fixture.jar", "w", zipfile.ZIP_DEFLATED) as jar:
            jar.write(addon / "fixture/LegacyAddon.class", "fixture/LegacyAddon.class")
            jar.writestr("astrium.mod.json", '{"id":"legacy_fixture","version":"1","entrypoint":"fixture.LegacyAddon"}')
        run([str(java), "-cp", os.pathsep.join(map(str, (archive, agent))),
             "astrium.VersionSelection", str(client)], work,
            ("PASS unknown and conflicting Minecraft client versions rejected",))
        jvm = [str(java), "-Xverify:all", f"-javaagent:{agent}", "-Dastrium.example=off"]
        classpath = os.pathsep.join(str(path) for path in (archive, client, asm, *dependencies))
        run([*jvm, "-cp", classpath, "astrium.LegacyArchive", str(client)], work,
            ("PASS official 1.12.2 hook sites and JVM class verification",))
        run([*jvm, "-Dastrium.minecraft.version=1.12.2", f"-Dastrium.mods.dir={mods}",
             "-cp", str(smoke), "LegacySmoke"], work,
            ("PASS legacy addon startup under its class loader",
             "PASS legacy startup and tick callbacks in runtime order"))


if __name__ == "__main__":
    main()
