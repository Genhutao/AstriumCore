# round 129：`/gamerule doMobSpawning` 真实自然刷怪门控（关闭抑制 / 开启恢复，正反对照）

- 日期：2026-12-28 18:15–19:40 +08:00
- 目标：objective 第 1 项（剩余原版命令）/第 3 项（生物/刷怪）。round 128 最终报告 §2.5 列出：`/gamerule` 其余规则（含 `doMobSpawning`）无真实执行器（写 → `No live executor`）。本轮把 `doMobSpawning` 接入已有 `mc_mobs` 自然刷怪模型（`g_natural_spawning` 门控 + 运行时正反实测）。
- 分支/提交：`protocol-393-play-verifier`（父提交 `a7c93a9` B4-108；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 129。

## 0. 结论（先看）

| 项 | 基线（`a7c93a9` B4-108） | **本轮（B4-109）** |
| --- | --- | --- |
| `/gamerule` 写规则 | 5 条：`advance_time`、`doDaylightCycle`、`doWeatherCycle`、`max_block_modifications`、`commandModificationBlockLimit` | **6 条**：新增 `doMobSpawning` 真实写行为（`true/false`；非法值 → `Expected true or false`） |
| `doMobSpawning` 语义 | 明确报 `No live executor for game rule doMobSpawning` | 门控 `mc_mobs_tick` 的自然刷怪分支：`false` → 不产生自然刷怪（`mc_mobs_tick` 跳过自然刷怪段）；`true` → 恢复（每 20 tick 尝试、夜晚/上限守卫不变）。`/summon`、已有 mob 的 AI/近战/掉落完全不受影响；不清除已存在 mob |
| 查询 | level.dat 可读值 | 宿主存在时读真实 `mc_mobs` 开关（`Gamerule doMobSpawning is currently set to: true/false`） |
| tab 补全 | 无 `doMobSpawning` | `/gamerule doM` → `doMobSpawning`；`/gamerule doMobSpawning t` → `true` |
| 自测 | 520/520 | **524/524**（+4：无世界查询/设置、tab 规则、tab 值） |
| 命令运行时 | command_probe 501 | **command_probe 507/507**（+6：初值/非法值/false/查询/true/查询） |
| 生物运行时 | mob_probe 14 | **mob_probe 15/15 PASS**（+1 净增：`natural_spawn_suppressed_when_disabled` 全程无自然刷怪 + `natural_spawn_hostile` 恢复后正对照实际刷出敌对生物） |
| 回归 | r188 33/33；heavy 13/13 | **runner r190 33/33 PASS**（`18:27:31–18:47:54`；worldgen 160/160、command 507、selftest 524、mob 15/15、redstone 26、worldtime 24、container 66、harvest 44、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469）→ **heavy r192 13/13 首跑全绿**（`23:51:50–00:25:51`，B4-109 二进制，`failed=[]`；fillbiome/重启持久化全真）；r190 的 decocraft 慢机 tick 超时与 r191 中断见 §4.1 |

**诚实边界**：① 运行期生效，不写回 level.dat（重启/停服后回到初始值：默认 true，除非启动 env `MCCHAJIAN_MOBS_DISABLE=1`）；② 只门控 `mc_mobs_tick` 的自然刷怪分支——不影响 `/summon`、已有 mob 的 AI/近战、刷怪上限（敌对 8/玩家）、昼夜与地面规则；③ `false` 不删除已存在的自然刷怪 mob（vanilla 语义：停止新刷，已有保留）；④ 其余 gamerule（`keepInventory`/`pvp`/`doFireTick`/`randomTickSpeed` 等）仍无真实执行器。

## 1. 原生实现（`native/src/world/mobs.{h,cpp}`）

- 既有 `g_natural_spawning`（默认 true；首次 `mc_mobs_init` 读 env `MCCHAJIAN_MOBS_DISABLE=1` 可置 false）与 `mc_mobs_tick` 内门控 `if (g_natural_spawning && ...)` 已在（非本轮新增自然刷怪逻辑）。
- 新增 API：
  - `void mc_mobs_set_natural_spawning(int enable)`：设置 `g_natural_spawning` 并置 `g_spawn_fast_env_read=true`（显式设置后禁止后续 init 用 env 覆盖）；
  - `int mc_mobs_natural_spawning(void)`：返回当前 1/0。
- 原生 mobs 自测（`mc_mobs_probe_run`，`[mobs-probe]`）扩展：`natural-spawn-gate-default`、`natural-spawn-gate-off-getter`、`natural-spawn-gated-off`（fast 模式 30 tick 无新增）、`natural-spawn-gate-on-getter`、`natural-spawn`（恢复后刷出）——与既有 natural-spawn 检查同一场景。

## 2. 宿主 / JNI / Java 接线

