# round 142：玩家死亡掉落 + `/gamerule keepInventory` 真实生效（尸体不拾取、死亡清效果、重生后第二次死亡事件修复）

- 日期：2026-12-29 14:20–15:30 +08:00
- 目标：objective 第 1 项（生物/战斗/死亡玩法缺口）+ gamerule 剩余项（`keepInventory` 原为 `No live executor`）。基线（`6c6cff1` B4-121）：玩家死亡**没有**任何掉落/清背包/清 XP 行为（`/kill` 仅 0x42 死亡事件；重生重置生命/饥饿/位置，保留背包/XP/效果）；`/gamerule keepInventory ...` → `No live executor for game rule keepInventory`。
- 分支/提交：`protocol-393-play-verifier`（父 `6c6cff1` B4-121）；只推该分支；`FabricApiClassLoader.java` 不暂存。
- 轮次：goal round 142。

## 0. 结论（先看）

| 项 | 基线（B4-121） | **本轮（B4-122）** |
| --- | --- | --- |
| 玩家死亡（`/kill`、`/damage`、战斗、环境等血量归零） | 只发 0x42 死亡事件并等重生；无掉落/清背包 | **逐 tick 真实死亡处理**（`PlayerDeathHandler`）：读取实体池真实血量；仅处理"此前被观察到存活过"的在线玩家（避免进服瞬态误判）；按 entityId→UUID 记本命；重生清除标记 |
| `keepInventory=false`（默认） | 无行为 | **真实死亡掉落**：背包 41 槽中每个非空堆叠 → 在死亡位置经 `World.dropItemNaturally` 生成真实物品实体（Add Entity 0x01 type=71；含主手/副手/护甲；每堆叠 1 个实体，确定性 ±0.15 散布）；随后清空背包；XP 归零（`setTotalExperience(0)`，真实 0x65）；两种模式均清除药水效果（0x4C） |
| `keepInventory=true` | 不支持 | **背包（41 槽）与 XP 等级/进度/总经验全部保留**、不掉落物；药水效果仍清除（vanilla 死亡清除）；重生由既有流程重置 20/20/5 与出生点 |
| `/gamerule keepInventory` / `keep_inventory` | `No live executor`；只读 level.dat | **真实 live 规则**：query/set/tab（`true`/`false`）；支持 `keepInventory`/`keep_inventory` 与 `minecraft:` 前缀；运行期生效、不写 level.dat（重启回默认 false，与 pvp/doTileDrops/doMobLoot 同一边界） |
| 死亡玩家拾取 | 死亡尸体仍可拾取掉落物（0.5s 后 `item entity PICKUP` 回自己背包，使掉落形同虚设） | **死亡玩家不拾取**（`McItem.collectItem` 检查 health≤0 → 返回 0，native 保留物品）；存活玩家（含旁观 ProbeB）拾取真实生效并入背包/0x12+0x67 同步 |
| 重生后第二次死亡事件 | `mc_entity_set_health` 只置 `dead=1` 不清 0 → 重生后 `dead` 仍为 1 → 第二次死亡 `player_death_watch_tick` 不再发 0x42 | **`dead` 镜像当前 health**（`health>0 → 0`；`≤0 → 1`）→ 重生后第二次 `/kill` 正常发 `0x42`（`ProbeA died`）；首次击杀消息保持 `ProbeA was slain by ProbeB` |
| 自测 | 610/610 | **615/615**（+5：keepInventory query/set no world；默认 false；setter true/false 往返） |
| command_probe | 704/704 | **743/743**（+39：旧 2 项 keepInventory 断言更新为 live 默认 false/set false；新增 `death.*` 37 项，见 §2） |
| 回归 | r221 33/33；heavy r222 13/13 | **r224 32/33**（唯一 `rel-func-op` 为旧断言 `gamerule keepInventory true → No live executor` 过时；单跑 func-op **45/45 PASS** 复验，见 §4.2）→ **r226 33/33 PASS**（`15:29:19–15:48:37`；func-op **45/45**、command **743**、selftest **615**、worldgen **160/160**、harvest **61/61**、container **71/71**）；**heavy r225 13/13 首跑全绿**（`14:58:36–15:28:53`，`failed=[]`，无重试；graveyard `drops=[1114]`）；**本轮有原生改动**（`entitypool.cpp` + 重新构建 bridge DLL，已部署 `build/lite-host/heavy-r5/final/`，14:34） |

