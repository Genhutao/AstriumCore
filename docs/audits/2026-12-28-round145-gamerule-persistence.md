# round 145：运行期 gamerule 持久化到 level.dat（关停写回 + 启动加载；9 条规则重启回读实测）

- 日期：2026-12-29 18:15–19:20 +08:00
- 目标：统一缺口——所有运行期 gamerule 此前不写 level.dat、重启回默认。本轮把 9 条 live 规则接入 level.dat 持久化（`pvp`、`doTileDrops`/`block_drops`、`doMobLoot`/`mob_drops`、`doMobSpawning`/`spawn_mobs`、`randomTickSpeed`/`random_tick_speed`、`doFireTick`（`fire_spread_radius_around_player` 投影）、`doWeatherCycle`/`advance_weather`、`keepInventory`/`keep_inventory`、`doImmediateRespawn`/`immediate_respawn`），并保留既有 `advance_time`/Time/天气/难度/出生点持久化。
- 基线（`95a2333` B4-124）：`worldsave` 仅写回 Time/DayTime/rainTime/thunderTime/clearWeatherTime/raining/thundering/Difficulty/DifficultyLocked + `game_rules.minecraft:advance_time`（10 个受管字段）；`leveldat` 仅读取 `advance_time`（昼夜循环）到运行期；其余规则关停即丢、重启回默认。
- 分支/提交：`protocol-393-play-verifier`（父 `95a2333` B4-124）；只推该分支；`FabricApiClassLoader.java` 不暂存。
- 轮次：goal round 145。

## 0. 结论（先看）

| 项 | 基线（B4-124） | **本轮（B4-125）** |
| --- | --- | --- |
| 关停写回 level.dat | 10 个受管字段（时间/天气/难度/出生点/advance_time） | **11 个受管字段**：新增 `set_gamerules` 一次写入 `game_rules` 复合内 9 条规则（Byte/Int 规范类型；保留其它未受管规则原样；`保留 31 个原有标签` 守恒） |
| 启动加载（native） | 仅 `advance_time` | `mc_leveldat` 新增 9 条规则字段（has_/value；兼容新式 `game_rules` 与旧式 `GameRules` 字符串）；宿主启动应用到 acceptor（pvp/block_drops）、mobs（mob_drops/spawn_mobs）、worldplay（random_tick_speed/fire tick）、worldtime（advance_weather） |
| 启动加载（Java） | 无（keepInventory/doImmediateRespawn 恒默认 false） | `Bootstrap.start` → `McWorld.initRuntimeGamerulesFromLevelDat()` 从 level.dat 恢复 `keepInventory` / `doImmediateRespawn`；Java setter 经 `NativeBridge.mirrorDeathRules` 镜像到 native 供关停写回；纯 JVM/无存档保持默认 false |
| 重启实测 | 无（无法持久化） | `dimension_probe`（复用其"关停→同存档重启"流程）：host1 在 nether 设置 9 条规则 → 关停（写回 11 字段）→ host2 重启读回：**7 条 native 规则 + 2 条 Java 规则全部命中新值**；host2 日志 `[gamerules] loaded from level.dat: pvp=0 block_drops=0 mob_drops=0 spawn_mobs=0 random_tick_speed=7 advance_weather=0 fire_tick=0 keep_inventory=1 immediate_respawn=1` |
| 自测 | 622/622 | **624/624**（+2：fixture level.dat `keep_inventory=0`/`immediate_respawn=0` 启动初始化回 false） |
| dimension_probe | 14/14 | **18/18**（+4：设 9 条 / 7 native 读回 / 2 Java 读回 / host 日志加载行） |
| 回归 | r230 33/33；heavy r231 13/13 | **r232 33/33 PASS**（`18:28:12–18:46:57`；dimension **18/18**、command 810、selftest 624、end-portal 17/17、worldgen 160/160、harvest 61/61、container 71/71、mob 16/16、func-op 45/45、screen 19/19）；**heavy r233 13/13 首跑全绿**（`18:47:00–19:16:36`，`failed=[]`，无重试；graveyard `drops=[1114,1549]`）；原生改动（leveldat/worldsave/main/acceptor/jvm_host → host+bridge 18:26 重建部署） |

