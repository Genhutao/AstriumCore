# round 144：`/gamerule doImmediateRespawn`（`immediate_respawn`）真实生效——死亡处理完成后自动重生（无需客户端 0x0B）

- 日期：2026-12-29 17:15–18:15 +08:00
- 目标：objective 第 1 项（生物/战斗/死亡/重生循环）+ gamerule 剩余项（`doImmediateRespawn` 为最后一个文档化 `No live executor` 示例规则）。基线（`c6e698d` B4-123）：`/gamerule doImmediateRespawn true` → `No live executor for game rule doImmediateRespawn`；死亡后只发 0x42，必须等客户端 `Client Command(0x0B) PERFORM_RESPAWN` 才发 0x50 重生帧。
- 分支/提交：`protocol-393-play-verifier`（父 `c6e698d` B4-123）；只推该分支；`FabricApiClassLoader.java` 不暂存。
- 轮次：goal round 144。

## 0. 结论（先看）

| 项 | 基线（B4-123） | **本轮（B4-124）** |
| --- | --- | --- |
| `/gamerule doImmediateRespawn` / `immediate_respawn`（+`doimmediaterespawn`、`minecraft:` 前缀） | `No live executor`；只读 level.dat | **真实 live 规则**：query/set/tab（`true`/`false`）；默认 `false`；运行期生效、不写 level.dat（重启回默认，同 keepInventory/pvp 边界） |
| `doImmediateRespawn=true` 死亡 | 发 0x42 后等客户端 0x0B | **自动重生**：Java 死亡处理（掉落/清背包/清 XP/清效果）完成 → 请求 native → 确认本命 **0x42 已写出** 后由连接线程合成 `Client Command(0x0B) PERFORM_RESPAWN` 走既有重生帧（0x50 Respawn → 0x46 Sync Position → 0x66 Set Health → 0x65 Set Experience → 0x3E Abilities → 0x5F spawn → 必要区块增量）；客户端收到 0x50 即关闭死亡屏；**无需客户端发 0x0B** |
| 顺序保证 | — | **0x42 必先于 0x50**：`player_death_watch_tick` 在实际写出 0x42 后才置 `death_event_reported`；连接线程仅在 `auto_respawn_pending && death_event_reported` 时消费；探针断言 `index(0x42) < index(0x50)` |
| 与 `keepInventory` 组合 | — | `false`：自动重生 + 真实掉落（死亡点留物，重生回出生点）+ 清背包 + XP 0 + 清效果；`true`：自动重生 + 背包/XP 保留 + 0 掉落 + 清效果（探针两种组合均验证） |
| 可重复 | — | 同一条命重生后 `PlayerDeathHandler.onRespawn` 清标记；第二次死亡再次自动 0x42+0x50（探针验证） |
| `doImmediateRespawn=false`（默认/关回） | 原行为 | 原行为不变：死亡仅 0x42；无自动 0x50；客户端 0x0B 仍手动重生（探针验证 1.3s 内无 0x50 → 发 0x0B → 0x50） |
| 自测 | 617/617 | **622/622**（+5：query/set no world；默认 false；setter true/false 往返） |
| command_probe | 754/754 | **810/810**（+56：`6g-9` `imm.*` 全链路 54 项 + 别名/错误等 2 项，见 §2.2） |
| 回归 | r229 33/33；heavy r228 13/13 | **r230 33/33 PASS**（`17:23:02–17:42:29`；command 810、selftest 622、end-portal 17/17、worldgen 160/160、harvest 61/61、container 71/71、mob 16/16、func-op 45/45、func-nonop 36/36、dimension 14、screen 19/19）；**heavy r231 13/13 首跑全绿**（`17:42:39–18:13:15`，`failed=[]`，无重试；graveyard `drops=[1549]`）；原生改动（acceptor.cpp/acceptor.h/jvm_host.cpp → host+bridge 17:20 重建并部署） |

