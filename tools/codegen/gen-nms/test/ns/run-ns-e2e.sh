#!/usr/bin/env bash
# ============================================================================
#  P2-02 + P2-03 端到端验收：Fabric API 最小面 + 三命名空间真实树（懒加载）
#
#  证据（全部写入 tools/codegen/gen-nms/reports/）：
#    73-fabric-api-ns-e2e.txt   本报告
#    build/tmp/ns-e2e/classlog-*.txt  -Xlog:class+load 类加载日志
#
#  断言：
#    1 默认启动（无模组）：stdout 43 行不变；class+load 里 net.minecraft/gen_nms 影子类 = 0
#    2 intermediary 命名的模组：懒加载打开 intermediary 树、mixin 命中 net.minecraft.class_328、
#      影子对象分配 + 字段直读成功、SRG 树不泄漏到该模组类加载链
#    3 SRG 命名的模组：懒加载打开 SRG 树、net.minecraft.src.C_328_ 可加载
#    4 两个命名空间同进程：两棵树都打开、互不可见
#    5 Fabric API 最小面：真实签名类可加载、Event 注册/派发真的工作、未实现成员明确抛错
#
#  Usage: bash tools/codegen/gen-nms/test/ns/run-ns-e2e.sh
#  Exit : 0 = all assertions PASS.
# ============================================================================
set -uo pipefail
cd "$(dirname "$0")/../../../../.." || exit 2
GEN=tools/codegen/gen-nms
B="$GEN/build/tmp/ns-e2e"
HOST=build/native/msvc-x64-debug/mcchajian_host.exe
REPORT="$GEN/reports/73-fabric-api-ns-e2e.txt"

PASS=0
FAIL=0
ok()  { echo "[PASS] $1" | tee -a "$REPORT"; PASS=$((PASS+1)); }
bad() { echo "[FAIL] $1" | tee -a "$REPORT"; FAIL=$((FAIL+1)); }
log() { echo "$@" | tee -a "$REPORT"; }

mkdir -p "$GEN/reports" "$B"
: > "$REPORT"
log "=== P2-02 Fabric API minimal surface + P2-03 three-namespace shadow trees ==="
log "date: $(date '+%Y-%m-%d %H:%M:%S')"
log "host: $HOST"
[ -f "$HOST" ] || { echo "host not built: $HOST"; exit 2; }

command -v python > /dev/null || { echo "python required"; exit 2; }
python "$GEN/test/ns/make_ns_jars.py" >> "$REPORT" 2>&1 || { echo "fixture build failed"; exit 2; }

run_host() { # $1 = scenario dir ("" = default), $2 = classlog file; stdout 到 $3, stderr 到 $3.err
    local out="$3"
    if [ -n "$1" ]; then
        MCCHAJIAN_CLASSLOG="$B/$2" "$HOST" --mods "$1" > "$out" 2> "$out.err"
    else
        MCCHAJIAN_CLASSLOG="$B/$2" "$HOST" > "$out" 2> "$out.err"
    fi
}

# ---------------------------------------------------------------- 1 default
run_host "" classlog-default.txt "$B/default.log"
LINES=$(grep -c '' "$B/default.log")
log ""
log "--- 1) default startup (no mods) ---"
log "default stdout lines = $LINES (baseline 43); stderr lines = $(grep -c '' "$B/default.log.err")"
if [ "$LINES" -eq 43 ]; then ok "default output is 43 lines (unchanged)"; else bad "default output changed ($LINES lines, expected 43)"; fi
SHADOW_LOADS=$(grep -cE "(class,load).*(net\.minecraft|gen_nms|com\.mcchajian\.rt\.mixin)" "$B/classlog-default.txt" 2>/dev/null || true)
log "shadow/mixin class+load entries in default run = $SHADOW_LOADS"
if [ "$SHADOW_LOADS" -eq 0 ]; then ok "default startup loads 0 shadow/mixin classes (-Xlog:class+load)"; else bad "default startup loaded $SHADOW_LOADS shadow classes"; fi
if ! grep -q "\[mod\]" "$B/default.log"; then ok "default startup has no [mod] output"; else bad "default startup emitted [mod] lines"; fi

# ---------------------------------------------------------------- 2 intermediary mod
run_host "$B/scenario-intermediary" classlog-intermediary.txt "$B/inter.log"
log ""
log "--- 2) intermediary-named Fabric mod (lazy intermediary tree) ---"
grep -q "\[mod\] shadow-ns=intermediary " "$B/inter.log" && ok "intermediary tree opened lazily (shadow-ns=intermediary)" || bad "intermediary tree not opened"
grep -q "\[mod\] mixin applied target=net.minecraft.class_328" "$B/inter.log" && ok "mixin applied on intermediary tree target net.minecraft.class_328" || bad "mixin target not applied"
grep -q "\[nsmod\] loaded=net.minecraft.class_328 tree=ShadowClassLoader" "$B/inter.log" && ok "intermediary mod loaded class_328 from namespace tree" || bad "class_328 not loaded from tree"
grep -q "\[nsmod\] MIXIN fired on intermediary tree" "$B/inter.log" && ok "mixin handler fired on intermediary tree" || bad "mixin handler did not fire"
grep -q "\[nsmod\] class_328.x=0" "$B/inter.log" && ok "shadow object allocated + A-category field read (0 JNI) works" || bad "field read failed"
grep -q "\[nsmod\] srg-visible=false" "$B/inter.log" && ok "SRG tree not visible in intermediary loader chain (namespace isolation)" || bad "SRG tree leaked"
grep -q "shadow-ns=srg" "$B/inter.log" && bad "SRG tree was opened for an intermediary-only run" || ok "SRG tree NOT opened for intermediary-only run (lazy)"
grep -qE "net\.minecraft\.class_328" "$B/classlog-intermediary.txt" && ok "class+load shows class_328 loaded" || bad "classlog missing class_328"
grep -qE "advancements\.TreeNodePosition|net\.minecraft\.src\.C_" "$B/classlog-intermediary.txt" && bad "named/SRG shadow class leaked into intermediary run" || ok "no named/SRG shadow classes loaded in intermediary run"

