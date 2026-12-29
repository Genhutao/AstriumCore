# round 146：`max_block_modifications` 持久化（最后一条 live gamerule；关闭持久化统一缺口）

- 日期：2026-12-29 19:20–20:15 +08:00
- 目标：round 145 已持久化 9 条 live 规则 + 既有 `advance_time`；**`max_block_modifications`/`commandModificationBlockLimit`** 是最后一条有真实执行器但未持久化的 gamerule（Java `liveGameRuleOverrides` 进程内覆盖）。本轮把它接入 level.dat 写回/重启恢复，使**全部 live 运行期 gamerule（13 条 + 别名）均跨重启保留**，并以真实 `/fill` 上限行为验证重启后生效。
- 基线（`6f18f7b` B4-125）：`/gamerule max_block_modifications 8` → `McWorld` 覆盖表生效、`/fill` 立即按 8 校验；关停不写该值，重启后回到 level.dat 原值（fixture 32768）。
- 分支/提交：`protocol-393-play-verifier`（父 `6f18f7b` B4-125）；只推该分支；`FabricApiClassLoader.java` 不暂存。
- 轮次：goal round 146。

## 0. 结论（先看）

| 项 | 基线（B4-125） | **本轮（B4-126）** |
| --- | --- | --- |
| 持久化规则集合 | 9 条 live 规则 + advance_time 等 | **10 条 live 规则 + advance_time**：新增 `max_block_modifications`（Int；`minecraft:max_block_modifications`） |
| 覆盖值写回 | 仅进程内 `liveGameRuleOverrides` | `setGameRuleValue` 写覆盖后经 `NativeBridge.mirrorMaxBlockModifications(int)` → native 原子镜像 → 关停 `game_rules` 写回；`[gamerules] loaded ...` 日志新增 `max_block_modifications=` |
| 重启恢复 | 回 level.dat 原值 | native 启动读入 level.dat（`has_max_block_modifications`，兼容旧式 `commandModificationBlockLimit`）→ 镜像；Java 覆盖表为空时 `getGameRuleValue`/`maxBlockModifications` 直接读 level.dat 快照 → 重启后查询与 `/fill` 上限均为新值 |
| 重启实测 | 无 | `dimension_probe`：host1 设 `max_block_modifications 8`（共 10 条）→ 关停（保留 31 标签、改写 11 字段）→ host2 读回 `8`，且 **`/fill` 9 格被拒 `(maximum 8, but specified 9)`、4 格成功 `Successfully filled 4 block(s)`** |
| 自测 | 624/624 | **626/626**（+2：独立 `McWorld` 覆盖 8 → `maxBlockModifications()==8`；恢复 32768） |
| dimension_probe | 18/18 | **20/20**（+2：max_block 读回 + fill 上限行为；set 组扩为 10 条；日志断言加 `max_block_modifications=8`） |
| 回归 | r232 33/33；heavy r233 13/13 | **r234 33/33 PASS**（`19:23:22–19:43:04`；dimension **20/20**、selftest **626/626**、command 810、worldgen 160/160、harvest 61/61、container 71/71、mob 16/16、func-op 45/45、screen 19/19）；**heavy r235 13/13 首跑全绿**（`19:43:18–20:12:53`，`failed=[]`，无重试；graveyard `drops=[1114]`）；原生改动 → host 19:22 5,154,304B + bridge 19:22 17,428,992B 重建部署 |

**诚实边界**：
1. **持久化范围**：至此所有**有真实执行器**的 live gamerule 均持久化（10 条 + `advance_time`/`doDaylightCycle`；含 `pvp`/`block_drops`/`mob_drops`/`spawn_mobs`/`random_tick_speed`/`advance_weather`/`fire_spread_radius_around_player`（`doFireTick` 投影）/`keep_inventory`/`immediate_respawn`/`max_block_modifications`）。其余规则仍 `No live executor`，不写回（存档原值保留）。
2. **旧式键**：读取兼容 `GameRules.commandModificationBlockLimit`（旧式字符串优先）；写回只写新式 `game_rules.minecraft:max_block_modifications`（Int）。
3. **非法值**：level.dat 中 `<1` / 非数值 → 视为缺失（native 默认 32768；Java 无覆盖时回退 32768，`maxBlockModifications()` 另有 `Math.max(1, …)` 防御）；`/gamerule` 写入仍要求整数 ≥1（既有校验）。
4. **写入时机**：仅在真实服务端会话正常关停时落盘；不即时写盘（与其它规则一致）。纯 JVM/无 native 库时覆盖仅进程内生效（selftest 覆盖该路径：镜像异常被吞）。
5. **测试环境说明**：selftest 的 `_testserver/world/level.dat` fixture 在本环境不存在（`world==null`，既有 world.* 用例 SKIP）；round 145 的 2 条 `gamerules.init … fixture` 检查在此环境走"无 level.dat → 保持默认 false"分支（若 fixture 存在则读真实 fixture）。本轮新增 2 条不依赖 fixture（独立 `new McWorld()`，仅进程内覆盖；不涉及 native）。
6. **原生 C ABI**：`mc_ws_leveldat_patch` 结构体末尾追加 `gr_max_block_modifications`（零初始化旧调用方不变）；`mc_leveldat` 末尾追加字段（内部结构，随源码编译）。
7. **与 `/clone` 共用**：`McWorld.maxBlockModifications()` 同时为 `/fill` 与 `/clone` 上限；重启后两者均按新值。

