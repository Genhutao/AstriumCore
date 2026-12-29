# round 143：`/tp` / `/spreadplayers` 服务端位置持久化（native 主动采纳 Java 传送；修复静态客户端被池同步回滚）

- 日期：2026-12-29 15:50–17:00 +08:00
- 目标：修复 round 142 实测发现的主玩法缺口（objective 第 1 项：传送/物理/位置子系统）——`/tp`（以及调用同一 `Player.teleport` 路径的 `/spreadplayers` 等）在静态客户端（不发移动包的机器人/站定玩家）下服务端位置被每 tick 的实体池同步回滚到旧点。
- 分支/提交：`protocol-393-play-verifier`（父 `41d1627` B4-122）；只推该分支；`FabricApiClassLoader.java` 不暂存。
- 轮次：goal round 143。

## 0. 结论（先看）

| 项 | 基线（B4-122） | **本轮（B4-123）** |
| --- | --- | --- |
| `/tp` 服务端位置（静态客户端） | `McPlayer.teleport` 写 Java 可见实体池 + 发 0x46 + 登记 Java `PENDING_TELEPORT`；native 只在 **收到客户端大跳移动包** 时才 `takeServerTeleport` 采纳。静态客户端不发移动包 → 永不采纳；`itemdrop_net_sync_players` 每 tick 用旧 `PlaySlot::position` 回写兼容池 → `/tp` 1 tick 内被回滚（round 142 实证：`/tp ProbeA 6 -59 6` 后死亡掉落仍出现在 `(0.65,-59,0.65)`） | **Java 主动推送 → native 待采纳队列**：`noteServerTeleport` 调新 JNI `NativeBridge.serverTeleport` → `mc_acceptor_note_server_teleport`；`tick_world` 开头 `adopt_java_server_teleports_tick` 采纳进 `PlaySlot::position`（实体池/掉落物/追踪/红石实体坐标立即使用新位置）；连接线程在下一个包处理前 `apply_adopted_server_teleport` 同步 `PlayRuntime::position`；移动包兜底路径保留（先到先采纳，避免重复） |
| `/spreadplayers` 服务端位置 | 同样经 `Player.teleport` → 同样被回滚（客户端 0x46 只是表象） | 同样真实持久（同一路径修复；探针按 0x46 实际坐标验证） |
| 1s / 20+ tick 后位置 | 已回滚到旧点 | **保持新点**（`execute as ProbeA at @s if block ~ ~1 ~` 命中目标点上方玻璃，连续两次 `/tp` 与 `/spreadplayers` 均通过） |
| 性能 | — | 无传送时：`tick_world` 一次互斥锁 + `empty()` 立即返回；连接线程 `handle_play_packet` 每包一次 atomic 读（0）；**零 JNI 轮询**（由 Java 主动推） |
| 自测 | 615/615 | **617/617**（+2：`noteServerTeleport` 纯 JVM 回退入队；`takeServerTeleport` 一次性消费） |
| command_probe | 743/743 | **754/754**（+11：`tp.persist.*` 8 项 + `spreadplayers.persist.*` 3 项） |
| 回归 | r226 33/33；heavy r225 13/13 | **r227 32/33**（唯一 `end-portal` 因旧探针要求日志子串 `Java /tp adopted: server position ->`，新 tick 日志前缀不同；恢复兼容前缀后单跑 end-portal **17/17 PASS**）→ **r229 33/33 PASS**（`16:21:28–16:40:14`）；**heavy r228 13/13 首跑全绿**（`16:40:47–17:11:20`，`failed=[]`，无重试；graveyard `drops=[1114,1549]`）；本轮有原生改动（`acceptor.cpp`/`acceptor.h`/`jvm_host.cpp` → host + bridge 16:20 重建部署） |