**诚实边界**：
1. **XP 不生成经验球**：本运行时无 XP orb 实体/拾取模型；`keepInventory=false` 时 XP 直接清零（等价"经验丢失"），`true` 时保留；不是"掉经验球可拾回"。
2. **不派发 Bukkit `PlayerDeathEvent`**、不提供掉落内容/位置/经验自定义；`/kill`、`/damage`、环境死亡路径原本也不派发该事件（仅战斗攻击致死派发 `EntityDeathEvent`，未改动）。死亡处理是"真实默认行为"，不是事件系统扩展。
3. **掉落形态简化**：每个非空堆叠生成 1 个物品实体（按原 NBT/组件栈 `clone()`，含护甲/副手；无耐久损耗、无附魔拆分、无随机槽序）；`dropItemNaturally` 确定性 ±0.15 散布（同 McWorld 既有语义）；拾取延迟 9 tick；物品留在原地直到被存活玩家拾取/超时（5 分钟）。
4. **`keepInventory` 运行期化**：不写 level.dat，重启回默认 `false`（与 pvp/doTileDrops/doMobLoot/doMobSpawning/doFireTick/randomTickSpeed/doWeatherCycle 同一边界；运行期 gamerule 持久化仍是统一差距）。
5. **客户端背包同步时序**：死亡清空发生在 tick 线程（Java 权威立即为空）；客户端槽位在下一次成功命令（native `play_inventory_broadcast_changes` 差分 0x14）或重连时更新，死亡/重生瞬间不单独推 0x12/0x14。拾取由 living player 拾取路径正常 0x12+0x67 同步；尸体不拾取后物品留给存活玩家/重生后自己。
6. **`/tp` 持久化缺口（本轮新发现，未修）**：`McPlayer.teleport` 写 Java 池坐标并发 0x46，但 native `PlaySlot.position` 仅在**收到客户端移动包**时才通过 `takeServerTeleport` 采纳；`itemdrop_net_sync_players` 每 tick 用 `slot->position` 回写玩家池坐标 → 静态客户端（探针/站定玩家）`/tp` 后服务端位置被回滚到旧点。本轮死亡测试因此改在出生点原地死亡并记录；列为下一轮候选（native 在 Accept Teleportation/tick 直接采纳 pending teleport）。
7. **`/kill` 不发送 0x66 Set Health**：只由 `player_death_watch_tick` 发 0x42 Death Combat Event（`/damage` 才发 0x66）；本次未改该行为（探针首版误断言 0x66 已修正为 0x42）。
8. **环境/状态边界**：死亡扫描只看在线真实玩家（`PlayerRegistry.online()`）；离线玩家不处理；死亡位置无世界时**不丢物品也不清背包**（避免静默丢物，仅日志）；未实现 `doImmediateRespawn`、死亡掉落物锁定/归属、墓碑等。
9. **死亡效果清除**：`clearActivePotionEffects()` 两条模式都调用（vanilla 死亡清效果；`keepInventory` 不清效果）；日志 `effectsCleared=false` 仅表示该玩家当时无效果（无 0x4C 可发）。

## 1. 实现

### 1.1 新增 `java/rt/src/com/mcchajian/rt/player/PlayerDeathHandler.java`
- `static volatile boolean keepInventory`（默认 false）+ `keepInventory()`/`setKeepInventory(boolean)`。
- `Map<Integer,UUID> HANDLED`（本命已处理死亡；同 id 新 UUID 不沿用）；`Set<Integer> SEEN_ALIVE`（至少观察到一次 `health > 0` 才允许判死，防进服瞬态 0）。
- `onTick(long tick)`：遍历 `PlayerRegistry.online()` → 读取 `getEntityId()/getUniqueId()/getHealth()`；`health > 0` → 记 `SEEN_ALIVE`（若本命标记还在且健康已恢复则清除）；`health ≤ 0` 且此前存活过且本命未处理 → 记 `HANDLED` 并 `handleDeath`；每 tick 清理离线 id。
- `onRespawn(int entityId)`：`HANDLED.remove(entityId)`。
- `handleDeath(player, tick)`：
  - `keep=true`：跳过掉落/清背包/清 XP。
  - `keep=false`：`player.getInventory().getContents()` 快照 → 非空堆叠逐个 `loc.getWorld().dropItemNaturally(loc, stack.clone())`；`inventory.clear()`；`player.setTotalExperience(0)`；无世界/无位置时保留物品并打日志（不静默丢物）。
  - 两条模式都 `clearActivePotionEffects()`。
  - 日志：`[death] player=<name> tick=<t> keepInventory=<bool> -> dropped <stacks> stack(s) / <items> item(s); inventoryCleared=<bool> xpReset=<bool> effectsCleared=<bool>`。