# ---------------------------------------------------------------- 3 srg mod
run_host "$B/scenario-srg" classlog-srg.txt "$B/srg.log"
log ""
log "--- 3) SRG-named mod (lazy SRG tree) ---"
grep -q "\[mod\] shadow-ns=srg " "$B/srg.log" && ok "SRG tree opened lazily (shadow-ns=srg)" || bad "SRG tree not opened"
grep -q "\[srgmod\] loaded=net.minecraft.src.C_328_" "$B/srg.log" && ok "SRG mod loaded C_328_ from SRG tree" || bad "C_328_ not loaded"
grep -q "\[srgmod\] C_328_.x=0" "$B/srg.log" && ok "SRG shadow object field read works" || bad "SRG field read failed"
grep -q "shadow-ns=intermediary" "$B/srg.log" && bad "intermediary tree opened for an SRG-only run" || ok "intermediary tree NOT opened for SRG-only run (lazy)"

# ---------------------------------------------------------------- 4 both
run_host "$B/scenario-both" classlog-both.txt "$B/both.log"
log ""
log "--- 4) both namespaces in one process ---"
grep -q "shadow-ns=intermediary" "$B/both.log" && grep -q "shadow-ns=srg" "$B/both.log" \
    && ok "both namespace trees opened for the combined run" || bad "namespace trees not both opened"
grep -q "\[nsmod\] class_328.x=0" "$B/both.log" && grep -q "\[srgmod\] C_328_.x=0" "$B/both.log" \
    && ok "both mods worked in the same process (each from its own tree)" || bad "combined run failed"
grep -q "\[mod\] summary discovered=2" "$B/both.log" && ok "combined summary discovered=2" || bad "combined summary missing"

# ---------------------------------------------------------------- 5 Fabric API
run_host "$B/scenario-fabricapi" classlog-fabricapi.txt "$B/api.log"
log ""
log "--- 5) Fabric API minimal surface (real signatures from local Fabric API jar) ---"
grep -q "\[mod\] fabric-api surface=" "$B/api.log" && ok "Fabric API surface summary line present" || bad "surface summary missing"
SURFACE=$(grep -oE "surface=[0-9]+" "$B/api.log" | head -1 | cut -d= -f2)
EVENTS=$(grep -oE "events=[0-9]+" "$B/api.log" | head -1 | cut -d= -f2)
GENERATED=$(grep -oE "generated=[0-9]+" "$B/api.log" | head -1 | cut -d= -f2)
FIRED=$(grep -oE "lifecycle-fired=[0-9]+" "$B/api.log" | head -1 | cut -d= -f2)
log "surface=$SURFACE classes events=$EVENTS generated=$GENERATED lifecycle-fired=$FIRED"
[ "$SURFACE" -ge 20 ] && ok "Fabric API surface declares $SURFACE classes (>=20)" || bad "surface too small ($SURFACE)"
[ "$EVENTS" -ge 8 ] && ok "Fabric API surface declares $EVENTS dispatchable events (>=8)" || bad "events too few ($EVENTS)"
grep -q "\[apimod\] tick listener fired" "$B/api.log" && ok "Event.register + invoker() direct dispatch works (tick listener fired)" || bad "tick event dispatch failed"
grep -q "\[apimod\] SERVER_STARTED listener fired" "$B/api.log" && ok "ServerLifecycleEvents.SERVER_STARTED really dispatched by runtime" || bad "SERVER_STARTED not dispatched"
grep -q "\[apimod\] expected-unsupported blockentity=" "$B/api.log" && ok "unimplemented member throws explicit UnsupportedOperationException" || bad "unsupported member did not throw"
grep -q "\[mod\] summary discovered=1 skipped=0 loaded=1 initialized=1 failed=0" "$B/api.log" && ok "Fabric API mod loaded/initialized with 0 failures" || bad "Fabric API mod failed"
grep -qE "net\.fabricmc\.fabric\.api\.event\.Event" "$B/classlog-fabricapi.txt" && ok "classlog shows synthesized Fabric API classes loaded" || bad "classlog missing Fabric API classes"
log ""
log "=== summary: PASS=$PASS FAIL=$FAIL ==="
if [ "$FAIL" -eq 0 ]; then echo "ALL CHECKS PASSED ($PASS)"; exit 0; else echo "$FAIL CHECK(S) FAILED"; exit 1; fi
