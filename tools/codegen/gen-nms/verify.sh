#!/usr/bin/env bash
# End-to-end verification for the NMS shadow class generator (M-A).
#
#   tools/codegen/gen-nms/verify.sh
#
# Produces:
#   build/tmp/nmsg/                          compiled generator
#   build/tmp/compile-*                      javac output of the generated Java
#   out/sample-mojang/                       ProGuard (2 namespaces) sample output
#   out/sample-tiny3/                        Tiny v2 merge sample output (3 namespaces)
#   out/real/named|spigot|named-flat/        real 6.4 MB Paper/Tiny mapping output
#   reports/                                 collected evidence (logs, greps, class lists)
#
# Notes: only touches tools/codegen/gen-nms/** and build/tmp/nmsg (never the main build).
set -uo pipefail
cd "$(dirname "$0")"
REPO="$(cd ../../.. && pwd -W 2>/dev/null || pwd)"
BUILD=build/tmp/nmsg
OUT=out
REP=reports
TMP=build/tmp
REAL_MAPPINGS="$REPO/_testserver/plugins/.paper-remapped/mappings/reversed/5028247881868F33795961B8387BB1B13C018B83E4523A77C8A8D8EFCD8F6FEE.tiny"
SERVER_JAR="$REPO/_testserver/versions/1.21.11/paper-1.21.11.jar"
mkdir -p "$BUILD" "$OUT" "$REP" "$TMP"
PASS=0
FAIL=0
ok()   { echo "[PASS] $1"; PASS=$((PASS+1)); }
bad()  { echo "[FAIL] $1"; FAIL=$((FAIL+1)); }

echo "================================================================"
echo " 1. compile the generator"
echo "================================================================"
rm -rf "$BUILD"
mkdir -p "$BUILD"
javac -encoding UTF-8 -d "$BUILD" $(find src -name '*.java') > "$REP/01-generator-javac.txt" 2>&1
if [ $? -eq 0 ]; then ok "generator javac (0 error)"; else bad "generator javac"; cat "$REP/01-generator-javac.txt"; exit 1; fi
echo "javac: OK ($(find src -name '*.java' | wc -l) source files -> $BUILD)" | tee -a "$REP/01-generator-javac.txt"

echo
echo "================================================================"
echo " 2. local mapping asset scan (no network)"
echo "================================================================"
{
  echo "# local mapping scan, repo=$REPO"
  echo
  echo "## Mojang ProGuard style files (server.txt / client.txt / *.srg) under _testserver"
  find "$REPO/_testserver" -maxdepth 8 \( -name 'server.txt' -o -name 'client.txt' -o -name '*.srg' \) 2>/dev/null | head -20
  echo "(none = not found)"
  echo
  echo "## files whose name contains 'mappings'"
  find "$REPO" -path "$REPO/build" -prune -o -path "$REPO/dist" -prune -o -type f -iname '*mappings*' -print 2>/dev/null | head -20
  echo
  echo "## Tiny v2 mapping assets (real, parsed by TinyV2Parser)"
  ls -la "$REAL_MAPPINGS" 2>/dev/null || echo "(missing)"
  echo "header: $(head -1 "$REAL_MAPPINGS" 2>/dev/null)"
  echo "namespace labels: $(head -1 "$REAL_MAPPINGS" | cut -f4- | tr '\t' ' ')"
  echo "parsed classes: $(awk -F'\t' '$1=="c"' "$REAL_MAPPINGS" | wc -l)"
  echo "parsed fields:  $(awk -F'\t' '$1=="" && $2=="f"' "$REAL_MAPPINGS" | wc -l)"
  echo "parsed methods: $(awk -F'\t' '$1=="" && $2=="m"' "$REAL_MAPPINGS" | wc -l)"
  echo "left namespace  = Spigot runtime names (e.g. net/minecraft/world/level/World)"
  echo "right namespace = Mojang named names   (e.g. net/minecraft/world/level/Level)"
  echo "neither side is obfuscated single letters; it is a two-readable-namespace pair."
  echo
  echo "## class-file sources usable for hierarchy/flags (Mojang-named jar needed)"
  ls -la "$SERVER_JAR" 2>/dev/null || echo "(missing)"
  if [ -f "$REPO/build/tmp/server-1.21.11.jar" ]; then
    echo "extracted vanilla server jar (build/tmp/server-1.21.11.jar): OBFUSCATED"
    echo "  sample entries: $(jar tf "$REPO/build/tmp/server-1.21.11.jar" 2>/dev/null | tr -d '\r' | grep -E '^[a-z]{1,2}\.class' | head -3 | tr '\n' ' ')"
    echo "  single letter top level classes: $(jar tf "$REPO/build/tmp/server-1.21.11.jar" 2>/dev/null | tr -d '\r' | grep -cE '^[a-z]{1,2}\.class')"
    echo "  => usable as Mixin target bytecode source, NOT as a named --classfile-index"
  fi
  echo "net/minecraft classes in paper (named) jar: $(jar tf "$SERVER_JAR" 2>/dev/null | tr -d '\r' | grep -cE '^net/minecraft/.*\.class')"
  echo
  echo "## intermediary / SRG mappings present?"
  find "$REPO/_testserver" -maxdepth 9 \( -iname '*intermediary*' -o -name '*.srg' -o -iname '*mcp*' \) 2>/dev/null | head -10
  echo "(none = missing; generator keeps multi-namespace input slots, see reports/40-*)"
} > "$REP/02-mapping-scan.txt" 2>&1
ok "mapping scan report -> $REP/02-mapping-scan.txt"
cat "$REP/02-mapping-scan.txt" | head -40

