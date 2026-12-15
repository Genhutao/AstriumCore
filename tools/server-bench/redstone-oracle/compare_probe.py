#!/usr/bin/env python3
"""Compare the native redstone probe against Paper oracle evidence.

Inputs:
  --log      native host log produced with MCCHAJIAN_REDSTONE_PROBE=1
  --golden   legacy oracle_golden.json (15-wire/lamp/button/wire-shape lanes)
  --oracle-dir  directory with oracle-*.log from run_oracle.py

Outputs a JSON report and prints PASS/FAIL per group:
  1) legacy golden: 72 keys (one documented historical wire-shape deviation)
  2) old-15 semantics: 15..0 power sequence, button 20-tick release, lamp +4 off
  3) new components: every [rs-probe] S.* state from scenario-components/extra/
     extra2/piston-retract compared to the native [redstone-probe] state line
  4) perf medians (15line / 100elements / engine floor)
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
DEFAULT_GOLDEN = Path(r"J:/MC-chajian/build/tmp/redstone/oracle_golden.json")
DEFAULT_ORACLE_DIR = ROOT / "build" / "redstone-oracle"
ORACLE_LOGS = ("oracle-components.log", "oracle-extra.log", "oracle-extra2.log",
               "oracle-piston-retract.log")
KNOWN_GOLDEN_DEVIATIONS = {
    "H.wire_x5": "vanilla updateShape crossState 断线十字瞬态形状（历史依赖，power 一致）",
}


def parse_state_line(line: str, tag: str):
    m = re.search(r"\[" + tag + r"\] (?:state )?(?:tick=\d+ )?([^\s@]+) @ \([^)]*\) = (.+)$",
                  line.strip())
    if not m:
        return None
    return m.group(1), m.group(2).strip()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--log", type=Path, required=True)
    ap.add_argument("--golden", type=Path, default=DEFAULT_GOLDEN)
    ap.add_argument("--oracle-dir", type=Path, default=DEFAULT_ORACLE_DIR)
    ap.add_argument("--out", type=Path, default=None)
    args = ap.parse_args()

    text = args.log.read_text(encoding="utf-8", errors="replace")
    native = {}
    for line in text.splitlines():
        parsed = parse_state_line(line, "redstone-probe")
        if parsed:
            native[parsed[0]] = parsed[1]

    report = {"log": str(args.log), "groups": {}, "fail": 0}

    # ---- 1) legacy golden ----
    golden = json.loads(args.golden.read_text(encoding="utf-8"))
    g_ok, g_bad, g_dev = [], [], []
    for key, want in sorted(golden.items()):
        got = native.get(key)
        if got == want:
            g_ok.append(key)
        elif key in KNOWN_GOLDEN_DEVIATIONS:
            g_dev.append({"key": key, "oracle": want, "native": got,
                          "note": KNOWN_GOLDEN_DEVIATIONS[key]})
        else:
            g_bad.append({"key": key, "oracle": want, "native": got})
    report["groups"]["legacy_golden"] = {
        "total": len(golden), "match": len(g_ok), "known_deviation": g_dev,
        "mismatch": g_bad,
    }
    report["fail"] += len(g_bad)
    print(f"[golden] {len(g_ok)}/{len(golden)} match, {len(g_dev)} known deviation, "
          f"{len(g_bad)} mismatch")
    for bad in g_bad:
        print("  FAIL", bad)

    # ---- 2) old-15 semantics ----
    p15 = {}
    for x in range(2, 18):
        v = native.get(f"P15.wire_x{x}", "")
        m = re.search(r"power=(\d+)", v)
        if m:
            p15[x] = int(m.group(1))
    want_seq = list(range(15, -1, -1))
    got_seq = [p15.get(x) for x in range(2, 18)]
    btn19 = native.get("J.button_at_press_plus19", "")
    btn20 = native.get("J.button_at_press_plus20", "")
    lamp_on = native.get("L.lamp_after_lever_on", "")
    sem = {
        "wire15_sequence": got_seq,
        "wire15_expected": want_seq,
        "wire15_ok": got_seq == want_seq,
        "button_plus19": btn19,
        "button_plus20": btn20,
        "button_ok": ("powered=true" in btn19 and "powered=false" in btn20),
        "lamp_after_lever_on": lamp_on,
        "lamp_on_ok": "lit=true" in lamp_on,
        "button_delta_20": "delta=20" in text,
        "lamp_off_delay_ok": bool(re.search(
            r"lit_at_start_plus3=minecraft:redstone_lamp\[lit=true\] "
            r"lit_at_start_plus4=minecraft:redstone_lamp\[lit=false\]", text)),
    }
    sem_fail = [k for k in ("wire15_ok", "button_ok", "lamp_on_ok", "button_delta_20",
                            "lamp_off_delay_ok") if not sem[k]]
    sem["fail"] = sem_fail
    report["groups"]["old15_semantics"] = sem
    report["fail"] += len(sem_fail)
    print(f"[old15] wire15={sem['wire15_ok']} button20={sem['button_ok']} "
          f"lamp4={sem['lamp_off_delay_ok']} lamp_on={sem['lamp_on_ok']} "
          f"delta20={sem['button_delta_20']} fail={sem_fail}")

    # ---- 3) new components vs Paper oracle ----
    oracle = {}
    for name in ORACLE_LOGS:
        p = args.oracle_dir / name
        if not p.exists():
            continue
        for line in p.read_text(encoding="utf-8", errors="replace").splitlines():
            parsed = parse_state_line(line, "rs-probe")
            if parsed:
                oracle[parsed[0]] = (parsed[1], name)
    comp = {"total": 0, "match": 0, "mismatch": [], "uncompared_native": []}
    for key, (want, src) in sorted(oracle.items()):
        if key not in native:
            continue
        comp["total"] += 1
        if native[key] == want:
            comp["match"] += 1
        else:
            comp["mismatch"].append({"key": key, "oracle": want, "native": native[key],
                                     "source": src})
    for key in sorted(native):
        if key.startswith("S.") and key not in oracle:
            comp["uncompared_native"].append({"key": key, "native": native[key]})
    report["groups"]["components_oracle"] = comp
    report["fail"] += len(comp["mismatch"])
    print(f"[components] {comp['match']}/{comp['total']} match, "
          f"{len(comp['mismatch'])} mismatch")
    for bad in comp["mismatch"]:
        print("  FAIL", bad)
    for unc in comp["uncompared_native"]:
        print("  note (no oracle probe label):", unc["key"], "=", unc["native"])

    # ---- 4) perf ----
    perf = {}
    for line in text.splitlines():
        m = re.search(r"\[redstone-probe\] perf (\S+) rounds=(\d+)[^\n]*median_us=([0-9.]+)"
                      r"[^\n]*avg_us=([0-9.]+)[^\n]*best_us=([0-9.]+)", line)
        if m:
            perf[m.group(1)] = {"median_us": float(m.group(3)),
                                "avg_us": float(m.group(4)),
                                "best_us": float(m.group(5)),
                                "rounds": int(m.group(2))}
        m = re.search(r"\[redstone-probe\] perf (engine_floor_100_entries) avg_us=([0-9.]+)", line)
        if m:
            perf[m.group(1)] = {"avg_us": float(m.group(2))}
    perf_fail = []
    if "15line" not in perf or perf["15line"]["median_us"] > 50.0:
        perf_fail.append("15line")
    if "100elements" not in perf or perf["100elements"]["median_us"] > 1000.0:
        perf_fail.append("100elements")
    report["groups"]["perf"] = {"values": perf, "fail": perf_fail}
    report["fail"] += len(perf_fail)
    print("[perf]", json.dumps(perf))

    report["pass"] = report["fail"] == 0
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print("[report]", args.out)
    print("RESULT:", "PASS" if report["pass"] else "FAIL", "fail=", report["fail"])
    return 0 if report["pass"] else 1


if __name__ == "__main__":
    sys.exit(main())
