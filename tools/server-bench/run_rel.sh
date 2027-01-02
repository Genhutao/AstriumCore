#!/usr/bin/env bash
# ============================================================================
#  tools/server-bench/run_rel.sh — 统一回归 runner（round 102 / 第 140 轮固化）
#
#  一条命令跑完既有回归（替代 build/tmp 下的临时脚本）：
#    A. 探针/自测（--rel-only 可跳过）：
#       - C ABI 探针：item_tags_probe.py（41）、block_tags_probe.py（44）、
#         block_items_probe.py（58）
#       - 独立真实树自测：ItemTagsSelfTest（33）、BlockTagsSelfTest（29）、
#         BlockItemsSelfTest（116）
#       - MixinSelfTest（157；需要命名影子树，缺失时 SKIP）
#       - end_portal_probe.py（17，round 105；真实 host + 协议 bot：要塞末地传送门
#         休眠/末影之眼填框激活/传送至末地与返回，需要 host/bridge/fixture）
#       - managed_early_probe.py（9，round 109；托管容器放置：进服早期/就绪延迟/commit
#         重试一次，真实 host + 协议 bot，需要 host/fixture）
#       - 红石回归（round 116 入库；历史已实现但未进统一 runner）：
#         cprobe-redstone-r2（50，纯 DLL：红石火把反相/烧毁/恢复、阳光传感器、压力板、线供电）、
#         cprobe-redstone-r3（48 带 oracle 陷阱箱 region / 44 无：绊线+钩、moving_piston 中间态、
#         陷阱箱 analog）、cprobe-redstone-animoff（31，MCCHAJIAN_PISTON_ANIM=0 即时落终态）、
#         rel-redstone（26，真实 host+协议 bot+/cmdstate：中继器/比较器/观察者/活塞/粘性/
#         不可推/支撑掉落/交互，--piston-anim 中间态 0x08 更新；需 CommandStateProbe 插件，
#         缺失时由 ensure_cmdstate_plugin.sh 从源码构建）
#       - 世界模拟/容器扩展回归（round 120 入库；历史已实现但未进统一 runner）：
#         cprobe-worldsim（native worldplay：流体/重力/随机刻/火/树叶/作物/观察者广播）、
#         cprobe-fluids2（12：岩浆-水反应/玄武岩/草褪色）、
#         cprobe-worldtime（round 127：doWeatherCycle 天气周期门控——冻结/恢复雨雷晴倒计时）、
#         rel-worldspawn（/setworldspawn 重启）、
#         rel-anvil（铁砧改名/附魔合并/冲突/XP）、rel-enchanting（附魔台 offers/按钮/扣级）、
#         rel-brewing（round 123 入库：酿造台 GUI 协议 0x39/0x37/0x11/0x12/0x13 + 药水组件 49；
#         真实 host+协议 bot：放置/水+地狱疣+烈焰粉酿造/时间与燃料同步/过时 state 拒绝/重启持久化/
#         满背包关闭掉落/生存挖掉掉落；约 60s）、
#         rel-stonecutter（切石机配方对照 vanilla jar + 交互）、rel-smithing（锻造升级对照 vanilla jar）；
#         后两者需 vanilla server jar（J:/MC-chajian/build/tmp/server-1.21.11.jar，可用
#         MCCHAJIAN_VANILLA_JAR 覆盖），缺失时 SKIP
#    B. REL 包含命令、自测、容器、功能、采集、生物、维度及以下集成检查
#       容器命令与并发区块存储的 C 层探针
#       带玩家选择器、物品溢出与全部特征预设的命令联测
#       多次启动的计划函数、Paper 游戏规则和死亡/重生/经验/掉落物联测
#
#  用法：
#    bash tools/server-bench/run_rel.sh                 # 全部（A + B）
#    bash tools/server-bench/run_rel.sh --rel-only      # 只跑 REL
#    bash tools/server-bench/run_rel.sh --extras-only   # 只跑探针/自测（A）
#    bash tools/server-bench/run_rel.sh --with-worldgen --with-screen
#                                                       # 含 worldgen 和 screen heavy
#    bash tools/server-bench/run_rel.sh --out build/rel-r142 --log build/tmp/lead17/rel-r142
#
#  前置（默认值可用环境变量覆盖）：
#    - 已构建：java/rt/build/classes、java/demo/build/classes、
#      build/native/msvc-x64-rel/mcchajian_host.exe、mcchajian_bridge.dll
#    - 影子树：build/fabric-r12z/classes-real-intermediary（MCCHAJIAN_SHADOW_DIR）
#    - 外部 fixture：World 区域（MCCHAJIAN_FIXTURE_WORLD）、mcdata
#      （MCCHAJIAN_MCDATA）、命名影子树（MCCHAJIAN_MIXIN_SHADOW_DIR）、
#      _testserver/libs（MCCHAJIAN_LIBS，独立自测用）
#    - command/functional 探针插件目录：build/cmd-probe/plugins、
#      build/functional-probe-{op,nonop}/plugins（缺失时对应项 SKIP 并列出）
#
#  退出码：0 = 无 FAIL（SKIP 会在汇总列出）；1 = 有 FAIL；2 = 参数/环境错误。
# ============================================================================
set -u

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT" || exit 2