echo
echo "================================================================"
echo " 3. sample A: Mojang ProGuard format (5 classes, named + official)"
echo "================================================================"
rm -rf "$OUT/sample-mojang" "$TMP/compile-sample-mojang"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings samples/sample-mojang.txt \
  --hints samples/sample-mojang.hierarchy.txt \
  --out "$OUT/sample-mojang" --namespace named --namespace official --limit 0 \
  > "$REP/10-sample-mojang-generate.txt" 2>&1
if [ $? -eq 0 ]; then ok "sample-mojang generation"; else bad "sample-mojang generation"; fi
grep -E "namespace|selected|mapping loaded" "$REP/10-sample-mojang-generate.txt"
mkdir -p "$TMP/compile-sample-mojang"
javac -encoding UTF-8 -nowarn -d "$TMP/compile-sample-mojang" $(find "$OUT/sample-mojang" -name '*.java') \
  > "$REP/11-sample-mojang-javac.txt" 2>&1
if [ $? -eq 0 ]; then ok "sample-mojang generated Java javac (empty classpath)"; else bad "sample-mojang generated Java javac"; head -20 "$REP/11-sample-mojang-javac.txt"; fi
echo "generated sources: $(find "$OUT/sample-mojang" -name '*.java' | wc -l)  classes: $(find "$OUT/sample-mojang" -name '*.java' | grep -v shadow | wc -l)" | tee -a "$REP/11-sample-mojang-javac.txt"

echo
echo "================================================================"
echo " 4. sample B: Tiny v2, TWO mapping files merged -> 3 namespaces"
echo "================================================================"
rm -rf "$OUT/sample-tiny3" "$TMP/compile-sample-tiny3"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings samples/sample-tiny3-a.tiny \
  --mappings samples/sample-tiny3-b.tiny \
  --hints samples/sample-tiny3.hierarchy.txt \
  --out "$OUT/sample-tiny3" --namespace official --namespace intermediary --namespace named --limit 0 \
  > "$REP/20-sample-tiny3-generate.txt" 2>&1
if [ $? -eq 0 ]; then ok "sample-tiny3 generation (official+intermediary merged with intermediary+named)"; else bad "sample-tiny3 generation"; fi
grep -E "mapping loaded|merged mapping|namespaces|namespace .* \(" "$REP/20-sample-tiny3-generate.txt"
mkdir -p "$TMP/compile-sample-tiny3"
javac -encoding UTF-8 -nowarn -d "$TMP/compile-sample-tiny3" $(find "$OUT/sample-tiny3" -name '*.java') \
  > "$REP/21-sample-tiny3-javac.txt" 2>&1
