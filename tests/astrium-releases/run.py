#!/usr/bin/env python3
"""Verify the production Astrium lifecycle transform for every audited official client archive."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
FIXTURE = Path(__file__).with_name("ArchiveHooks.java")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--references", required=True, type=Path, help="directory containing <version>/client.jar")
    parser.add_argument("--audit", required=True, type=Path, help="lifecycle_audit JSON report")
    parser.add_argument("--asm", required=True, type=Path, help="ASM core JAR with Java 25 classfile support")
    parser.add_argument("--agent", type=Path, help="verify an existing candidate instead of rebuilding")
    parser.add_argument("--java", default="java", help="Java 21 or newer executable")
    parser.add_argument("--javac", default="javac", help="JDK 21 or newer compiler executable")
    args = parser.parse_args()
    report = json.loads(args.audit.read_text(encoding="utf-8"))
    entries = report["entries"]
    if report["failures"] or len(entries) != report["expected_releases"] or len(entries) != report["verified_releases"]:
        raise ValueError("A complete lifecycle audit is required")
    keys = ("version", "game_class", "startup_method", "tick_method", "startup_injection_point")
    with tempfile.TemporaryDirectory(prefix="astrium-release-test-") as temp:
        work = Path(temp)
        audit = work / "audit.tsv"
        classes = work / "classes"
        audit.write_text("".join("\t".join(entry[key] for key in keys) + "\n" for entry in entries), encoding="utf-8")
        if args.agent is None:
            agent = work / "agent.jar"
            subprocess.run([sys.executable, str(ROOT / "java/client/build-agent.py"),
                            "--asm", str(args.asm.resolve(strict=True)), "--output", str(agent),
                            "--javac", args.javac], check=True)
        else:
            agent = args.agent.resolve(strict=True)
        with zipfile.ZipFile(agent) as package:
            names = package.namelist()
            if ("astrium/internal/asm/ClassReader.class" not in names or
                    any(name.startswith("org/objectweb/asm/") for name in names)):
                raise ValueError("Astrium must publish ASM under its private package")
        classpath = f"{agent}{os.pathsep}{args.asm.resolve(strict=True)}"
        subprocess.run([args.javac, "--release", "21", "-encoding", "UTF-8", "-cp", classpath,
                        "-d", str(classes), str(FIXTURE)], check=True)
        subprocess.run([args.java, "-Xverify:all", "-cp", f"{classes}{os.pathsep}{classpath}",
                        "astrium.ArchiveHooks", str(args.references.resolve(strict=True)), str(audit)], check=True)


if __name__ == "__main__":
    main()