**诚实边界**：
1. **采纳时序**：`/tp` 在 tick 线程执行时先写 Java 池并回包；native `PlaySlot::position` 在**下一次 `tick_world`（≤1 tick / 50ms）** 才更新。同一 tick 内紧随 `/tp` 的命令所读 Java 池已是新位置；native 侧（实体池同步/掉落物/追踪/红石）从下一 tick 起用新位置；不伪造"瞬时同步"。
2. **连接局部 `PlayRuntime::position`**：在下一个客户端包处理前同步（`handle_play_packet` 开头）。纯静态客户端从不发包时，其 `PlayRuntime::position` 仍为旧值，但 `PlaySlot::position`/实体池/其它玩家可见位置/命令读取均已更新；真实客户端在传送后会发送移动/交互包，随即同步。
3. **区块增量**：`/tp` 仍只发 0x46；目标点周围未加载区块的 Level Chunk 增量由客户端下一次移动包触发 `send_play_chunk_delta`（与既有传送路径一致，本轮未新增"传送即推送新区块"）。探针测试均在已加载区块内。
4. **连续多次传送（同 tick/未消费前）**：Java 与 native 待采纳表按 entityId **后者覆盖前者**（最终位置=最后一次）；但 adopted 表可能被连接线程依次消费（先旧后新），表现为"先同步旧采纳值、下一包再同步最新值"（r227 探针 host.log 实见 ProbeB `24.5,-63,15.5` 后 `21.5,-59,24.5`），最终位置正确。
5. **只覆盖 Java `Player.teleport` 路径**：`/tp`、`/spreadplayers`、以及调用 `teleport()` 的命令/插件；`/execute in` 跨维度、传送门（native `perform_dimension_switch`）、`/summon` 等 native 自有位置路径不变。离线/未知 entity 的待采纳项在 tick 中丢弃（不保留过期位置、不报错）。
6. **保留字段**：仅更新 x/y/z/yaw/pitch；`on_ground`/`eye_height`/速度/摔落距离等沿用既有状态（未改变 `/tp` 原有物理语义）；跨世界传送仍由既有 `teleportTo` 明确拒绝。
7. **纯 JVM 回退**：`NativeBridge.serverTeleport` 未接线时（纯 JVM 自测）忽略异常，保留 Java `PENDING_TELEPORT` 供旧移动包兜底路径；自测验证入队/一次性消费。
8. **移动包先到竞态**：若客户端移动包先于 tick 到达并按大跳采纳 Java pending，native 侧同时丢弃 pending 项（`discard_pending_java_server_teleport`），避免重复采纳；若移动包未触发大跳（如短距离 `/tp` < 2 格阈值），仍由 tick 采纳生效（不再依赖移动包）。

## 1. 根因链（B4-122 实测证据）

- round 142 command2 host.log：`/tp ProbeA 6 -59 6` → `[player] server teleport entity_id=1 pos=(6.0,-59.0,6.0) ... teleport_id=2`，客户端 `Accept Teleportation(0x0) teleport_id=2 ok`；随后 `/kill ProbeA` 时 `[death] ... dropped 2 stack(s)`，掉落物位置 `(0.65,-59.00,0.65)`（出生点+散布），证明服务端池坐标已回滚到旧点。
- 代码链：`McPlayer.teleportTo` → 写 Java 池 x/y/z + `sendServerTeleport`(0x46) + `Bootstrap.noteServerTeleport`(Java PENDING)；native `handle_play_move` 仅在 `jump > kServerTeleportPullDistance` 时 `server_sync_take_teleport`；而 `Acceptor::tick_world → itemdrop_net_tick → itemdrop_net_sync_players`（无掉落物时也走 `if (!lite_pickup && !slots.empty()) itemdrop_net_sync_players(slots)`）每 tick 用 `play_slot_position(slot)`（`PlaySlot::position`，仍是旧 spawn）`entity_pool_write_position(host_slot, ...)` 回写 Java 池 → 静态客户端永不采纳、1 tick 回滚。

## 2. 实现

