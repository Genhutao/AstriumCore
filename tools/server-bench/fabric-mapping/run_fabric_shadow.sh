#!/usr/bin/env bash
# ============================================================================
#  run_fabric_shadow.sh - reproducible build of the real Fabric intermediary
#  1.21.11 shadow tree, C++ dispatch table, coverage report and mapping sample
#  validation (task-178).
#
#  Pipeline:
#    raw Fabric intermediary tiny + Mojang ProGuard + obf server jar
#      -> build_merged_mapping.py   (official <-> intermediary <-> named tiny)
#      -> gen_nms.ShadowGenerator   (source tree + C++ dispatch/layout tables)
#      -> javac                     (classes-real-intermediary, must be 0 error)
#      -> coverage.py               (heavy-mod reference coverage JSON)
#      -> validate_mapping.py       (random-sample end-to-end validation JSON)
#
#  Usage:
#    bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh [OUT_ROOT]
#
#  OUT_ROOT defaults to <repo>/build/fabric-intermediary.  The final workspace
#  artifacts were produced with the defaults (see docs/audits/2026-12-15-fabric-intermediary.md).
#
#  Environment overrides:
#    MCCHAJIAN_REPO        local Minecraft/Paper cache root (default /j/MC-chajian)
#    MCCHAJIAN_HEAVY_PACK  heavy mod jar directory   (default <repo>/build/heavy-pack/jars)
#    JAVA_HOME / JAVAC     JDK 21 (defaults to `javac` on PATH)
#    REBUILD_MAPPING=1     rebuild the merged tiny even if it already exists
#  Flags (environment): SKIP_COVERAGE=1, SKIP_VALIDATE=1, SKIP_JAVAC=1
# ============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/../../.." && pwd)"
OUT_ROOT="${1:-$ROOT/build/fabric-intermediary}"
OUT_ROOT="$(mkdir -p "$OUT_ROOT" && cd "$OUT_ROOT" && pwd)"
winpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }
OUT_ROOT_W="$(winpath "$OUT_ROOT")"
MC_REPO="${MCCHAJIAN_REPO:-/j/MC-chajian}"
[ -d "$MC_REPO" ] || MC_REPO="J:/MC-chajian"
MC_REPO_W="$(winpath "$MC_REPO")"
HEAVY_PACK="${MCCHAJIAN_HEAVY_PACK:-$ROOT/build/heavy-pack/jars}"
JAVAC="${JAVAC:-javac}"
JAVA="${JAVA:-java}"
PY="${PYTHON:-python}"
FABRIC_TINY="$ROOT/build/lead-recipe/intermediary-mappings.tiny"
PROGUARD="$MC_REPO/build/tmp/traffic/client-mappings-1.21.11.txt"
SERVER_JAR="$MC_REPO/build/tmp/server-1.21.11.jar"
CLIENT_JAR="$MC_REPO/_testserver/cache/client_1.21.11.jar"
PAPER_JAR="$MC_REPO/_testserver/versions/1.21.11/paper-1.21.11.jar"
LIB_DIR="$MC_REPO/_testserver/libraries"
MAP_DIR="$OUT_ROOT/mappings"
MERGED_TINY="$MAP_DIR/fabric-1.21.11-official-intermediary-named.tiny"
MERGE_REPORT="$MAP_DIR/merge-report.json"

TOOLS="$ROOT/tools/server-bench/fabric-mapping"
GEN_SRC="$ROOT/tools/codegen/gen-nms/src/gen_nms"
DISPATCH_SPEC="$ROOT/tools/codegen/gen-nms/dispatch/curated-methods.txt"
CTOR_TOOL="$ROOT/tools/codegen/gen-nms/ctor_plan.py"
SEED_TOOL="$ROOT/tools/codegen/gen-nms/static_seed_plan.py"

say() { printf '\n== %s ==\n' "$*"; }
need() { [ -e "$1" ] || { echo "missing input: $1" >&2; exit 2; }; }

for f in "$FABRIC_TINY" "$PROGUARD" "$SERVER_JAR" "$PAPER_JAR" "$DISPATCH_SPEC"; do need "$f"; done