if [ $? -eq 0 ]; then ok "sample-tiny3 3-namespace generated Java javac (empty classpath)"; else bad "sample-tiny3 generated Java javac"; head -20 "$REP/21-sample-tiny3-javac.txt"; fi

echo
echo "================================================================"
echo " 5. Mixin compatibility evidence (no final/abstract shadow methods)"
echo "================================================================"
LITERAL_HITS=$(grep -rE '^(public|protected|private).*(final|abstract)' "$OUT" --include='*.java' | wc -l)
# The generated REF_SLOTS field is a static final int[] (data, not a shadow method): the
# Mixin contract only forbids final/abstract shadow METHODS, so that one declaration is excluded.
KEYWORD_HITS=$(grep -rEn '\b(final|abstract)\b' "$OUT" --include='*.java' | grep -v '/gen_nms/shadow/' | grep -v 'static final int\[\] REF_SLOTS' | wc -l)
PUBLIC_METHODS=$(grep -rhE '^    public ' "$OUT" --include='*.java' | grep -v '/gen_nms/shadow/' | wc -l)
{
  echo "# literal criterion: grep -E '^(public|protected|private).*(final|abstract)' out/**/*.java"
  grep -rE '^(public|protected|private).*(final|abstract)' "$OUT" --include='*.java'
  echo "literal grep hits = $LITERAL_HITS"
  echo
  echo "# direct keyword scan over generated shadow classes only (runtime helpers excluded)"
  echo "keyword hits = $KEYWORD_HITS"
  grep -rEn '\b(final|abstract)\b' "$OUT" --include='*.java' | grep -v '/gen_nms/shadow/' | head -10
  echo
  echo "# generated shadow methods (all public, none final/abstract): $PUBLIC_METHODS public method lines"
} > "$REP/30-mixin-compat.txt" 2>&1
if [ "$LITERAL_HITS" = "0" ] && [ "$KEYWORD_HITS" = "0" ]; then ok "Mixin grep: 0 final/abstract hits"; else bad "Mixin grep: literal=$LITERAL_HITS keyword=$KEYWORD_HITS"; fi
cat "$REP/30-mixin-compat.txt"

echo
echo "================================================================"
echo " 6. slot-constant consistency across 3 namespaces (same cell, same constant)"
echo "================================================================"
SLOT=$(grep -A3 'getLevel()' "$OUT/sample-tiny3/net/minecraft/world/level/Level.java" | grep -oE 'S_[0-9A-F]{8}' | head -1)
{
  echo "# identical cell (Level.level / class_1.method_4 / a.a()) carries the SAME compile-time slot constant"
  echo "slot constant = $SLOT"
  grep -rn "$SLOT" "$OUT/sample-tiny3" --include='*.java' | sort
} > "$REP/31-methodid-consistency.txt" 2>&1
LINES=$(grep -c "$SLOT" "$REP/31-methodid-consistency.txt")
if [ -n "$SLOT" ] && [ "$LINES" -ge 3 ]; then ok "slot constant $SLOT present in all 3 namespaces"; else bad "slot constant consistency"; fi
cat "$REP/31-methodid-consistency.txt"

echo
echo "================================================================"
echo " 7. real mapping -> named namespace (6.4 MB Paper tiny mapping)"
echo "================================================================"
rm -rf "$OUT/real"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$REAL_MAPPINGS" --role left=spigot --role right=named --primary named \
  --namespace named --filter net/minecraft/ --limit 200 \
  --classfile-index "$SERVER_JAR" \
  --out "$OUT/real/named" > "$REP/40-real-named-generate.txt" 2>&1
if [ $? -eq 0 ]; then ok "real mapping generation (named)"; else bad "real mapping generation (named)"; fi
grep -E "mapping loaded|classfile index|mapping classes|namespace" "$REP/40-real-named-generate.txt"
find "$OUT/real/named/net" -name '*.java' | sed 's#.*/net/#net/#; s#\.java$##; s#/#.#g' | sort | head -20 > "$REP/41-real-class-list-20.txt"
echo "first 20 generated real classes -> $REP/41-real-class-list-20.txt"
cat "$REP/41-real-class-list-20.txt"