- `native/src/host/jvm_host.cpp`：JNI `mobsNaturalSpawning()Z` / `mobsSetNaturalSpawning(Z)V`（`MC_JNI_GUARD_*`；直接读写 `mc_mobs` 全局，无额外锁——命令在 tick 线程执行，与 `mc_mobs_tick` 同线程）；加入 RegisterNatives 主表。
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`：`mobsNaturalSpawning()`、`mobsSetNaturalSpawning(boolean)`。
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`：`isMobSpawningRule`（`doMobSpawning`/`minecraft:`/大小写）；`mobsNative()` 探测（同 `worldtimeNative` 模式）；`getGameRuleValue`（宿主存在返回真实开关，含 canonical `domobspawning`）、`isGameRule`、`setGameRuleValue`（校验 true/false；无宿主 → `UnsupportedOperationException("Changing doMobSpawning requires a running host")`）。
- `java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`：query 走真实状态机；set 分支（非法值 `Expected true or false`）；tab 规则名/值补全；jar 注释更新。
- `java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`：`GAMERULE_IMPLEMENTED` 加 `doMobSpawning`；值补全白名单加 `domobspawning`/`minecraft:domobspawning`。
- 不变：`advance_time`/`doDaylightCycle`/`doWeatherCycle`/`max_block_modifications`/`commandModificationBlockLimit`；其余规则 `No live executor`；未知规则 `Unknown game rule`。

## 3. 验证

### 3.1 自测（独立 JVM，无 native）
- `CommandExecutionSelfTest`：**524/524 PASS**（旧 520；+4）：`gamerule.doMobSpawning query no world`、`gamerule.doMobSpawning set no world`、`tab.gamerule rule [doMobSpawning]`（`/gamerule doM`）、`tab.gamerule doMobSpawning value [true]`。

### 3.2 命令运行时（`command_probe.py`，真实 host+bot）
- **507/507 PASS**（旧 501；+6，`18:21:31–18:22:32`）：
  - `gamerule.mobspawn.initial`：查询默认 `true`；
  - `gamerule.mobspawn.bad value`：`/gamerule doMobSpawning maybe` → `Expected true or false`；
  - `gamerule.mobspawn.off` / `.off.query`：写 false 后查询 false；
  - `gamerule.mobspawn.on` / `.on.query`：写 true 后查询 true。

### 3.3 生物运行时（`mob_probe.py`，真实 host+bot 自然刷怪正反对照）
- **15/15 PASS**（`18:25:37–18:27:12`）：
  - 午夜设定（`time set midnight`）后立即 `/gamerule doMobSpawning false`（回执 `now set to: false`）；随后召唤/攻击/击杀各段全部在关闭状态下进行；
  - `natural_spawn_suppressed_when_disabled`：整个关闭期（含第 5 段 4.5s 观察窗）**无非召唤敌对实体**出现（`mobspawn_off_all=[]`、`mobspawn_off_window=[]`）；host 日志无自然 `mob SPAWN` 记录；
  - `natural_spawn_hostile`：`/gamerule doMobSpawning true`（回执 `now set to: true`）后 18s 内出现自然刷出的敌对生物——`{'id': 10, 'type': 115 (skeleton), 'x': -34.47, 'y': -59.0, 'z': -6.45}`（host 日志 `play mob SPAWN: wire=10 type=115`），正对照成立。
- 调试记录：首版把关闭命令放在第 5 段才开始 → 午夜后前 4 段已自然刷出 8 只敌对（wire 5/7/8/9/10/11/12/15）填满 `kHostileCapPerPlayer=8`，恢复 true 后因上限不再新刷（`natural_spawn_hostile` 失败）；改为午夜开始即关闭 → 全程无累积、恢复后正常刷出。
- 说明：`natural_spawn_hostile` 保留原断言（恢复后确有一只新的自然敌对生物）；`/summon`、已有 mob AI/近战/掉落等 13 项原检查全部保持通过（关闭状态不影响 `/summon` 与已有僵尸近战——`mob_attack_player` 等通过）。

## 4. 回归

- **runner r190（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r190**：见 §4.1。

### 4.1 重型 `--all`（round 129）

**r190（`18:48–19:27:53`，exit 0）：12/13 首跑全绿，`decocraft` 仅 `server.tick_control` 失败；注意本轮 r190 实际使用 `heavy-r5/final` 于 16:02 部署的 B4-108 二进制**（round 129 于 18:20 重建 native 后尚未重新部署）——因此 r190 证明 B4-108 无回归，B4-109 以 r191 为准：