**诚实边界**：
1. **自动重生延迟**：死亡发生在某 tick → 同一宿主 tick 的 `tick_world` 发 0x42 并置位 → 连接线程 ≤200ms 循环内消费并发送重生帧；实际延迟 ≤~250ms（非零延迟，探针等待 1.5–1.6s）。真实客户端在 0x42 后会短暂显示死亡屏，0x50 到达即按 vanilla `ClientPacketListener.handleRespawn` 关闭（与 Paper `doImmediateRespawn` 的"立即重生"效果一致；不伪造客户端行为）。
2. **0x42 仍发送**：立即重生不跳过死亡事件（死亡消息/0x42 照常；探针断言 0x42 存在且先于 0x50）。
3. **运行期规则**：`doImmediateRespawn` 不写 level.dat，重启回默认 `false`（与 keepInventory/pvp/doTileDrops/doMobLoot/doMobSpawning/doFireTick/randomTickSpeed/doWeatherCycle 同一统一缺口；持久化留待后续轮次）。
4. **掉落语义沿用 round 142**：`keepInventory=false` 时在死亡位置生成真实掉落物实体、清空 41 槽背包、XP 归零（不生成经验球，XP 丢失）；若重生点就在掉落物旁，存活玩家（含重生后的自己）仍可在拾取延迟后拾取（本例探针在 6,-59,6 死亡、出生点重生，掉落留在原地不拾取）。
5. **客户端重复 0x0B**：既有 `handle_play_client_command` 不设血量闸门（代码注释已说明）；若客户端在自动重生前后又发送 0x0B，会再执行一次重生（再次 0x50，回到出生点；无物品/状态破坏）。正常客户端在 0x50 关闭死亡屏后不会再点重生按钮。
6. **0x42 未成功写出**（连接槽已关闭）：`death_event_reported` 保持 false → pending 不消费（无 0x50，连接已关）；`auto respawn failed` 会明确记录并关闭连接，不静默。
7. **不派发 PlayerDeathEvent**、无死亡屏动画/冷却/死亡掉落物归属（沿用既有边界）；立即重生只对真实在线玩家（PlayerRegistry 绑定 + PLAY 连接槽）生效。
8. **日志**：`[death]` 行追加 `autoRespawnRequested=true/false`；重生日志在 `health_before=%.2f` 后加 `trigger=doImmediateRespawn` / `trigger=client-0x0B`；另发 `doImmediateRespawn triggered (death_event_reported=1) -> synthetic PERFORM_RESPAWN handled; Respawn(0x50) sent`。既有日志子串（`PERFORM_RESPAWN health_before=...`、`RESPAWN applied` 等）保留。

## 1. 实现

### 1.1 Java `PlayerDeathHandler` + gamerule
- 新运行期标志 `private static volatile boolean immediateRespawn = false`；`immediateRespawn()` / `setImmediateRespawn(boolean)`。
- `handleDeath`：在完成掉落/清背包/清 XP/清效果之后：
  ```java
  boolean autoRespawnRequested = false;
  if (immediateRespawn) {
      try {
          final int entityId = player.getEntityId();
          if (entityId > 0) {
              com.mcchajian.rt.NativeBridge.requestImmediateRespawn(entityId);
              autoRespawnRequested = true;
          }
      } catch (final RuntimeException | LinkageError unavailable) {
          System.out.printf("[death] player=%s tick=%d doImmediateRespawn request failed: %s%n", ...);
      }
  }
  ```
  `[death]` 日志追加 `autoRespawnRequested=...`。**先完成死亡处理再请求**，保证掉落/清背包先于重生把血量重置为 20。
- `McWorld`：`isImmediateRespawnRule`（`doimmediaterespawn`/`immediate_respawn`/`immediaterespawn`，去 `minecraft:` 前缀）→ `getGameRuleValue` 返回标志（含 canonical 分支）、`isGameRule` true、`setGameRuleValue` 校验 true/false 后写标志。
- `GameRuleCommand`：`isImmediateRespawn`（三种拼写 + `minecraft:`）；query live 集合；set 分支（`Expected true or false` → 写 → `Gamerule <rule> is now set to: <v>`）；tab 名称 `doImmediateRespawn`、`immediate_respawn` 与布尔值；javadoc 说明。
- `NativeBridge.java`：`public static native void requestImmediateRespawn(int entityId);`。