# ------------------------------------------------------------------ [1] merged mapping
say "[1/6] merged official <-> intermediary <-> named mapping"
mkdir -p "$MAP_DIR"
if [ "${REBUILD_MAPPING:-0}" = "1" ] || [ ! -f "$MERGED_TINY" ] || [ ! -f "$MERGE_REPORT" ]; then
  ( cd "$TOOLS" && "$PY" build_merged_mapping.py \
      --intermediary-tiny "$(winpath "$FABRIC_TINY")" \
      --proguard "$(winpath "$PROGUARD")" \
      --server-jar "$(winpath "$SERVER_JAR")" \
      --out "$(winpath "$MERGED_TINY")" \
      --report "$(winpath "$MERGE_REPORT")" ) | tee "$OUT_ROOT/merge.log"
else
  echo "reusing $MERGED_TINY (set REBUILD_MAPPING=1 to regenerate)"
fi

# ------------------------------------------------------------------ [1b] ctor plan
say "[1b/6] real parameterized constructor plan from server jar bytecode"
"$PY" "$(winpath "$CTOR_TOOL")" "$(winpath "$SERVER_JAR")" "$(winpath "$MERGED_TINY")" \
  "$(winpath "$OUT_ROOT/ctor-plan.tsv")" | tee "$OUT_ROOT/ctor-plan.log"
"$PY" -B "$(winpath "$ROOT/tools/codegen/gen-nms/block_property_plan.py")" "$(winpath "$MERGED_TINY")" \
  "$(winpath "$SERVER_JAR")" "$(winpath "$OUT_ROOT/ctor-plan.tsv")"

# ------------------------------------------------------------------ [1c] static seed plan
say "[1c/6] static seed plan (Blocks / ToolMaterial / GameRuleCategory)"
"$PY" "$(winpath "$SEED_TOOL")" "$(winpath "$MERGED_TINY")" \
  "$(winpath "$OUT_ROOT/static-seeds.tsv")" "$(winpath "$SERVER_JAR")" | tee "$OUT_ROOT/static-seed.log"

