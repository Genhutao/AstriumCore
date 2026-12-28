# round 131：`/gamerule doFireTick` 真实火方块刻门控（关闭抑制火 tick / 恢复后正常老化蔓延烧尽）

- 日期：2026-12-29 01:28–02:50 +08:00
- 目标：objective 第 1 项（剩余原版命令 / 火 / 随机刻 / 物理）。round 130 最终报告 §2.5 列出：`/gamerule` 其余规则（含 `doFireTick`）无真实执行器（写 → `No live executor`）。本轮把 `doFireTick` 接入已有 `worldplay` 火方块刻（`kind=106`，`fire_tick_at` 老化/蔓延/烧尽/消耗可燃物），并用原生探针做正反对照。
- 分支/提交：`protocol-393-play-verifier`（父提交 `d3728f8` B4-110；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 131。

## 0. 结论（先看）

| 项 | 基线（`d3728f8` B4-110） | **本轮（B4-111）** |
| --- | --- | --- |
| `/gamerule` 写规则 | 7 条：`advance_time`、`doDaylightCycle`、`doWeatherCycle`、`doMobSpawning`、`doMobLoot`、`max_block_modifications`、`commandModificationBlockLimit` | **8 条**：新增 `doFireTick` 真实写行为（`true/false`；非法值 → `Expected true or false`） |
| `doFireTick` 语义 | 明确报 `No live executor for game rule doFireTick` | 门控 `worldplay` 火方块刻：`false` 时 ① `schedule_fire_tick` 不排任何新火刻（放置/蔓延/转火/邻接更新均不排）；② 已排程的 `kind=106` 到点仅消费 pending marker，不执行 `fire_tick_at`、不续排（火不老化、不蔓延、不烧尽、不消耗可燃物）；③ 已有火保留。`true` 恢复后由邻接更新/重新放置触发重新排程（vanilla `FireBlock.tick` 提前返回语义）。水/重力/随机刻/树叶/作物等其它 worldplay 模拟完全不受影响 |
| 查询 | level.dat 可读值 | 宿主存在时读真实 `worldplay` 开关（`Gamerule doFireTick is currently set to: true/false`） |
| tab 补全 | 无 `doFireTick` | `/gamerule doF` → `doFireTick`；`/gamerule doFireTick t` → `true` |
| 自测 | 527/527 | **531/531**（+4：`doFireTick` 无世界查询/设置、tab 规则、tab 值） |
| 命令运行时 | command_probe 513 | **command_probe 519/519**（+6：初值/非法值/false/查询/true/查询） |
| 世界模拟运行时 | `mc_worldplay_probe_run` 火场景 3 项 + 观察者 5/5 | **+2 项**：`fire.dofiretick_false_suppresses`（关闭时 `fire_kept=1 planks_ok=1 fires_near=1 fire_ticks_delta=0`）与 `fire.dofiretick_true_resumes`（恢复后 `fire_ticks_delta=16 burned=1 spread=1 planks_changed=1`）；原有 `fire.ages_and_burns_out`/`fire.spreads_to_flammable`/`fire.consumes_flammable`/`observer.writes_broadcast` 5/5 保持 PASS |
| 回归 | r193 33/33；heavy r194 13/13 | **runner r195 33/33 PASS**（`01:33:20–01:51:53`；worldgen 160/160、command 519、selftest 531、mob 16/16、worldsim PASS 含 2 项 `doFireTick` 正反对照、redstone 26、worldtime 24、container 66、harvest 44、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469/RSS 666）；heavy r196 见 §4.1 |

**诚实边界**：① 运行期生效，不写 level.dat（重启/停服后回到默认 true）；② 只门控 `worldplay` 的火方块刻（火老化/蔓延/烧尽/消耗可燃物）；水/重力/随机刻/树叶/作物/观察者/岩浆/流体不变；③ `false` 不删除已有火，也不清除已排程刻度队列（到点时静默消费 marker）；恢复后已有火需邻接更新或重新放置才会重新排程（vanilla 语义；不会自动“补烧”）；④ worldplay 火模型本身是既有的简化模型（`fire_tick_at` 概率表、无完整 vanilla FireBlock 的每一面/雨天/难度细节；岩浆点燃/闪电/爆炸生火不在 worldplay 范围）；⑤ `doTileDrops`/`keepInventory`/`pvp`/`randomTickSpeed` 等其余 gamerule 仍无真实执行器。

## 1. 原生实现（`native/src/world/worldplay.{h,cpp}`）

- `struct Worldplay` 新增 `bool do_fire_tick = true;`。**注意**：`mc_worldplay_init` 开头有 `std::memset(&g, 0, sizeof(g))`，因此 init 后显式 `g.do_fire_tick = true;` 恢复默认（调试记录见 §3.4）。
- 新增 C API（`worldplay.h` 声明）：
  - `void mc_worldplay_set_do_fire_tick(int enable);`
  - `int mc_worldplay_do_fire_tick(void);`