echo
echo "================================================================"
echo " 8. real mapping -> spigot namespace (same ids, different names)"
echo "================================================================"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$REAL_MAPPINGS" --role left=spigot --role right=named --primary named \
  --namespace left --filter net/minecraft/ --limit 200 \
  --classfile-index "$SERVER_JAR" \
  --out "$OUT/real/spigot" > "$REP/42-real-spigot-generate.txt" 2>&1
if [ $? -eq 0 ]; then ok "real mapping generation (spigot)"; else bad "real mapping generation (spigot)"; fi
grep -E "namespace .* \(" "$REP/42-real-spigot-generate.txt"
# id consistency on the real mapping: same slot constant appears in both namespaces
{
  echo "# same storage cell -> same slot constant across real named + spigot trees"
  SLOT2=$(grep -rhoE 'S_[0-9A-F]{8}' "$OUT/real/named/net/minecraft" --include='*.java' 2>/dev/null | head -1)
  echo "sample slot constant = $SLOT2 (taken from the generated named tree)"
  grep -rn "$SLOT2" "$OUT/real/named/net" "$OUT/real/spigot/net" --include='*.java' | head -6
} > "$REP/43-real-methodid-consistency.txt" 2>&1
cat "$REP/43-real-methodid-consistency.txt"

echo
echo "================================================================"
echo " 9. javac the REAL generated Java (against locally available server jar + libs)"
echo "================================================================"
rm -rf "$TMP/compile-real"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$REAL_MAPPINGS" --role left=spigot --role right=named --primary named \
  --namespace named --filter net/minecraft/ --limit 200 --no-hierarchy \
  --out "$OUT/real/named-flat" > "$REP/44-real-flat-generate.txt" 2>&1
if [ $? -eq 0 ]; then ok "real flat generation for javac"; else bad "real flat generation"; fi
python - "$REPO" "$TMP/real-cp.txt" <<'PY' > /dev/null 2>&1
import glob, os, sys
repo, out = sys.argv[1], sys.argv[2]
root = repo + "/_testserver"
jars = [root + "/versions/1.21.11/paper-1.21.11.jar"]
jars += sorted(glob.glob(root + "/libraries/**/*.jar", recursive=True))
seen = set(); outlist = []
for j in jars:
    if j not in seen:
        seen.add(j)
        w = os.path.normpath(j)
        if w.startswith("\\"):
            w = "J:" + w
        outlist.append(w)
open(out, "w").write(";".join(outlist))
PY
CP=$(cat "$TMP/real-cp.txt")
mkdir -p "$TMP/compile-real"
javac -encoding UTF-8 -nowarn -cp "$CP" -d "$TMP/compile-real" $(find "$OUT/real/named-flat" -name '*.java') \
  > "$REP/45-real-javac.txt" 2>&1
if [ $? -eq 0 ]; then ok "real generated Java javac (classpath = local server jar + libraries)"; else bad "real generated Java javac"; head -25 "$REP/45-real-javac.txt"; fi
echo "generated sources: $(find "$OUT/real/named-flat" -name '*.java' | wc -l)" | tee -a "$REP/45-real-javac.txt"