**诚实边界**：
1. **持久化范围**：仅 9 条 live 运行期规则 + 既有 advance_time/时间/天气/难度/出生点；`max_block_modifications`/`commandModificationBlockLimit`（Java `liveGameRuleOverrides`）**仍未持久化**；其余 `No live executor` 规则（`naturalRegeneration`、`doEntityDrops`、`doPatrolSpawning`、`doTraderSpawning` 等）无执行器也不写。`doEntityDrops`/`natural_health_regeneration` 等存档原值保留不动。
2. **doFireTick 投影**：vanilla 1.21.11 无布尔 `doFireTick`，新规则是整数 `fire_spread_radius_around_player`（默认 128）。本运行时以 `fire_spread_radius_around_player` 持久化：`doFireTick=true` 保留已有正半径（缺失/≤0 时写 128），`false` 写 0；加载时 `>0 → true`、`0 → false`。半径数值本身不可经 `/gamerule doFireTick` 配置，也不在查询中暴露（避免伪造未建模的半径语义）。
3. **旧式 `GameRules`**：读取兼容（`doTileDrops`/`doMobLoot`/`doMobSpawning`/`randomTickSpeed`/`doFireTick`/`doWeatherCycle`/`keepInventory`/`doImmediateRespawn` 字符串，旧式优先）；**写回只写新式 `game_rules`**（`minecraft:` 键；`advance_time` 仍按旧行为同时更新旧式 `doDaylightCycle`）。两套并存且值冲突时旧式优先（与既有 daylight 读取约定一致）。
4. **写入时机**：仅在真实服务端会话正常关停（`net_session_ran && have_level`）时写回；进程崩溃/强杀不落盘（与既有时间/天气持久化同一边界）；`/gamerule` 不即时写盘、不一命令一写。
5. **缺失规则**：level.dat 中缺某规则 → 该子系统保持运行期默认（不覆盖）；pvp 缺省时仍按 server.properties/env 默认（level.dat `has_pvp` 存在则持久化值优先，覆盖 env 默认）。
6. **Java 侧加载时序**：`Bootstrap.start` 早期读取 level.dat；启动窗口内（PLAY 未开放前）无查询。纯 JVM 自测无 level.dat 时保持默认 `false`。
7. **测试隔离**：dimension 探针在临时世界副本上运行（fixture 源存档不动）；设置 `pvp/doMobLoot/doMobSpawning/randomTickSpeed/doFireTick/doWeatherCycle` 等发生在全部传送/战斗用例之后（关停前），不影响既有维度断言。
8. **verify 口径**：写后内存 NBT 自校验 + 写后回读校验均含 `ld_gamerules_ok`（9 条规则值/类型检查）；失败自动从 `.bak` 还原（既有事务机制）。

## 1. 根因与设计

- 既有 `worldsave`：`mc_world_save_leveldat_with_spawn` 只接受 `mc_ws_leveldat_patch`（时间/天气/难度 + `advance_time`）与 `spawn_patch`；`ld_patch_advance_time` 是唯一写 `game_rules` 的路径。
- 既有 `leveldat`：`mc_leveldat` 只解析 `advance_time`（`read_daylight_cycle`），其余 game_rules 仅由 Java `McWorld.LevelDat` 懒加载用于只读查询；JNI 运行期门控（pvp/block_drops/mobs/worldplay/worldtime）全部为进程内默认值。
- 设计：**native 持有 7 条子系统规则的读写真值 + Java 2 条死亡规则镜像**；启动时 native + Java 各自从同一 level.dat 恢复；关停时 native 从各子系统 getter + 镜像统一写回 `game_rules`。

## 2. 实现

### 2.1 `native/src/world/leveldat.h` / `leveldat.cpp`
- `mc_leveldat` 末尾新增：`has_pvp/pvp`、`has_do_tile_drops/do_tile_drops`、`has_do_mob_loot/do_mob_loot`、`has_do_mob_spawning/do_mob_spawning`、`has_random_tick_speed/random_tick_speed`、`has_do_weather_cycle/do_weather_cycle`、`has_do_fire_tick/do_fire_tick`、`has_keep_inventory/keep_inventory`、`has_immediate_respawn/immediate_respawn`。
- 解析 helper（在 `read_daylight_cycle` 之后）：
  - `new_game_rule_num(data, key, out)`：`game_rules` 中查 `minecraft:<key>` 再查 `<key>`（Byte/Short/Int/Long 数值）。
  - `legacy_game_rule_str(data, key, out)`：旧式 `GameRules` 字符串。
  - `read_bool_rule(data, legacy_key, new_key, out)`：旧式 `"true"/"false"` 优先，其次新式数值 `!=0`。
  - `read_int_rule(data, legacy_key, new_key, out)`：旧式十进制字符串优先，其次新式数值。
- `mc_leveldat_load_with_pitch` 在难度块之后解析 9 条规则；`do_fire_tick`：旧式 `doFireTick` 字符串优先，否则 `fire_spread_radius_around_player > 0`；`pvp` 只读新式。

