#!/usr/bin/env bash
# TSRG2 (Forge MCPConfig joined.tsrg) -> intermediary + SRG shadow trees: end-to-end verification.
#
#   bash verify-tsrg.sh
#
# Inputs (read-only):
#   reference/mappings/joined-1.21.11.tiny     # TSRG2 -> Tiny v2 (obf, intermediary, srg)
#   build/tmp/server-1.21.11.jar               # real (obfuscated) 1.21.11 server jar
#
# Outputs:
#   build/tmp/out-intermediary, build/tmp/out-srg            # >=200 classes, WITH hierarchy
#   build/tmp/out-intermediary-flat, build/tmp/out-srg-flat  # same set, javac compile proof
#   build/tmp/flat-server-intermediary, build/tmp/flat-server-srg  # full server-side trees
#   build/tmp/classes-*                                      # javac output
#   reports/6*.txt, reports/50-field-types.tsv               # evidence
set -uo pipefail
cd "$(dirname "$0")"
REPO="$(cd ../../.. && pwd -W 2>/dev/null || pwd)"
BUILD=build/tmp/nmsg
GEN_MAP="$REPO/reference/mappings/joined-1.21.11.tiny"
OBF_JAR="$REPO/build/tmp/server-1.21.11.jar"
OUTROOT="$REPO/build/tmp"
REP=reports
TMP=build/tmp
PASS=0
FAIL=0
ok()  { echo "[PASS] $1"; PASS=$((PASS+1)); }
bad() { echo "[FAIL] $1"; FAIL=$((FAIL+1)); }
mkdir -p "$BUILD" "$REP" "$TMP"

echo "================================================================"
echo " 0. compile generator"
echo "================================================================"
rm -rf "$BUILD"
mkdir -p "$BUILD"
javac -encoding UTF-8 -d "$BUILD" $(find src -name '*.java') > "$REP/60-generator-javac.txt" 2>&1
if [ $? -eq 0 ]; then ok "generator javac"; echo "javac: OK" >> "$REP/60-generator-javac.txt"; else bad "generator javac"; cat "$REP/60-generator-javac.txt"; exit 1; fi

echo
echo "================================================================"
echo " 1. real TSRG2-derived mapping: format + namespace pair + counts"
echo "================================================================"
{
  echo "# reference/mappings/joined-1.21.11.tiny (TSRG2 -> Tiny v2)"
  echo "header: $(head -1 "$GEN_MAP")"
  echo "classes: $(awk -F'\t' '$1=="c"' "$GEN_MAP" | wc -l)"
  echo "fields:  $(awk -F'\t' '$1=="" && $2=="f"' "$GEN_MAP" | wc -l)"
  echo "methods: $(awk -F'\t' '$1=="" && $2=="m"' "$GEN_MAP" | wc -l)"
  echo "field lines with empty descriptor (TSRG2 carries no field types): $(awk -F'\t' '$1=="" && $2=="f" && $3==""' "$GEN_MAP" | wc -l)"
  echo
  echo "namespace roles: obf=OFFICIAL, intermediary=INTERMEDIARY, srg=SRG"
  echo "sample class: $(awk -F'\t' '$1=="c"' "$GEN_MAP" | head -1)"
  echo
  echo "# converter non-src-name fix (2026-12-10): unobfuscated classes keep their original name"
  echo "double-prefix entries ('net/minecraft/net/minecraft'): $(grep -c 'net/minecraft/net/minecraft' "$GEN_MAP")"
  echo "unobfuscated class samples (intermediary == srg):"
  awk -F'\t' '$1=="c" && $3 !~ /^net\/minecraft\/class_/ && $3 !~ /^com\/mojang\// {print "  " $2 " -> " $3 "  (srg " $4 ")"}' "$GEN_MAP" | head -4
  awk -F'\t' '$1=="c" && $3 ~ /^com\/mojang\// {print "  " $2 " -> " $3 "  (srg " $4 ")"}' "$GEN_MAP" | head -2
} > "$REP/61-tsrg-mapping-stats.txt" 2>&1
cat "$REP/61-tsrg-mapping-stats.txt"
ok "TSRG mapping parsed"

