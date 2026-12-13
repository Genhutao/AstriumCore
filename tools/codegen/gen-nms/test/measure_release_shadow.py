#!/usr/bin/env python3
"""Rebuild only test harnesses and record Windows Release shadow microbenchmarks."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import statistics
import subprocess

ROOT = Path(__file__).resolve().parents[4]
GEN = ROOT / "tools/codegen/gen-nms"
TEST = GEN / "test"
NUMBER = r"([0-9]+\.[0-9]+)"


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def tree_hashes(root, pattern):
    files = sorted(path for path in root.rglob(pattern) if path.is_file())
    if not files:
        raise ValueError(f"no {pattern} inputs under {root}")
    return {path.relative_to(root).as_posix(): digest(path) for path in files}


def matches(pattern, text):
    return re.findall(pattern, text, re.MULTILINE)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def parse_dispatch(stdout, mode):
    native = matches(rf"^HARNESS RESULT: passed=(\d+) failed=0 mode={mode}$", stdout)
    java = matches(r"^DISPATCH-E2E: passed=(\d+) failed=0$", stdout)
    require(len(native) == 1 and int(native[0]) >= (29 if mode == "host" else 28)
            and len(java) == 2 and min(map(int, java)) >= 280, "incomplete dispatch E2E")
    for label in ("refreturn-free-path", "abi3.blockstate.release-path"):
        require(stdout.splitlines().count(f"PASS {label} [native-live=true -> false]") == 2,
                f"missing allocation-specific release proof: {label}")
    require(len(matches(r"^PASS refslot-released-on-free \[IllegalStateException:.*\]$", stdout)) == 2,
            "missing reference-handle release proof")
    game = matches(rf"^BENCH dispatch\.getGameTime: {NUMBER} ns/op \(3000000 calls, sink=(\d+)\)$", stdout)
    lookup = matches(rf"^PASS cpp-lookup-bench \[{NUMBER} ns/lookup \(20M lookups, no JNI\)\]$", stdout)
    require([int(total) for _, total in game] == [tick * 3_200_000 for tick in (4242, 990001)]
            and len(lookup) == 1, "invalid dispatch timing or checksum")
    return {"host_checks": int(native[0]), "java_checks": list(map(int, java)),
            "getGameTime_ns_per_op": [float(value) for value, _ in game],
            "lookup_ns_per_op": float(lookup[0])}


def parse_shadow(stdout):
    checks = matches(r"^RESULT: PASS \((\d+)/(\d+)\)$", stdout)
    require(len(checks) == 1 and checks[0][0] == checks[0][1] and int(checks[0][0]) >= 56
            and "[PASS] ref-0-jni-read-loop  jni-delta=0 reads=1000000" in stdout.splitlines()
            and "[PASS] 0-jni-read-loop  jni-delta=0 objects=64 reads=5000000 checksum-ok=true" in stdout.splitlines(),
            "incomplete shadow E2E or zero-JNI proof")
    timing = matches(rf"^perf: best={NUMBER} ns/op avg={NUMBER} ns/op "
                     r"\(64 rotating objects, 1000000 reads/round, checksum=\d+\)$", stdout)
    require(len(timing) == 1, "missing rotating getter timing")
    best, mean = map(float, timing[0])
    require(0 < best <= mean and best <= 5, "invalid rotating getter timing")
    return {"checks": int(checks[0][0]), "jni_delta": 0,
            "best_ns_per_op": best, "mean_ns_per_op": mean}


class Run:
    def __init__(self, out, jdk, cpu_percent):
        self.out = out
        self.java = jdk / "bin/java.exe"
        self.javac = jdk / "bin/javac.exe"
        self.jar = jdk / "bin/jar.exe"
        self.env = {**os.environ, "JAVA_HOME": str(jdk)}
        self.cpu_percent = cpu_percent

    def command(self, label, args, *, timed=False, cwd=ROOT):
        print(label, flush=True)
        cmd = [str(arg) for arg in args]
        log = self.out / f"{label}.log"
        before = self.cpu_percent(interval=0.35) if timed else None
        with log.open("xb") as output:
            result = subprocess.run(cmd, cwd=cwd, env=self.env, stdout=output,
                                    stderr=subprocess.STDOUT, timeout=180)
        after = self.cpu_percent(interval=0.35) if timed else None
        require(result.returncode == 0, f"{label} exited {result.returncode}; see {log}")
        return log.read_text(encoding="utf-8", errors="replace"), [before, after]

    def compile(self, label, dest, sources, *, classpath=None):
        dest.mkdir()
        args = ["-encoding", "UTF-8", "-proc:none", "-d", dest]
        if classpath:
            args.extend(["-classpath", classpath])
        argfile = self.out / f"{label}.args"
        # Java argfile lexer treats backslashes as escapes inside double quotes.
        with argfile.open("x", encoding="utf-8") as output:
            for arg in [*args, *sources]:
                output.write('"' + str(arg).replace("\\", "/").replace('"', '\\"') + '"\n')
        self.command(label, [self.javac, "@" + str(argfile)])

    def powershell(self, label, script, *args):
        self.command(label, ["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
                             "-File", script, *args])


def measure_dispatch(run, generated, release, report):
    classes = run.out / "dispatch-classes"
    native = run.out / "dispatch-native"
    dll = native / "mcchajian_bridge.dll"
    executable = native / "HostShadowDispatch.exe"
    region = ROOT / "fixtures/world-20261209/region"
    run.env["MCCHAJIAN_REGION_DIR"] = str(region)
    generated_hashes = tree_hashes(generated, "*.java")
    region_hashes = tree_hashes(region, "*.mca")
    paper = ROOT / "_testserver/versions/1.21.11/paper-1.21.11.jar"
    jars = [paper, *sorted((ROOT / "_testserver/libraries").rglob("*.jar"))]
    require(paper.is_file() and len(jars) > 1, "missing staged Paper 1.21.11 or libraries")
    deps = os.pathsep.join(map(str, jars))
    driver = TEST / "dispatch/java/DispatchDriver.java"
    mth = TEST / "dispatch/java/mth-expected.tsv"
    report.update(generated_tree=str(generated), generated_java_sha256=generated_hashes,
                  region_sha256_before=region_hashes, paper_sha256=digest(paper),
                  host_source_sha256=digest(TEST / "dispatch/HostShadowDispatch.cpp"),
                  driver_sha256=digest(driver), mth_reference_sha256=digest(mth), samples=[])
    run.compile("dispatch-javac", classes, [*(generated / p for p in generated_hashes), driver], classpath=deps)
    shutil.copyfile(mth, classes / mth.name)
    cp = str(classes) + os.pathsep + deps
    (run.out / "dispatch-classpath.txt").write_text(cp + "\n", encoding="utf-8")
    run.powershell("dispatch-msvc", TEST / "dispatch/build-dispatch-harness.ps1",
                   "-OutDir", native, "-BridgeDir", release)
    report["test_exe_sha256"] = digest(executable)
    report["loaded_bridge_sha256"] = digest(dll)
    require(report["loaded_bridge_sha256"] == digest(release / dll.name), "staged bridge differs from Release DLL")
    for number in range(1, 7):
        label = f"dispatch-host-{number}"
        stdout, load = run.command(label, [executable, cp, dll, "host"], timed=True, cwd=native)
        report["samples"].append({"log": label + ".log", "cpu_percent_before_after": load,
                                  **parse_dispatch(stdout, "host")})
    stdout, _ = run.command("dispatch-load", [executable, cp, dll, "load"], cwd=native)
    report["load_mode_e2e"] = {"log": "dispatch-load.log", **parse_dispatch(stdout, "load")}
    require(tree_hashes(region, "*.mca") == region_hashes, "dispatch source regions changed")
    require(tree_hashes(generated, "*.java") == generated_hashes, "dispatch generated sources changed")
    require(digest(dll) == report["loaded_bridge_sha256"], "staged bridge changed during the runs")
    report["read_only_inputs_unchanged"] = True
    report["getGameTime_summary"] = summarize(v for row in report["samples"] for v in row["getGameTime_ns_per_op"])
    report["lookup_summary"] = summarize(row["lookup_ns_per_op"] for row in report["samples"])


def measure_shadow(run, report):
    classes = run.out / "shadow-classes"
    generated = run.out / "shadow-generated"
    gen_classes = run.out / "generator-classes"
    fixture_classes = run.out / "fixture-classes"
    fixture_jar = run.out / "probe-fixture.jar"
    dll = run.out / "shadow-native/shadowmem_test.dll"
    dll.parent.mkdir()
    shadowmem = ROOT / "native/src/bridge/shadowmem.cpp"
    helper = TEST / "shadow/shadow_test_jni.cpp"
    driver = TEST / "shadow/java/ShadowMemoryTest.java"
    mapping = TEST / "shadow/probe.tiny"
    report.update(shadowmem_source_sha256=digest(shadowmem), jni_helper_sha256=digest(helper),
                  driver_sha256=digest(driver), mapping_sha256=digest(mapping), samples=[])
    run.compile("generator-javac", gen_classes, sorted((GEN / "src").rglob("*.java")))
    run.compile("fixture-javac", fixture_classes, sorted((TEST / "shadow/fixture").rglob("*.java")))
    run.command("fixture-jar", [run.jar, "cf", fixture_jar, "-C", fixture_classes, "."])
    run.command("shadow-generate", [run.java, "-cp", gen_classes, "gen_nms.ShadowGenerator",
                                   "--mappings", mapping, "--classfile-index", fixture_jar,
                                   "--classfile-index-ns", "named", "--namespace", "named",
                                   "--primary", "named", "--limit", "0", "--out", generated])
    run.compile("shadow-javac", classes, [*sorted(generated.rglob("*.java")), driver])
    run.powershell("shadow-msvc", TEST / "shadow/build-test-dll.ps1", "-RepoRoot", ROOT,
                   "-JdkHome", run.java.parents[1], "-ShadowmemSrc", shadowmem,
                   "-TestSrc", helper, "-OutDll", dll)
    report["test_dll_sha256"] = digest(dll)
    layout = generated / "gen_nms/shadow/shadow-layout.tsv"
    report["generated_layout_sha256"] = digest(layout)
    require(report["shadowmem_source_sha256"] == digest(shadowmem), "shadowmem source changed")
    for number in range(1, 7):
        label = f"shadow-{number}"
        stdout, load = run.command(label, [run.java, "-Xms32m", "-Xmx256m", "-cp", classes,
                                           "ShadowMemoryTest", dll, layout], timed=True)
        report["samples"].append({"log": label + ".log", "cpu_percent_before_after": load,
                                  **parse_shadow(stdout)})
    require(digest(dll) == report["test_dll_sha256"], "shadow test DLL changed during the runs")
    report["best_summary"] = summarize(row["best_ns_per_op"] for row in report["samples"])
    report["mean_summary"] = summarize(row["mean_ns_per_op"] for row in report["samples"])


def summarize(values):
    values = list(values)
    return {"n": len(values), "min": min(values), "median": statistics.median(values), "max": max(values)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True, help="new evidence directory; never overwritten")
    parser.add_argument("--generated-dispatch", type=Path, default=GEN / "build/tmp/dispatch/named",
                        help="generated 1.21.11 shadow Java tree matching the Release bridge table")
    opts = parser.parse_args()

    if os.name != "nt" or not os.environ.get("JAVA_HOME"):
        parser.error("Windows/MSVC and JAVA_HOME pointing to JDK 21 are required")
    try:
        from psutil import cpu_percent
    except ImportError:
        parser.error("psutil is required to record CPU load around each sample")
    out = opts.output.resolve()
    release = ROOT / "build/native/msvc-x64-rel"
    jdk = Path(os.environ["JAVA_HOME"]).resolve()
    binaries = ("mcchajian_host.exe", "mcchajian_bridge.dll", "mcchajian_bridge.lib")
    before = {name: digest(release / name) for name in binaries}
    out.mkdir(parents=True, exist_ok=False)
    runner = Run(out, jdk, cpu_percent)
    report = {"status": "failed", "product_sha256_before": before, "dispatch": {}, "shadow": {}}
    try:
        version, _ = runner.command("java-version", [runner.java, "-version"])
        require('version "21.' in version, "JDK 21 is required")
        report["java_version"] = version.strip()
        measure_dispatch(runner, opts.generated_dispatch.resolve(), release, report["dispatch"])
        measure_shadow(runner, report["shadow"])
        report["status"] = "passed"
    except (ValueError, OSError, subprocess.TimeoutExpired) as exc:
        report["error"] = str(exc)
    finally:
        report["product_sha256_after"] = {name: digest(release / name) if (release / name).is_file() else None
                                          for name in binaries}
        report["product_binaries_unchanged"] = before == report["product_sha256_after"]
        if not report["product_binaries_unchanged"]:
            report.update(status="failed", error="Release product binaries changed during the run")
        with (out / "result.json").open("x", encoding="utf-8") as output:
            json.dump(report, output, ensure_ascii=False, indent=2)
            output.write("\n")
    if report["status"] != "passed":
        parser.exit(1, f"FAIL: {report['error']}\nEvidence: {out}\n")
    print(f"PASS: dispatch host ×6 and load ×1; rotating shadow ×6; evidence: {out}")


if __name__ == "__main__":
    main()