## 1. 实现

### 1.1 native
- `acceptor.cpp` / `acceptor.h`：`std::atomic<int> g_max_block_modifications{32768}`；C API `mc_acceptor_set_max_block_modifications(int)`（下限 1）/ `mc_acceptor_max_block_modifications()`。
- `jvm_host.cpp`：JNI `mc_jni_mirrorMaxBlockModifications(JNIEnv*, jclass, jint)` → `mc_acceptor_set_max_block_modifications`；表项 `{"mirrorMaxBlockModifications", "(I)V", ...}`。
- `leveldat.h` / `leveldat.cpp`：`mc_leveldat` 追加 `has_max_block_modifications` / `max_block_modifications`；`read_int_rule(data, "commandModificationBlockLimit", "max_block_modifications", &limit)` 且 `limit >= 1` 才生效。
- `worldsave.h` / `worldsave.cpp`：patch 追加 `gr_max_block_modifications`；`ld_patch_gamerules` 写 `minecraft:max_block_modifications`（Int；`<1` clamp 为 1）；`ld_gamerules_ok` 校验该值（clamp 后相等）。
- `main.cpp`：`apply_level_gamerules` 增加 `has_max_block_modifications → mc_acceptor_set_max_block_modifications`；启动日志追加 ` max_block_modifications=%d`；关停 `ld_patch.gr_max_block_modifications = mc_acceptor_max_block_modifications()`。

### 1.2 Java
- `NativeBridge.java`：`public static native void mirrorMaxBlockModifications(int limit);`。
- `McWorld.java`：`setGameRuleValue` 的 `max_block_modifications` 分支在写覆盖后调用 `mirrorMaxBlockModificationsToNative(parsed)`（纯 JVM 捕获 `RuntimeException | LinkageError` 忽略）；更新 `liveGameRuleOverrides` / `maxBlockModifications` javadoc（不再声称"不写 level.dat"）。
- `GameRuleCommand.java` javadoc：`doImmediateRespawn`（round 145 起持久化）与 `max_block_modifications`（round 146 起持久化）说明更新。

### 1.3 探针
- `CommandExecutionSelfTest`（+2 → 626）：独立 `new McWorld()`：`setGameRuleValue("max_block_modifications","8")` → `maxBlockModifications()==8`；设回 `32768` → `==32768`。
- `dimension_probe.py`（+2 → 20）：
  - host1 关停前 `gr_sets` 增 `('max_block_modifications', '8')`（共 10 条；`gr.persist.set_all_before_shutdown` 覆盖 10 条）。
  - host2 重启后 `gr_queries` 增 `('max_block_modifications', '8')`；`gr.persist.max_block_modifications_reloaded_after_restart` 查询命中 8；`gr.persist.max_block_modifications_fill_limit_after_restart`：`/fill 0 100 0 2 100 2`（9 格）→ 含 `(maximum 8, but specified 9)`；`/fill 0 100 0 1 100 1`（4 格）→ 含 `Successfully filled 4 block(s)`；`gr.persist.host_log_loaded_from_leveldat` 追加 `max_block_modifications=8`。

## 2. 验证

### 2.1 自测
`CommandExecutionSelfTest`：**626/626 PASS**（`19:24:21`，2180ms；+2 见 §1.3）。

### 2.2 `dimension_probe.py`（`19:23–19:24`）
- **20/20 PASS**：
  - host1 启动（L15）：`[gamerules] loaded from level.dat: pvp=1 ... immediate_respawn=0 max_block_modifications=32768`（fixture 原值）。
  - host1 关停（L294）：`已写回 level.dat（保留 31 个原有标签，改写 11 个受管字段，新增 0，...）`。
  - host2 启动（L15）：`[gamerules] loaded from level.dat: pvp=0 ... immediate_respawn=1 max_block_modifications=8`。
  - 重启后 `/gamerule max_block_modifications` → `8`；`/fill` 9 格 → `Too many blocks in the specified area (maximum 8, but specified 9)`；`/fill` 4 格 → `Successfully filled 4 block(s)`；既有 18 项全部保持 PASS。
