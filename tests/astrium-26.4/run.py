#!/usr/bin/env python3
"""Test Astrium's named 26.x client profiles offline on Java 25."""

import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = Path(__file__).resolve().parent
VERSIONS = ("26.1", "26.1.1", "26.1.2", "26.2", "26.3", "26.4")


def checked(command, cwd, *markers):
    result = subprocess.run(command, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            encoding="utf-8", errors="replace", timeout=60)
    if result.returncode or any(marker not in result.stdout for marker in markers):
        raise AssertionError(f"Command failed or missed expected output ({result.returncode}):\n{result.stdout}")
    for marker in markers:
        print(marker)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    inputs = parser.add_mutually_exclusive_group(required=True)
    inputs.add_argument("--client", type=Path, help="single official client archive (defaults to 26.4)")
    inputs.add_argument("--references", type=Path, help="directory containing <version>/client.jar for all 26.x profiles")
    parser.add_argument("--version", choices=VERSIONS, help="version of a single --client archive")
    parser.add_argument("--libraries", type=Path,
                        help="staged libraries for JVM class verification, grouped by version with --references")
    parser.add_argument("--asm", required=True, type=Path, help="ASM core JAR with Java 25 classfile support")
    parser.add_argument("--java25", required=True, type=Path, help="Java 25 executable")
    parser.add_argument("--javac", default="javac", help="JDK 21+ compiler executable")
    args = parser.parse_args()
    asm, java = (path.resolve(strict=True) for path in (args.asm, args.java25))
    libraries = args.libraries.resolve(strict=True) if args.libraries else None
    if args.references:
        if args.version:
            parser.error("--version is only used with --client")
        cases = [(version, args.references / version / "client.jar", libraries / version if libraries else None)
                 for version in VERSIONS]
    else:
        cases = [(args.version or "26.4", args.client, libraries)]
    with tempfile.TemporaryDirectory(prefix="astrium-26x-test-") as temp:
        work = Path(temp)
        agent = work / "agent.jar"
        official = work / "official"
        fixture = work / "fixture"
        checked([str(java), "-version"], work, 'version "25')
        checked([sys.executable, str(ROOT / "java/client/build-agent.py"), "--asm", str(asm),
                 "--output", str(agent), "--javac", args.javac], work)
        build_classpath = os.pathsep.join(map(str, (agent, asm)))
        compile_java = [args.javac, "--release", "21", "-encoding", "UTF-8", "-cp", build_classpath, "-d"]
        checked([*compile_java, str(official), str(FIXTURES / "OfficialClient.java")], work)
        checked([*compile_java, str(fixture), str(FIXTURES / "ClientLoop.java"), str(FIXTURES / "Minecraft.java")], work)
        jvm = [str(java), "-Xverify:all", f"-javaagent:{agent}", "-Dastrium.example=off"]
        for version, client, library_dir in cases:
            client = client.resolve(strict=True)
            dependencies = [] if library_dir is None else sorted(
                path for path in library_dir.rglob("*.jar") if "-natives-" not in path.name)
            if library_dir is not None and not dependencies:
                raise ValueError(f"No client libraries at {library_dir}")
            classpath = os.pathsep.join(map(str, (official, client, asm, *dependencies)))
            link = ["--verify-linkage"] if library_dir is not None else []
            markers = [f"PASS official {version} lifecycle call graph and injected hooks"]
            if link:
                markers.append(f"PASS official {version} JVM class verification")
            checked([*jvm, "-cp", classpath, "astrium.OfficialClient", version, str(client), *link], work, *markers)
            checked([*jvm, f"-Dastrium.minecraft.version={version}", "-cp", str(fixture), "ClientLoop", version], work,
                    f"PASS {version} startup callback is one-shot and precedes the first tick")


if __name__ == "__main__":
    main()
