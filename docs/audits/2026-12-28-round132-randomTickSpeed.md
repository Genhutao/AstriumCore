# round 132：`/gamerule randomTickSpeed` 真实随机刻采样门控（0 停随机刻 / 64 恢复草蔓延）

- 日期：2026-12-29 02:22–04:15 +08:00
- 目标：objective 第 1 项（剩余原版命令 / 随机刻 / 物理）。round 131 最终报告 §2.5 列出：`/gamerule` 其余规则（含 `randomTickSpeed`）无真实执行器（写 → `No live executor`）。本轮把 `randomTickSpeed` 接入 `worldplay` 随机刻采样（`sample_per_section`；生产默认 3 与 vanilla 默认一致），并以原生探针验证 0 停随机刻 / 64 恢复。
- 分支/提交：`protocol-393-play-verifier`（父提交 `d77a42f` B4-111；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 132。

## 0. 结论（先看）

| 项 | 基线（`d77a42f` B4-111） | **本轮（B4-112）** |
| --- | --- | --- |
| `/gamerule` 写规则 | 8 条：`advance_time`、`doDaylightCycle`、`doWeatherCycle`、`doFireTick`、`doMobSpawning`、`doMobLoot`、`max_block_modifications`、`commandModificationBlockLimit` | **9 条**：新增 `randomTickSpeed` 真实写行为（整数 0..4096；默认 3；非法/越界 → `Invalid value for gamerule randomTickSpeed: <v> (expected an integer between 0 and 4096)`） |
| `randomTickSpeed` 语义 | 明确报 `No live executor for game rule randomTickSpeed` | 写入 `worldplay` 随机刻每段每 tick 均匀采样数：`0` 完全停随机刻（watch 热点表 + 均匀采样均跳过；草蔓延/树叶腐烂/作物生长/树苗生长等全部停止）；`N>0` 每段采样 N 次（并按 FAST/探针模式决定是否启用 watch）。水/重力/火方块刻（kind=106）等排程刻不受影响 |
| 查询 | level.dat 可读值（存档里通常存 3） | 宿主存在时读真实 `worldplay` gamerule 值（`Gamerule randomTickSpeed is currently set to: 3`） |
| tab 补全 | 无 `randomTickSpeed` | `/gamerule rand` → `randomTickSpeed`；值为整数，无 true/false 补全（按既有数值规则行为） |
| 自测 | 531/531 | **534/534**（+3：`randomTickSpeed` 无世界查询/设置、tab 规则） |
| 命令运行时 | command_probe 519 | **command_probe 527/527**（+8：初值 3 / 非整数 / 越界 5000 / 0 / 查询 0 / 64 / 查询 64 / 恢复 3） |
| 世界模拟运行时 | worldsim PASS（含 2 项 `doFireTick` 场景） | **worldsim PASS（0 failure）**：新增 `randomtickspeed.zero_suppresses`（`speed=0 setter_rc=0 grass=grass dirt=dirt`）与 `randomtickspeed.nonzero_resumes`（`speed=64 setter_rc=0 dirt->grass`）；既有 `fire.*`、`observer 5/5`、`fire.dofiretick_*` 全部保持 PASS |
| 回归 | r195 33/33；heavy r196 13/13 | **runner r197 33/33 PASS**；heavy r200 **13/13 首跑全绿**（`03:17:07–03:46:34`，B4-112 二进制 + graveyard 掉落探针加固，`failed=[]`，fillbiome/重启持久化全真）；r198 12/13 + graveyard 随机空掉落见 §4.1/§4.3 |

**诚实边界**：① 运行期生效，不写 level.dat（重启/停服后回到默认 3；`MCCHAJIAN_WORLDSIM_FAST`/`MCCHAJIAN_WORLDSIM_SAMPLE` 仅探针加速用，显式 gamerule 写入后以写入值为准）；② 只调随机刻**均匀采样数**与 `0` 时全停（watch + 均匀）；FAST/探针模式的 watch 热点表在生产默认关闭（生产仅均匀采样）；③ 不影响排程刻：水/岩浆/重力落点/火方块刻/树叶 distance 波次/流体复核等照常；④ `randomTickSpeed` 的 vanilla 精确语义是“每段每 tick 随机刻次数”，本实现生产默认 3 与之对齐，但样本分布用确定性 RNG（`random_roll(tick,x,y,z,...)`，非 vanilla 的 `RandomSource`），且无方块随机刻概率表的完整复刻；⑤ `randomTickSpeed` 不改变生物自然刷怪（由 round 129 `doMobSpawning` 门控）；⑥ 其余 gamerule（`keepInventory`/`pvp`/`doImmediateRespawn`/`doTileDrops` 等）仍无真实执行器。