echo
echo "================================================================"
echo "11. shadow memory wiring (0-JNI direct Unsafe access)"
echo "================================================================"
SM="$OUT/real/named/gen_nms/shadow/ShadowMemory.java"
SB="$OUT/real/named/gen_nms/shadow/ShadowBase.java"
SLOTS="$OUT/real/named/gen_nms/shadow/ShadowSlots0.java"
LAYOUT="$OUT/real/named/gen_nms/shadow/shadow-layout.tsv"
NOTWIRED=$(grep -c 'notWired' "$SM" 2>/dev/null | head -1); NOTWIRED=${NOTWIRED:-0}
UNSAFE_HITS=$(grep -c 'invokeExact' "$SM" 2>/dev/null | head -1); UNSAFE_HITS=${UNSAFE_HITS:-0}
# Reference slots are implemented (Java-side handle table, 0 JNI): the old "refUnsupported"
# marker is gone, so the wiring evidence is the handle table + the generated per-class REF_SLOTS.
REF_HITS=$(grep -c 'public static void refRelease' "$SM" 2>/dev/null | head -1); REF_HITS=${REF_HITS:-0}
REF_SLOTS_HITS=$(grep -rhc 'REF_SLOTS = {' "$OUT/real/named/net/minecraft" --include='*.java' 2>/dev/null | awk '{s+=$1} END {print s+0}')
CLEANER_HITS=$(grep -c 'class Tracked implements Runnable' "$SM" 2>/dev/null | head -1); CLEANER_HITS=${CLEANER_HITS:-0}
BASE_FIELDS=$(grep -c 'long nativePtr' "$SB" 2>/dev/null | head -1); BASE_FIELDS=${BASE_FIELDS:-0}
PTR_CALLS=$(grep -rhc 'ShadowMemory\.readI32(this' "$OUT/real/named/net/minecraft" --include='*.java' 2>/dev/null | awk '{s+=$1} END {print s+0}')
# C 类方法已接 C++ 分发表：合法的调用点是 ShadowDispatch.iN(ShadowIds.M_xxx, ...)。
# "旧路径"指字段/方法未接线时期的 ShadowMemory.notWired(M_xxx) —— 必须为 0。
LEGACY_CALLS=$(grep -rhc 'notWired(M_' "$OUT/real/named/net/minecraft" --include='*.java' 2>/dev/null | awk '{s+=$1} END {print s+0}')
DISPATCH_CALLS=$(grep -rhc 'ShadowDispatch\.' "$OUT/real/named/net/minecraft" --include='*.java' 2>/dev/null | awk '{s+=$1} END {print s+0}')
SLOT_CALLS=$(grep -rhc 'ShadowSlots' "$OUT/real/named/net/minecraft" --include='*.java' 2>/dev/null | awk '{s+=$1} END {print s+0}')
{
  echo "# wiring evidence on the real named tree (call sites use compile-time slot offsets)"
  echo "ShadowMemory notWired hits     = $NOTWIRED (must be 0)"
  echo "ShadowMemory invokeExact hits  = $UNSAFE_HITS (Unsafe fast path present)"
  echo "ShadowMemory refRelease         = $REF_HITS (Java-side reference handle table)"
  echo "generated REF_SLOTS overrides   = $REF_SLOTS_HITS (per-class instance reference slots)"
  echo "ShadowMemory GC Cleaner state   = $CLEANER_HITS (handles released when the object dies)"
  echo "ShadowBase long nativePtr      = $BASE_FIELDS"
  echo "slot-constant call sites       = $SLOT_CALLS"
  echo "legacy notWired(M_*) call sites= $LEGACY_CALLS (must be 0)"
  echo "C-class dispatch call sites   = $DISPATCH_CALLS (ShadowDispatch.iN + ShadowIds.M_*)"
  echo "readI32(this, <slot>) sites    = $PTR_CALLS"
  if [ -f "$LAYOUT" ]; then echo "layout manifest lines          = $(wc -l < "$LAYOUT" | tr -d ' ')"; else echo "layout manifest                = MISSING"; fi
  echo
  echo "# getter sample (first wired primitive getters in the real named tree)"
  grep -rn 'ShadowMemory\.readI32(this' "$OUT/real/named/net/minecraft" --include='*.java' | head -2
  grep -rn 'ShadowMemory\.readI64(this' "$OUT/real/named/net/minecraft" --include='*.java' | head -2
  echo
  echo "# static getter sample (global static slot region)"
  grep -rn 'ShadowMemory\.readI32(gen_nms' "$OUT/real/named/net/minecraft" --include='*.java' | head -2
  echo
  echo "# ShadowSlots sample"
  head -12 "$SLOTS" 2>/dev/null
} > "$REP/80-shadow-memory-wiring.txt" 2>&1
if [ "$NOTWIRED" = "0" ] && [ "$UNSAFE_HITS" -gt 0 ] && [ "$REF_HITS" -gt 0 ] && [ "$REF_SLOTS_HITS" -gt 0 ] \
   && [ "$CLEANER_HITS" -gt 0 ] && [ "$BASE_FIELDS" -ge 1 ] && [ "$PTR_CALLS" -gt 0 ] && [ "$LEGACY_CALLS" = "0" ] && [ -f "$LAYOUT" ]; then
  ok "shadow memory wired: 0 notWired, Unsafe slot reads, ref handle table + Cleaner + REF_SLOTS"
