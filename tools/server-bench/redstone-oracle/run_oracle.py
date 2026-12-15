#!/usr/bin/env python3
"""Run the RedstoneOracle Paper harness in a private build/redstone-oracle run dir.

Usage:
  python run_oracle.py meta
  python run_oracle.py scenario <scenario.txt> [--tag NAME] [--port 25712]
"""
import argparse, os, shutil, subprocess, sys, time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
BUILD = ROOT / "build" / "redstone-oracle"
JAR = Path("J:/MC-chajian/_testserver/paper.jar")
PLUGIN = ROOT / "tools/server-bench/redstone-oracle/target/redstone-oracle-1.0.0.jar"
JAVA = "F:/JDK21/jdk-21.0.3+9/bin/java.exe"
if not Path(JAVA).exists():
    JAVA = "java"


def prepare(run: Path, port: int, plugins=("redstone-oracle-1.0.0.jar",)):
    if run.exists():
        shutil.rmtree(run)
    (run / "plugins").mkdir(parents=True)
    (run / "eula.txt").write_text("eula=true\n")
    props = [
        "online-mode=false", f"server-port={port}", "level-name=oracle-world",
        "level-type=minecraft\\:flat",
        "generator-settings={\"layers\":[{\"block\":\"minecraft:bedrock\",\"height\":1},"
        "{\"block\":\"minecraft:dirt\",\"height\":3},{\"block\":\"minecraft:grass_block\",\"height\":1}],"
        "\"biome\":\"minecraft:plains\"}",
        "gamemode=creative", "difficulty=peaceful", "spawn-monsters=false",
        "spawn-animals=false", "spawn-npcs=false", "generate-structures=false",
        "view-distance=4", "simulation-distance=4", "max-tick-time=-1",
        "allow-flight=true", "pause-when-empty-seconds=0", "snooper-enabled=false",
        "spawn-protection=0", "enforce-whitelist=false", "broadcast-console-to-ops=false",
    ]
    (run / "server.properties").write_text("\n".join(props) + "\n")
    for p in plugins:
        shutil.copy2(ROOT / "tools/server-bench/redstone-oracle/target" / p, run / "plugins" / p)
    (run / "plugins" / "RedstoneOracle").mkdir(exist_ok=True)


def run_server(run: Path, extra_jvm=(), timeout=240):
    log = run / "server.log"
    env = dict(os.environ)
    env["JAVA_TOOL_OPTIONS"] = "-Dfile.encoding=UTF-8"
    cmd = [JAVA, "-Xmx2G", *extra_jvm, "-jar", str(JAR), "--nogui"]
    with open(log, "wb") as f:
        proc = subprocess.Popen(cmd, cwd=run, stdin=subprocess.DEVNULL, stdout=f,
                                stderr=subprocess.STDOUT, env=env)
    t0 = time.time()
    while time.time() - t0 < timeout:
        time.sleep(0.5)
        if proc.poll() is not None:
            break
        try:
            if "Done (" in log.read_text(encoding="utf-8", errors="replace"):
                break
        except OSError:
            pass
    t_end = time.time()
    while proc.poll() is None and time.time() - t_end < timeout:
        time.sleep(0.5)
    if proc.poll() is None:
        proc.kill()
    return log


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("mode", choices=["meta", "scenario"])
    ap.add_argument("scenario", nargs="?")
    ap.add_argument("--tag", default="scenario")
    ap.add_argument("--port", type=int, default=0)
    ap.add_argument("--timeout", type=int, default=240)
    args = ap.parse_args()
    BUILD.mkdir(parents=True, exist_ok=True)
    if args.mode == "meta":
        run = BUILD / "run-meta"
        prepare(run, 25711)
        log = run_server(run, ["-Drs.mode=meta"], timeout=args.timeout)
        text = log.read_text(encoding="utf-8", errors="replace")
        for line in text.splitlines():
            if "[rs-meta]" in line or "RedstoneOracle" in line and "ERROR" in line:
                print(line)
        src = run / "plugins/RedstoneOracle/meta.txt"
        if src.exists():
            dst = BUILD / "block_meta.txt"
            shutil.copy2(src, dst)
            print(f"[oracle] meta copied to {dst} ({sum(1 for _ in open(dst, encoding='utf-8'))} lines)")
            return 0
        print("[oracle] meta.txt missing; see", log)
        return 1
    if not args.scenario:
        ap.error("scenario required")
    run = BUILD / f"run-{args.tag}"
    port = args.port or 25712
    prepare(run, port)
    shutil.copy2(args.scenario, run / "plugins/RedstoneOracle/scenario.txt")
    log = run_server(run, [], timeout=args.timeout)
    text = log.read_text(encoding="utf-8", errors="replace")
    out = BUILD / f"oracle-{args.tag}.log"
    out.write_text(text, encoding="utf-8")
    lines = [l for l in text.splitlines() if "[rs-probe]" in l or "[rs-watch]" in l or "[rs-scene]" in l]
    for l in lines:
        print(l)
    print(f"[oracle] log={out} lines={len(lines)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