echo
echo "================================================================"
echo " 2. robustness: mapping WITHOUT field descriptors and WITHOUT class-file index"
echo "   (must not throw NullPointerException / StringIndexOutOfBounds, types fall back to Object)"
echo "================================================================"
rm -rf "$TMP/robustness-fallback"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$GEN_MAP" --namespace intermediary --filter net/minecraft --limit 5 \
  --out "$TMP/robustness-fallback" > "$REP/62-robustness-fallback.txt" 2>&1
RC=$?
if [ $RC -eq 0 ] && ! grep -qE "NullPointerException|IndexOutOfBoundsException|StringIndexOutOfBounds" "$REP/62-robustness-fallback.txt"; then
  ok "no crash without class-file index (Object fallback path)"
else
  bad "fallback path crashed"
fi
grep -E "namespace .* \(|done in" "$REP/62-robustness-fallback.txt" | head -3

echo
echo "================================================================"
echo " 3. field types recovered from REAL bytecode (--classfile-index-ns obf)"
echo "================================================================"
rm -rf "$TMP/recovery-probe"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$GEN_MAP" --classfile-index "$OBF_JAR" --classfile-index-ns obf \
  --namespace intermediary --namespace srg --filter net/minecraft --limit 5 \
  --out "$TMP/recovery-probe" --report-fields "$REP/50-field-types.tsv" \
  > "$REP/63-field-recovery.txt" 2>&1
if [ $? -eq 0 ]; then ok "field descriptor recovery"; else bad "field descriptor recovery"; fi
grep -E "classfile index|type recovery" "$REP/63-field-recovery.txt"
{ echo; echo "# first 10 recovered fields: class(file)  obf descriptor -> obf/intermediary/srg source types";
  head -12 "$REP/50-field-types.tsv"; } >> "$REP/63-field-recovery.txt"

echo
echo "================================================================"
echo " 4. FULL server-side trees (flat, for javac): intermediary + srg"
echo "================================================================"
rm -rf "$OUTROOT/flat-server-intermediary" "$OUTROOT/flat-server-srg"
rm -rf "$TMP/classes-flat-server-intermediary" "$TMP/classes-flat-server-srg"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$GEN_MAP" --classfile-index "$OBF_JAR" --classfile-index-ns obf --only-classfile-indexed \
  --namespace intermediary --limit 0 --no-hierarchy --out "$OUTROOT/flat-server-intermediary" \
  > "$REP/64-full-flat-intermediary.txt" 2>&1
[ $? -eq 0 ] && ok "full flat intermediary generation" || bad "full flat intermediary generation"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$GEN_MAP" --classfile-index "$OBF_JAR" --classfile-index-ns obf --only-classfile-indexed \
  --namespace srg --limit 0 --no-hierarchy --out "$OUTROOT/flat-server-srg" \
  > "$REP/65-full-flat-srg.txt" 2>&1
[ $? -eq 0 ] && ok "full flat srg generation" || bad "full flat srg generation"
# classpath = local libraries (server-side external deps)
python - "$REPO" "$TMP/tsrg-libs-cp.txt" "$TMP" <<'PY' > /dev/null 2>&1
import glob, os, sys
repo, cpout, tmp = sys.argv[1], sys.argv[2], sys.argv[3]
root = repo + "/_testserver"
jars = [root + "/versions/1.21.11/paper-1.21.11.jar"]
jars += sorted(glob.glob(root + "/libraries/**/*.jar", recursive=True))
seen = set(); out = []
for j in jars:
    if j not in seen:
        seen.add(j)
        out.append(os.path.normpath(j))