## 1. 原生实现（`native/src/world/worldplay.{h,cpp}`）

- `struct Worldplay` 新增 `int random_tick_speed = 3;`；`mc_worldplay_init` 在 `memset(&g,0,...)` 后显式 `g.random_tick_speed = 3;`（与 `do_fire_tick=true` 同一处理）。
- 新增 C API（`worldplay.h`）：
  - `int mc_worldplay_set_random_tick_speed(int speed);` — 校验 0..4096；`g.random_tick_speed = speed; g.sample_per_section = speed;` 返回 0；非法返回 -1；
  - `int mc_worldplay_random_tick_speed(void);` — 返回 gamerule 值（默认 3）。
- `mc_worldplay_tick`：
  - watch 热点表循环加门控 `if (g.random_tick_speed > 0 && g.watch_enabled && g.watch_count > 0)`；
  - 均匀采样 `sample_visitor` 使用 `g.sample_per_section`（setter 同步为 gamerule 值；0 → 0 次循环）。
  - 排程刻（水/重力/火/叶/流体）不受影响；既有 `g.fast`/`SAMPLE` 探针加速逻辑保留（`probe_run` 仍以 `sample_per_section=8` + watch 跑原场景，结束后恢复 `probe_old_sps` 与 `random_tick_speed`）。

## 2. 宿主 / JNI / Java 接线

- `native/src/host/jvm_host.cpp`：JNI `worldplayRandomTickSpeed()I` / `worldplaySetRandomTickSpeed(I)Z`（`MC_JNI_GUARD_*`；设置返回是否成功）；加入 RegisterNatives 主表。
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`：`worldplayRandomTickSpeed()`、`worldplaySetRandomTickSpeed(int)`。
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`：`isRandomTickSpeedRule`（`randomTickSpeed`/`minecraft:`/大小写）；`getGameRuleValue`（含 canonical `randomtickspeed`）、`isGameRule`（`worldplayNative()`）、`setGameRuleValue`（整数解析 0..4096；无宿主 → `UnsupportedOperationException("Changing randomTickSpeed requires a running host")`；调用 native 并返回结果）。
- `java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`：query 走真实状态机；set 分支（整数解析 + 0..4096 校验；成功回显 `Gamerule randomTickSpeed is now set to: <parsed>`）；tab 规则名补全加 `randomTickSpeed`（值补全保持数值规则行为 = 空）；jar 注释更新。
- `java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`：`GAMERULE_IMPLEMENTED` 加 `randomTickSpeed`；值补全白名单不加（非布尔规则）。
- 不变：既有 8 条写规则；其余规则 `No live executor`；未知规则 `Unknown game rule`。

## 3. 验证

### 3.1 自测（独立 JVM，无 native）
- `CommandExecutionSelfTest`：**534/534 PASS**（旧 531；+3）：`gamerule.randomTickSpeed query no world`、`gamerule.randomTickSpeed set no world`（`/gamerule randomTickSpeed 64` → `No world is available.`）、`tab.gamerule rule [randomTickSpeed]`（`/gamerule rand`）。

### 3.2 命令运行时（`command_probe.py`，真实 host+bot）
- **527/527 PASS**（旧 519；+8，`02:25:30–02:26:31`）：
  - `gamerule.rts.initial`：`/gamerule randomTickSpeed` → `... currently set to: 3`；
  - `gamerule.rts.bad`：`abc` → `Invalid value for gamerule randomTickSpeed: abc (expected an integer between 0 and 4096)`；
  - `gamerule.rts.range`：`5000` → 同格式越界报错；
  - `gamerule.rts.zero` / `.zero.query`：写 0 → 查询 0；
  - `gamerule.rts.high` / `.high.query`：写 64 → 查询 64；
  - `gamerule.rts.restore`：恢复 3。