REL_ONLY=0
EXTRAS_ONLY=0
WITH_WORLDGEN=0
WITH_SCREEN=0
OUT="build/rel"
LOG="build/tmp/rel"
while [ $# -gt 0 ]; do
  case "$1" in
    --rel-only) REL_ONLY=1; shift ;;
    --extras-only) EXTRAS_ONLY=1; shift ;;
    --with-worldgen) WITH_WORLDGEN=1; shift ;;
    --with-screen) WITH_SCREEN=1; shift ;;
    --out) OUT="$2"; shift 2 ;;
    --log) LOG="$2"; shift 2 ;;
    -h|--help) sed -n '2,44p' "$0"; exit 0 ;;
    *) echo "unknown argument: $1 (try --help)" >&2; exit 2 ;;
  esac
done

HOST="${MCCHAJIAN_HOST:-build/native/msvc-x64-rel/mcchajian_host.exe}"
BRIDGE="${MCCHAJIAN_BRIDGE_DLL:-build/native/msvc-x64-rel/mcchajian_bridge.dll}"
SHADOW="${MCCHAJIAN_SHADOW_DIR:-build/fabric-r12z/classes-real-intermediary}"
WORLD="${MCCHAJIAN_FIXTURE_WORLD:-J:/MC-chajian/fixtures/world-20261209}"
MCDATA="${MCCHAJIAN_MCDATA:-J:/MC-chajian/reference/mcdata}"
MIXIN_SHADOW="${MCCHAJIAN_MIXIN_SHADOW_DIR:-J:/MC-chajian/tools/codegen/gen-nms/build/tmp/compile-real}"
SCREEN_SHADOW="${MCCHAJIAN_SCREEN_SHADOW:-J:/MC-chajian/tools/codegen/gen-nms/classes-real-named}"
LIBS="${MCCHAJIAN_LIBS:-J:/MC-chajian/_testserver/libraries}"
VANILLA_JAR="${MCCHAJIAN_VANILLA_JAR:-J:/MC-chajian/build/tmp/server-1.21.11.jar}"
FIXTURES_WORLD="$ROOT/fixtures/world-20261209"
TAG="${MCCHAJIAN_REL_TAG:-rel}"

JAVA_BIN="${MCCHAJIAN_JAVA:-}"
if [ -z "$JAVA_BIN" ]; then
  if command -v java >/dev/null 2>&1; then
    JAVA_BIN="$(command -v java)"
  elif [ -x "F:/JDK21/jdk-21.0.3+9/bin/java.exe" ]; then
    JAVA_BIN="F:/JDK21/jdk-21.0.3+9/bin/java.exe"
  fi
fi