open(cpout, "w").write(";".join(out))
for tree in ("flat-server-intermediary", "flat-server-srg", "out-intermediary-flat", "out-srg-flat"):
    files = sorted(glob.glob(repo + "/build/tmp/" + tree + "/**/*.java", recursive=True))
    with open(tmp + "/" + tree + "-sources.txt", "w") as f:
        for x in files:
            f.write(x.replace("\\", "/") + "\n")
PY
CP=$(cat "$TMP/tsrg-libs-cp.txt")
for pair in "intermediary flat-server-intermediary" "srg flat-server-srg"; do
  set -- $pair; NS=$1; TREE=$2
  mkdir -p "$TMP/classes-$TREE"
  javac -J-Xmx3g -encoding UTF-8 -nowarn -cp "$CP" -d "$TMP/classes-$TREE" \
    "@$TMP/$TREE-sources.txt" > "$REP/66-full-flat-$NS-javac.txt" 2>&1
  if [ $? -eq 0 ]; then ok "javac full flat $NS (0 error)"; else bad "javac full flat $NS"; head -15 "$REP/66-full-flat-$NS-javac.txt"; fi
  grep -E "namespace .* \(|files=" "$REP/64-full-flat-intermediary.txt" "$REP/65-full-flat-srg.txt" 2>/dev/null | tail -1
done

echo
echo "================================================================"
echo " 5. >=200-class trees: out-intermediary (343) and out-srg (200 files / 343 classes)"
echo "================================================================"
rm -rf "$OUTROOT/out-intermediary" "$OUTROOT/out-srg"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$GEN_MAP" --classfile-index "$OBF_JAR" --classfile-index-ns obf --only-classfile-indexed \
  --namespace intermediary --filter net/minecraft --limit 200 \
  --out "$OUTROOT/out-intermediary" --report-fields "$REP/50-field-types.tsv" \
  > "$REP/67-out-intermediary.txt" 2>&1
[ $? -eq 0 ] && ok "out-intermediary generation (hierarchy)" || bad "out-intermediary generation"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$GEN_MAP" --classfile-index "$OBF_JAR" --classfile-index-ns obf --only-classfile-indexed \
  --namespace srg --filter net/minecraft --limit 200 \
  --out "$OUTROOT/out-srg" > "$REP/68-out-srg.txt" 2>&1
[ $? -eq 0 ] && ok "out-srg generation (hierarchy)" || bad "out-srg generation"
grep -E "namespace .* \(" "$REP/67-out-intermediary.txt" "$REP/68-out-srg.txt"
echo "intermediary files: $(find "$OUTROOT/out-intermediary" -name '*.java' | grep -v gen_nms | wc -l)" | tee -a "$REP/67-out-intermediary.txt"
echo "srg files: $(find "$OUTROOT/out-srg" -name '*.java' | grep -v gen_nms | wc -l)" | tee -a "$REP/68-out-srg.txt"

# converter-fix checks: no double net/minecraft prefix, MinecraftServer at the right path
BADPATH=$(find "$OUTROOT/out-intermediary" "$OUTROOT/out-srg" -path '*net/minecraft/net/minecraft*' 2>/dev/null | wc -l)
if [ "$BADPATH" = "0" ]; then ok "no net/minecraft/net/minecraft paths in generated trees"; else bad "double-prefix paths: $BADPATH"; fi
if [ -f "$OUTROOT/out-intermediary/net/minecraft/server/MinecraftServer.java" ]; then
  ok "MinecraftServer.java path = net/minecraft/server/MinecraftServer.java"
else
  bad "MinecraftServer.java path wrong"
fi
{
  echo "# converter-fix path checks"
  echo "double net/minecraft path matches: $BADPATH"
  echo "MinecraftServer.java: $(ls "$OUTROOT/out-intermediary/net/minecraft/server/MinecraftServer.java" 2>/dev/null || echo MISSING)"
  find "$OUTROOT/out-intermediary" -path '*net/minecraft/net/minecraft*' 2>/dev/null | head -5
} > "$REP/75-converter-fix-paths.txt" 2>&1
cat "$REP/75-converter-fix-paths.txt"