### 3.3 世界模拟运行时（`worldsim_probe.py` → `mc_worldplay_probe_run`，真实 blockupdates 引擎 + worldplay）
- **RESULT PASS（0 failure(s)）**（`02:25:30`）：
  - **新增** `randomtickspeed.zero_suppresses`：
    - 场景：`(bx+6, 270, bz+6)` 石质支撑上放草方块 + 邻接泥土；`mc_worldplay_set_random_tick_speed(0)`；`probe_notify` 两者；tick 520..550（31 tick，FAST+watch 本会频繁随机刻）；
    - 结果：**`speed=0 setter_rc=0 grass=grass dirt=dirt`** —— 草/泥土保持不变（无草蔓延；0 停随机刻生效）。
  - **新增** `randomtickspeed.nonzero_resumes`：
    - 设 `mc_worldplay_set_random_tick_speed(64)`；`probe_notify` 触发 watch；tick 560..620（61 tick，每段 64 采样 + watch）；
    - 结果：**`speed=64 setter_rc=0 dirt->grass`** —— 泥土在真实随机刻下变成草方块（随机刻恢复并生效）。
  - 既有断言全部保持 PASS：`fire.ages_and_burns_out`、`fire.spreads_to_flammable`、`fire.consumes_flammable`、`observer.writes_broadcast`（5/5）、`fire.dofiretick_false_suppresses`、`fire.dofiretick_true_resumes`、水/重力/随机刻其它项。
  - 断言后恢复原方块与 `g.random_tick_speed`/`g.sample_per_section` 原值；`mc_worldplay_probe_run` 返回 0。

### 3.4 调试记录
- 本轮实现/命令/原生探针均一次通过：`worldsim_probe` 首跑即 0 failure；`command_probe` 首跑 527/527；自测 534/534。
- **heavy r198 发现探针假设过严（非产品回归）**：`the-graveyard-fabric` 的 `server.mob_entity_loot` 失败——3 只 `graveyard:ghoul` 被击杀并移除，但 0 掉落。查 `ghoul.json`：pool 1 rolls 1 等权二选一：`rotten_flesh`（`set_count` uniform 1–2，必 ≥1）或 `graveyard:corruption`（`set_count` uniform 0–1，可为 0 → 空栈被过滤）；故每次击杀有 **25%** 合法“无掉落”，3 杀全空 ≈ **1.56%**；host 日志 `[loot] entity graveyard:ghoul -> empty (table evaluated to no drops)` ×3 与理论一致（round 130/131/132 未改掉落路径；r194 掉落 `[1114,1549]`、r196 掉落 `[1114]` 亦证明随机性）。**加固**：`heavy_join_probe.py` 仅当 3 杀全空时补杀最多 2 轮×3 只（9 杀全空概率 ≈3.8e-6）以确保战利品表/掉落同步路径被真实执行；正常路径不变。

## 4. 回归

- **runner r197（低负载，33 项：A 22 + B 9 + C 2）**：**33/33 PASS**（`02:26:37–02:44:35`，exit 0）。
- **heavy `--all` r198**：见 §4.1 / §4.3（graveyard 掉落随机性；加固后重跑）。
- 部署：B4-112 native 二进制（`02:25` 构建）已复制到 `build/lite-host/heavy-r5/final/` 后再跑 runner/heavy。

### 4.1 重型 `--all`（round 132）

- **r198（`02:44:40–03:14:11`，exit 0；B4-112 二进制已部署 02:26）：12/13 首跑全绿，`the-graveyard-fabric` 仅 `server.mob_entity_loot` 失败**（其余 12 slug `failed=[]`：cc-tweaked 109.7s、artifacts 123.7s、farmers-delight 110.1s、magic-vibe 108.9s、streams-reflowing 106.6s、prefab 110.6s、friends-and-foes 124.6s、decocraft 131.6s、roadweaver 112.3s、roguelikedungeons 110.5s、big-globe 236.4s、fish-of-thieves 227.0s）。graveyard 失败根因与证据见 §3.4/§4.3（ghoul 战利品表 25%/杀 合法空掉落，3 杀全空 ≈1.56% 命中；非产品回归）。
- 加固后 `the-graveyard-fabric` 单跑（`03:14:19–03:16:58`，159.2s）：**`failed_checks=[]` PASS**（`heavy-graveyard-r200.log`）。
- **r200（`03:17:07–03:46:34`，exit 0；B4-112 二进制 + 加固后的 heavy 探针）：13/13 首跑全绿（`failed=[]`，无重试）**：cc-tweaked 110.9s、artifacts 124.2s、farmers-delight 109.7s、magic-vibe 108.2s、graveyard 158.5s（`dropped_item_ids=[1114]`，本轮未触发 `loot_retry`）、streams-reflowing 106.3s（wire_only）、prefab 108.6s、friends-and-foes 123.7s、decocraft 129.2s、roadweaver 110.4s（wire_only）、roguelikedungeons 111.2s、big-globe 235.8s、fish-of-thieves 228.8s；均 `root_init=true join=true`。全部 slug 的 `server.fillbiome_command`（含 round 126 tag 6 项）与重启持久化（big-globe/decocraft/fish：`forest_ok/pyramid_ok`）保持全真；`server.tick_control`/`server.perf_report`/`server.jfr_recording` 均 PASS。证据：`build/tmp/lead17/r200-evidence/`（`join-r200-final.log`、`slugs/<slug>.json`）。

