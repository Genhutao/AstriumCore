#!/usr/bin/env bash
# ============================================================================
#  Shadow runtime end-to-end: "load mod -> mixin into shadow class -> call the
#  shadow method and read real C++ data".
#
#  This wires the generated shadow tree into a runtime classpath (exactly what the
#  host main.cpp change does) and proves the chain in one process:
#
#    [1] generator javac + regenerate out/real/named (single source of truth)
#    [2] out/real/named/**.java -> classes-real-named/ (stable classpath dir)
#    [3] compile the Java E2E driver + the test mod (mixin) against java/rt
#    [4] build the host harness against the PRODUCTION bridge DLL
#    [5] derive accessor slots from generated source + shadow-layout.tsv
#    [6] run host mode  : C++ RegisterNatives (host authority, no System.load)
#    [7] run load mode  : no RegisterNatives; ShadowMemory System.load + duplicate tolerance
#    [8] run standalone : plain `java`, library discovered via -Dmcchajian.shadow.library
#
#  Usage:  bash tools/codegen/gen-nms/test/shadow/run-runtime-e2e.sh
#  Exit:   0 = all assertions PASS.
# ============================================================================
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 2
GEN_NMS="$(pwd)"
REPO="$(cd "$GEN_NMS/../../.." && pwd)"
B="$GEN_NMS/build/tmp/shadow-runtime"
REPORT="$GEN_NMS/reports/83-shadow-runtime-e2e.txt"
REAL_MAPPINGS="$REPO/_testserver/plugins/.paper-remapped/mappings/reversed/5028247881868F33795961B8387BB1B13C018B83E4523A77C8A8D8EFCD8F6FEE.tiny"
SERVER_JAR="$REPO/_testserver/versions/1.21.11/paper-1.21.11.jar"

mkdir -p "$B"
: > "$REPORT"
log() { echo "$@" | tee -a "$REPORT"; }

log "=== Shadow runtime E2E (gen-nms shadow tree -> host classpath -> mixin -> C++ memory) ==="
log "repo: $REPO"
log "date: $(date '+%Y-%m-%d %H:%M:%S')"

# ---------------------------------------------------------------- [1] generator
log ""
log "=== [1/8] compile gen-nms generator + regenerate out/real/named ==="
rm -rf "$GEN_NMS/build/tmp/nmsg"
mkdir -p "$GEN_NMS/build/tmp/nmsg"
javac -encoding UTF-8 -d "$GEN_NMS/build/tmp/nmsg" $(find "$GEN_NMS/src" -name '*.java') 2>&1 | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "GENERATOR-COMPILE: FAIL"; exit 1; fi
if [ ! -f "$REAL_MAPPINGS" ]; then log "missing real mapping: $REAL_MAPPINGS"; exit 1; fi
rm -rf "$GEN_NMS/out/real/named"
java -cp "$GEN_NMS/build/tmp/nmsg" gen_nms.ShadowGenerator \
  --mappings "$REAL_MAPPINGS" --role left=spigot --role right=named --primary named \
  --namespace named --filter net/minecraft/ --limit 200 \
  --classfile-index "$SERVER_JAR" \
  --out "$GEN_NMS/out/real/named" > "$B/gen-named.log" 2>&1
GEN_RC=$?
tail -3 "$B/gen-named.log" | tee -a "$REPORT"
log "generated sources: $(find "$GEN_NMS/out/real/named" -name '*.java' | wc -l)"
if [ "$GEN_RC" -ne 0 ]; then log "GENERATOR: FAIL"; exit 1; fi

# ---------------------------------------------------------------- [2] classes dir
log ""
log "=== [2/8] compile out/real/named -> classes-real-named (stable runtime classpath) ==="
powershell -NoProfile -ExecutionPolicy Bypass -File "$GEN_NMS/build-real-classes.ps1" -Clean 2>&1 | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "SHADOW-CLASSES-BUILD: FAIL"; exit 1; fi

# ---------------------------------------------------------------- [3] java driver + mod
log ""
log "=== [3/8] compile Java driver + test mod (mixin) against java/rt ==="
RT="$REPO/java/rt/build/classes"
RT_W="$(cygpath -w "$RT")"
SHADOW_CP="$GEN_NMS/classes-real-named"
SHADOW_CP_W="$(cygpath -w "$SHADOW_CP")"
ASM_CP="$(cygpath -w "$REPO/_testserver/libraries/org/ow2/asm/asm/9.9.1/asm-9.9.1.jar");$(cygpath -w "$REPO/_testserver/libraries/org/ow2/asm/asm-tree/9.9.1/asm-tree-9.9.1.jar");$(cygpath -w "$REPO/_testserver/libraries/org/ow2/asm/asm-commons/9.9.1/asm-commons-9.9.1.jar")"
DRIVER_CP="$RT_W;$SHADOW_CP_W;$ASM_CP"
rm -rf "$B/driver-classes" "$B/mod-classes" "$B/mod-jar"
mkdir -p "$B/driver-classes" "$B/mod-classes" "$B/mod-jar"
javac -encoding UTF-8 -proc:none -cp "$DRIVER_CP" -d "$B/driver-classes" \
  $(find "$GEN_NMS/test/shadow/runtime/java" -name '*.java') 2>&1 | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "DRIVER-COMPILE: FAIL"; exit 1; fi