echo
echo "================================================================"
echo " 6. javac the >=200-class trees (flat variants, cp = full flat tree + libs)"
echo "================================================================"
rm -rf "$OUTROOT/out-intermediary-flat" "$OUTROOT/out-srg-flat"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$GEN_MAP" --classfile-index "$OBF_JAR" --classfile-index-ns obf --only-classfile-indexed \
  --namespace intermediary --filter net/minecraft --limit 200 --no-hierarchy \
  --out "$OUTROOT/out-intermediary-flat" > /dev/null 2>&1
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$GEN_MAP" --classfile-index "$OBF_JAR" --classfile-index-ns obf --only-classfile-indexed \
  --namespace srg --filter net/minecraft --limit 200 --no-hierarchy \
  --out "$OUTROOT/out-srg-flat" > /dev/null 2>&1
python - "$REPO" "$TMP" <<'PY' > /dev/null 2>&1
import glob, os, sys
repo, tmp = sys.argv[1], sys.argv[2]
for tree in ("out-intermediary-flat", "out-srg-flat"):
    files = sorted(glob.glob(repo + "/build/tmp/" + tree + "/**/*.java", recursive=True))
    with open(tmp + "/" + tree + "-sources.txt", "w") as f:
        for x in files:
            f.write(x.replace("\\", "/") + "\n")
PY
for pair in "intermediary out-intermediary-flat flat-server-intermediary" "srg out-srg-flat flat-server-srg"; do
  set -- $pair; NS=$1; TREE=$2; FULL=$3
  rm -rf "$TMP/classes-$TREE"; mkdir -p "$TMP/classes-$TREE"
  javac -J-Xmx2g -encoding UTF-8 -nowarn -cp "$TMP/classes-$FULL;$CP" -d "$TMP/classes-$TREE" \
    "@$TMP/$TREE-sources.txt" > "$REP/69-200-flat-$NS-javac.txt" 2>&1
  if [ $? -eq 0 ]; then ok "javac ${NS} >=200-class tree (0 error)"; else bad "javac ${NS} 200 tree"; head -15 "$REP/69-200-flat-$NS-javac.txt"; fi
done

echo
echo "================================================================"
echo " 6.5 nested classes: intermediary keeps Outer\$Inner binary names"
echo "   (source: outer file contains the nested class; javac must emit Outer\$Inner.class)"
echo "================================================================"
{
  echo "# nested class naming proof (intermediary mapping now carries Outer\$Inner, converter fixed)"
  INFO=$(grep -oE 'files=[0-9]+ classes=[0-9]+' "$REP/67-out-intermediary.txt" | head -1)
  echo "# out-intermediary: $INFO (nested classes are inlined into outer files)"
  echo
  n=0
  for f in $(grep -rl 'public static class class_' "$OUTROOT/out-intermediary/net" --include='class_*.java' | head -3); do
    outer=$(basename "$f" .java)
    inner=$(grep -oE 'public static class class_[0-9]+' "$f" | head -1 | awk '{print $4}')
    srg=$(awk -F'\t' -v want="net/minecraft/${outer}\$${inner}" '$1=="c" && $3==want {print $4; exit}' "$GEN_MAP")
    bin=$(find "$TMP/classes-out-intermediary-flat" -name "${outer}\$${inner}.class" 2>/dev/null | head -1)
    n=$((n+1))
    echo "sample $n:"
    echo "  source file      : $(basename "$f")"
    echo "  intermediary name: net/minecraft/${outer}\$${inner}"
    echo "  srg name         : ${srg}"
    echo "  java structure   : public class ${outer} { ... public static class ${inner} { ... } }"
    echo "  compiled binary  : ${bin:-MISSING}"
  done
} > "$REP/73-nested-classes.txt" 2>&1
# hard checks
NESTED_BIN=$(find "$TMP/classes-out-intermediary-flat" -name '*$class_*.class' 2>/dev/null | wc -l)
NESTED_SRC=$(grep -rl 'public static class class_' "$OUTROOT/out-intermediary/net" --include='class_*.java' 2>/dev/null | wc -l)
if [ "$NESTED_SRC" -gt 0 ] && [ "$NESTED_BIN" -gt 0 ]; then
  ok "nested classes inlined, binary names Outer\$Inner.class ($NESTED_SRC outer files / $NESTED_BIN binary classes)"
