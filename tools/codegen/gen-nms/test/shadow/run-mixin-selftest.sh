#!/usr/bin/env bash
# ============================================================================
#  Run the claude Mixin converter self test against the REAL generated shadow tree.
#
#  Context: since the shadow-memory brick landed, a generated shadow class allocates a
#  C++ block in its constructor, so the converter self test's "real shadow class" case
#  needs the bridge library to be reachable.  The generated ShadowMemory now binds itself
#  from -Dmcchajian.shadow.library; this wrapper supplies the production bridge DLL and
#  regenerates build/tmp/compile-real from the *current* generated tree first.
#
#  Usage: bash tools/codegen/gen-nms/test/shadow/run-mixin-selftest.sh
#  Exit:  0 = 37/37 PASS
# ============================================================================
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 2
GEN_NMS="$(pwd)"
REPO="$(cd "$GEN_NMS/../../.." && pwd)"
B="$GEN_NMS/build/tmp"
REPORT="$GEN_NMS/reports/84-mixin-selftest-runtime.txt"

: > "$REPORT"
log() { echo "$@" | tee -a "$REPORT"; }

log "=== Mixin converter self test against the generated shadow tree ==="
log "repo: $REPO"
log "date: $(date '+%Y-%m-%d %H:%M:%S')"

# Production bridge DLL (the same file the host loads).
DLL="$REPO/build/native/msvc-x64-debug/mcchajian_bridge.dll"
if [ ! -f "$DLL" ]; then
  log "missing bridge DLL: $DLL (run scripts/build-native.ps1 first)"
  exit 1
fi

# javac classpath for the generated tree: local Paper named server jar + libraries.
CP_FILE="$B/real-cp.txt"
if [ ! -f "$CP_FILE" ]; then
  python - "$REPO" "$CP_FILE" <<'PY'
import glob, os, sys
repo, out = sys.argv[1], sys.argv[2]
root = repo + "/_testserver"
jars = [root + "/versions/1.21.11/paper-1.21.11.jar"]
jars += sorted(glob.glob(root + "/libraries/**/*.jar", recursive=True))
open(out, "w").write(";".join(jars))
PY
fi
CP=$(cat "$CP_FILE")

# compile-real = current generated flat tree (what verify.sh step 9 produces).
cd "$GEN_NMS" || exit 2
rm -rf "$B/compile-real"
mkdir -p "$B/compile-real"
log ""
log "=== compile out/real/named-flat -> build/tmp/compile-real ==="
javac -encoding UTF-8 -nowarn -cp "$CP" -d "$(cygpath -w "$B/compile-real")" \
  $(find out/real/named-flat -name '*.java') 2>&1 | tee -a "$REPORT"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then log "COMPILE-REAL: FAIL"; exit 1; fi
log "compiled classes: $(find "$B/compile-real" -name '*.class' | wc -l)"

ASM_CP="$(cygpath -wa "$REPO/_testserver/libraries/org/ow2/asm/asm/9.9.1/asm-9.9.1.jar");$(cygpath -wa "$REPO/_testserver/libraries/org/ow2/asm/asm-tree/9.9.1/asm-tree-9.9.1.jar");$(cygpath -wa "$REPO/_testserver/libraries/org/ow2/asm/asm-commons/9.9.1/asm-commons-9.9.1.jar")"

log ""
log "=== run MixinSelfTest (ShadowMemory binds the production bridge DLL) ==="
java -Dmcchajian.shadow.library="$(cygpath -wa "$DLL")" \
  -Dmixtest.shadowDir="$(cygpath -wa "$B/compile-real")" \
  -cp "$(cygpath -wa "$REPO/java/rt/build/classes");$ASM_CP" \
  com.mcchajian.rt.mixin.selftest.MixinSelfTest 2>&1 | tee -a "$REPORT"
RC=${PIPESTATUS[0]}
log ""
if [ "$RC" -eq 0 ]; then
  log "MIXIN-SELFTEST: PASS"
else
  log "MIXIN-SELFTEST: FAIL (exit $RC)"
fi
log "report: $REPORT"
exit "$RC"