# Windows 侧工具（Java System.load / Python / host）需要 J:/... 形式；MSYS 的 /j/... 会失败。
ROOT_WIN="$(cygpath -m "$ROOT" 2>/dev/null || printf '%s' "$ROOT")"
abs_path() { case "$1" in [A-Za-z]:*|/*) printf '%s' "$1" ;; *) printf '%s/%s' "$ROOT_WIN" "$1" ;; esac; }
HOST_ABS="$(abs_path "$HOST")"
BRIDGE_ABS="$(abs_path "$BRIDGE")"
SHADOW_ABS="$(abs_path "$SHADOW")"
MIXIN_SHADOW_ABS="$(abs_path "$MIXIN_SHADOW")"

mkdir -p "$OUT" "$LOG" || exit 2

# 红石/命令探针的 /cmdstate 插件：缺失或源码更新时从源码构建（失败不致命，对应项 SKIP）。
JAVA_BIN="$JAVA_BIN" MCCHAJIAN_LIBS="$LIBS" bash tools/server-bench/ensure_cmdstate_plugin.sh >/dev/null 2>&1 || true

NAMES=(); RESULTS=()
record() { NAMES+=("$1"); RESULTS+=("$2"); }

# run_logged <name> <timeout-sec> <cmd...>
run_logged() {
  local name="$1" tmo="$2"; shift 2
  local logf="$LOG/$TAG-$name.log"
  echo "=== [$name] $(date +%T)"
  timeout "$tmo" "$@" > "$logf" 2>&1
  local rc=$?
  if [ $rc -eq 0 ]; then
    echo "PASS $name"
    record "$name" PASS
  else
    echo "FAIL $name (exit=$rc; log=$logf)"
    record "$name" FAIL
  fi
}

skip() { echo "SKIP $1 ($2)"; record "$1" SKIP; }

# --- A. 探针与独立自测 -------------------------------------------------------
if [ "$REL_ONLY" -eq 0 ]; then
  if [ -f "$BRIDGE_ABS" ]; then
    run_logged cprobe-item-tags 120 python -B -X utf8 tools/server-bench/item_tags_probe.py --dll "$BRIDGE_ABS"
    run_logged cprobe-block-tags 120 python -B -X utf8 tools/server-bench/block_tags_probe.py --dll "$BRIDGE_ABS"
    run_logged cprobe-block-items 120 python -B -X utf8 tools/server-bench/block_items_probe.py --dll "$BRIDGE_ABS"
  else
    skip cprobe-item-tags "bridge dll not found: $BRIDGE_ABS"
    skip cprobe-block-tags "bridge dll not found: $BRIDGE_ABS"
    skip cprobe-block-items "bridge dll not found: $BRIDGE_ABS"
  fi

  if [ -n "$JAVA_BIN" ] && [ -d "$SHADOW_ABS" ] && [ -d "$LIBS" ] && [ -f "$BRIDGE_ABS" ]; then
    EXTRA="$(find "$LIBS/com/mojang" "$LIBS/io/netty" "$LIBS/com/google" "$LIBS/org/slf4j" \
      "$LIBS/it/unimi" "$LIBS/org/apache/commons" -name '*.jar' 2>/dev/null | tr '\n' ';')"
    CP_ST="java/rt/build/classes;$(cat tools/codegen/deps-cp.txt);$EXTRA$SHADOW_ABS"
    COMMON=(-Ditemtags.shadowDir="$SHADOW_ABS" -Dblocktags.shadowDir="$SHADOW_ABS" \
      -Dblockitems.shadowDir="$SHADOW_ABS" -Ditemtags.bridge="$BRIDGE_ABS" \
      -Dblocktags.bridge="$BRIDGE_ABS" -Dblockitems.bridge="$BRIDGE_ABS" \
      -Dblockitems.blocks="$MCDATA/blocks.json")
    run_logged selftest-item-tags 180 "$JAVA_BIN" "${COMMON[@]}" -cp "$CP_ST" \
      com.mcchajian.rt.mixin.selftest.ItemTagsSelfTest
    run_logged selftest-block-tags 180 "$JAVA_BIN" "${COMMON[@]}" -cp "$CP_ST" \
      com.mcchajian.rt.mixin.selftest.BlockTagsSelfTest
    run_logged selftest-block-items 180 "$JAVA_BIN" "${COMMON[@]}" -cp "$CP_ST" \
      com.mcchajian.rt.mixin.selftest.BlockItemsSelfTest
  else
    skip selftest-item-tags "missing java/shadow/libs/bridge"
    skip selftest-block-tags "missing java/shadow/libs/bridge"
    skip selftest-block-items "missing java/shadow/libs/bridge"
  fi

  if [ -n "$JAVA_BIN" ] && [ -d "$MIXIN_SHADOW_ABS" ] && [ -f "$BRIDGE_ABS" ]; then
    CP_MX="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
    run_logged selftest-mixin 240 "$JAVA_BIN" -Dmixtest.shadowDir="$MIXIN_SHADOW_ABS" \
      -Dmcchajian.shadow.library="$BRIDGE_ABS" -cp "$CP_MX" \
      com.mcchajian.rt.mixin.selftest.MixinSelfTest
  else
    skip selftest-mixin "named shadow tree / bridge not found"
  fi

  if [ -f "$HOST_ABS" ] && [ -f "$BRIDGE_ABS" ] && [ -d "$WORLD/region" ]; then
    run_logged end-portal 120 python -B -X utf8 tools/server-bench/end_portal_probe.py \
      --host "$HOST_ABS" --bridge "$BRIDGE_ABS" --region "$WORLD" \
      --out "$OUT/end-portal" --seconds 85
  else
    skip end-portal "host/bridge/fixture world missing"
  fi

  if [ -f "$HOST_ABS" ] && [ -d "$WORLD/region" ]; then
    run_logged managed-early 120 python -B -X utf8 tools/server-bench/managed_early_probe.py \
      --host "$HOST_ABS" --fixture "$WORLD" --out "$OUT/managed-early"
  else
    skip managed-early "host/fixture world missing"
  fi

  # --- 红石回归（round 116 入库）--------------------------------------------
  if [ -f "$BRIDGE_ABS" ] && [ -d "$WORLD/region" ]; then
    run_logged cprobe-redstone-r2 120 python -B -X utf8 tools/server-bench/redstone_round2_probe.py \
      --dll "$BRIDGE_ABS" --region "$WORLD/region"
    run_logged cprobe-redstone-contacts 120 python -B -X utf8 tools/server-bench/redstone_contacts_probe.py \
      --dll "$BRIDGE_ABS" --region "$WORLD/region"
    if [ -d "$ROOT/build/analog8/trapped/region" ]; then
      run_logged cprobe-redstone-r3 120 python -B -X utf8 tools/server-bench/redstone_round3_probe.py \
        --dll "$BRIDGE_ABS" --region "$WORLD/region" \
        --trapped-region "$ROOT_WIN/build/analog8/trapped/region"
    else
      run_logged cprobe-redstone-r3 120 python -B -X utf8 tools/server-bench/redstone_round3_probe.py \
        --dll "$BRIDGE_ABS" --region "$WORLD/region"
    fi
    run_logged cprobe-redstone-animoff 120 env MCCHAJIAN_PISTON_ANIM=0 python -B -X utf8 \
      tools/server-bench/redstone_round3_probe.py --dll "$BRIDGE_ABS" --region "$WORLD/region"
  else
    skip cprobe-redstone-r2 "bridge/fixture region missing"
    skip cprobe-redstone-contacts "bridge/fixture region missing"
    skip cprobe-redstone-r3 "bridge/fixture region missing"
    skip cprobe-redstone-animoff "bridge/fixture region missing"
  fi

  if [ -f "$HOST_ABS" ] && [ -d "$WORLD/region" ] && [ -f "$ROOT/build/cmd-probe/plugins/CommandStateProbe.jar" ]; then
    run_logged rel-redstone 420 python -B -X utf8 tools/server-bench/redstone_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" \
      --plugins "$ROOT_WIN/build/cmd-probe/plugins" --out "$OUT/redstone" \
      --seconds 220 --piston-anim
  else
    skip rel-redstone "host/fixture region/CommandStateProbe plugin missing"
  fi

  # --- 世界模拟 / 容器扩展回归（round 120 入库）--------------------------------
  if [ -f "$BRIDGE_ABS" ] && [ -d "$WORLD/region" ]; then
    run_logged cprobe-worldsim 180 python -B -X utf8 tools/server-bench/worldsim_probe.py \
      "$BRIDGE_ABS" "$WORLD/region"
    run_logged cprobe-fluids2 180 python -B -X utf8 tools/server-bench/fluids_round2_probe.py \
      --dll "$BRIDGE_ABS"
    run_logged cprobe-worldtime 90 python -B -X utf8 tools/server-bench/worldtime_probe.py \
      --dll "$BRIDGE_ABS"
  else
    skip cprobe-worldsim "bridge/fixture region missing"
    skip cprobe-fluids2 "bridge/fixture region missing"
    skip cprobe-worldtime "bridge missing"
  fi

  if [ -f "$HOST_ABS" ] && [ -d "$FIXTURES_WORLD/region" ]; then
    run_logged rel-worldspawn 180 python -B -X utf8 tools/server-bench/worldspawn_probe.py \
      --host "$HOST_ABS"
  else
    skip rel-worldspawn "host/repo fixtures world missing"
  fi

  if [ -f "$HOST_ABS" ] && [ -d "$WORLD/region" ]; then
    run_logged rel-anvil 240 python -B -X utf8 tools/server-bench/anvil_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" --out "$OUT/anvil" --seconds 90
    # Both menu probes send stop after the last verified window.
    run_logged rel-enchanting 240 python -B -X utf8 tools/server-bench/enchanting_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" --out "$OUT/enchanting" --seconds 90
    run_logged rel-brewing 240 python -B -X utf8 tools/server-bench/brewing_menu_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" --out "$OUT/brewing"
  else
    skip rel-anvil "host/fixture region missing"
    skip rel-enchanting "host/fixture region missing"
    skip rel-brewing "host/fixture region missing"
  fi

  if [ -f "$HOST_ABS" ] && [ -d "$WORLD/region" ] && [ -f "$VANILLA_JAR" ]; then
    run_logged rel-stonecutter 240 python -B -X utf8 tools/server-bench/stonecutter_probe.py \
      --host "$HOST_ABS" --jar "$VANILLA_JAR" --seconds 15
    run_logged rel-smithing 240 python -B -X utf8 tools/server-bench/smithing_probe.py \
      --host "$HOST_ABS" --jar "$VANILLA_JAR" --seconds 20
  else
    skip rel-stonecutter "host/fixture region/vanilla jar missing"
    skip rel-smithing "host/fixture region/vanilla jar missing"
  fi
fi

# --- B. REL -------------------------------------------------------------
if [ "$EXTRAS_ONLY" -eq 1 ]; then
  : # --extras-only：跳过 REL
else
  if [ -n "$JAVA_BIN" ]; then
    CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
    run_logged rel-runtime 720 python -B -X utf8 tools/server-bench/runtime_selftest.py --java "$JAVA_BIN"
    run_logged rel-command-selftest 180 "$JAVA_BIN" -cp "$CP" \
      com.mcchajian.rt.command.CommandExecutionSelfTest
  else
    skip rel-runtime "java not found"
    skip rel-command-selftest "java not found"
  fi

  run_logged rel-route-selftest 120 python -B -X utf8 tools/server-bench/survival_route_self_test.py
  if [ -f "$BRIDGE_ABS" ] && [ -d "$WORLD/region" ]; then
    run_logged rel-itemdrop-physics 180 python -B -X utf8 tools/server-bench/itemdrop_physics_checks.py \
      --dll "$BRIDGE_ABS" --world-dir "$WORLD" --out "$OUT"
    run_logged rel-potion-storage 180 python -B -X utf8 tools/server-bench/potion_storage_checks.py \
      --library "$BRIDGE_ABS"
    run_logged rel-villager-storage 180 python -B -X utf8 tools/server-bench/villager_storage_checks.py \
      --library "$BRIDGE_ABS" --out "$OUT"
    run_logged rel-wither-storage 180 python -B -X utf8 tools/server-bench/wither_storage_checks.py \
      --library "$BRIDGE_ABS" --out "$OUT"
    run_logged rel-region-side-parallel 180 python -B -X utf8 native/tests/region_side_parallel_test.py \
      --dll "$BRIDGE_ABS" --out "$OUT"
    run_logged rel-light-parity 240 python -B -X utf8 native/tests/light_flat_parity.py \
      "$BRIDGE_ABS" --runs 20 --out "$OUT/light-flat.json"
    run_logged rel-chunk-metadata 240 python -B -X utf8 tools/server-bench/chunk_metadata_probe.py \
      --dll "$BRIDGE_ABS" --world-dir "$WORLD" --out "$OUT/chunk-metadata.json"
    run_logged rel-container-command 240 python -B -X utf8 tools/server-bench/container_command_probe.py \
      --dll "$BRIDGE_ABS" --region "$WORLD/region"
    # Compare the generated contents and exercise the capacity limit. Elapsed
    # times are evidence only, never a flaky pass/fail threshold.
    run_logged rel-store 300 python -B -X utf8 tools/server-bench/bench_store_concurrency.py \
      --dll "$BRIDGE_ABS" --chunks 64 --rounds 1 --stress-limits --out "$OUT/store.json"
  else
    skip rel-itemdrop-physics "bridge or fixture world missing"
    skip rel-potion-storage "bridge or fixture world missing"
    skip rel-villager-storage "bridge or fixture world missing"
    skip rel-wither-storage "bridge or fixture world missing"
    skip rel-region-side-parallel "bridge or fixture world missing"
    skip rel-light-parity "bridge or fixture world missing"
    skip rel-chunk-metadata "bridge or fixture world missing"
    skip rel-container-command "bridge or fixture world missing"
    skip rel-store "bridge or fixture world missing"
  fi

  if [ -f "$BRIDGE_ABS" ] && [ -f "$MCDATA/item_tags.json" ] &&
     [ -f "$MCDATA/items.json" ] && [ -d "$MCDATA/recipes" ]; then
    run_logged rel-recipe-table 360 python -B -X utf8 tools/server-bench/recipe_table_probe.py \
      --dll "$BRIDGE_ABS" --mcdata "$MCDATA" --transmute --out "$OUT/recipe-table.json"
  else
    skip rel-recipe-table "bridge or recipe data missing"
  fi
  PAPER_CHECKS=(spawn_terrain worldgen_structure_protocol
                grindstone managed_dimension dimension_light chunk_api inhabited_time world_query persistent_api checkpoint recipe_api
                ray world_handle tag_api blockdata dig_progress join_footing placement_support vertical_placement offhand_placement
                bucket cauldron ender_chest craft_batch shulker_craft drop_keys menu_api merchant tile_api oven_api breeding natural_dimension
                dragon_battle eye_of_ender end_crystal dragon_interactions dragon_collision end_gateway city_shulker city_ship rocket_flight ghast_fireball
                difficulty spawner_lifecycle)
  INTERACTION_CHECKS=(mining_tool natural_break shulker shulker_state shulker_payload field_tool nether_portal portal_travel portal_cooldown spawner placed_spawner spawner_types blaze_fireball
                      creeper skeleton enderman daylight sunlight placement_receipt entity_exposure end_return
                      natural_light fishing teleport_order tracking_stream potion mob_effect trial_effect villager villager_trade wither wither_combat wither_fortress wither_rose wither_rose_contact beacon beacon_menu book)
  if [ -f "$HOST_ABS" ] && [ -d "$WORLD/region" ]; then
    run_logged rel-play-load 480 python -B -X utf8 tools/server-bench/bench_play_load.py \
      --host "$HOST_ABS" --world-dir "$WORLD" --out "$OUT/play-load" \
      --players 4 --drivers 2 --seconds 8 --view 3 --verify-payloads
    run_logged rel-play-stream 900 python -B -X utf8 tools/server-bench/play_stream_probe.py \
      --host "$HOST_ABS" --world-dir "$WORLD" --out "$OUT/play-stream" --all
    for probe in "${PAPER_CHECKS[@]}"; do
      # Give every invocation an empty directory so re-running into --out
      # never invalidates a previous staged world or accidentally reuses it.
      name="${probe//_/-}"
      probe_out="$(mktemp -d "$OUT/$name.XXXXXX")" || { record "rel-$name" FAIL; continue; }
      run_logged "rel-$name" 1200 python -B -X utf8 "tools/server-bench/${probe}_probe.py" \
        --host "$HOST_ABS" --world-dir "$WORLD" --out "$probe_out"
    done
    for probe in "${INTERACTION_CHECKS[@]}"; do
      name="${probe//_/-}"
      probe_out="$(mktemp -d "$OUT/$name.XXXXXX")" || { record "rel-$name" FAIL; continue; }
      run_logged "rel-$name" 1200 python -B -X utf8 "tools/server-bench/${probe}_checks.py" \
        --host "$HOST_ABS" --world-dir "$WORLD" --out "$probe_out"
    done
    run_logged rel-crystal-events 1200 python -B -X utf8 tools/server-bench/end_crystal_probe.py \
      --host "$HOST_ABS" --world-dir "$WORLD" --out "$OUT/crystal-events" --events
    run_logged rel-dragon-events 900 python -B -X utf8 tools/server-bench/dragon_battle_probe.py \
      --host "$HOST_ABS" --world-dir "$WORLD" --out "$OUT/dragon-events" --events --breath
    run_logged rel-eye-events 900 python -B -X utf8 tools/server-bench/eye_of_ender_probe.py \
      --host "$HOST_ABS" --world-dir "$WORLD" --out "$OUT/eye-events" --events
    run_logged rel-crafting 240 python -B -X utf8 tools/server-bench/crafting_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" --out "$OUT/crafting" --seconds 55
    run_logged rel-furnace 240 python -B -X utf8 tools/server-bench/furnace_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" --out "$(mktemp -d "$OUT/furnace.XXXXXX")" --seconds 55
    run_logged rel-container 300 python -B -X utf8 tools/server-bench/container_round2_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" --out "$OUT/container" --seconds 70
    if [ -d build/cmd-probe/plugins ]; then
      run_logged rel-command 960 python -B -X utf8 tools/server-bench/command_probe.py \
        --host "$HOST_ABS" --world-dir "$WORLD" --plugins build/cmd-probe/plugins \
        --out "$OUT/command" --seconds 540 --startup-timeout 240 --all-feature-presets --give-overflow
    else
      skip rel-command "build/cmd-probe/plugins missing"
    fi
    if [ -d build/functional-probe-op/plugins ]; then
      run_logged rel-func-op 320 python -B -X utf8 tools/server-bench/functional_probe.py \
        --host "$HOST_ABS" --region "$WORLD/region" --plugins build/functional-probe-op/plugins \
        --out "$OUT/func-op" --mode op --seconds 65
    else
      skip rel-func-op "build/functional-probe-op/plugins missing"
    fi
    if [ -d build/functional-probe-nonop/plugins ]; then
      run_logged rel-func-nonop 320 python -B -X utf8 tools/server-bench/functional_probe.py \
        --host "$HOST_ABS" --region "$WORLD/region" --plugins build/functional-probe-nonop/plugins \
        --out "$OUT/func-nonop" --mode nonop --seconds 65
    else
      skip rel-func-nonop "build/functional-probe-nonop/plugins missing"
    fi
    run_logged rel-harvest 240 python -B -X utf8 tools/server-bench/harvest_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" --out "$OUT/harvest" --seconds 30
    # round 129: mob_probe 增加 doMobSpawning 关闭窗口（4.5s）+ 恢复后自然刷怪等待，
    # host hold 45s -> 90s，runner 超时 300 -> 360。
    run_logged rel-mob 360 python -B -X utf8 tools/server-bench/mob_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" --out "$OUT/mob" --seconds 90 --movement
    run_logged rel-dimension 900 python -B -X utf8 tools/server-bench/dimension_probe.py \
      --host "$HOST_ABS" --region "$WORLD/region" --out "$OUT/dimension" --seconds 48 --startup-timeout 240
    run_logged rel-schedule 1200 python -B -X utf8 tools/server-bench/schedule_command_probe.py \
      --host "$HOST_ABS" --world-dir "$WORLD" --out "$OUT/schedule"
    run_logged rel-gamerule 1200 python -B -X utf8 tools/server-bench/gamerule_probe.py \
      --host "$HOST_ABS" --world-dir "$WORLD" --out "$OUT/gamerule"
    run_logged rel-player-death 3600 python -B -X utf8 tools/server-bench/player_death_probe.py \
      --host "$HOST_ABS" --world-dir "$WORLD" --out "$OUT/player-death" --all
  else
    for probe in "${PAPER_CHECKS[@]}"; do
      skip "rel-${probe//_/-}" "host or fixture world missing"
    done
    for probe in "${INTERACTION_CHECKS[@]}"; do
      skip "rel-${probe//_/-}" "host or fixture world missing"
    done
    skip rel-crystal-events "host or fixture world missing"
    skip rel-play-load "host or fixture world missing"
    skip rel-play-stream "host or fixture world missing"
    skip rel-dragon-events "host or fixture world missing"
    skip rel-eye-events "host or fixture world missing"
    skip rel-crafting "host or fixture world missing"
    skip rel-furnace "host or fixture world missing"
    skip rel-container "host or fixture world missing"
    skip rel-command "host or fixture world missing"
    skip rel-func-op "host or fixture world missing"
    skip rel-func-nonop "host or fixture world missing"
    skip rel-harvest "host or fixture world missing"
    skip rel-mob "host or fixture world missing"
    skip rel-dimension "host or fixture world missing"
    skip rel-schedule "host or fixture world missing"
    skip rel-gamerule "host or fixture world missing"
    skip rel-player-death "host or fixture world missing"
  fi
fi

# --- C. 可选：worldgen 全量与 screen heavy ---------------------------------
if [ "$WITH_WORLDGEN" -eq 1 ]; then
  if [ -f "$BRIDGE_ABS" ] && [ -f "$HOST_ABS" ] && [ -d "$WORLD/region" ]; then
    run_logged worldgen 900 python -B -X utf8 tools/server-bench/worldgen_probe.py \
      --dll "$BRIDGE_ABS" --host "$HOST_ABS" --region "$WORLD" --out "$OUT/worldgen" \
      --startup-timeout 240 --bot-hold 55
    run_logged survival-route 1200 python -B -X utf8 tools/server-bench/survival_route_probe.py \
      --host "$HOST_ABS" --world-dir "$WORLD" --out "$OUT/survival-route" --input-first --materials
  else
    skip survival-route "bridge/host/fixture world missing"
    skip worldgen "bridge/host/fixture world missing"
  fi
fi

if [ "$WITH_SCREEN" -eq 1 ]; then
  if [ -f "$HOST_ABS" ] && [ -d "$SHADOW_ABS" ] && [ -d "$SCREEN_SHADOW" ]; then
    run_logged screen-heavy 600 python -B -X utf8 tools/server-bench/screen_heavy.py \
      "$SHADOW_ABS" "$HOST_ABS" --pinned --named-shadow "$SCREEN_SHADOW" \
      --only large --require-roots
  else
    skip screen-heavy "host/shadow/named-shadow missing"
  fi
fi

# --- 汇总 --------------------------------------------------------------------
echo
echo "================ run_rel summary (out=$OUT, log=$LOG) ================"
PASS=0; FAIL=0; SKIP=0
for i in "${!NAMES[@]}"; do
  printf '%-26s %s\n' "${NAMES[$i]}" "${RESULTS[$i]}"
  case "${RESULTS[$i]}" in
    PASS) PASS=$((PASS + 1)) ;;
    FAIL) FAIL=$((FAIL + 1)) ;;
    *) SKIP=$((SKIP + 1)) ;;
  esac
done
echo "TOTAL: $((PASS + FAIL + SKIP))  PASS: $PASS  FAIL: $FAIL  SKIP: $SKIP"
if [ "$FAIL" -gt 0 ]; then
  exit 1
fi
exit 0