javac -encoding UTF-8 -proc:none -cp "$DRIVER_CP;$(cygpath -w "$B/driver-classes")" -d "$B/mod-classes" \
  $(find "$GEN_NMS/test/shadow/runtime/mod" -name '*.java') 2>&1 | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "MOD-COMPILE: FAIL"; exit 1; fi
cp -r "$B/mod-classes"/* "$B/mod-jar"/
cat > "$B/mod-jar/shadowmod.mixins.json" <<'JSON'
{"required":true,"package":"shadowmod.mixin","compatibilityLevel":"JAVA_21","mixins":["MixinAdvancementProgress"],"client":[],"server":[],"injectors":{"defaultRequire":1}}
JSON
(cd "$B/mod-jar" && jar cf "$B/shadowmod.jar" .) 2>&1 | tee -a "$REPORT"
if [ ! -f "$B/shadowmod.jar" ]; then log "MOD-JAR: FAIL"; exit 1; fi
log "mod jar: $B/shadowmod.jar ($(jar tf "$B/shadowmod.jar" | wc -l) entries)"

# ---------------------------------------------------------------- [4] harness
log ""
log "=== [4/8] build embedding-host harness against the production bridge DLL ==="
powershell -NoProfile -ExecutionPolicy Bypass -File "$GEN_NMS/test/shadow/runtime/build-runtime-host.ps1" \
  -OutDir "$(cygpath -w "$B")" 2>&1 | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "HARNESS-BUILD: FAIL"; exit 1; fi

# ---------------------------------------------------------------- [5] accessor points
log ""
log "=== [5/8] derive accessor slots from generated source + shadow-layout.tsv ==="
PYTHON="python"
command -v python >/dev/null 2>&1 || PYTHON="python3"
"$PYTHON" "$GEN_NMS/test/shadow/runtime/gen-points.py" "$GEN_NMS" 2>&1 | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "POINTS: FAIL"; exit 1; fi
"$PYTHON" "$GEN_NMS/test/shadow/runtime/gen-points.py" "$GEN_NMS" > "$B/shadow-points.tsv" 2>/dev/null

# ---------------------------------------------------------------- [6]/[7] host + load modes
JVM_CP="$(cygpath -w "$B/driver-classes");$SHADOW_CP_W;$RT_W;$ASM_CP"
HARNESS="$B/HostShadowRuntime.exe"
DLL="$B/mcchajian_bridge.dll"

log ""
log "=== [6/8] host mode: C++ RegisterNatives (host authority, generated Java does not load) ==="
"$HARNESS" "$JVM_CP" "$(cygpath -w "$DLL")" "$(cygpath -w "$B/shadow-points.tsv")" \
  "$(cygpath -w "$B/shadowmod.jar")" "$(cygpath -w "$SHADOW_CP")" host 2>&1 | tee -a "$REPORT"
HOST_RC=${PIPESTATUS[0]}

log ""
log "=== [7/8] load mode: no RegisterNatives; ShadowMemory System.load + duplicate tolerance ==="
"$HARNESS" "$JVM_CP" "$(cygpath -w "$DLL")" "$(cygpath -w "$B/shadow-points.tsv")" \
  "$(cygpath -w "$B/shadowmod.jar")" "$(cygpath -w "$SHADOW_CP")" load 2>&1 | tee -a "$REPORT"
LOAD_RC=${PIPESTATUS[0]}

# ---------------------------------------------------------------- [8] standalone
log ""
log "=== [8/8] standalone java: -Dmcchajian.shadow.library fallback (no embedding host) ==="
java -Dmcchajian.shadow.library="$(cygpath -w "$DLL")" -cp "$JVM_CP" shadowrt.RuntimeDriver \
  "$(cygpath -w "$DLL")" 2>&1 | tee -a "$REPORT"
STANDALONE_RC=${PIPESTATUS[0]}

# ---------------------------------------------------------------- verdict
log ""
if [ "$HOST_RC" -eq 0 ] && [ "$LOAD_RC" -eq 0 ] && [ "$STANDALONE_RC" -eq 0 ]; then
  log "SHADOW-RUNTIME E2E: PASS (host=$HOST_RC load=$LOAD_RC standalone=$STANDALONE_RC)"
  log "report: $REPORT"
  exit 0
fi
log "SHADOW-RUNTIME E2E: FAIL (host=$HOST_RC load=$LOAD_RC standalone=$STANDALONE_RC)"
log "report: $REPORT"
exit 1