### 2.2 `native/src/world/worldsave.h` / `worldsave.cpp`
- `mc_ws_leveldat_patch` 末尾新增：`set_gamerules` + `gr_pvp/gr_do_tile_drops/gr_do_mob_loot/gr_do_mob_spawning/gr_random_tick_speed/gr_do_weather_cycle/gr_do_fire_tick/gr_keep_inventory/gr_immediate_respawn`（旧调用方零初始化 → 行为不变）。
- `ld_set_rule(data, key, as_int, value, tags_added)`：写入/创建 `game_rules` 复合；已有键保持原数值类型（`w_set_i64`），缺失按 Byte/Int 规范类型 `mc_nbt_new_integer` 添加。
- `ld_patch_gamerules(data, patch, tags_added)`：写 `minecraft:pvp`、`block_drops`、`mob_drops`、`spawn_mobs`、`random_tick_speed`（clamp 0..4096）、`advance_weather`、`fire_spread_radius_around_player`（见边界 2）、`keep_inventory`、`immediate_respawn`。
- `ld_gamerules_ok(data, patch)`：逐条读回校验（fire tick 按 `>0 / ==0` 语义）。
- 主流程：`requested==0` 判定加 `!set_gamerules`；`set_advance_time` 之后写 gamerules 并 `++fields_written`；内存自校验与写后回读均追加 `ld_gamerules_ok`；日志变为 `改写 11 个受管字段`（新增 0 时）。

### 2.3 `native/src/host/main.cpp`
- 新增 `apply_level_gamerules(const mc_leveldat&, mc_worldtime*)`：按 has_* 应用 pvp/block_drops/mob_drops/spawn_mobs/random_tick_speed/fire_tick/advance_weather/keep_inventory/immediate_respawn（幂等，缺失不覆盖）。
- 启动：`mc_worldtime_init` 后调用一次（天气循环先就位）；**`mc_mobs_init` 与 `mc_worldplay_init` 之后再次调用**（这两个 init 会 memset 重置 `do_fire_tick=true`/`random_tick_speed=3`，见调试）。
- 启动日志（仅 `g_net != nullptr && have_level`，默认无网输出不变）：`[gamerules] loaded from level.dat: pvp=.. block_drops=.. mob_drops=.. spawn_mobs=.. random_tick_speed=.. advance_weather=.. fire_tick=.. keep_inventory=.. immediate_respawn=..`。
- 关停：`ld_patch.set_gamerules = 1` + 9 个 live getter（acceptor/mobs/worldplay/worldtime/mirror）。
- 说明：`worldsave` 写回发生在 `shutdown_net()` 之后、JVM 拆除之前；Java 镜像值由运行期 setter 持续推送，无需关停时 JNI 回读。

### 2.4 Java
- `PlayerDeathHandler`：`setKeepInventory` / `setImmediateRespawn` 更新标志后调用 `mirrorDeathRulesToNative()`（`NativeBridge.mirrorDeathRules(keep, immediate)`；纯 JVM 捕获异常忽略）。`isImmediateRespawn`/`immediateRespawn`、`keepInventory` 现有 getter 不变。
- `NativeBridge.java`：`public static native void mirrorDeathRules(boolean keepInventory, boolean immediateRespawn);`。
- `native/src/net/acceptor.cpp`：`g_keep_inventory{false}`、`g_immediate_respawn{false}` 原子；C API `mc_acceptor_set_keep_inventory/keep_inventory/set_immediate_respawn/immediate_respawn/set_death_rules`；`acceptor.h` 声明。
- `jvm_host.cpp`：JNI `mc_jni_mirrorDeathRules(ZZ)V` → `mc_acceptor_set_death_rules`；`JNINativeMethod` 表注册 `{"mirrorDeathRules", "(ZZ)V", ...}`。
- `McWorld.initRuntimeGamerulesFromLevelDat()`（`Bootstrap.start` 在 `base = baseAddress` 后调用）：`LevelDat.snapshot()` → `gameRules` 中取 `keepinventory`→`keepInventory`、`immediaterespawn`/`doimmediaterespawn`→`immediateRespawn`（`GameRuleVal.value` 为 Boolean 时）→ `PlayerDeathHandler.set*`；无路径/解析失败/纯 JVM 保持默认 false（不猜）。
- `CommandExecutionSelfTest`：+2（fixture level.dat 启动初始化 keepInventory/immediateRespawn → false）。