- 线程模型：tick 线程调用 `onTick`；`onRespawn` 由 tick 线程的 `networkPlayerRespawn` 调用；方法 `synchronized` 防重入。

### 1.2 `Bootstrap.java`
- `onTick`：`tickCount++` 后调用 `PlayerDeathHandler.onTick(tick)`（真实 tick 源，每 tick 一次；无在线玩家时零开销清空）。
- `networkPlayerRespawn`：真实重生重置 health/food/sat/position 后、返回成功前调用 `PlayerDeathHandler.onRespawn(entityId)`。

### 1.3 `keepInventory` gamerule
- `GameRuleCommand`：`isKeepInventory`（`keepinventory`/`keep_inventory`/`minecraft:` 前缀）；query live 集合加入；set 分支（非 true/false → `Expected true or false`；写标志 → `Gamerule keepInventory is now set to: <v>`）；tab 名称（`keepInventory`、`keep_inventory`）与布尔值补全；javadoc 说明。
- `McWorld`：`isKeepInventoryRule`；`getGameRuleValue` 直接返回 `PlayerDeathHandler.keepInventory()`（含 canonical 分支）；`isGameRule` true；`setGameRuleValue` 校验 true/false 后写标志（不要求宿主/不写 level.dat）。
- 纯 JVM 自测无世界仍走 `No world is available.`（命令层先取 world），标志默认 false/setter 可测。

### 1.4 两项原生死角修复（本轮探针暴露）
- `native/src/bridge/entitypool.cpp` `mc_entity_set_health`：`s->dead = (health > 0.0) ? 0u : 1u;`（原只在 ≤0 时置 1，重生后 `dead` 残留 1 → 第二次死亡不发 0x42；与 `mc_entity_spawn` 的 `dead = (health>0)?0:1` 对称）。
- `java/rt/src/com/mcchajian/rt/entity/McItem.java` `collectItem(4 参)` 顶部：`PlayerRegistry.get(playerEntityId)` 且 `getHealth() ≤ 0` → `return 0`（未放入；native 保留物品；不删实体、不发拾取包）；异常/池不可用不拦截。修复"死亡尸体立刻捡回自己掉落物"（原第 1 次探针实录 `PICKUP player entity_id=1 picked=6`，且发生在重生之前）。

## 2. 验证

### 2.1 自测（`com.mcchajian.rt.command.CommandExecutionSelfTest`）
- **615/615 PASS**（旧 610；+5）：`gamerule.keepInventory query no world` / `set no world`；`death.keepInventory default false (pure JVM)`；setter roundtrip true / false。

### 2.2 `command_probe.py`（真实 host + 协议；`14:37`）
- **743/743 PASS**（旧 704；+39）：
  - 旧 `gamerule.keepInventory query reads level.dat` / `set -> no live executor` 更新为：`gamerule.keepInventory query live default false`（`Gamerule keepInventory is currently set to: false`）、`set false live`（`... is now set to: false`）。
  - **`6g-8` 玩家死亡掉落 + keepInventory（37 项）**：
    1. 默认查询 false；双方 survival；`/clear ProbeA`；`/effect give ProbeA speed 30 0`；主手 `apple 5`、副手 `shield`；`/xp set ProbeA 5 levels`；查询 5 级。
    2. `/kill ProbeA` → `Killed ProbeA`；1.5s 内 **Add Entity 0x01 type=71 计数 = 2**（apple×5 + shield 两个真实掉落物）；`0x42` 死亡事件到达 ProbeA。
    3. **死亡状态下**（尸体不拾取）：`/execute unless items entity ProbeA mainhand *` → `r142-empty-main`；offhand 同理 `r142-empty-off`；XP 仍可查。
    4. 发送 `Client Command(0x0B) PERFORM_RESPAWN` → `0x50 Respawn`；0.9s 后：**存活玩家 ProbeB 主手拾到 `minecraft:apple`**（`item entity PICKUP player entity_id=2 picked=6`，真实入包）；ProbeA 重生后主手仍空（`r142-still-empty`）；XP = 0；speed 效果已清除（`cmdstate effect ProbeA speed` = absent）。
    5. `/gamerule keepInventory true` → 查询 true；`/clear`、`/effect give speed`、apple×4、shield、XP 7；`/kill` → 1.5s 内 **0 个掉落物 0x01**；`0x42` 再次到达（`ProbeA died`）；重生 0x50。
    6. 重生后：主手仍 `apple`（`r142-kept-main`）、副手仍 `shield`（`r142-kept-off`）、XP 仍 7 级、speed 效果已清除（`effects_cleared`）。
    7. 清理：`/gamerule keepInventory false`；`/clear ProbeA`；`/clear ProbeB`。