### 1.2 native 自动重生
- `PlaySlot` 新增：`std::atomic<bool> auto_respawn_pending{false}`（Java 请求待消费）、`std::atomic<bool> death_event_reported{false}`（本命 0x42 是否已写出）。
- `mc::net` 新增（外部链接，定义在 `Acceptor::tick_world` 之前；匿名命名空间内定义曾导致 LNK2019，已移出）：
  ```cpp
  void request_immediate_respawn(std::int32_t entity_id) {
      if (entity_id <= 0) return;
      const PlaySlotPtr slot = play_slot_by_entity(entity_id);
      if (!slot) return;
      slot->auto_respawn_pending.store(true, std::memory_order_release);
  }
  ```
- `player_death_watch_tick`：`play_slot_send_frame(slot, frame)` 成功后 `slot->death_event_reported.store(sent, release)`；`!dead` 分支每 tick 置 false（复活/回滚清标记）。
- 连接线程主循环（`serve_client`，`if (state == ConnectionState::play)` 内、`/fillbiome` resync 前）：
  ```cpp
  if (play_runtime.slot &&
      play_runtime.slot->auto_respawn_pending.load(acquire) &&
      play_runtime.slot->death_event_reported.load(acquire) &&
      play_runtime.slot->auto_respawn_pending.exchange(false, acq_rel)) {
      static const std::uint8_t kAutoRespawnPayload[1] = {0x00};
      mc::net::PacketView auto_respawn{kPlayServerboundClientCommand, kAutoRespawnPayload, 1};
      play_runtime.auto_respawn_in_progress = true;
      const bool auto_ok = handle_play_client_command(index, auto_respawn, play_runtime, auto_why);
      play_runtime.auto_respawn_in_progress = false;
      if (!auto_ok) { close_reason = "auto respawn failed: " + auto_why; log; break; }
      log_net("play conn=%llu doImmediateRespawn triggered (death_event_reported=1) -> "
              "synthetic PERFORM_RESPAWN handled; Respawn(0x%X) sent", ...);
  }
  ```
  复用 `handle_play_client_command` 的完整 `PERFORM_RESPAWN` 路径（`play_respawn_via_bridge` → Java `networkPlayerRespawn` 重置 health/food/sat/position + `PlayerDeathHandler.onRespawn`；0x50→0x46→0x66→0x65→0x3E→0x5F→区块增量；`runtime.position`/`slot->position`/跨玩家广播）。`PlayRuntime::auto_respawn_in_progress` 仅用于重生日志 `trigger=...`。
- `acceptor.h`：`namespace mc::net { void request_immediate_respawn(std::int32_t); }` + `void mc_acceptor_request_immediate_respawn(int entity_id);`。
- `acceptor.cpp` 文件尾：`mc_acceptor_request_immediate_respawn` 调 `mc::net::request_immediate_respawn`。
- `jvm_host.cpp`：JNI `mc_jni_requestImmediateRespawn`（`(I)V`）→ C API；`JNINativeMethod` 表注册 `{"requestImmediateRespawn", "(I)V", ...}`。
- 顺序保证：`Bootstrap.onTick`（`jvm.tick`）先跑 Java 死亡处理；同一宿主 tick 的 `tick_world` 再发 0x42 并置 `death_event_reported`；连接线程仅在两者皆成立后消费 pending → 线上顺序恒为 0x42 → 0x50（探针显式断言顺序）。若 0x42 已在上一 tick 发出，则 `death_event_reported` 已 true，连接线程可立即消费。

## 2. 验证

### 2.1 自测
- `CommandExecutionSelfTest`：**622/622 PASS**（`17:20:55`，2626ms；+5：`gamerule.doImmediateRespawn query/set no world`；`death.doImmediateRespawn` 默认 false、setter true/false 往返）。