# ------------------------------------------------------------------ [2] generator
say "[2/6] compile gen-nms generator"
rm -rf "$OUT_ROOT/gen-build"
mkdir -p "$OUT_ROOT/gen-build"
"$JAVAC" -J-Duser.language=en -J-Duser.region=US -encoding UTF-8 -d "$OUT_ROOT_W/gen-build" "$GEN_SRC"/*.java
echo "generator classes: $(find "$OUT_ROOT/gen-build" -name '*.class' | wc -l | tr -d ' ')"

# ------------------------------------------------------------------ [3] generate tree + tables
say "[3/6] generate intermediary shadow tree + C++ dispatch table"
rm -rf "$OUT_ROOT/source-intermediary" "$OUT_ROOT/cpp"
mkdir -p "$OUT_ROOT/source-intermediary"
"$PY" -B "$(winpath "$ROOT/tools/codegen/gen-nms/attribute_plan.py")" "$(winpath "$MERGED_TINY")" \
  "$(winpath "$SERVER_JAR")" "$(winpath "$DISPATCH_SPEC")" "$OUT_ROOT_W/dispatch-attributes.txt" \
  "$OUT_ROOT_W/source-intermediary/net/minecraft/ShadowAttributePlan.java"
"$JAVA" -cp "$OUT_ROOT_W/gen-build" gen_nms.ShadowGenerator \
  "$(winpath "$MERGED_TINY")" "$OUT_ROOT_W/source-intermediary" 0 \
  --namespace intermediary --primary named \
  --filter net/minecraft --only-classfile-indexed \
  --classfile-index "$(winpath "$SERVER_JAR")" --classfile-index-ns official \
  --enum-bridge-all \
  --carrier-slot net/minecraft/world/level/block/state/BlockState:stateId \
  --carrier-slot net/minecraft/world/level/block/Block:blockIndex \
  --dispatch-spec "$OUT_ROOT_W/dispatch-attributes.txt" \
  --ctor-plan "$(winpath "$OUT_ROOT/ctor-plan.tsv")" \
  --dispatch-out "$OUT_ROOT_W/cpp" > "$OUT_ROOT/generate.log" 2>&1
grep -v 'shadow cell width conflict' "$OUT_ROOT/generate.log" \
  | grep -E 'mapping classes|enum bridges|pruned enum|carrier slots|dispatch table|dispatch spec|namespace intermediary|shadow layout|done'

# extra hand-written classes merged into the generated tree (e.g. concrete implementations of
# mapped interfaces); copied before javac so they are compiled with the tree.
if [ -d "$ROOT/tools/codegen/gen-nms/extra-src" ]; then
  cp -r "$ROOT/tools/codegen/gen-nms/extra-src/." "$OUT_ROOT/source-intermediary/"
  echo "extra-src: $(find "$ROOT/tools/codegen/gen-nms/extra-src" -name '*.java' | wc -l | tr -d ' ') file(s)"
fi

# Fabric's pre-transform tooltip scan needs the original, rather than generated, ItemStack body.
"$PY" "$(winpath "$ROOT/tools/codegen/gen-nms/tooltip_order.py")" "$(winpath "$MERGED_TINY")" \
  "$(winpath "$SERVER_JAR")" "$OUT_ROOT_W/source-intermediary/net/minecraft/ShadowTooltipOrder.java"

# Decode fixed-price listings and preserve positional boundaries for Fabric's append-only API.
"$PY" -B "$(winpath "$ROOT/tools/codegen/gen-nms/trade_plan.py")" "$(winpath "$MERGED_TINY")" \
  "$(winpath "$SERVER_JAR")" "$OUT_ROOT_W/source-intermediary/net/minecraft/ShadowTradeTables.java"
"$PY" -B "$(winpath "$ROOT/tools/codegen/gen-nms/compost_plan.py")" "$(winpath "$MERGED_TINY")" \
  "$(winpath "$SERVER_JAR")" "$OUT_ROOT_W/source-intermediary/net/minecraft/ShadowCompost.java"
"$PY" -B "$(winpath "$ROOT/tools/codegen/gen-nms/tracked_plan.py")" "$(winpath "$MERGED_TINY")" \
  "$(winpath "$SERVER_JAR")" "$OUT_ROOT_W/source-intermediary/net/minecraft/ShadowTrackedData.java"

# ------------------------------------------------------------------ [4] javac full tree
say "[4/6] javac full tree (4376 sources, --release 21)"
"$PY" - "$OUT_ROOT_W" <<'PY'
import glob, os, sys
out_root = sys.argv[1].replace('\\', '/')
files = sorted(glob.glob(os.path.join(out_root, 'source-intermediary', '**', '*.java'), recursive=True))
with open(os.path.join(out_root, 'sources-fwd.txt'), 'w') as fh:
    fh.write('\n'.join(os.path.abspath(f).replace('\\', '/') for f in files) + '\n')
with open(os.path.join(out_root, 'sources.txt'), 'w') as fh:
    fh.write('\n'.join(os.path.abspath(f) for f in files) + '\n')
print('sources:', len(files))
PY
if [ "${SKIP_JAVAC:-0}" = "1" ]; then
  echo "SKIP_JAVAC=1: skipping javac"
else
  CP="$(winpath "$PAPER_JAR")"
  while IFS= read -r jar; do CP="$CP;$(winpath "$jar")"; done < <(find "$LIB_DIR" -name '*.jar' | sort)
  STAGE="$OUT_ROOT/classes-real-intermediary.stage.$$"
  rm -rf "$STAGE" "$OUT_ROOT/classes-real-intermediary"
  mkdir -p "$STAGE"
  set +e
  "$JAVAC" -J-Duser.language=en -J-Duser.region=US -J-Xmx6g -nowarn -encoding UTF-8 --release 21 -proc:none \
    -cp "$CP" -d "$(winpath "$STAGE")" "@$(winpath "$OUT_ROOT/sources-fwd.txt")" > "$OUT_ROOT/javac.log" 2>&1
  RC=$?
  set -e
  ERRORS=$(grep -c 'error:' "$OUT_ROOT/javac.log" || true)
  echo "javac exit=$RC errors=$ERRORS"
  if [ "$RC" -ne 0 ] || [ "$ERRORS" -ne 0 ]; then
    tail -20 "$OUT_ROOT/javac.log" >&2
    echo "TREE-JAVAC: FAIL" >&2
    exit 1
  fi
  "$PY" -B "$(winpath "$ROOT/tools/codegen/gen-nms/netty_buffers.py")" "$(winpath "$MERGED_TINY")" \
    "$(winpath "$SERVER_JAR")" "$(winpath "$STAGE")" --libraries "$(winpath "$LIB_DIR")"
  mv "$STAGE" "$OUT_ROOT/classes-real-intermediary"
  echo "TREE-JAVAC: OK ($(find "$OUT_ROOT/classes-real-intermediary" -name '*.class' | wc -l | tr -d ' ') classes)"
fi

# ------------------------------------------------------------------ [5] fingerprint consistency
say "[5/6] Java <-> C++ dispatch table fingerprint consistency"
JAVAP="${JAVAP:-javap}"
FP_JAVA_DEC=$("$JAVAP" -p -constants -cp "$OUT_ROOT_W/classes-real-intermediary" gen_nms.shadow.ShadowDispatch 2>/dev/null \
  | sed -n 's/.*TABLE_FINGERPRINT = \(-\?[0-9]*\)l;.*/\1/p' | head -1)