### 2.1 native `acceptor.cpp`
- 匿名命名空间新增：`struct AcceptorJavaServerTeleport{x,y,z,yaw,pitch}`；`g_java_tp_mutex` + `g_java_tp_pending`（entityId→位置，最后一次覆盖）；`g_adopted_tp_mutex` + `g_adopted_tp` + `std::atomic<int> g_adopted_tp_count`。
- `mc::net` 新增（在 `PlayRuntime` 定义之后、`handle_play_move` 之前）：
  - `discard_pending_java_server_teleport(entityId)`：移动包兜底路径采纳后清 native 待采纳项。
  - `adopt_java_server_teleports_tick()`：无 pending 时加锁+empty 即返回；有则快照 slots，丢弃离线 entity 的 pending，逐项 `play_slot_by_entity` → `PlayPosition` 副本改 x/y/z/yaw/pitch → `play_slot_set_position(slot, pos)` → 写 `g_adopted_tp` + 原子计数 → `log_net("play conn=... Java /tp adopted: server position -> (x,y,z) yaw=... pitch=... [on tick: entity_id=...; PlaySlot::position updated; ...]")`。
  - `apply_adopted_server_teleport(PlayRuntime&)`：`g_adopted_tp_count==0` 快速返回；否则取走本 entity 的 adopted 项、更新 `runtime.position` x/y/z/yaw/pitch、`log_net("play conn=... Java /tp synced to PlayRuntime: ...")`。
- `Acceptor::tick_world`：在参数空检查后立即 `adopt_java_server_teleports_tick();`（先于红石实体坐标、itemdrop、追踪、生存等全部 tick 逻辑）。
- `handle_play_packet`：异常注入检查之后、`/setidletimeout` 之前调用 `apply_adopted_server_teleport(runtime);`（每个 serverbound 包处理前同步连接局部位置）。
- `handle_play_move` 大跳采纳分支：`play_slot_set_position` 后追加 `discard_pending_java_server_teleport(runtime.slot->entity_id)`。
- 文件尾 C API：`mc_acceptor_note_server_teleport(entity_id, x,y,z,yaw,pitch)`（校验 `entity_id>0` 与全部有限；锁内写入 `g_java_tp_pending`）。

### 2.2 native `acceptor.h` / `jvm_host.cpp`
- `acceptor.h`：声明 `mc_acceptor_note_server_teleport(...)` + 注释。
- `jvm_host.cpp`：JNI `mc_jni_serverTeleport(env, cls, jint entity_id, jdouble x,y,z,yaw,pitch)`（`MC_JNI_GUARD_BEGIN/END_VOID`）调用 C API；`JNINativeMethod` 表新增 `{"serverTeleport", "(IDDDDD)V", ...}`。

### 2.3 Java
- `NativeBridge.java`：`public static native void serverTeleport(int entityId, double x, double y, double z, double yaw, double pitch);`。
- `Bootstrap.noteServerTeleport`：存 `PENDING_TELEPORT` 后 `try { NativeBridge.serverTeleport(entityId, x, y, z, yaw, pitch); } catch (RuntimeException | LinkageError unavailable) { /* 纯 JVM 回退 */ }`。
- `CommandExecutionSelfTest`：+2（`Bootstrap.noteServerTeleport(4242,1.5,2.5,3.5,10,20)` → 纯 JVM 回退入队；`takeServerTeleport` 返回 true 且五值正确；第二次返回 false）。

### 2.4 探针 `command_probe.py`（+11）
- `spreadplayers` 段（`/spreadplayers 20 20 3 8 true @a` 后，使用 0x46 实际坐标 `pos_a`）：
  - `spreadplayers.persist.setup_glass`：`/setblock <floor(x)> <floor(y)+1> <floor(z)> minecraft:glass`（本轮 `pos_a=(24.5,-63,15.5)` → `(24,-62,15)`）。
  - `spreadplayers.persist.server_pos`（sleep 0.9s 后，>18 tick）：`/execute as ProbeA at @s if block ~ ~1 ~ minecraft:glass run say r143-spread-persist` → `r143-spread-persist`。
  - `spreadplayers.persist.cleanup_glass`：还原空气。