- 证据：`build/tmp/lead17/dim-r234-test/`（host.log、host2.log、world/level.dat、world/level.dat.bak）与 `dim-r234-test.log`。

### 2.3 调试记录
- 原生/Java 构建一次通过。
- 首次 selftest 仍为 624：新加 2 条检查放在 `if (world != null)` 内，而本环境 `_testserver/world/level.dat` 不存在（`world==null`，既有 world.* 用例本就 SKIP）→ 改为独立 `new McWorld()` 无条件执行 → **626/626**。
- `dimension_probe` 首次即 20/20。

## 3. 改动文件

- `native/src/net/acceptor.cpp`、`acceptor.h`
- `native/src/host/jvm_host.cpp`、`main.cpp`
- `native/src/world/leveldat.h`、`leveldat.cpp`
- `native/src/world/worldsave.h`、`worldsave.cpp`
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`
- `java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`
- `tools/server-bench/dimension_probe.py`
- 本审计、最终报告；不暂存 `FabricApiClassLoader.java`。
- 原生改动：host.exe 19:22（5,154,304B）+ bridge.dll 19:22（17,428,992B），已部署 `build/lite-host/heavy-r5/final/`。

## 4. 回归

- 部署：`build/lite-host/heavy-r5/final/` 更新为 19:22 二进制。
- **runner r234**（33 项）：见 §5.1。
- **heavy `--all` r235**（独立运行 13 slug）：见 §5.2。
- 关注回归点：`rel-dimension`（20 项）、`rel-command`（810，含 max_block_modifications 覆盖/fill 上限；同一进程内覆盖在关停写回 → 临时世界副本）、`rel-command-selftest`（626）、其余同 r232/r233。

## 5. 回归结果

### 5.1 runner r234（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r234 --log build/tmp/lead17/rel-r234`（`19:23:22–19:43:04`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**；最终二进制 host 19:22 5,154,304B + bridge 19:22 17,428,992B）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal **17/17**、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26、cprobe-worldsim PASS、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **626/626**、rel-crafting 15、rel-container **71/71**、rel-command **810/810**、rel-func-op **45/45**、rel-func-nonop **36/36**、rel-harvest **61/61**、rel-mob 16/16、rel-dimension **20/20**（含 6 项 gamerule 持久化/重启 fill 上限断言）。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 680**。
- 证据：`build/tmp/lead17/r234-evidence/`（`runrel-full-r234.log`、`rel-r234/` 日志、`rel-r234-results/`、`dim-r234-test/`、`dim-r234-test.log`）。

### 5.2 heavy `--all` r235（独立运行）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-126 原生 `acceptor`/`jvm_host`/`leveldat`/`worldsave`/`main` 改动；最终 host.exe 19:22 5,154,304B + bridge.dll 19:22 17,428,992B 已部署 `build/lite-host/heavy-r5/final/`；`19:43:18–20:12:53`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r235-evidence/join-r235-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：artifacts 125.2s、big-globe 234.7s（`forest_ok/pyramid_ok` true）、cc-tweaked 110.9s、decocraft 127.0s（`forest_ok/pyramid_ok` true）、farmers-delight 110.8s、fish-of-thieves 227.3s（`forest_ok/pyramid_ok` true）、friends-and-foes 125.8s、magic-vibe 110.0s、prefab 110.6s、roadweaver 111.7s（wire_only）、roguelikedungeons 111.2s、streams-reflowing 107.4s（wire_only）、the-graveyard-fabric 161.0s（`dropped_item_ids=[1114]`，`loot_retry=None`；运行时变体）；均 `root_init=true join=true`。
- 既有重型行为零回归：全部 `server.data_command`（含 `(4,100,4)` chest `Items` 写回）、`server.loot_command`、`server.fillbiome_command`、`server.place_command`、`server.fillbiome_persist` 通过；模组命令/方块/掉落（doTileDrops 默认 true）与 `tick_control`/`perf_report`/`jfr_recording`、以及传送/重生/位置相关探针全部 PASS；各 slug 关停写回 level.dat 为 11 个受管字段（含 10 条 gamerule；max_block 从默认 32768 写回），重启持久化无回归。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父 `6f18f7b` B4-125）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① `/locate structure`（worldgen 结构选址：村庄/金字塔/女巫小屋/神庙/前哨/船难/雪屋/府邸/古迹废墟/海底神殿/废弃传送门/地下结构等；需把结构选址从 `generate_chunk` 抽出复用或等价哈希+地形判定）；② `/place feature`；③ `/execute store ... if <condition>` 与 `store block`（容器 `Items` 数值路径）；④ XP 经验球 / `PlayerDeathEvent` / 掉落归属；⑤ `fire_spread_radius_around_player` 整数半径语义；⑥ `naturalRegeneration`/`doEntityDrops` 等无执行器规则。