- 门控点：
  1. `schedule_fire_tick()`：`if (!g.do_fire_tick) return false;`（不排新火刻）；
  2. `ensure_fire_ticks_near()`：`if (!g.do_fire_tick) return;`（邻接更新/放置不触发排程）；
  3. `on_scheduled_tick()` 的 `kind == kKindFireTick`：`pending_take` 之后、`fire_tick_at` 之前 `if (!g.do_fire_tick) return cur;`（消费 marker、不执行火刻、不续排）；
  4. `kind == kKindRandomWrite` 写回新火（蔓延/转火）时调 `schedule_fire_tick`，同样被门控。
- 火刻路径本身未改：`fire_tick_at()`（age+1、≥15 灭、无支撑且无可燃邻灭、6 邻可燃物概率烧尽/转火、约 1/2 蔓延）保持原语义；`g.stat_fire_ticks` 只在真正执行 `fire_tick_at` 时递增（可用于断言关闭窗口 0 次火刻）。

## 2. 宿主 / JNI / Java 接线

- `native/src/host/jvm_host.cpp`：JNI `worldplayDoFireTick()Z` / `worldplaySetDoFireTick(Z)V`（`MC_JNI_GUARD_*`；命令在 JVM tick 线程执行，与 worldplay 同线程）；加入 RegisterNatives 主表。
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`：`worldplayDoFireTick()`、`worldplaySetDoFireTick(boolean)`。
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`：`isFireTickRule`（`doFireTick`/`minecraft:`/大小写）；`worldplayNative()` 探测（同 `mobsNative`/`worldtimeNative` 模式）；`getGameRuleValue`（含 canonical `dofiretick`）、`isGameRule`、`setGameRuleValue`（校验 true/false；无宿主 → `UnsupportedOperationException("Changing doFireTick requires a running host")`）。
- `java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`：query 走真实状态机；set 分支；tab 规则名/值补全（`doFireTick` 在 names 中位于 `doWeatherCycle` 后、`doMobLoot` 前；`/gamerule doF` 只匹配 `doFireTick`）；jar 注释更新。
- `java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`：`GAMERULE_IMPLEMENTED` 加 `doFireTick`；值补全白名单加 `dofiretick`/`minecraft:dofiretick`。
- 不变：既有 7 条写规则；其余规则 `No live executor`；未知规则 `Unknown game rule`。

## 3. 验证

### 3.1 自测（独立 JVM，无 native）
- `CommandExecutionSelfTest`：**531/531 PASS**（旧 527；+4）：`gamerule.doFireTick query no world`、`gamerule.doFireTick set no world`、`tab.gamerule rule [doFireTick]`（`/gamerule doF`）、`tab.gamerule doFireTick value [true]`（`/gamerule doFireTick t`）。

### 3.2 命令运行时（`command_probe.py`，真实 host+bot）
- **519/519 PASS**（旧 513；+6，`01:32:07–01:33:08`）：
  - `gamerule.firetick.initial`：查询默认 `true`；
  - `gamerule.firetick.bad value`：`/gamerule doFireTick maybe` → `Expected true or false`；
  - `gamerule.firetick.off` / `.off.query`：写 false 后查询 false；
  - `gamerule.firetick.on` / `.on.query`：写 true 后查询 true。

### 3.3 世界模拟运行时（`worldsim_probe.py` → `mc_worldplay_probe_run`，真实 blockupdates 引擎 + worldplay）
- **RESULT PASS（0 failure(s)）**（`01:31:37–01:31:38`）：
  - 既有火断言全部通过：`fire.ages_and_burns_out`（`orig_fire=air max_fire_seen=2 spread=yes`）、`fire.spreads_to_flammable`、`fire.consumes_flammable`（`adjacent_planks_remaining=0/2 min_seen=0`）、`observer.writes_broadcast`（`block_kinds_seen=5/5`）；
  - **新增** `fire.dofiretick_false_suppresses`：
    - 场景：在 `(bx+2, 268, bz+2)` 石质支撑上放火 + 两块橡木板邻接（`bz+1`/`bx+1`），先 `mc_worldplay_set_do_fire_tick(0)`，`probe_notify` 触发排程，tick 200..260（FAST 火刻延迟 2）；
    - 结果：**`gate=off fire_kept=1 planks_ok=1 fires_near=1 fire_ticks_delta=0`** —— 火保持（age 不增）、邻接木板未被烧/未蔓延、火刻计数 0 次；
  - **新增** `fire.dofiretick_true_resumes`：
    - 恢复 `doFireTick=true`，对火自身 `probe_notify`（等价邻接更新/重新放置）触发重新排程，tick 300..380；
    - 结果：**`gate=on fire_ticks_delta=16 burned=1 spread=1 planks_changed=1`** —— 真实火刻恢复执行，火最终烧尽（`burned=1`）、发生蔓延（`spread=1`）并改变木板（`planks_changed=1`）。
  - 断言后恢复原方块与门控默认值；`mc_worldplay_probe_run` 返回 0。