read -r FP_CPP COUNT_CPP LAYOUT < <("$PY" - "$OUT_ROOT_W/cpp/shadow_dispatch_table.h" <<'PY'
import re, sys
# header metadata is at the top of the file; read a bounded prefix so the huge table
# body never has to be scanned by sed/regex.
head = open(sys.argv[1], encoding='utf-8', errors='replace').read(20000)
def grab(name, pat):
    m = re.search(name + pat, head)
    return m.group(1) if m else '?'
print(grab('MC_SHADOW_TABLE_FINGERPRINT', r'\s*=\s*0x([0-9A-Fa-f]+)ULL'),
      grab('MC_SHADOW_TABLE_COUNT', r'\s*=\s*(\d+)u'),
      grab('MC_SHADOW_TABLE_LAYOUT_FINGERPRINT', r'\s*=\s*0x([0-9A-Fa-f]+)ULL'))
PY
)
FP_JAVA_HEX=$("$PY" -c "import sys; print('%016X' % (int(sys.argv[1]) & 0xFFFFFFFFFFFFFFFF))" "${FP_JAVA_DEC:-0}")
echo "java TABLE_FINGERPRINT = 0x$FP_JAVA_HEX"
echo "cpp  TABLE_FINGERPRINT = 0x$FP_CPP  entries=$COUNT_CPP"
if [ "$FP_JAVA_HEX" != "$FP_CPP" ]; then
  echo "FINGERPRINT-MISMATCH" >&2
  exit 1
fi
echo "FINGERPRINT: MATCH"
echo "cpp layout-fingerprint   = 0x$LAYOUT"

# ------------------------------------------------------------------ [6] coverage + validation
if [ "${SKIP_COVERAGE:-0}" != "1" ] && [ -d "$HEAVY_PACK" ]; then
  say "[6a/6] coverage of heavy-mod references"
  "$PY" "$TOOLS/coverage.py" \
    --tree "$OUT_ROOT_W/classes-real-intermediary" \
    --mapping "$(winpath "$MERGED_TINY")" \
    --heavy-pack "$(winpath "$HEAVY_PACK")" \
    --out "$OUT_ROOT_W/coverage.json" --all | tail -n 8
fi
if [ "${SKIP_VALIDATE:-0}" != "1" ]; then
  say "[6b/6] mapping / tree random-sample validation"
  "$PY" "$TOOLS/validate_mapping.py" \
    --merged "$(winpath "$MERGED_TINY")" \
    --fabric-tiny "$(winpath "$FABRIC_TINY")" \
    --proguard "$(winpath "$PROGUARD")" \
    --server-jar "$(winpath "$SERVER_JAR")" \
    --client-jar "$(winpath "$CLIENT_JAR")" \
    --tree "$OUT_ROOT_W/classes-real-intermediary" \
    --merge-report "$(winpath "$MERGE_REPORT")" \
    --out "$OUT_ROOT_W/mapping-sample-validation.json" | tail -n 8
fi

say "DONE"
echo "out root : $OUT_ROOT"
echo "tree     : $OUT_ROOT/classes-real-intermediary"
echo "cpp      : $OUT_ROOT/cpp (TABLE_FINGERPRINT=0x$FP_CPP, entries=$COUNT_CPP, layout=0x$LAYOUT)"
echo "coverage : $OUT_ROOT/coverage.json"
echo "mapping  : $OUT_ROOT/mapping-sample-validation.json"