- `/tp` 段：
  - `tp.persist.setup_glass_6`：`/setblock 6 -58 6 minecraft:glass`；`tp.persist.cmd_6`：`/tp ProbeA 6 -59 6`；sleep 1.0s；`tp.persist.server_pos_6`：`/execute as ProbeA at @s if block ~ ~1 ~ minecraft:glass run say r143-tp-persist`。
  - `tp.persist.setup_glass_7`：`/setblock 7 -58 7 minecraft:glass`；`tp.persist.cmd_7`：`/tp ProbeA 7 -59 7`；sleep 1.0s；`tp.persist.server_pos_7`（`r143-tp-persist-2`）；两处 cleanup 还原空气。
- 判定原理：`execute as ProbeA at @s` 取 ProbeA 真实位置（Java 池，来自 native `PlaySlot::position` 同步），`~ ~1 ~` 命中目标坐标上方玻璃 ⇒ 位置仍在新点；若被回滚到出生点/旧点，条件失败（旧实现即如此）。

## 3. 验证

### 3.1 自测
- `CommandExecutionSelfTest`：**617/617 PASS**（`15:57:25`，2864ms；+2 见 §2.3）。

### 3.2 `command_probe.py`（真实 host + 协议；`15:57:25–15:58:59`）
- **754/754 PASS**（旧 743；+11）：`spreadplayers.persist.*` 3 项 + `tp.persist.*` 8 项全部通过；旧 743 项零回归。
- host.log 链路证据（`rel-r227-test/command/host.log`）：
  - `/tp ProbeA 6 -59 6`：`[player] server teleport entity_id=1 pos=(6.0,-59.0,6.0) ... teleport_id=4`（L1162）→ `[net] play conn=5 Java /tp adopted on tick: entity_id=1 -> (6.00,-59.00,6.00) ...`（L1163）→ `[net] play conn=5 Java /tp synced to PlayRuntime: position=(6.00,-59.00,6.00) ...`（L1165）。
  - `/tp ProbeA 7 -59 7`：`teleport_id=5`（L1173）→ `adopted on tick ... (7.00,-59.00,7.00)`（L1174）→ `synced to PlayRuntime ... (7.00,-59.00,7.00)`（L1176）。
  - `/spreadplayers 20 20 3 8 true @a`：`server teleport entity_id=1 pos=(24.5,-63.0,15.5)`（L1142）/ `entity_id=2`（L1143）→ `adopted on tick entity_id=1 -> (24.50,-63.00,15.50)`（L1144）/ `entity_id=2 -> (24.50,-63.00,15.50)`（L1147）→ `synced to PlayRuntime`（L1148）。
  - 第二次 spreadplayers（`20 20 0 5 false @a`）：`entity_id=1 -> (19.50,-59.00,21.50)`（L1190）、`entity_id=2 -> (21.50,-59.00,24.50)`（L1192），随后 `synced to PlayRuntime`（L1193/L1202）。
- 对照基线（round 142 command2）：同命令后死亡掉落出现在 `(0.65,-59.00,0.65)`；本轮位置持久生效。

### 3.3 调试记录
- 首版补丁脚本因引用锚点含中文注释整行尾部（`/setidletimeout` 行后续还有说明文字）两次未匹配；改用 `"in play packet handler (move packet)");\n    }\n    // /setidletimeout：` 前缀锚点后一次应用成功；构建 0 error；自测/探针首跑全绿，无需修正。
- r227 中 `end-portal` 17 项里 `tp_to_stronghold` 失败：`end_portal_probe.py` 断言 host.log 含 `Java /tp adopted: server position ->`（旧移动包采纳路径日志）；tick 采纳后该行不再出现（旧路径在静态客户端不触发），新日志 `Java /tp adopted on tick: ...` 不匹配。修正：tick 采纳日志沿用兼容前缀 `Java /tp adopted: server position -> (x,y,z) yaw=.. pitch=.. [on tick: entity_id=..; ...]`，既有日志契约与外侧探针零改动；重建 bridge（16:20）后单跑 end-portal **17/17 PASS**（`tp_to_stronghold log=True`；`/tp 248.5 -34 -39.5` 与 `/tp 0.5 100 0.5` 均走 tick 采纳）。