### 2.5 `tools/server-bench/dimension_probe.py`（+4 checks；复用既有重启流程）
- host1（玩家在 nether、全部维度/传送断言之后、`bot.close()` 之前）依次设置 9 条规则并断言回执：
  `pvp false`、`doTileDrops false`、`doMobLoot false`、`doMobSpawning false`、`randomTickSpeed 7`、`doFireTick false`、`doWeatherCycle false`、`keepInventory true`、`doImmediateRespawn true` → `gr.persist.set_all_before_shutdown`。
- host1 正常关停 → `[worldsave] 已写回 level.dat（保留 31 个原有标签，改写 11 个受管字段，新增 0...）`。
- host2（同存档重启；`--hold-seconds` 14→24 以容纳查询）加入后查询 9 条规则：
  - `gr.persist.native_rules_reloaded_after_restart`：pvp/doTileDrops/doMobLoot/doMobSpawning/randomTickSpeed=7/doFireTick=false/doWeatherCycle=false；
  - `gr.persist.java_rules_reloaded_after_restart`：keepInventory=true / doImmediateRespawn=true；
  - `gr.persist.host_log_loaded_from_leveldat`：host2.log 含 `[gamerules] loaded from level.dat:` 且 9 个值全为 `pvp=0 block_drops=0 mob_drops=0 spawn_mobs=0 random_tick_speed=7 advance_weather=0 fire_tick=0 keep_inventory=1 immediate_respawn=1`。

## 3. 验证

### 3.1 自测
- `CommandExecutionSelfTest`：**624/624 PASS**（`18:23:10`，2459ms；+2 见 §2.4）。

### 3.2 `dimension_probe.py`（真实 host 两次启动 + 同存档重启；`18:27–18:28`）
- **18/18 PASS**（旧 14；+4）：
  - host1 启动日志（L15）：`[gamerules] loaded from level.dat: pvp=1 block_drops=1 mob_drops=1 spawn_mobs=1 random_tick_speed=3 advance_weather=1 fire_tick=1 keep_inventory=0 immediate_respawn=0`（fixture 原值）。
  - host1 关停（L293）：`[worldsave] 已写回 level.dat（保留 31 个原有标签，改写 11 个受管字段，新增 0，备份 .../level.dat.bak）`。
  - host2 启动日志（L15）：`[gamerules] loaded from level.dat: pvp=0 block_drops=0 mob_drops=0 spawn_mobs=0 random_tick_speed=7 advance_weather=0 fire_tick=0 keep_inventory=1 immediate_respawn=1`。
  - 重启后 9 条 `/gamerule <rule>` 查询全部返回新值（`gr.persist.*` 三组断言 PASS）；既有 14 项维度/传送门断言零回归。
- 证据：`build/tmp/lead17/dim-r232-test/`（`host.log`、`host2.log`、`world/level.dat`、`world/level.dat.bak`）、`dim-r232-test.log`。

### 3.3 调试记录
1. `dimension_probe` 首次运行在 detail 字典推导 `for r in gr_queries[:7]` 取到元组 → `KeyError: ('pvp','false')`；改 `for r, _ in ...`（判定逻辑本身已通过）→ 17/18。
2. 第二次 17/18：`randomTickSpeed` 重启后回到 `3`、`doFireTick` 回到 `true`，尽管 `[gamerules] loaded ... random_tick_speed=7 ... fire_tick=0` 已打印。根因：主机启动早期应用规则后，`mc_mobs_init`（2740）与 `mc_worldplay_init`（2762）才运行，`mc_worldplay_init` 内部 `memset(&g,0)` 后显式重置 `do_fire_tick=true`、`random_tick_speed=3`，覆盖了已加载值。修正：抽出 `apply_level_gamerules`，在 `mc_worldplay_init` 之后**再次应用**（幂等），并保留早期调用（worldtime 天气循环在 `set_world_state` 前生效）→ 18/18。
3. 原生构建一次通过（无编译/链接错误）。

## 4. 改动文件

- `native/src/world/leveldat.h` / `leveldat.cpp`（9 条规则解析字段 + legacy/new 读取）
- `native/src/world/worldsave.h` / `worldsave.cpp`（`set_gamerules` 写回 + 校验）
- `native/src/host/main.cpp`（`apply_level_gamerules` 两次调用、`[gamerules] loaded` 日志、关停 patch 填充）
- `native/src/net/acceptor.cpp` / `acceptor.h`（keepInventory/immediateRespawn 镜像原子 + C API）
- `native/src/host/jvm_host.cpp`（JNI `mirrorDeathRules` + 注册）
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`（`mirrorDeathRules` native）
- `java/rt/src/com/mcchajian/rt/player/PlayerDeathHandler.java`（setter 镜像）
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`（`initRuntimeGamerulesFromLevelDat`）
- `java/rt/src/com/mcchajian/rt/Bootstrap.java`（启动调用）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+2）
- `tools/server-bench/dimension_probe.py`（+4 + host2 hold 24）
- 本审计、最终报告
- 不暂存 `FabricApiClassLoader.java`。
- 原生改动：leveldat/worldsave/main/acceptor/jvm_host → host.exe（5,153,792B，18:26）+ bridge DLL（17,428,480B，18:22；18:26 重部署）已部署 `build/lite-host/heavy-r5/final/`。