### 2.2 `command_probe.py`（真实 host + 协议；`17:20:55–17:22:40`）
- **810/810 PASS**（旧 754；+56，`6g-9` 段）：
  - 规则面（5 项）：`doImmediateRespawn` 默认 false；别名 `immediate_respawn` 查询 false；非法值 `maybe` → `Expected true or false`；用别名 `immediate_respawn true` 设置成功；用旧名 `doImmediateRespawn` 查询为 true。
  - **`keepInventory=false` + immediate（24 项）**：`/tp ProbeA 6 -59 6`、玻璃 `(0,-58,0)` 标定出生点、清背包/加 `speed` 效果/主手苹果×5/副手盾/XP 5 → `/kill ProbeA` → 1.6s 后：`0x42` 到达、**`0x50` 到达且未发客户端 0x0B**、`0x42` 在 `0x50` 之前、ProbeB 收到 **2 个 0x01 type=71 掉落物**、0x66 血量恢复到 20、ProbeA 位于出生点（`~ ~1 ~` 命中玻璃）、主/副手为空、XP 0 级、`speed` 效果已清、ProbeB 主手为空（掉落留在 6,6 未被拾取）。
  - **重复（4 项）**：再 `/tp 6 -59 6`、XP 3、`/kill` → 再次 `0x42` + 自动 `0x50`；XP 0。
  - **`keepInventory=true` + immediate（14 项）**：自动 `0x42`+`0x50`、0 掉落、主手苹果/副手盾保留、XP 7 保留、效果清除；恢复 keepInventory=false。
  - **关回 false（8 项）**：设 false/查询 false、清背包、`/kill` → 1.3s 内仅 `0x42` **无 0x50**；客户端发 `0x0B` → `0x50`（手动路径恢复）；清理出生点玻璃与背包。
  - 原 754 项（`death.*`、`tp.persist.*`、`execute.*` 等）零回归。
- host.log 链路证据（`rel-r230-test/command/host.log`）：
  - 旧默认死亡（round 142 段）：`[death] ... autoRespawnRequested=false` → 客户端 0x0B → `PERFORM_RESPAWN health_before=0.00 trigger=client-0x0B -> RESPAWN applied: ...`。
  - immediate + keepInventory=false：`[death] player=ProbeA tick=1398 keepInventory=false -> dropped 2 stack(s) / 6 item(s); inventoryCleared=true xpReset=true effectsCleared=true autoRespawnRequested=true`（L1071）→ `PERFORM_RESPAWN health_before=0.00 trigger=doImmediateRespawn -> RESPAWN applied: health=20.00 ... pos=(0.50,-59.00,0.50)`（L1077）→ `doImmediateRespawn triggered (death_event_reported=1) -> synthetic PERFORM_RESPAWN handled; Respawn(0x50) sent`（L1078）。
  - 第二次自动重生：L1119/L1123/L1125 同链；keepInventory=true：L1149/L1151/L1152（`dropped 0 stack(s)`）。
  - 关回 false：L1175 `autoRespawnRequested=false`；手动 0x0B → L1179 `trigger=client-0x0B`。

### 2.3 调试记录
- 首次原生构建 LNK2019：`mc::net::request_immediate_respawn` 定义落在匿名命名空间（内部链接），文件尾 C API 引用外部符号失败 → 将定义移到 `Acceptor::tick_world` 之前的 `mc::net` 非匿名位置（外部链接）；重建通过。其余一次通过（自测 622、command_probe 810 首跑全绿）。

## 3. 改动文件

- `java/rt/src/com/mcchajian/rt/player/PlayerDeathHandler.java`（immediateRespawn 标志 + 死亡处理后请求 + 日志）
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`（doImmediateRespawn live 规则）
- `java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`（query/set/tab/javadoc）
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`（`requestImmediateRespawn` native）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+5）
- `native/src/net/acceptor.cpp`（PlaySlot 两个原子标志、`request_immediate_respawn`、death watch 置位、连接循环自动重生、日志 trigger、C API）
- `native/src/net/acceptor.h`（声明）
- `native/src/host/jvm_host.cpp`（JNI `requestImmediateRespawn` + 注册）
- `tools/server-bench/command_probe.py`（+56 `imm.*`）
- 本审计、最终报告
- 不暂存 `FabricApiClassLoader.java`。
- 原生改动：`acceptor.cpp`/`acceptor.h`/`jvm_host.cpp` → host.exe（5,151,232B，17:20）+ bridge DLL（17,421,312B，17:20）重建并部署 `build/lite-host/heavy-r5/final/`。