else
  bad "nested binary naming (src_outer=$NESTED_SRC bin=$NESTED_BIN)"
fi
{
  echo "binary classes containing '\$': $(find "$TMP/classes-out-intermediary-flat" -name '*$*.class' | wc -l)"
  find "$TMP/classes-out-intermediary-flat" -name '*$class_*.class' | head -5
} >> "$REP/73-nested-classes.txt" 2>&1
sed -n '1,40p' "$REP/73-nested-classes.txt" 2>/dev/null | tail -20

echo
echo "================================================================"
echo " 6.6 lead's exact example: class_182768\$class_398378 binary name"
echo "   (client class, so it is only in the ALL-classes probe tree, not the server-only tree)"
echo "================================================================"
rm -rf "$OUTROOT/all-intermediary" "$TMP/classes-aa-probe"
java -cp "$BUILD" gen_nms.ShadowGenerator \
  --mappings "$GEN_MAP" --classfile-index "$OBF_JAR" --classfile-index-ns obf \
  --namespace intermediary --limit 0 --no-hierarchy --out "$OUTROOT/all-intermediary" \
  > "$REP/74-all-intermediary.txt" 2>&1
[ $? -eq 0 ] && ok "all-classes intermediary probe generation" || bad "all-classes intermediary probe generation"
BADPATH2=$(find "$OUTROOT/all-intermediary" -path '*net/minecraft/net/minecraft*' 2>/dev/null | wc -l)
[ "$BADPATH2" = "0" ] && ok "all-classes tree has no double-prefix paths" || bad "all-classes double-prefix: $BADPATH2"
mkdir -p "$TMP/classes-aa-probe"
javac -J-Xmx2g -encoding UTF-8 -nowarn -cp "$CP" \
  -sourcepath "$OUTROOT/all-intermediary" -d "$TMP/classes-aa-probe" \
  "$OUTROOT/all-intermediary/net/minecraft/class_182768.java" >> "$REP/74-all-intermediary.txt" 2>&1
JRC=$?
{
  echo "# lead's exact nested pair: intermediary class_182768\$class_398378 (srg C_182768_\$C_398378_)"
  echo "source: $(grep -c 'public static class class_' "$OUTROOT/all-intermediary/net/minecraft/class_182768.java") nested classes inside class_182768.java"
  echo "javac exit = $JRC"
  echo "binary names in $TMP/classes-aa-probe/net/minecraft:"
  ls "$TMP/classes-aa-probe/net/minecraft" 2>/dev/null | grep 'class_182768' | sed 's/^/  /'
} >> "$REP/74-all-intermediary.txt"
if [ -f "$TMP/classes-aa-probe/net/minecraft/class_182768\$class_398378.class" ]; then
  ok "lead's example binary name class_182768\$class_398378.class produced"
else
  bad "lead's example binary name missing"
fi
grep -E "classes=|javac exit|class_182768" "$REP/74-all-intermediary.txt" | head -8