## 4. 改动文件

- `native/src/net/acceptor.cpp`（待采纳队列、tick 采纳、连接线程同步、C API、move 兜底去重）
- `native/src/net/acceptor.h`（C API 声明）
- `native/src/host/jvm_host.cpp`（JNI `serverTeleport` 注册）
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`（native 方法）
- `java/rt/src/com/mcchajian/rt/Bootstrap.java`（noteServerTeleport 推送 + 纯 JVM 回退）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+2）
- `tools/server-bench/command_probe.py`（+11）
- 本审计、最终报告
- 不暂存 `FabricApiClassLoader.java`。
- 原生改动：`acceptor.cpp`/`acceptor.h`/`jvm_host.cpp` → host.exe（5,151,232B，15:57）与 bridge DLL（17,419,264B，15:57）重建并部署到 `build/lite-host/heavy-r5/final/`。

## 5. 回归

- 部署：`build/lite-host/heavy-r5/final/` 已更新为 **16:20** 最终二进制（host.exe 15:57 5,151,232B + bridge.dll 16:20 17,419,776B；bridge 含日志前缀兼容修正）。
- **runner r227**（低负载 33 项，`15:59:17–16:19:38`，exit 1，**32/33 PASS**）：A 21/22（仅 `end-portal` 旧日志子串，见 §3.3）；B 9/9（selftest 617、command **754/754** 含 11 项新持久化检查、func-op 45/45、func-nonop 36/36、harvest 61/61、container 71/71、mob 16/16、dimension 14/14、crafting 15）；C 2/2（worldgen **160/160**、screen **19/19 root、95/95 init、469、RSS 680**）。
- **end-portal 单跑复验**（`16:20:37–16:21:17`，新 bridge）：**17/17 PASS**（`tp_to_stronghold log=True`）。
- **r229（干净全量重跑）**：见 §5.1.1（待填）。
- **heavy `--all` r228**（独立运行 13 slug）：见 §5.2。
- 关注回归点：`rel-func-op`（`cmd_tp` / `tp_sync_position`）、`rel-dimension`（传送门/维度切换与 `/execute in` 的 native 路径）、`rel-container`/`rel-mob`/`rel-harvest`（玩家位置/实体池/红石压力板坐标）、`worldgen`、`screen-heavy`（窗口/实体同步）；以及 `rel-command-selftest` 617、`rel-command` 754。

### 5.1 runner r227（低负载）与 end-portal 复验

- **r227（`15:59:17–16:19:38`，exit 1，32/33 PASS）**：A 21/22（唯一 `end-portal` 旧日志子串问题，见 §3.3；其余 cprobe-item-tags 41/block-tags 44/block-items 58、selftest-item-tags 33/block-tags 29/block-items 116/mixin 157、managed-early 9/9、cprobe-redstone-r2 50/r3 48/animoff 31、rel-redstone 26/26、cprobe-worldsim PASS、cprobe-fluids2 12/12、cprobe-worldtime 24/24、worldspawn、anvil 10/10、enchanting 16/16、brewing、stonecutter、smithing 全 PASS）；B 9/9（selftest **617/617**、crafting 15、container **71/71**、command **754/754**（含 11 项 `tp.persist.*`/`spreadplayers.persist.*`）、func-op **45/45**（`cmd_tp`/`tp_sync_position` 无回归）、func-nonop 36/36、harvest **61/61**、mob 16/16、dimension 14/14）；C 2/2（worldgen **160/160**、screen-heavy **19/19 root、95/95 init、469、RSS 680**）。
- **end-portal 单跑复验（`16:20:37–16:21:17`）**：新 bridge（16:20 重建）下 **17/17 PASS**（`tp_to_stronghold` log=True；`/tp 248.5 -34 -39.5` → `Java /tp adopted: server position -> (248.50,-34.00,-39.50) ... [on tick: ...]`；`/tp 0.5 100 0.5` 同理；末地传送门往返 40t 无回归）。
- **r229（干净全量重跑）**：`16:21:28–16:40:14`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**（`end-portal` 17/17 恢复；其余指标见 §5.1.1）。

### 5.1.1 runner r229（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r229 --log build/tmp/lead17/rel-r229`（`16:21:28–16:40:14`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**；最终二进制 host 15:57 + bridge 16:20）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal **17/17**、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26、cprobe-worldsim PASS、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **617/617**、rel-crafting 15、rel-container **71/71**、rel-command **754/754**（含 11 项 `tp.persist.*`/`spreadplayers.persist.*` + 37 项 `death.*` + 54 项 `execute.align/store.*` + 28 项 `data.block.write.*` + 35 项 `loot.insert.*`）、rel-func-op **45/45**、rel-func-nonop **36/36**、rel-harvest **61/61**、rel-mob 16/16、rel-dimension 14/14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 680**。
- 证据：`build/tmp/lead17/r229-evidence/`（`runrel-full-r229.log`、`rel-r229/` 日志、`rel-r229-results/`）；r227 现场/end-portal 复验在 `r227-evidence/`。