- 12/13 首跑全绿（`failed=[]`）：cc-tweaked 116.9s、artifacts 142.9s、farmers-delight 177.9s、magic-vibe 114.0s、graveyard 195.4s、streams-reflowing 170.1s（wire_only）、prefab 182.8s、friends-and-foes 188.8s、roadweaver 148.8s（wire_only）、roguelikedungeons 183.6s、big-globe 312.4s、fish-of-thieves 305.0s。
- `decocraft` 151.7s：`failed_checks=['server.tick_control']`——`/tick query` 两次尝试均遇 host 命令通道 1.0s 超时（`host.log`：`NOT EXECUTED ... (channel_ns=1000262600)`、`(channel_ns=1037943500)`；`run_cmd` 默认只重试 1 次），随后 `/tick freeze` 3.7ms 正常执行、其余 tick 检查全通过；属 tick 线程瞬时 ~2s 卡顿，非语义失败。证据：`r190-evidence/slugs/`、`r190-evidence/decocraft-r190-host.log`、`r190-evidence/join-r190-final.log`。
- 慢机加固（只加等待/重试，不改断言语义）：`heavy_join_probe.py` 的 `tick_query` `retries=4` + 初始查询空回执再查 2 轮；`/tick freeze|step|unfreeze|rate|sprint` `retries=2`（仅对 host 明确 `命令未执行（命令通道失败）` 标记重试）。
- 部署 B4-109 二进制到 `build/lite-host/heavy-r5/final/`（19:28）后单跑 `decocraft`（`19:32:16–19:34:35`，133.0s）：先 `tick_control` 通过，又暴露 `server.perf_report`——`/perf start` 在 host 侧 `exec_ns=4.59s`（JFR 初始化），超过探针默认 4s 等待，`r_perf_start` 回执为空 → `started=false`（命令实际已执行且 `perf_report_has_real_data=True`、JFR FLR magic 正常）。**加固**：`/perf start` 等待 4s→15s（等真实回执）、`/perf stop` 8s→12s、`/timings` 8s+retries=2。再单跑 `decocraft`：**`failed_checks=[]`，133.0s PASS**（`heavy-decocraft-r191b.log`）。
- r191（`19:35–19:42`）因会话/工具中断在 `farmers-delight` 中途被终止（仅 `cc-tweaked`、`artifacts` 通过；日志 `join-r191-final.log` 止于 farmers 中途），作废重跑。
- **r192（`--all`，B4-109 二进制已部署 19:28 + 上述加固；`23:51:50–00:25:51`，exit 0）：13/13 首跑全绿（`failed=[]`，无重试）**：cc-tweaked 194.8s、artifacts 133.1s、farmers-delight 126.5s、magic-vibe 113.9s、graveyard 170.5s、streams-reflowing 115.2s（wire_only）、prefab 113.8s、friends-and-foes 133.6s、**decocraft 143.3s**、roadweaver 123.0s（wire_only）、roguelikedungeons 117.3s、big-globe 303.6s、fish-of-thieves 249.8s；均 `root_init=true join=true`。全部 slug 的 `server.fillbiome_command`（含 round 126 tag 6 项）与重启持久化（big-globe/decocraft/fish：`forest_ok/pyramid_ok`）保持全真；`decocraft` 的 `server.tick_control`、`server.perf_report`、`server.jfr_recording` 全 PASS。
- 证据：`build/tmp/lead17/r192-evidence/`（`join-r192-final.log`、`slugs/<slug>.json`）。

### 4.2 runner r190（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r190 --log build/tmp/lead17/rel-r190`（`18:27:31–18:47:54`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **524/524**、rel-crafting 15、rel-container 66、rel-command **507/507**、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、**rel-mob 15/15**（`doMobSpawning` 关闭全程无非召唤敌对 + 恢复后自然刷出 `id=11 type=115` 骷髅；见 `rel-mob.log`/`mob/mob_probe.json`）、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 661**。
- 证据：`build/tmp/lead17/r190-evidence/`（`runrel-full-r190.log`、`rel-r190/` 日志、`rel-r190-results/`、`selftest-r190a.log`）。

## 5. 边界（诚实）

1. **不持久化**：`doMobSpawning` 运行期生效；重启后 `g_natural_spawning` 回到默认真（或 env `MCCHAJIAN_MOBS_DISABLE=1` 的初值），不读/不写 level.dat `game_rules.doMobSpawning`（与 `doWeatherCycle`/`max_block_modifications` 同一运行期覆盖边界）。
2. **门控范围**：仅 `mc_mobs_tick` 自然刷怪分支；`/summon`、已有 mob AI/近战/掉落/战斗、刷怪上限（敌对 8/玩家、被动 4/玩家、总 256）、昼夜/地面/已载入区块守卫均不变；`false` 不清理已存在 mob。
3. **其它 gamerule**：`keepInventory`、`pvp`、`doFireTick`、`randomTickSpeed`、`doImmediateRespawn`、`doMobLoot` 等仍无真实执行器（写 → `No live executor`，查询读 level.dat）。
4. 自然刷怪本身仍是本实现既有简化模型（刷新距离 14–40 格、8 次尝试、地表采样、无群系/光照等级细分），本轮只加门控未改刷怪语义。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `a7c93a9` B4-108）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 入库：`native/src/world/mobs.{h,cpp}`、`native/src/host/jvm_host.cpp`、`java/rt/src/com/mcchajian/rt/NativeBridge.java`、`java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`、`java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`、`java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`、`java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`、`tools/server-bench/command_probe.py`、`tools/server-bench/mob_probe.py`、`tools/server-bench/run_rel.sh`、本审计。
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先：① `/gamerule keepInventory`（玩家死亡掉落/保留）或 `doFireTick`（worldplay 火 tick 门控）或 `randomTickSpeed`；② `/locate structure` 固定站点或 `/data get block`（BE NBT 视图）；③ 容器长尾（grindstone/loom/cartography/beacon/crafter/ender chest）；④ 更新最终差距报告（`/gamerule` 6 条写规则、`doMobSpawning` 闭合）。
