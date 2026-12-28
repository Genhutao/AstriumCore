# round 130：`/gamerule doMobLoot` 真实击杀掉落门控（关闭不掉落 / 恢复掉猪排，正反对照）

- 日期：2026-12-28 00:31–01:40 +08:00（跨 2026-12-29）
- 目标：objective 第 1 项（剩余原版命令）/第 3 项（生物/战斗/掉落）。round 129 最终报告 §2.5 列出：`/gamerule` 其余规则（含 `doMobLoot`）无真实执行器（写 → `No live executor`）。本轮把 `doMobLoot` 接入已有 `mc_mobs` 击杀掉落路径（`spawn_drops_for()` 门控 + 运行时正反实测）。
- 分支/提交：`protocol-393-play-verifier`（父提交 `02e11e9` B4-109；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 130。

## 0. 结论（先看）

| 项 | 基线（`02e11e9` B4-109） | **本轮（B4-110）** |
| --- | --- | --- |
| `/gamerule` 写规则 | 6 条：`advance_time`、`doDaylightCycle`、`doWeatherCycle`、`doMobSpawning`、`max_block_modifications`、`commandModificationBlockLimit` | **7 条**：新增 `doMobLoot` 真实写行为（`true/false`；非法值 → `Expected true or false`） |
| `doMobLoot` 语义 | 明确报 `No live executor for game rule doMobLoot` | 门控 `spawn_drops_for()`：`false` 时玩家击杀 mob 不生成任何掉落物（`mc_itemdrop_spawn` 不调用；击杀/伤害/死亡/移除/击退/战利品表求值照常）；`true` 恢复（真实实体战利品表 / 内置 `kDrops`）。不影响方块掉落、已有掉落物、`/summon` |
| 查询 | level.dat 可读值 | 宿主存在时读真实 `mc_mobs` 开关（`Gamerule doMobLoot is currently set to: true/false`） |
| tab 补全 | 无 `doMobLoot` | `/gamerule doM` → `doMobLoot`、`doMobSpawning`；`/gamerule doMobLoot t` → `true` |
| 自测 | 524/524 | **527/527**（+3：`doMobLoot` 无世界查询/设置、tab 值；`/gamerule doM` 断言更新为两规则） |
| 命令运行时 | command_probe 507 | **command_probe 513/513**（+6：初值/非法值/false/查询/true/查询） |
| 生物运行时 | mob_probe 15 | **mob_probe 16/16 PASS**（+1 净增：`mob_loot_suppressed_when_disabled` 关闭时猪被移除且无掉落；`mob_drop_item_entity` 恢复后必掉猪排） |
| 回归 | r190 33/33；heavy r192 13/13 | **runner r193 33/33 PASS**（`00:36:06–00:55:04`；worldgen 160/160、command 513、selftest 527、mob 16/16、redstone 26、worldtime 24、container 66、harvest 44、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469/RSS 665）；heavy r194 见 §4.1 |

**诚实边界**：① 运行期生效，不写 level.dat（重启/停服后回到默认 true）；② 只门控玩家击杀 mob 的掉落生成（`spawn_drops_for` 唯一调用点）——击杀结算、伤害、死亡动画/移除、击退、无敌帧、实体战利品表求值（`MobLootBridge.evaluateEntityLoot` 真实数据包/模组 jar 表）与内置 `kDrops` 回退均不变；③ 不涉及 XP 球（本运行时无 XP 球实体模型）；④ 方块掉落（`doTileDrops`）仍无独立执行器；⑤ 其余 gamerule（`keepInventory`/`pvp`/`doFireTick`/`randomTickSpeed` 等）仍无真实执行器。

## 1. 原生实现（`native/src/world/mobs.{h,cpp}`）