else
  bad "shadow memory wiring (notWired=$NOTWIRED unsafe=$UNSAFE_HITS ref=$REF_HITS refSlots=$REF_SLOTS_HITS cleaner=$CLEANER_HITS base=$BASE_FIELDS ptrCalls=$PTR_CALLS legacyCalls=$LEGACY_CALLS dispatchCalls=$DISPATCH_CALLS)"
fi
cat "$REP/80-shadow-memory-wiring.txt"

echo
echo "================================================================"
echo " 12. P2-03: three-namespace real trees (intermediary + SRG; lazy namespace layer)"
echo "================================================================"
# 映射资产：reference/mappings/joined-1.21.11.tiny（obf/intermediary/srg）+ client.txt
# （obf->named），按 obf 命名空间合并后 --primary named 生成，三套树 method id/存储格 id 同源。
GEN_HOME="$PWD"
for ns in intermediary srg; do
  rm -rf "$OUT/real/$ns"
  NS_ARGS=(--mappings "$REPO/reference/mappings/joined-1.21.11.tiny" \
    --mappings "$REPO/build/tmp/mcclient/client.txt" \
    --primary named --namespace "$ns" --limit 0 --only-classfile-indexed \
    --classfile-index "$REPO/build/tmp/server-1.21.11.jar" --classfile-index-ns obf)
  if [ "$ns" = "srg" ]; then NS_ARGS+=(--no-hierarchy); fi
  java -Xmx3g -cp "$BUILD" gen_nms.ShadowGenerator "${NS_ARGS[@]}" --out "$OUT/real/$ns" \
    > "$REP/70-ns-$ns-generate.txt" 2>&1
  if [ $? -eq 0 ]; then
    ok "real $ns tree generated ($(find "$OUT/real/$ns" -name '*.java' | wc -l) sources)"
  else
    bad "real $ns tree generation"
  fi
  grep -E "namespace $ns|selected top level" "$REP/70-ns-$ns-generate.txt"
  powershell -NoProfile -ExecutionPolicy Bypass -File "$GEN_HOME/build-ns-classes.ps1" -Namespace "$ns" \
    > "$REP/71-ns-$ns-classes-build.log" 2>&1
  if [ $? -eq 0 ]; then
    ok "$ns tree compiled ($(find "$GEN_HOME/classes-real-$ns" -name '*.class' | wc -l) classes)"
  else
    bad "$ns tree compile"; tail -5 "$REP/71-ns-$ns-classes-build.log"
  fi
done

echo
echo "================================================================"
echo "10. summary"
echo "================================================================"
{
  echo "# summary"
  echo "sample-mojang:  $(find "$OUT/sample-mojang" -name '*.java' | grep -v shadow | wc -l) generated classes, javac $( [ -s "$REP/11-sample-mojang-javac.txt" ] && echo see log )"
  echo "sample-tiny3:   $(find "$OUT/sample-tiny3" -name '*.java' | grep -v shadow | wc -l) generated classes across 3 namespaces"
  echo "real named:     $(find "$OUT/real/named" -name '*.java' | grep -v shadow | wc -l) generated classes"
  echo "real named-flat:$(find "$OUT/real/named-flat" -name '*.java' | grep -v shadow | wc -l) generated classes"
  echo "real intermediary:$(find "$OUT/real/intermediary" -name '*.java' | grep -v shadow | wc -l) generated sources (P2-03)"
  echo "real srg:        $(find "$OUT/real/srg" -name '*.java' | grep -v shadow | wc -l) generated sources (P2-03)"
  echo "PASS=$PASS FAIL=$FAIL"
} > "$REP/90-summary.txt" 2>&1
cat "$REP/90-summary.txt"
echo
if [ "$FAIL" -eq 0 ]; then echo "ALL CHECKS PASSED ($PASS)"; else echo "$FAIL CHECK(S) FAILED"; exit 1; fi