### 5.2 heavy `--all` r228（独立运行）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-123 原生 `acceptor.cpp`/`acceptor.h`/`jvm_host.cpp` 改动；最终 host.exe 15:57 5,151,232B + bridge.dll 16:20 17,419,776B 已部署 `build/lite-host/heavy-r5/final/`；`16:40:47–17:11:20`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r228-evidence/join-r228-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：artifacts 133.5s、big-globe 243.7s（`forest_ok/pyramid_ok` true）、cc-tweaked 119.3s、decocraft 138.1s（`forest_ok/pyramid_ok` true）、farmers-delight 117.5s、fish-of-thieves 234.9s（`forest_ok/pyramid_ok` true）、friends-and-foes 128.9s、magic-vibe 114.0s、prefab 113.2s、roadweaver 118.2s（wire_only）、roguelikedungeons 115.3s、streams-reflowing 113.0s（wire_only）、the-graveyard-fabric 166.6s（`dropped_item_ids=[1114,1549]`，`loot_retry=None`）；均 `root_init=true join=true`。
- 既有重型行为零回归：全部 `server.data_command`（含 `(4,100,4)` chest `Items` 写回）、`server.loot_command`、`server.fillbiome_command`、`server.place_command`、`server.fillbiome_persist` 通过；模组命令/方块/掉落（doTileDrops 默认 true）与 `tick_control`/`perf_report`/`jfr_recording`、以及传送/重生/位置相关探针全部 PASS；新 `/tp` 采纳路径未干扰模组注册/事件/命令/实体。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父 `41d1627` B4-122）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① 运行期 gamerule 持久化到 level.dat（keepInventory/pvp/doTileDrops/doMobLoot/doMobSpawning/doFireTick/randomTickSpeed/doWeatherCycle，重启回读）；② `doImmediateRespawn`（0x42 后自动重生 + 0x50 时序）；③ `/locate structure`（worldgen 结构选址）；④ `/place feature`；⑤ `store ... if <condition>` 条件输出存储 / `store block` 容器 `Items` 数值路径；⑥ XP 经验球 / `PlayerDeathEvent` / 掉落归属；⑦ 传送后立即推送目标点区块（可选优化，补全"传送即见新地形"）。