- 既有 `spawn_drops_for(Mob&, looting, smelts_loot)` 是玩家击杀掉落的唯一出口：先按真实实体战利品表（`fetch_entity_loot`，数据包 + 模组 jar）求值，回退内置 `kDrops`，均调用 `mc_itemdrop_spawn`。
- 新增：
  - `bool g_mob_loot = true;`（默认 true，不读 env）；
  - `void mc_mobs_set_loot_enabled(int enable)` / `int mc_mobs_loot_enabled(void)`；
  - `spawn_drops_for` 开头（`g_store`/`def` 检查之后）：
    ```cpp
    if (!g_mob_loot) { log_mob("mob loot suppressed (doMobLoot=false) mob=%s", m.def->name); return; }
    ```
- 调用链：`mc_mobs_player_attack` 击杀（`rc == 2`）→ `spawn_drops_for`；关闭时击杀仍返回 2、掉落实体数不增加。

## 2. 宿主 / JNI / Java 接线

- `native/src/host/jvm_host.cpp`：JNI `mobsLootEnabled()Z` / `mobsSetLootEnabled(Z)V`（`MC_JNI_GUARD_*`；与 `mc_mobs_player_attack` 同 tick 线程）；加入 RegisterNatives 主表。
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`：`mobsLootEnabled()`、`mobsSetLootEnabled(boolean)`。
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`：`isMobLootRule`（`doMobLoot`/`minecraft:`/大小写）；`getGameRuleValue`（含 canonical `domobloot`）、`isGameRule`、`setGameRuleValue`（校验 true/false；无宿主 → `UnsupportedOperationException("Changing doMobLoot requires a running host")`）；复用 `mobsNative()` 绑定探测。
- `java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`：query 走真实状态机；set 分支；tab 规则名/值补全（`doMobLoot` 位于 `doMobSpawning` 前，`/gamerule doM` 顺序 `doMobLoot, doMobSpawning`）；jar 注释更新。
- `java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`：`GAMERULE_IMPLEMENTED` 加 `doMobLoot`；值补全白名单加 `domobloot`/`minecraft:domobloot`。
- 不变：`advance_time`/`doDaylightCycle`/`doWeatherCycle`/`doMobSpawning`/`max_block_modifications`/`commandModificationBlockLimit`；其余规则 `No live executor`；未知规则 `Unknown game rule`。

## 3. 验证

### 3.1 自测（独立 JVM，无 native）
- `CommandExecutionSelfTest`：**527/527 PASS**（旧 524；+3）：`gamerule.doMobLoot query no world`、`gamerule.doMobLoot set no world`、`tab.gamerule doMobLoot value [true]`；`/gamerule doM` 断言由 `[doMobSpawning]` 更新为 `[doMobLoot, doMobSpawning]`。

### 3.2 命令运行时（`command_probe.py`，真实 host+bot）
- **513/513 PASS**（旧 507；+6，`00:33:15–00:34:18`）：
  - `gamerule.mobloot.initial`：查询默认 `true`；
  - `gamerule.mobloot.bad value`：`/gamerule doMobLoot maybe` → `Expected true or false`；
  - `gamerule.mobloot.off` / `.off.query`：写 false 后查询 false；
  - `gamerule.mobloot.on` / `.on.query`：写 true 后查询 true。

### 3.3 生物运行时（`mob_probe.py`，真实 host+bot 击杀掉落正反对照）
- **16/16 PASS**（`00:34:18–00:35:50`）：
  - `mob_loot_suppressed_when_disabled`：`/gamerule doMobLoot false`（回执 `now set to: false`）后召唤 pig1（`id=7`），玩家近战击杀 → `pig_kill_remove` 成立（移除包 `0x4B`）、等待 1.2s 窗口内**无任何 type=71 掉落实体**（`pig_drop_when_disabled=None`）；
  - `mob_drop_item_entity`：`/gamerule doMobLoot true`（回执 `now set to: true`）后召唤 pig2（`id=8`），击杀 → 3s 内出现猪排掉落实体 `{'id': 9, 'type': 71, 'x': 2.52, 'y': -58.54, 'z': 0.55}`（必掉猪排 1–3）；`pig_kill_remove` 同时要求 pig1 与 pig2 均被移除。
  - 说明：猪的战利品（porkchop 1–3）为必掉，故适合做确定性正对照；僵尸战利品随机（0–2 腐肉），原 `zombie_drop_entity` 仅记录不断言。
  - 原有 `player_attack_kill_remove`、`mob_attack_player`、`natural_spawn_*` 等 15 项原检查（含 round 129 的 `doMobSpawning`）全部保持通过。