### 4.2 runner r197（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r197 --log build/tmp/lead17/rel-r197`（`02:26:37–02:44:35`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、**cprobe-worldsim PASS（0 failure；`randomtickspeed.zero_suppresses` PASS `speed=0 setter_rc=0 grass=grass dirt=dirt`、`randomtickspeed.nonzero_resumes` PASS `speed=64 setter_rc=0 dirt->grass`；`fire.dofiretick_*` 与既有火/观察者断言全 PASS）**、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **534/534**、rel-crafting 15、rel-container 66、rel-command **527/527**、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 668**。
- 证据：`build/tmp/lead17/r197-evidence/`（`runrel-full-r197.log`、`rel-r197/` 日志、`rel-r197-results/`、`selftest-r197a.log`、`worldsim-r197a.log`）。

### 4.3 heavy r198（12/13）与 graveyard 探针加固

- r198（`02:44:40–`）：12/13 首跑全绿；`the-graveyard-fabric` 仅 `server.mob_entity_loot` 失败——见 §3.4（ghoul 战利品表 25%/杀 合法空掉落，3 杀全空 ≈1.56% 命中；host 日志 3× `[loot] entity graveyard:ghoul -> empty`）。`graveyard` 的其它检查（`summoned_all`/`killed_all`/HP/攻击力/AI/attr 等）均 PASS，其它 slug 均 `failed=[]`。
- 加固（`tools/server-bench/heavy_join_probe.py`，+50 行）：仅当初始 3 杀全空时补杀最多 2 轮×3 只（9 杀全空 ≈3.8e-6），仍要求真实 `0x01 Add Entity + 0x61 item meta` 掉落；正常路径完全不变。
- 加固后：`the-graveyard-fabric` 单跑（`03:14:19–03:16:58`，159.2s）**`failed_checks=[]` PASS**；完整 heavy r200 见 §4.1。
- 说明：r198 的 9 项 graveyard 检查中 `summoned_all`/`killed_all`/`entity_real_hp_from_hits`/`entity_real_attack_damage`/`allowed_ids_known`/`no_unexpected_items`/`hostile_ai_chase`/`hostile_ai_attack_attempted` 均 PASS，仅 `item_entity_dropped`/`item_meta_decoded`/`drops_from_table` 因随机空掉落失败。

## 5. 边界（诚实）

1. **不持久化**：`randomTickSpeed` 运行期生效；重启/停服后回到默认 3（不读/不写 level.dat `game_rules.randomTickSpeed`；与 `doWeatherCycle`/`doMobSpawning`/`doMobLoot`/`doFireTick` 同一运行期覆盖边界）。
2. **门控范围**：随机刻均匀采样数 + 0 时全停（watch + 均匀）；水/岩浆/重力/火方块刻/树叶 distance 波次/流体复核等排程刻不受影响；不影响生物自然刷怪/掉落。
3. **随机刻模型**：沿用既有 `worldplay` 随机刻（确定性 `random_roll`、watch 热点表仅 FAST/探针模式、每段均匀采样）；不是 vanilla `RandomSource`/方块概率表逐项复刻；`randomTickSpeed` 只调采样数。
4. **环境变量**：`MCCHAJIAN_WORLDSIM_FAST`/`MCCHAJIAN_WORLDSIM_SAMPLE` 仍用于探针加速；显式 gamerule 写入后以写入值为准（getter 返回 gamerule 值）。生产/宿主默认均为 3。
5. **其它 gamerule**：`keepInventory`、`pvp`、`doImmediateRespawn`、`doTileDrops` 等仍无真实执行器（写 → `No live executor`，查询读 level.dat）。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `d77a42f` B4-111）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 入库：`native/src/world/worldplay.{h,cpp}`、`native/src/host/jvm_host.cpp`、`java/rt/src/com/mcchajian/rt/NativeBridge.java`、`java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`、`java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`、`java/rt/src/com/mcchajian/rt/command/BuiltinCommands.java`、`java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`、`tools/server-bench/command_probe.py`、`tools/server-bench/heavy_join_probe.py`、本审计、最终报告。
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先：① `/gamerule keepInventory`（需先评估/落地玩家死亡掉落与重生模型）或 `pvp`/`doImmediateRespawn`；② `/locate structure` 固定站点或 `/data get block`（BE NBT 视图）；③ 容器长尾（grindstone/loom/cartography/beacon/crafter/ender chest）；④ 更新最终差距报告（`/gamerule` 9 条写规则、`randomTickSpeed` 闭合）。
