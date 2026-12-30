"""Regenerate or check the 1.21.11 shape and entity indices using a local mapped Paper server."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

import collision_index
import support_index

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
INDEX = ROOT / "java/rt/resources/block-shapes.bin"
ENTITIES = ROOT / "java/rt/resources/entity-types.bin"
EYES = ROOT / "native/gen/mob_eye_heights.gen.h"


def publish(binary: Path, output: Path, check: bool):
    if check:
        import gzip
        if gzip.decompress(binary.read_bytes()) != gzip.decompress(output.read_bytes()):
            raise SystemExit(f"{output.name} differs from Paper")
        print(f"PASS {output.name}")
    else:
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(binary, output)
        print(f"Saved {output} ({binary.stat().st_size} bytes)")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--server", type=Path, default=ROOT / "_testserver")
    ap.add_argument("--server-jar", type=Path)
    ap.add_argument("--libraries", type=Path)
    ap.add_argument("--output", type=Path, default=INDEX)
    ap.add_argument("--collision-output", type=Path,
                    help="Native collider index (defaults to the tracked file for the standard shape path)")
    ap.add_argument("--support-oracle", type=Path, help="Raw per-state support and conductor results")
    ap.add_argument("--support-output", type=Path, help="Native per-state redstone and face support table")
    ap.add_argument("--entity-output", type=Path, default=ENTITIES)
    ap.add_argument("--eyes-output", type=Path, help="Native eye heights by network entity ID")
    ap.add_argument("--oracle", type=Path, help="Also export unoptimized state/position results")
    ap.add_argument("--rays", type=Path, help="Also capture ray contacts from BlockGetter.clip")
    ap.add_argument("--attributes", type=Path, help="Export raw attribute modifier expectations")
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    jar = args.server_jar or args.server / "versions/1.21.11/paper-1.21.11.jar"
    libraries = args.libraries or args.server / "libraries"
    if not jar.is_file() or not libraries.is_dir():
        ap.error("Supply a local Paper 1.21.11 installation with --server or --server-jar and --libraries")
    with tempfile.TemporaryDirectory(prefix="shape-probe-") as d:
        work = Path(d)
        entry = [work, jar, *sorted(libraries.rglob("*.jar"))]
        cp = os.pathsep.join(str(p.resolve()) for p in entry)
        (work / "classpath.args").write_text(
            '-classpath "' + cp.replace("\\", "/") + '"\n', encoding="utf8")
        subprocess.run(["javac", "-proc:none", "-J-XX:ActiveProcessorCount=2", "--release", "21",
                        "-encoding", "UTF-8", "@classpath.args", "-d", str(work),
                        str(HERE / "ShapeProbe.java"), str(HERE / "EntityProbe.java")], cwd=work, check=True)
        binary = work / "shapes.bin"
        jvm = ["java", "-Xmx768m", "-XX:ActiveProcessorCount=2", "@classpath.args"]
        support = work / "support.bin"
        cmd = [*jvm, f"-Dastrium.support={support}", "ShapeProbe", str(binary)]
        if args.oracle:
            args.oracle.parent.mkdir(parents=True, exist_ok=True)
            cmd.append(str(args.oracle.resolve()))
        if args.rays:
            if not args.oracle:
                cmd.append(str(work / "lookup.bin"))
            args.rays.parent.mkdir(parents=True, exist_ok=True)
            cmd.append(str(args.rays.resolve()))
        subprocess.run(cmd, cwd=work, check=True)
        entities = work / "entities.bin"
        cmd = [*jvm, "EntityProbe", str(entities)]
        if args.attributes:
            args.attributes.parent.mkdir(parents=True, exist_ok=True)
            cmd.append(str(args.attributes.resolve()))
        eye_path = args.eyes_output
        if eye_path is None and args.entity_output.resolve() == ENTITIES:
            eye_path = EYES
        if eye_path:
            eyes = work / "eyes.h"
            if not args.attributes:
                cmd.append("-")
            cmd.append(str(eyes))
        subprocess.run(cmd, cwd=work, check=True)
        if eye_path:
            if args.check:
                if eye_path.read_text(encoding="utf8") != eyes.read_text(encoding="utf8"):
                    raise SystemExit(f"{eye_path.name} differs from Paper")
                print(f"PASS {eye_path.name}")
            else:
                eye_path.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(eyes, eye_path)
                print(f"Saved {eye_path} ({eyes.stat().st_size} bytes)")
        collision_path = args.collision_output
        if collision_path is None and args.output.resolve() == INDEX:
            collision_path = collision_index.OUTPUT
        if collision_path:
            collision_index.generate(binary, collision_path, args.check)
        if args.support_oracle:
            args.support_oracle.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(support, args.support_oracle)
        support_path = args.support_output
        if support_path is None and args.output.resolve() == INDEX:
            support_path = support_index.OUTPUT
        if support_path:
            support_index.generate(support, support_path, args.check)
        publish(binary, args.output, args.check)
        publish(entities, args.entity_output, args.check)


if __name__ == "__main__":
    main()
