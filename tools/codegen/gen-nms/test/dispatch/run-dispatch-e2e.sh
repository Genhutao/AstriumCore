#!/usr/bin/env bash
# ============================================================================
#  C-category shadow method dispatch — end-to-end test (M-A shadow layer).
#
#  What it does (single chain, no stubs left unproven):
#    1. compile the generator + emit the curated shadow tree AND the C++ dispatch
#       table (cpp/shadow_dispatch_table.h/.cpp under the run directory) from the real Paper mapping;
#    2. compile the generated Java shadow tree (0 error / 0 warning, -proc:none);
#    3. compile the C++ table as a standalone TU (0 warning) and build the
#       embedding-host harness against a private bridge build from the production sources;
#    4. run host mode  : RegisterNatives (mc_shadow_dispatch_bind_jni) + real host
#                        tick + real entity pool; Level.getGameTime() must return
#                        the host tick, Entity.getX/Y/Z() the pooled coordinates;
#    5. run load mode  : no registration, Java System.load path;
#    6. determinism    : generate the table twice and diff (byte identical).
#
#  Evidence: build/tmp/dispatch-<timestamp>-<pid>/86-shadow-dispatch-e2e.txt
#  Usage:    bash tools/codegen/gen-nms/test/dispatch/run-dispatch-e2e.sh
#            DISPATCH_E2E_OUT=<new-dir> bash tools/codegen/gen-nms/test/dispatch/run-dispatch-e2e.sh
#  Generated classes, tables, and logs stay in the isolated run directory. build-native.ps1
#  compiles against the run-local table include path into an isolated CMake build root.
#  Exit:     0 = all assertions PASS.
# ============================================================================
set -uo pipefail
CALLER_PWD="$PWD"
REQUESTED_OUT="${DISPATCH_E2E_OUT:-}"
RUN_STAMP="$(date '+%Y%m%d-%H%M%S')-$$"
cd "$(dirname "$0")/../.." || exit 2
GEN_NMS="$(pwd)"
REPO="$(cd "$GEN_NMS/../../.." && pwd)"
if [ -n "$REQUESTED_OUT" ]; then
  B="$(cygpath -u "$REQUESTED_OUT")"
  case "$B" in /*) ;; *) B="$CALLER_PWD/$B" ;; esac
else
  B="$GEN_NMS/build/tmp/dispatch-$RUN_STAMP"
fi
REPORT="$B/86-shadow-dispatch-e2e.txt"

REAL_MAPPINGS="$REPO/_testserver/plugins/.paper-remapped/mappings/reversed/5028247881868F33795961B8387BB1B13C018B83E4523A77C8A8D8EFCD8F6FEE.tiny"
SERVER_JAR="$REPO/_testserver/versions/1.21.11/paper-1.21.11.jar"
SPEC="$GEN_NMS/dispatch/curated-methods.txt"

if ! mkdir "$B"; then
  echo "refusing to reuse existing dispatch output directory: $B" >&2; exit 2
fi
mkdir "$B/nmsg" "$B/cpp" "$B/out" || exit 2
: > "$REPORT"
trap 'exit 130' INT
trap 'exit 143' TERM
log() { echo "$@" | tee -a "$REPORT"; }

log "=== shadow C dispatch e2e (generated C++ table -> Java shadow methods) ==="
log "repo: $REPO"
log "date: $(date '+%Y-%m-%d %H:%M:%S')"

GEN_ARGS=(
  --mappings "$REAL_MAPPINGS"
  --role left=spigot --role right=named --primary named
  --namespace named --filter net/minecraft/ --limit 200
  --include net/minecraft/world/level/Level
  --include net/minecraft/world/level/LevelAccessor
  --include net/minecraft/world/entity/Entity
  --include net/minecraft/core/Vec3i
  --include net/minecraft/core/BlockPos
  --include net/minecraft/world/phys/Vec3
  --include net/minecraft/util/Mth
  --include net/minecraft/core/Direction
  --include net/minecraft/world/level/block/state/BlockState
  --include net/minecraft/world/level/block/Block
  --include net/minecraft/world/level/block/state/BlockBehaviour
  --include net/minecraft/core/particles/ParticleOptions
  --include net/minecraft/core/particles/ParticleType
  --include net/minecraft/core/particles/SimpleParticleType
  --enum-bridge net/minecraft/core/Direction
  --carrier-slot net/minecraft/world/level/block/state/BlockState:stateId
  --carrier-slot net/minecraft/world/level/block/Block:blockIndex
  --classfile-index "$SERVER_JAR"
  --dispatch-spec "$SPEC"
  --dispatch-out "$B/cpp"
)
# This MSYS bash expands `$` even inside single/hard quotes of a parenthesized array literal,
# so the nested-class enum bridges are appended as individual elements built from a runtime '$'.
DOLLAR=$(printf '\044')
GEN_ARGS[${#GEN_ARGS[@]}]="--enum-bridge"
GEN_ARGS[${#GEN_ARGS[@]}]="net/minecraft/core/Direction${DOLLAR}Axis"
GEN_ARGS[${#GEN_ARGS[@]}]="--enum-bridge"
GEN_ARGS[${#GEN_ARGS[@]}]="net/minecraft/core/Direction${DOLLAR}AxisDirection"
# The curated spec is the single source of truth for how many methods must be implemented;
# a spec entry the generator could not resolve would keep the count lower (and it warns).
EXPECTED_IMPLEMENTED=$(grep -vE '^#|^[[:space:]]*$' "$SPEC" | wc -l | tr -d ' ')

# ---------------------------------------------------------------- [1] generator + tree
log ""
log "=== [1/7] compile generator + generate curated tree and C++ dispatch table ==="
javac -encoding UTF-8 -Xlint:all -Werror -d "$B/nmsg" \
  $(find "$GEN_NMS/src" -name '*.java') 2>&1 | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "GENERATOR-COMPILE: FAIL"; exit 1; fi
if [ ! -f "$REAL_MAPPINGS" ]; then log "missing real mapping: $REAL_MAPPINGS"; exit 1; fi
# B is freshly created above; generate only into this run's private output tree.
java -cp "$B/nmsg" gen_nms.ShadowGenerator "${GEN_ARGS[@]}" \
  --out "$B/named" > "$B/generate.log" 2>&1
GEN_RC=$?
grep -E "dispatch table|dispatch spec|namespace right|warning: dropped" "$B/generate.log" | tee -a "$REPORT"
if [ "$GEN_RC" -ne 0 ] \
   || ! grep -q "implemented(curated handlers)=$EXPECTED_IMPLEMENTED" "$B/generate.log"; then
  log "GENERATOR: FAIL (expected implemented(curated handlers)=$EXPECTED_IMPLEMENTED)"; exit 1
fi
log "curated handlers implemented = $EXPECTED_IMPLEMENTED (spec lines)"

# ---------------------------------------------------------------- [1b] java_native bytecode proof
log ""
log "=== [1b/7] java_native bodies: real-bytecode pattern scan + curated-spec verification ==="
ASM_JAR="$(find "$REPO/_testserver/libraries/org/ow2/asm/asm" -name 'asm-*.jar' | head -1)"
if [ -z "$ASM_JAR" ]; then log "PATTERN-SCAN: FAIL (ASM jar not found)"; exit 1; fi
mkdir -p "$B/scan"
javac -encoding UTF-8 -proc:none -cp "$(cygpath -w "$ASM_JAR")" -d "$(cygpath -w "$B/scan")" \
  "$(cygpath -w "$GEN_NMS/test/dispatch/java/BodyPatternScan.java")" > "$B/scan-javac.log" 2>&1
if [ $? -ne 0 ]; then log "PATTERN-SCAN-COMPILE: FAIL"; cat "$B/scan-javac.log"; exit 1; fi
SCAN_CP="$(cygpath -w "$B/scan");$(cygpath -w "$ASM_JAR")"
java -cp "$SCAN_CP" BodyPatternScan scan "$(cygpath -w "$SERVER_JAR")" \
  "$(cygpath -w "$B/cpp/shadow_dispatch_table.h")" "$(cygpath -w "$B/patterns.tsv")" \
  | tee -a "$REPORT"
SCAN_RC=${PIPESTATUS[0]}
if [ "$SCAN_RC" -ne 0 ]; then log "PATTERN-SCAN: FAIL (rc=$SCAN_RC)"; exit 1; fi
java -cp "$SCAN_CP" BodyPatternScan verify "$(cygpath -w "$SERVER_JAR")" \
  "$(cygpath -w "$SPEC")" "$(cygpath -w "$B/patterns.tsv")" | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "PATTERN-VERIFY: FAIL"; exit 1; fi
log "PATTERN-VERIFY: PASS (every java_native line has a recognised real-bytecode pattern)"

# ---------------------------------------------------------------- [1b] determinism
log ""
log "=== [2/7] generator determinism: same inputs -> byte-identical table ==="
mkdir -p "$B/det1" "$B/det2"
java -cp "$B/nmsg" gen_nms.ShadowGenerator "${GEN_ARGS[@]}" \
  --dispatch-out "$B/det1" --out "$B/det-named1" > "$B/det1.log" 2>&1
java -cp "$B/nmsg" gen_nms.ShadowGenerator "${GEN_ARGS[@]}" \
  --dispatch-out "$B/det2" --out "$B/det-named2" > "$B/det2.log" 2>&1
DET_RC=0
for f in shadow_dispatch_table.h shadow_dispatch_table.cpp shadow_layout.h; do
  if cmp -s "$B/det1/$f" "$B/det2/$f"; then
    log "determinism PASS: $f byte-identical ($(wc -c < "$B/det1/$f" | tr -d ' ') bytes)"
  else
    log "determinism FAIL: $f differs"; DET_RC=1
  fi
done
for f in shadow_dispatch_table.h shadow_dispatch_table.cpp shadow_layout.h; do
  if ! cmp -s "$B/det1/$f" "$B/cpp/$f"; then
    log "determinism FAIL: $f differs from out/cpp"; DET_RC=1
  fi
done
# Also compare against the tree emitted in step 1 (Java side): ShadowIds + dispatch bodies.
if diff -r "$B/named/gen_nms/shadow/ShadowDispatch.java" "$B/det-named1/gen_nms/shadow/ShadowDispatch.java" > /dev/null; then
  log "determinism PASS: ShadowDispatch.java byte-identical"
else
  log "determinism FAIL: ShadowDispatch.java differs"; DET_RC=1
fi
# Whole-tree determinism: every generated Java file, the layout manifest and the C++ layout header.
if diff -r "$B/named" "$B/det-named1" > "$B/det-tree-diff.txt" 2>&1; then
  log "determinism PASS: generated shadow tree byte-identical ($(find "$B/named" -name '*.java' | wc -l | tr -d ' ') java files + layout manifest)"
else
  log "determinism FAIL: generated shadow tree differs (see $B/det-tree-diff.txt)"; head -10 "$B/det-tree-diff.txt"; DET_RC=1
fi
if [ "$DET_RC" -ne 0 ]; then log "DETERMINISM: FAIL"; exit 1; fi

# ---------------------------------------------------------------- [2] generated Java
log ""
log "=== [3/7] compile generated shadow tree + driver (0 error / 0 warning) ==="
JARS=("$SERVER_JAR")
if [ -d "$REPO/_testserver/libraries" ]; then
  while IFS= read -r jar; do JARS+=("$jar"); done < <(find "$REPO/_testserver/libraries" -name '*.jar')
fi
SERVER_CP=""
for jar in "${JARS[@]}"; do SERVER_CP="$SERVER_CP$(cygpath -w "$jar");"; done
SERVER_CP="${SERVER_CP%;}"
rm -rf "$B/classes"
mkdir -p "$B/classes"
while IFS= read -r src; do cygpath -w "$src"; done < <(find "$B/named" -name '*.java') > "$B/sources.txt"
JAVAC_LOG="$B/javac.log"
# Note: no -Xlint:all here — the generated tree intentionally uses raw mapped types
# (e.g. Codec) and the Paper jar carries annotations whose jars are not in the local
# library set; build-real-classes.ps1 compiles it the same way.  Warnings still fail the run.
javac -J-Duser.language=en -J-Duser.country=US -encoding UTF-8 -proc:none \
  -cp "$SERVER_CP" -d "$(cygpath -w "$B/classes")" "@$(cygpath -w "$B/sources.txt")" > "$JAVAC_LOG" 2>&1
JAVAC_RC=$?
cat "$JAVAC_LOG" >> "$REPORT"
if [ "$JAVAC_RC" -ne 0 ]; then log "SHADOW-CLASSES-BUILD: FAIL (javac rc=$JAVAC_RC)"; exit 1; fi
if grep -qiE '\bwarning:|error:' "$JAVAC_LOG"; then
  log "SHADOW-CLASSES-BUILD: FAIL (javac warnings/errors)"; exit 1
fi
log "javac: 0 error / 0 warning -> $B/classes"

# driver classes are compiled against the generated tree (which shadows net.minecraft.*).
# -Xlint:-classfile only silences "Cannot find annotation method 'value()' in type 'Contract'"
# warnings that come from the Paper jar carrying @Contract annotations whose annotation jar is
# not in the local library set; every lint on our own sources stays fatal (-Werror).
javac -J-Duser.language=en -J-Duser.country=US -encoding UTF-8 -proc:none \
  -Xlint:all -Xlint:-classfile -Werror \
  -cp "$(cygpath -w "$B/classes");$SERVER_CP" -d "$(cygpath -w "$B/classes")" \
  "$(cygpath -w "$GEN_NMS/test/dispatch/java/DispatchDriver.java")" > "$B/javac-driver.log" 2>&1
DRIVER_RC=$?
cat "$B/javac-driver.log" >> "$REPORT"
if [ "$DRIVER_RC" -ne 0 ] || grep -qiE '\bwarning:|error:' "$B/javac-driver.log"; then
  cat "$B/javac-driver.log"
  log "DRIVER-COMPILE: FAIL"; exit 1
fi
log "javac: driver 0 error / 0 warning"
# Ground truth for the ABI v3 Mth parity check: generated by calling the REAL server Mth with
# the same inputs (build/tmp/gen_mth_probe.py); the driver loads it as a classpath resource.
cp "$GEN_NMS/test/dispatch/java/mth-expected.tsv" "$B/classes/"
log "mth-expected.tsv: $(wc -l < "$GEN_NMS/test/dispatch/java/mth-expected.tsv" | tr -d ' ') ground-truth rows -> classes/"

# ---------------------------------------------------------------- [3] native bridge
log ""
log "=== [4/7] build isolated dispatch bridge from this run's generated table (0 error / 0 warning) ==="
NATIVE_OUT="$B/native"
DLL="$NATIVE_OUT/final/mcchajian_bridge.dll"
read_fingerprint() {
  awk -v name="$1" '$6 == name && $7 == "=" && $8 ~ /^0x[[:xdigit:]]+ULL;$/ {print substr($8, 3, length($8)-6)}' "$2"
}
TABLE_FP=$(read_fingerprint MC_SHADOW_TABLE_FINGERPRINT "$B/cpp/shadow_dispatch_table.h")
LAYOUT_FP=$(read_fingerprint MC_SHADOW_LAYOUT_FINGERPRINT "$B/cpp/shadow_layout.h")
TABLE_LAYOUT_FP=$(read_fingerprint MC_SHADOW_TABLE_LAYOUT_FINGERPRINT "$B/cpp/shadow_dispatch_table.h")
if [[ ! "$TABLE_FP" =~ ^[[:xdigit:]]{16}$ || ! "$LAYOUT_FP" =~ ^[[:xdigit:]]{16}$ || "$LAYOUT_FP" != "$TABLE_LAYOUT_FP" ]]; then
  log "FINGERPRINT-EXTRACT: FAIL (missing, malformed, or inconsistent generated fingerprints)"; exit 1
fi
log "generated table fingerprint=0x$TABLE_FP layout=0x$LAYOUT_FP"
native_args=( -ShadowDispatchTableDir "$(cygpath -w "$B/cpp")" -ShadowDispatchBuildDir "$(cygpath -w "$NATIVE_OUT")" )
powershell -NoProfile -ExecutionPolicy Bypass -File "$(cygpath -w "$REPO/scripts/build-native.ps1")" "${native_args[@]}" > "$B/native-build.log" 2>&1
NATIVE_RC=$?
if [ "$NATIVE_RC" -ne 0 ] || grep -qiE '\b(warning|error)([[:space:]]+[A-Z]+[0-9]+)?[[:space:]]*:' "$B/native-build.log"; then
  tail -50 "$B/native-build.log" | tee -a "$REPORT"
  log "NATIVE-BUILD: FAIL (rc=$NATIVE_RC; see $B/native-build.log)"; exit 1
fi
if [ ! -f "$DLL" ]; then
  log "NATIVE-BUILD: FAIL (isolated bridge DLL missing)"; exit 1
fi
log "native build: 0 error / 0 warning -> $DLL"

# ---------------------------------------------------------------- [4] C++ table + harness
log ""
log "=== [5/7] compile generated table as standalone TU + build harness (0 warning) ==="
powershell -NoProfile -ExecutionPolicy Bypass -File "$GEN_NMS/test/dispatch/build-dispatch-harness.ps1" \
  -OutDir "$(cygpath -w "$B")" -BridgeDir "$(cygpath -w "$NATIVE_OUT/final")" 2>&1 | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "HARNESS-BUILD: FAIL"; exit 1; fi

# standalone compile of the generated table .cpp with the same warning level
cat > "$B/compile-table.ps1" <<'PS1'
$ErrorActionPreference = 'Stop'
$Repo = $env:MCCHAJIAN_REPO
$B = $env:MCCHAJIAN_OUT
. (Join-Path $Repo 'scripts\env-cpp.ps1') -Quiet
Push-Location $B
try {
  $out = & cl.exe /nologo /c /W4 /EHsc /std:c++20 /utf-8 /MD `
    /Fo:"$B\shadow_dispatch_table.obj" "$B\cpp\shadow_dispatch_table.cpp" 2>&1
  $out | ForEach-Object { Write-Host $_ }
  if ($LASTEXITCODE -ne 0) { throw "cl failed (exit $LASTEXITCODE)" }
  $warnings = @($out | Where-Object { $_ -match 'warning\s+[A-Z]+\d+' })
  if ($warnings.Count -gt 0) { throw ("cl reported $($warnings.Count) warning(s)") }
}
finally { Pop-Location }
Write-Host "[compile-table] ok, warnings=0"
PS1
MCCHAJIAN_REPO="$(cygpath -w "$REPO")" MCCHAJIAN_OUT="$(cygpath -w "$B")" \
  powershell -NoProfile -ExecutionPolicy Bypass -File "$(cygpath -w "$B/compile-table.ps1")" \
  >> "$REPORT" 2>&1
if [ $? -ne 0 ]; then log "TABLE-COMPILE: FAIL"; exit 1; fi

# ---------------------------------------------------------------- [4]/[5] e2e runs
CLASSES="$(cygpath -w "$B/classes")"
JAVA_CP="$CLASSES;$SERVER_CP"
if ! cmp -s "$DLL" "$B/mcchajian_bridge.dll"; then
  log "HARNESS-BRIDGE: FAIL (staged DLL differs from isolated build)"; exit 1
fi
BRIDGE_HASH=$(sha256sum "$DLL") || exit 1
log "harness bridge sha256: ${BRIDGE_HASH%% *}"
DLL="$(cygpath -w "$B/mcchajian_bridge.dll")"
HARNESS="$B/HostShadowDispatch.exe"

log ""
log "=== [6/7] host mode: RegisterNatives + host tick + entity pool + world time/store ==="
# Real C++ world data for the expanded handlers: the chunk store is loaded from the frozen
# fixture (read-only) and the world-time state machine is ticked by the harness.
export MCCHAJIAN_REGION_DIR="$(cygpath -w "$REPO/fixtures/world-20261209/region")"
"$HARNESS" "$JAVA_CP" "$DLL" host "$TABLE_FP" "$LAYOUT_FP" 2>&1 | tee -a "$REPORT"
HOST_RC=${PIPESTATUS[0]}

log ""
log "=== [7/7] load mode: no RegisterNatives, Java System.load(in library) path ==="
"$HARNESS" "$JAVA_CP" "$DLL" load "$TABLE_FP" "$LAYOUT_FP" 2>&1 | tee -a "$REPORT"
LOAD_RC=${PIPESTATUS[0]}

# ---------------------------------------------------------------- verdict
log ""
if [ "$HOST_RC" -eq 0 ] && [ "$LOAD_RC" -eq 0 ]; then
  log "SHADOW-DISPATCH E2E: PASS (host=$HOST_RC load=$LOAD_RC)"
  log "report: $REPORT"
  exit 0
fi
log "SHADOW-DISPATCH E2E: FAIL (host=$HOST_RC load=$LOAD_RC)"
log "report: $REPORT"
exit 1