### 3.4 调试记录
1. 首版只声明了 `mc_worldplay_set_do_fire_tick`/get 并调用，漏写定义 → `LNK2019`；补上定义后链接通过。
2. 链接通过后既有火断言（`fire.ages_and_burns_out`/`spreads`/`consumes`/observer 5/5）全部失败、整场 `fire_ticks=16`（全来自 gate 正对照），定位到 `mc_worldplay_init` 的 `std::memset(&g, 0, sizeof(g))` 把新增 `do_fire_tick` 清零 → init 后显式 `g.do_fire_tick = true;`；重跑后既有断言全部恢复 PASS，且新增两项 PASS。

## 4. 回归

- **runner r195（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r196**：见 §4.1。
- 部署：B4-111 native 二进制（`01:31` 构建）已复制到 `build/lite-host/heavy-r5/final/` 后再跑 runner/heavy。

### 4.1 重型 `--all`（round 131）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-111 二进制已于 `01:33` 部署到 `build/lite-host/heavy-r5/final/`；`01:51:59–02:21:37`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r196-evidence/join-r196-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：cc-tweaked 110.6s、artifacts 123.7s、farmers-delight 111.5s、magic-vibe 108.7s、graveyard 159.6s、streams-reflowing 106.8s（wire_only）、prefab 108.8s、friends-and-foes 124.2s、decocraft 132.9s、roadweaver 111.4s（wire_only）、roguelikedungeons 111.3s、big-globe 237.3s、fish-of-thieves 229.4s；均 `root_init=true join=true`。
- 全部 slug 的 `server.fillbiome_command`（含 round 126 tag 6 项）与重启持久化（big-globe/decocraft/fish：`forest_ok/pyramid_ok`）保持全真；`server.tick_control`/`server.perf_report`/`server.jfr_recording` 均 PASS。
- `doFireTick` 接入的是 worldplay 火刻路径，重型 13 slug 均无回归。

### 4.2 runner r195（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r195 --log build/tmp/lead17/rel-r195`（`01:33:20–01:51:53`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、**cprobe-worldsim PASS（0 failure；`fire.dofiretick_false_suppresses` PASS `gate=off fire_kept=1 planks_ok=1 fires_near=1 fire_ticks_delta=0`、`fire.dofiretick_true_resumes` PASS `gate=on fire_ticks_delta=16 burned=1 spread=1 planks_changed=1`；既有 3 项火断言 + observer 5/5 全 PASS）**、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **531/531**、rel-crafting 15、rel-container 66、rel-command **519/519**、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 666**。
- 证据：`build/tmp/lead17/r195-evidence/`（`runrel-full-r195.log`、`rel-r195/` 日志、`rel-r195-results/`、`selftest-r195a.log`、`worldsim-r195b.log`）。

## 5. 边界（诚实）

1. **不持久化**：`doFireTick` 运行期生效；重启/停服后回到默认 true（不读/不写 level.dat `game_rules.doFireTick`；与 `doWeatherCycle`/`doMobSpawning`/`doMobLoot` 同一运行期覆盖边界）。
2. **门控范围**：仅 `worldplay` 火方块刻（`kind=106` 排程 + 执行）；水/重力/随机刻/树叶/作物/观察者/岩浆/流体不变；`false` 不删除已有火/方块、不清队列（到点静默消费）；恢复后已有火需邻接更新/重新放置重新排程（vanilla 语义）。
3. **火模型**：沿用既有 `fire_tick_at` 简化模型（age/熄灭/可燃邻/概率烧尽转火/蔓延）；岩浆点燃、闪电、爆炸生火、雨天/维度细节不在 worldplay 范围。
4. **其它 gamerule**：`keepInventory`、`pvp`、`randomTickSpeed`、`doImmediateRespawn`、`doTileDrops` 等仍无真实执行器（写 → `No live executor`，查询读 level.dat）。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `d3728f8` B4-110）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 入库：`native/src/world/worldplay.{h,cpp}`、`native/src/host/jvm_host.cpp`、`java/rt/src/com/mcchajian/rt/NativeBridge.java`、`java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`、`java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`、`java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`、`java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`、`tools/server-bench/command_probe.py`、本审计、最终报告。
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先：① `/gamerule randomTickSpeed`（worldplay `sample_per_section` 门控/倍率）或 `keepInventory`（先评估玩家死亡/掉落模型）；② `/locate structure` 固定站点或 `/data get block`（BE NBT 视图）；③ 容器长尾（grindstone/loom/cartography/beacon/crafter/ender chest）；④ 更新最终差距报告（`/gamerule` 8 条写规则、`doFireTick` 闭合）。