## 5. 回归

- 部署：`build/lite-host/heavy-r5/final/` 更新为 18:26 二进制（host.exe + bridge.dll）。
- **runner r232**（低负载 33 项）：见 §6.1。
- **heavy `--all` r233**（独立运行 13 slug）：见 §6.2。
- 关注回归点：`rel-dimension`（现 18 项 + 重启）、`rel-command`（810，含 gamerule 测试；gamerule 设置/恢复在同一进程内，关停写回只在真实服务端关停时发生——command_probe 的临时世界副本会被写入 11 字段但不影响后续）、`rel-command-selftest`（624）、`rel-worldspawn`/`end-portal`（重启/世界写回）、`worldgen`、`screen-heavy`、`heavy`（各 slug 关停写回 level.dat → 11 字段；重启持久化断言不变）。

## 6. 回归结果

### 6.1 runner r232（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r232 --log build/tmp/lead17/rel-r232`（`18:28:12–18:46:57`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**；最终二进制 host 18:26 5,153,792B + bridge 18:22 17,428,480B）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal **17/17**、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26、cprobe-worldsim PASS、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **624/624**、rel-crafting 15、rel-container **71/71**、rel-command **810/810**、rel-func-op **45/45**、rel-func-nonop **36/36**、rel-harvest **61/61**、rel-mob 16/16、rel-dimension **18/18**（含 4 项 gamerule 持久化重启断言）。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 680**。
- 证据：`build/tmp/lead17/r232-evidence/`（`runrel-full-r232.log`、`rel-r232/` 日志、`rel-r232-results/`、`dim-r232-test/`（host.log/host2.log/world level.dat）、`dim-r232-test.log`）。

### 6.2 heavy `--all` r233（独立运行）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-125 原生 `leveldat`/`worldsave`/`main`/`acceptor`/`jvm_host` 改动；最终 host.exe 18:26 5,153,792B + bridge.dll 18:22 17,428,480B 已部署 `build/lite-host/heavy-r5/final/`；`18:47:00–19:16:36`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r233-evidence/join-r233-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：artifacts 125.9s、big-globe 234.5s（`forest_ok/pyramid_ok` true）、cc-tweaked 112.0s、decocraft 127.3s（`forest_ok/pyramid_ok` true）、farmers-delight 111.7s、fish-of-thieves 227.0s（`forest_ok/pyramid_ok` true）、friends-and-foes 124.6s、magic-vibe 108.7s、prefab 109.8s、roadweaver 110.7s（wire_only）、roguelikedungeons 110.8s、streams-reflowing 108.3s（wire_only）、the-graveyard-fabric 159.2s（`dropped_item_ids=[1114,1549]`，`loot_retry=None`）；均 `root_init=true join=true`。
- 既有重型行为零回归：全部 `server.data_command`（含 `(4,100,4)` chest `Items` 写回）、`server.loot_command`、`server.fillbiome_command`、`server.place_command`、`server.fillbiome_persist` 通过；模组命令/方块/掉落（doTileDrops 默认 true）与 `tick_control`/`perf_report`/`jfr_recording`、以及传送/重生/位置相关探针全部 PASS；各 slug 关停写回 level.dat 为 11 个受管字段（含 9 条 gamerule），重启持久化（fillbiome 等）无回归；模组运行时未设置非默认 gamerule，重启后规则仍为存档/默认值。

## 7. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父 `95a2333` B4-124）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① `max_block_modifications` 持久化（Java 覆盖表写回/加载）与 `/gamerule` 其它可执行规则补齐（`naturalRegeneration`、`doEntityDrops` 等）；② `/locate structure`（worldgen 结构选址）；③ `/place feature`；④ `store ... if <condition>` / `store block`（容器 Items 数值路径）；⑤ XP 经验球 / `PlayerDeathEvent` / 掉落归属；⑥ 传送后立即推送目标区块；⑦ `doFireTick` 整数半径语义（`fire_spread_radius_around_player` 可配置）。