### 2.3 调试记录
1. 首跑 734 项 3 失败：`health_zero_packet` 取错窗口且 `/kill` 本就不发 0x66（只发 0x42）→ 改断言 0x42 死亡事件；`inventory_empty_mainhand` 失败因死亡尸体站在掉落物上立刻拾回（`PICKUP player entity_id=1`）→ 先尝试 `/tp ProbeA 6 -59 6`，暴露 `/tp` 服务端位置被每 tick 池同步回滚（见边界 6），改为原地死亡 + 死亡状态校验 + 修复尸体拾取；同时发现第二次死亡无 0x42 → 修复 `mc_entity_set_health` 的 `dead` 标志。
2. 第二跑 741 项仅 `repicked_after_respawn` 失败：修复尸体不拾取后，**存活旁观者 ProbeB（entity_id=2）** 先拾走了 apple+shield（真实多人拾取）→ 断言改为 ProbeB 主手苹果、ProbeA 重生后仍空，并清理 ProbeB。
3. 第三跑 **743/743**。

## 3. 改动文件

- 新增 `java/rt/src/com/mcchajian/rt/player/PlayerDeathHandler.java`
- `java/rt/src/com/mcchajian/rt/Bootstrap.java`（onTick 死亡扫描 + 重生钩子）
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`（keepInventory 规则 live）
- `java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`（keepInventory query/set/tab）
- `java/rt/src/com/mcchajian/rt/entity/McItem.java`（死亡玩家不拾取）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+5）
- `native/src/bridge/entitypool.cpp`（`mc_entity_set_health` dead 镜像 health）
- `tools/server-bench/command_probe.py`（旧 2 项更新 + 37 项 `death.*`）
- 本审计、最终报告
- 不暂存 `FabricApiClassLoader.java`。
- 原生改动：仅 `entitypool.cpp`（bridge DLL）；已重建 host.exe + bridge DLL 并部署到 `build/lite-host/heavy-r5/final/`（14:34）。

## 4. 回归

- 部署：`mcchajian_host.exe` 5,150,208B（14:34 重部署；实体池修复在 bridge 内）+ `mcchajian_bridge.dll` 17,396,224B（14:34），已复制到 `build/lite-host/heavy-r5/final/`。
- **runner r224**（低负载 33 项：A 22 + B 9 + C 2）：见 §4.2。
- **heavy `--all` r225**（独立运行，13 slug）：见 §4.1。
- 关注回归点：`mc_entity_set_health` 清 dead 是否影响生物死亡/死亡监视；`McItem.collectItem` 死亡拦截是否影响正常拾取（存活玩家/模组物品）；harvest 61/61 与 container/mob 拾取；`rel-command` 新 743 项；`rel-command-selftest` 615。

### 4.1 重型 `--all`（round 142）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-122 含原生 `entitypool.cpp` 修改：bridge DLL 14:34 重建，host.exe 14:34 重部署；`14:58:36–15:28:53`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r225-evidence/join-r225-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：artifacts 127.2s、big-globe 242.8s（`forest_ok/pyramid_ok` true）、cc-tweaked 114.2s、decocraft 134.5s（`forest_ok/pyramid_ok` true）、farmers-delight 114.6s、fish-of-thieves 234.9s（`forest_ok/pyramid_ok` true）、friends-and-foes 127.2s、magic-vibe 111.0s、prefab 110.5s、roadweaver 114.0s（wire_only）、roguelikedungeons 113.2s、streams-reflowing 109.3s（wire_only）、the-graveyard-fabric 161.6s（`dropped_item_ids=[1114]`，`loot_retry=None`；注：r222 该 slug 曾掉 `[1114,1549]`，实体种类/掉落表运行时差异，断言均通过）；均 `root_init=true join=true`。
- 既有重型行为零回归：全部 `server.data_command`（含 `(4,100,4)` chest `Items` 写回）、`server.loot_command`、`server.fillbiome_command`、`server.place_command`、`server.fillbiome_persist` 通过；模组命令/方块/掉落（doTileDrops 默认 true）与 `tick_control`/`perf_report`/`jfr_recording` 均 PASS；原生 `dead` 标志/死亡玩家拾取拦截未影响模组实体/掉落/命令。

### 4.2 runner r224（低负载）与 r226 干净重跑

- **r224（`14:38:00–14:57:01`，exit 1，32/33 PASS）**：
  - **A 22 全 PASS**（cprobe-item-tags/block-tags/block-items、selftest-item-tags/block-tags/block-items/mixin、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2/r3/animoff、rel-redstone 26、cprobe-worldsim PASS、cprobe-fluids2、cprobe-worldtime 24/24、rel-worldspawn、rel-anvil、rel-enchanting 16/16、rel-brewing、rel-stonecutter、rel-smithing）。
  - **B 9**：rel-command-selftest **615/615**、rel-crafting 15、rel-container **71/71**、rel-command **743/743**（含 37 项 `death.*`）、rel-func-nonop **36/36**、rel-harvest **61/61**、rel-mob 16/16、rel-dimension 14；**唯一 `rel-func-op` FAIL**。
  - **C 2**：worldgen **160/160**、screen-heavy **19/19 root、95/95 init、469、RSS 680**。
  - **`rel-func-op` 根因**：`tools/server-bench/functional_probe.py` op 模式命令表仍期望旧行为 `gamerule keepInventory true → No live executor`（r224 实得 `Gamerule keepInventory is now set to: true`；其余 44 项全过）。这是旧断言未随 round 142 live 行为更新，不是逻辑回归。
    - 修复：期望改为 `Gamerule keepInventory is now set to: true`；单跑 `functional_probe.py --mode op`（`14:58:04–14:58:30`，`build/tmp/lead17/rel-r224/func-op-retry/`）→ **45/45 PASS，bad=[]**（`kill_b` 正常 `Killed ProbeB`；本环境 `keepInventory=true` 下 `kill ProbeB` 不掉落、无异常）；证据 `r224-evidence/func-op-retry/result.json`、`func-op-r224-retry.log`。
- **r226（干净全量重跑）**：`15:29:19–15:48:37`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**（`rel-func-op` 45/45 恢复正常；其余指标见 §4.3）。证据：`r226-evidence/`、`r224-evidence/`（r224 失败现场 + func-op 单跑复验）。

### 4.3 runner r226（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r226 --log build/tmp/lead17/rel-r226`（`15:29:19–15:48:37`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS（0 failure）、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **615/615**、rel-crafting 15、rel-container **71/71**、rel-command **743/743**（含 37 项 `death.*` + 54 项 `execute.align/store.*` + 28 项 `data.block.write.*` + 35 项 `loot.insert.*` + 16 项 `execute.if.items.*` + 8 项 `execute.if.loaded.*` + 15 项 `execute.if.data.*`）、rel-func-op **45/45**、rel-func-nonop **36/36**、rel-harvest **61/61**、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 680**。
- 证据：`build/tmp/lead17/r226-evidence/`（`runrel-full-r226.log`、`rel-r226/` 日志、`rel-r226-results/`、`func-op-r224-retry.log`）；r224 现场与 func-op 单跑复验在 `r224-evidence/`。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父 `6c6cff1` B4-121）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① **`/tp`/`/spreadplayers` 服务端持久化修复**（native 在 tick/Accept Teleportation 直接采纳 pending teleport，而非只等移动包）——本轮已抓到实证（静态客户端 `/tp` 后池坐标被 `itemdrop_net_sync_players` 回滚）；② 运行期 gamerule 持久化到 level.dat（keepInventory/pvp/doTileDrops/doMobLoot/doMobSpawning/doFireTick/randomTickSpeed/doWeatherCycle）；③ `doImmediateRespawn`（需 0x42 后自动重生与客户端 0x50 时序）；④ XP 经验球 / `PlayerDeathEvent` / 掉落物归属；⑤ `/locate structure`、`/place feature`；⑥ `store ... if`、`store block`（容器 Items 数值）；⑦ `/execute in/on/summon`、`if predicate`。