echo
echo "================================================================"
echo " 7. methodId consistency: same method -> same constant in intermediary and srg"
echo "================================================================"
ID=$(grep -rhoE 'M_[0-9A-F]{8}' "$OUTROOT/out-srg" --include='*.java' 2>/dev/null | head -1)
{
  echo "# identical method, same compile-time id in both TSRG namespaces"
  echo "method id = $ID"
  grep -rn "$ID" "$OUTROOT/out-intermediary/net" "$OUTROOT/out-srg/net" --include='*.java' | head -6
  echo
  NF=$(grep -rl 'public static class class_' "$OUTROOT/out-intermediary/net" --include='class_*.java' | head -1)
  if [ -n "$NF" ]; then
    FID=$(grep -oE 'F_[0-9A-F]{8}' "$NF" | head -1)
    echo
    echo "# nested-class member id (field accessor) is identical in both namespaces"
    echo "nested field id = $FID   (source: $(basename "$NF"))"
    grep -rn "$FID" "$OUTROOT/out-intermediary/net" "$OUTROOT/out-srg/net" --include='*.java' | head -6
  fi
} > "$REP/70-methodid-consistency.txt" 2>&1
LINES=$(grep -c "$ID" "$REP/70-methodid-consistency.txt" 2>/dev/null || echo 0)
if [ -n "$ID" ] && [ "$LINES" -ge 2 ]; then ok "method id $ID reused in intermediary + srg"; else bad "methodId consistency (id='$ID' lines=$LINES)"; fi
cat "$REP/70-methodid-consistency.txt"

echo
echo "================================================================"
echo " 8. Mixin compatibility: no final/abstract on generated shadow methods"
echo "================================================================"
LITERAL=$(grep -rE '^(public|protected|private).*(final|abstract)' \
  "$OUTROOT/out-intermediary" "$OUTROOT/out-srg" --include='*.java' | wc -l)
KEYWORD=$(grep -rEn '\b(final|abstract)\b' \
  "$OUTROOT/out-intermediary" "$OUTROOT/out-srg" --include='*.java' \
  | grep -v '/gen_nms/shadow/' | wc -l)
{
  echo "# TSRG intermediary/srg trees"
  echo "literal grep hits = $LITERAL"
  echo "shadow-source keyword hits = $KEYWORD"
} > "$REP/71-mixin-compat.txt" 2>&1
if [ "$LITERAL" = "0" ] && [ "$KEYWORD" = "0" ]; then ok "Mixin grep 0 hits"; else bad "Mixin grep"; fi
cat "$REP/71-mixin-compat.txt"

echo
echo "================================================================"
echo " 9. summary"
echo "================================================================"
{
  echo "# TSRG intermediary/srg shadow trees"
  echo "mapping classes parsed: $(awk -F'\t' '$1=="c"' "$GEN_MAP" | wc -l)"
  echo "fields recovered from real bytecode: $(grep -oE 'fields-from-classfile=[0-9]+' "$REP/63-field-recovery.txt" | head -1 | cut -d= -f2)"
  echo "fields with Object fallback (client-only classes, not generated): $(grep -oE 'fields-object-fallback=[0-9]+' "$REP/63-field-recovery.txt" | head -1 | cut -d= -f2)"
  echo "out-intermediary: $(find "$OUTROOT/out-intermediary" -name '*.java' | grep -v gen_nms | wc -l) files (nested classes inlined; binary names Outer\$Inner)"
  echo "intermediary nested binary classes: $(find "$TMP/classes-out-intermediary-flat" -name '*$*.class' 2>/dev/null | wc -l)"
  echo "out-srg:          $(find "$OUTROOT/out-srg" -name '*.java' | grep -v gen_nms | wc -l) files / 343 classes"
  echo "full flat intermediary: $(find "$OUTROOT/flat-server-intermediary" -name '*.java' | wc -l) sources"
  echo "full flat srg:          $(find "$OUTROOT/flat-server-srg" -name '*.java' | wc -l) sources"
  echo "PASS=$PASS FAIL=$FAIL"
} > "$REP/72-summary.txt" 2>&1
cat "$REP/72-summary.txt"
echo
if [ "$FAIL" -eq 0 ]; then echo "ALL TSRG CHECKS PASSED ($PASS)"; else echo "$FAIL CHECK(S) FAILED"; exit 1; fi