## 4. 回归

- 部署：`build/lite-host/heavy-r5/final/` 已更新为 17:20 新二进制（host.exe + bridge.dll）。
- **runner r230**（低负载 33 项）：见 §5.1。
- **heavy `--all` r231**（独立运行 13 slug）：见 §5.2。
- 关注回归点：`end-portal`（重生帧/0x50 计数）、`rel-func-op`（`kill_b` 默认 doImmediateRespawn=false 应无变化）、`rel-mob`、`rel-container`、`rel-dimension`、`rel-command` 810、`rel-command-selftest` 622、`worldgen`、`screen-heavy`。

## 5. 回归结果

### 5.1 runner r230（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r230 --log build/tmp/lead17/rel-r230`（`17:23:02–17:42:29`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**；最终二进制 host 17:20 5,151,232B + bridge 17:20 17,421,312B）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal **17/17**、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26、cprobe-worldsim PASS、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **622/622**、rel-crafting 15、rel-container **71/71**、rel-command **810/810**（含 56 项 `imm.*` + 11 项 `tp.persist.*`/`spreadplayers.persist.*` + 37 项 `death.*` + 54 项 `execute.align/store.*` + 28 项 `data.block.write.*` + 35 项 `loot.insert.*`）、rel-func-op **45/45**、rel-func-nonop **36/36**、rel-harvest **61/61**、rel-mob 16/16、rel-dimension 14/14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 680**。
- 证据：`build/tmp/lead17/r230-evidence/`（`runrel-full-r230.log`、`rel-r230/` 日志、`rel-r230-results/`、`command-probe-810.log`、`command-probe-host.log`）。

### 5.2 heavy `--all` r231（独立运行）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-124 原生 `acceptor.cpp`/`acceptor.h`/`jvm_host.cpp`；最终 host.exe 17:20 5,151,232B + bridge.dll 17:20 17,421,312B 已部署 `build/lite-host/heavy-r5/final/`；`17:42:39–18:13:15`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r231-evidence/join-r231-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：artifacts 129.8s、big-globe 238.1s（`forest_ok/pyramid_ok` true）、cc-tweaked 115.7s、decocraft 129.4s（`forest_ok/pyramid_ok` true）、farmers-delight 115.0s、fish-of-thieves 229.2s（`forest_ok/pyramid_ok` true）、friends-and-foes 130.3s、magic-vibe 112.3s、prefab 127.3s、roadweaver 112.9s（wire_only）、roguelikedungeons 111.9s、streams-reflowing 118.8s（wire_only）、the-graveyard-fabric 164.6s（`dropped_item_ids=[1549]`，`loot_retry=None`；本轮只掉 1 类，既往 2 类，运行时变体，断言均通过）；均 `root_init=true join=true`。
- 既有重型行为零回归：全部 `server.data_command`（含 `(4,100,4)` chest `Items` 写回）、`server.loot_command`、`server.fillbiome_command`、`server.place_command`、`server.fillbiome_persist` 通过；模组命令/方块/掉落（doTileDrops 默认 true）与 `tick_control`/`perf_report`/`jfr_recording`、以及传送/重生/位置相关探针全部 PASS；新 `doImmediateRespawn` 路径默认关闭，未影响模组注册/事件/命令/实体。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父 `c6e698d` B4-123）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① **运行期 gamerule 持久化到 level.dat**（keepInventory/pvp/doTileDrops/doMobLoot/doMobSpawning/doFireTick/randomTickSpeed/doWeatherCycle/doImmediateRespawn；写回 + 启动加载，重启回读实测）；② `/locate structure`（worldgen 结构选址）；③ `/place feature`；④ `store ... if <condition>` / `store block`（容器 Items 数值路径）；⑤ XP 经验球 / `PlayerDeathEvent` / 掉落归属；⑥ 传送后立即推送目标区块。