## 4. 回归

- **runner r193（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r194**：见 §4.1。
- 部署：B4-110 native 二进制（`00:32` 构建）已复制到 `build/lite-host/heavy-r5/final/` 后再跑 runner/heavy。

### 4.1 重型 `--all`（round 130）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-110 二进制已于 `00:36` 部署到 `build/lite-host/heavy-r5/final/`；`00:55:14–01:25:05`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r194-evidence/join-r194-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：cc-tweaked 112.4s、artifacts 127.0s、farmers-delight 112.4s、magic-vibe 109.9s、graveyard 160.8s、streams-reflowing 106.2s（wire_only）、prefab 108.8s、friends-and-foes 125.6s、decocraft 131.1s、roadweaver 111.9s（wire_only）、roguelikedungeons 112.6s、big-globe 241.4s、fish-of-thieves 229.1s；均 `root_init=true join=true`。
- 全部 slug 的 `server.fillbiome_command`（含 round 126 tag 6 项）与重启持久化（big-globe/decocraft/fish：`forest_ok/pyramid_ok`）保持全真；`server.tick_control`/`server.perf_report`/`server.jfr_recording` 均 PASS（round 129 的 heavy 慢机加固有效，本轮无 `/tick`/`/perf` 超时）。

### 4.2 runner r193（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r193 --log build/tmp/lead17/rel-r193`（`00:36:06–00:55:04`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **527/527**、rel-crafting 15、rel-container 66、rel-command **513/513**、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、**rel-mob 16/16**（`mob_loot_suppressed_when_disabled` + `mob_drop_item_entity`（pig2 掉落实体 id=10 type=71）+ `doMobSpawning` 抑制/恢复均通过）、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 665**。
- 证据：`build/tmp/lead17/r193-evidence/`（`runrel-full-r193.log`、`rel-r193/` 日志、`rel-r193-results/`、`selftest-r193a.log`）。

## 5. 边界（诚实）

1. **不持久化**：`doMobLoot` 运行期生效；重启/停服后回到默认 true（不读/不写 level.dat `game_rules.doMobLoot`；与 `doWeatherCycle`/`doMobSpawning`/`max_block_modifications` 同一运行期覆盖边界）。
2. **门控范围**：仅 `spawn_drops_for()`（玩家击杀 mob 掉落）；击杀判定/伤害/死亡/移除/击退、战利品表求值、内置 `kDrops` 回退、模块掉落表均不变；`false` 不删除已有掉落物；方块掉落、XP 球不在本轮范围。
3. **其它 gamerule**：`keepInventory`、`pvp`、`doFireTick`、`randomTickSpeed`、`doImmediateRespawn`、`doTileDrops` 等仍无真实执行器（写 → `No live executor`，查询读 level.dat）。
4. 掉落本身沿用既有战利品表/内置表模型（猪 1–3 猪排等）；本轮只加门控未改掉落语义。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `02e11e9` B4-109）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 入库：`native/src/world/mobs.{h,cpp}`、`native/src/host/jvm_host.cpp`、`java/rt/src/com/mcchajian/rt/NativeBridge.java`、`java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`、`java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`、`java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`、`java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`、`tools/server-bench/command_probe.py`、`tools/server-bench/mob_probe.py`、`tools/server-bench/run_rel.sh`、本审计、最终报告。
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先：① `/gamerule doFireTick`（worldplay 火 tick 门控）或 `randomTickSpeed`；② `/gamerule keepInventory`（需玩家死亡/掉落/重生模型，先评估）；③ `/locate structure` 固定站点或 `/data get block`（BE NBT 视图）；④ 容器长尾（grindstone/loom/cartography/beacon/crafter/ender chest）；⑤ 更新最终差距报告（`/gamerule` 7 条写规则、`doMobLoot` 闭合）。
