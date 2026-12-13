#!/usr/bin/env bash
# ============================================================================
#  Shadow memory end-to-end test (0-JNI shadow layer, M-A brick).
#
#  What it does:
#    1. compiles the generator
#    2. compiles + jars the class-file-index fixture (net.minecraft.test.Base/Probe)
#    3. regenerates shadow classes from test/shadow/probe.tiny
#    4. compiles the generated Java + the E2E test
#    5. builds the test DLL (native/src/bridge/shadowmem.cpp + test JNI helpers)
#    6. runs: C++ write -> Java getter, Java setter -> C++ read, static slots,
#       ref-slot refusal, 0-JNI counter, ns/op, free path.
#
#  Usage:  bash tools/codegen/gen-nms/test/shadow/run-shadow-test.sh
#          SHADOW_TEST_OUT=<new-dir> bash tools/codegen/gen-nms/test/shadow/run-shadow-test.sh
#  Output: unique timestamped directory by default; an explicit existing dir is refused
#  Exit:   0 = all assertions PASS.
# ============================================================================
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 2
GEN_NMS="$(pwd)"
REPO="$(cd "$GEN_NMS/../../.." && pwd)"
B="${SHADOW_TEST_OUT:-$GEN_NMS/build/tmp/shadow-test-$(date '+%Y%m%d-%H%M%S')}"
if [ -e "$B" ] || [ -L "$B" ]; then
  echo "refusing to reuse existing shadow-test output: $B" >&2
  echo "set SHADOW_TEST_OUT to a new directory to preserve prior evidence" >&2
  exit 2
fi
mkdir -p "$B/gen" "$B/fixture" "$B/out" "$B/classes"

echo "=== [1/6] compile generator ==="
javac -encoding UTF-8 -d "$B/gen" $(find "$GEN_NMS/src" -name '*.java') || exit 1

echo
echo "=== [2/6] compile + jar class-file-index fixture ==="
javac -encoding UTF-8 -d "$B/fixture" $(find "$GEN_NMS/test/shadow/fixture" -name '*.java') || exit 1
jar cf "$B/probe-fixture.jar" -C "$B/fixture" . || exit 1
echo "fixture classes:"
find "$B/fixture" -name '*.class' | sed "s#$B/fixture/##"

echo
echo "=== [3/6] generate shadow classes (probe.tiny + classfile index) ==="
java -cp "$B/gen" gen_nms.ShadowGenerator \
  --mappings "test/shadow/probe.tiny" \
  --classfile-index "$B/probe-fixture.jar" --classfile-index-ns named \
  --namespace named --primary named --limit 0 \
  --out "$B/out" || exit 1

echo
echo "=== [4/6] compile generated Java + E2E test ==="
javac -encoding UTF-8 -d "$B/classes" \
  $(find "$B/out" -name '*.java') \
  "$GEN_NMS/test/shadow/java/ShadowMemoryTest.java" || exit 1

echo
echo "=== [5/6] build test DLL ==="
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  JDK="$JAVA_HOME"
else
  JDK="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
fi
powershell -NoProfile -ExecutionPolicy Bypass -File "$GEN_NMS/test/shadow/build-test-dll.ps1" \
  -RepoRoot "$(cygpath -w "$REPO")" \
  -JdkHome "$(cygpath -w "$JDK")" \
  -ShadowmemSrc "$(cygpath -w "$GEN_NMS/../../../native/src/bridge/shadowmem.cpp")" \
  -TestSrc "$(cygpath -w "$GEN_NMS/test/shadow/shadow_test_jni.cpp")" \
  -OutDll "$(cygpath -w "$B/shadowmem_test.dll")" || exit 1

echo
echo "=== [6/6] run E2E test ==="
REPORT="$B/shadow-memory-e2e.txt"
java -cp "$B/classes" ShadowMemoryTest \
  "$(cygpath -w "$B/shadowmem_test.dll")" \
  "$(cygpath -w "$B/out/gen_nms/shadow/shadow-layout.tsv")" 2>&1 | tee "$REPORT"
RC=${PIPESTATUS[0]}
echo
echo "report: $REPORT"
if [ "$RC" -eq 0 ]; then
  echo "SHADOW-MEMORY E2E: PASS"
else
  echo "SHADOW-MEMORY E2E: FAIL (exit $RC)"
fi
exit "$RC"
