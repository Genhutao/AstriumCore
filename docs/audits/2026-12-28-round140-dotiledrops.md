# round 140：`/gamerule doTileDrops` 真实方块破坏掉落门控（存活破坏 + 容器 managed-break 双路径；内容物仍掉落）

- 日期：2026-12-29 11:48–13:00 +08:00
- 目标：objective 第 1 项（剩余 gamerule / 方块掉落）。基线（`fd9379b` B4-119）：`doTileDrops` 仅能从 level.dat 查询，写入 → `No live executor for game rule doTileDrops`；没有任何路径按该规则门控掉落。
- 分支/提交：`protocol-393-play-verifier`（父提交 `fd9379b` B4-119；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 140。

## 0. 结论（先看）

| 项 | 基线（`fd9379b` B4-119） | **本轮（B4-120）** |
| --- | --- | --- |
| `/gamerule doTileDrops` 查询 | level.dat（可读） | 宿主运行时 → 真实 live 门控值（`isTileDropsRule` + `worldDoTileDrops`）；无宿主回退 level.dat |
| `/gamerule doTileDrops false/true` | `No live executor ...` | **真实生效**：写 native `g_do_tile_drops` 原子门控；回复 `Gamerule doTileDrops is now set to: false/true`；非布尔 → `Expected true or false`；无宿主 → `Changing doTileDrops requires a running host` |
| 1.21.11 别名 `block_drops` | 仅别名表 | 与 `doTileDrops` 等价：query/set/tab 均支持（`/gamerule block_drops false` 同样生效） |
| `doTileDrops=false` 玩家生存破坏普通方块 | 正常掉落 | **方块照常破坏**（Block Update/air、硬度/工具/耐久/进度不变），但方块本体掉落（方块战利品表/默认掉落）**不生成**；host.log 记 `Block Break drop SUPPRESSED by doTileDrops=false` |
| `doTileDrops=false` 生存破坏容器 | 正常掉落方块本体 + 内容物 | 容器照常破坏；**内容物仍掉落**（dirt×2 等真实 item entity），**容器本体不掉落**（chest item id 不出现）；与 vanilla“containers still drop their contents, but not themselves”一致；host.log 记 `managed break: block item drop SUPPRESSED by doTileDrops=false` |
| `doTileDrops=true`（默认/恢复） | — | 恢复方块本体掉落：dirt 破坏后生成 1×dirt item entity（含 item metadata/count） |
| 自测 | 576/576 | **578/578**（+2：`doTileDrops` query/set 无世界明确报 `No world is available.`） |
| harvest 探针 | 44/44 | **61/61**（+17：`tiledrops.*`） |
| 回归 | r213 33/33；heavy r216 13/13 | **runner r217 33/33 PASS**（`11:59:19–12:17:56`；worldgen 160/160、harvest **61/61**、selftest 578、command 650、container 71/71、mob 16/16、worldsim PASS、redstone 26、worldtime 24、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469/RSS 669）；**heavy r218 13/13 首跑全绿**（`12:18:07–12:48:32`，`failed=[]`，无重试；13/13 `server.loot/data/place/fillbiome` 与重启持久化全真；graveyard `drops=[1114]`）；原生双路径门控 + Java/runtime-only |

**诚实边界**：
1. **仅门控玩家生存破坏路径**：普通方块（`tick_block_watches` 的 `break_drop` 确认路径）与容器（`managed_break_enabled` 时的 `apply_managed_break` 路径）。`/setblock ... destroy`、`/fill ... destroy` 等命令/环境破坏走各自显式掉落路径，**不受**本门控（保持既有行为；诚实边界，不宣称与 vanilla 命令路径等价）；`/loot`、`/give`、`/item`、容器内容物/harness 的 `queue_container_drops`（非 managed 路径）不受影响。
2. **容器内容物**：普通破块路径的 `container_drops` 与 managed 路径的内容物条目都保持掉落；shulker box 在本运行时与普通容器同模型（内容物照常掉落）——vanilla 在 `block_drops=false` 时潜影盒连内容物一起丢失的细节未复刻（既有容器破坏模型的边界）。
3. **运行期生效，不写 level.dat**：重启/停服后回到默认 `true`（与 `pvp`/`doMobLoot`/`doFireTick`/`randomTickSpeed` 同一边界）；本次未观察 level.dat 中已存的 `doTileDrops=false` 冷启动自动应用（与其它运行期 gamerule 一致：查询在宿主运行时优先 live 值）。
4. **创造模式**破坏本来就无掉落（既有 A2 行为，未改）；`BlockBreakEvent#setDropItems(false)` 路径（插件取消掉落）保持原语义（`continue`，含内容物也不掉），与本轮 `doTileDrops` 门控相互独立。
5. 不涉及附魔（精准采集/时运）、熔炉/爆炸/活塞摧毁等其它方块移除路径；`infested`/银鱼、盔甲架、物品展示框等未建模对象不在范围。
6. 不写 level.dat 的“重启后保持 false”需要后续把运行期门控持久化到 level.dat（当前所有 live gamerule 均未做，列为共同差距）。

## 1. 实现

### 1.1 原生（`native/src/net/acceptor.cpp` / `acceptor.h`）

- `std::atomic<bool> g_do_tile_drops{true};`（acceptor.cpp，紧邻 `g_pvp_enabled`）；C API 在文件尾 `mc_acceptor_set_do_tile_drops(int)` / `mc_acceptor_do_tile_drops(void)`；`acceptor.h` 声明与语义注释。
- **普通破块路径**（`tick_block_watches` 的 `break_drop` 确认分支，约 8858 行）：
  ```cpp
  if (!mc::net::g_do_tile_drops.load(std::memory_order_relaxed)) {
      log_net_hot("play Block Break drop SUPPRESSED by doTileDrops=false: ... block is still broken; container contents still drop");
  } else if (mc::net::play_break_drop_suppressed(...)) {
      ... continue;
  } else {
      ... 原有方块战利品表/默认掉落/queue_itemdrop_spawn 逻辑 ...
  }
  // 其后既有的 container_drops 队列仍执行（内容物照常掉落）
  ```
- **容器 managed-break 路径**（`apply_managed_break`，约 17566 行；当 `managed_break_enabled` 时容器破坏由 `enqueue_managed_placement` → `managed_placement_drain` → `decide_break` 处理）：`decision == 2` 时构造 `entries` 批次：
  ```cpp
  const bool tile_drops = mc::net::g_do_tile_drops.load(std::memory_order_relaxed);
  if (!request.creative && tile_drops) { ... block_item ... entries[size++] = {block_item,1,...}; }
  else if (!request.creative) { log_net_hot("managed break: block item drop SUPPRESSED by doTileDrops=false ... (container contents still drop)"); }
  ... 原有容器内容物 entries 循环照常执行 ...
  ```
  这样 `doTileDrops=false` 时 chest 破坏批次只含内容物条目；`apply_block(..., air)` 后 `drops.publish()` 只生成内容物实体。

### 1.2 JNI / NativeBridge / Java

- `jvm_host.cpp`：`mc_jni_worldDoTileDrops` / `mc_jni_worldSetDoTileDrops`；RegisterNatives 增 `worldDoTileDrops ()Z`、`worldSetDoTileDrops (Z)V`（紧随 pvp 之后）。
- `NativeBridge.java`：`worldDoTileDrops()`、`worldSetDoTileDrops(boolean)`。
- `McWorld.java`：`isTileDropsRule`（`doTileDrops` / `block_drops`，兼容 `minecraft:` 前缀与大小写）；`getGameRuleValue`（live 优先 + canonical 分支）、`isGameRule`、`setGameRuleValue`（布尔校验；无宿主抛 `Changing doTileDrops requires a running host`；写 native 原子门控）。
- `GameRuleCommand.java`：`isTileDrops` 归一化匹配（`dotiledrops` / `block_drops` 及前缀）；query/set 分支；tab 名单与布尔值候选；javadoc 写入规则说明与边界。
- 自测（`CommandExecutionSelfTest`）：+2 无世界 query/set 检查 → 578。

### 1.3 探针（`tools/server-bench/harvest_probe.py`）

- `ids` 增学 `chest`（真实 item id）。
- 新段 `I: /gamerule doTileDrops`（17 项）：
  - `tiledrops.set_false` / `tiledrops.query_false`：`/gamerule doTileDrops false` → `Gamerule doTileDrops is now set to: false`；查询 → `is currently set to: false`；
  - `tiledrops.off`（`case` 4 项，dirt @ `(3,-59,4)` 复用 H 后空气位）：`placed` / `broken`（真实 Block Update state=0）/ `air` / `no_drop`（0 item entities，`expected_forbidden=28`）；
  - 容器 `(4,-59,4)`：`container.placed`（chest）/ `container.filled`（`/data merge block 4 -59 4 {Items:[{Slot:0b,id:"minecraft:dirt",count:2}]}` → `Modified block data of 4, -59, 4`，同时交叉验证 round 139）/ `container.broken` / `container.contents_dropped`（metadata `item_id=28 count=2` 的 dirt item entity）/ `container.self_not_dropped`（metadata 无 `item_id=331`（已学到的 chest item id））；
  - `set_true`；`tiledrops.on`（`case` 5 项，dirt @ `(5,-59,2)`）：`placed`/`broken`/`air`/`dropped`/`count1`（item entity item_id=28）。

## 2. 验证

### 2.1 自测（`11:54`）
- `CommandExecutionSelfTest`：**578/578 PASS**（`gamerule.doTileDrops query/set no world` 2 项新增；`tab.gamerule` 等既有项保持通过）。

### 2.2 harvest 探针（真实 host + survival 挖掘 + item entity 元数据；`11:59:07`）
- **61/61 PASS**（旧 44；+17）：
  - `tiledrops.set_false` / `query_false` PASS；
  - `tiledrops.off.placed` / `off.broken` / `off.air` / `off.no_drop`（entities=0、meta=[]）PASS；
  - `tiledrops.container.placed` / `filled` / `broken` / `contents_dropped`（meta `item_id=28 count=2`）/ `self_not_dropped`（meta 无 chest id）PASS；
  - `tiledrops.set_true` / `on.placed` / `on.broken` / `on.air` / `on.dropped`（meta `item_id=28 count=1`）/ `on.count1` PASS；
  - 既有 A–H（stone/diamond_ore/obsidian/dirt/oak_log 工具规则）与 6 项 `ticks.*`（150/23/150/15/834/188）全 PASS。

### 2.3 调试记录（真实路径发现）
1. 首版新用例放在 `(6,-59,2/3/4)`，全部 `broken=false`；host.log：`Block Break(0x28) pos=(6,-59,2) REJECTED: too far from player: eye->block AABB 5.734 blocks >= limit 5.5`。改到先前用例破坏后空气位 `(3,-59,4)`（off）、`(4,-59,4)`（容器）、`(5,-59,2)`（on）后普通方块 off/on 场景通过。
2. 首版 `doTileDrops=false` 下 chest 仍掉落了 chest 本体（item id 331）：host.log 显示该次破坏**未走** `Block Break(0x28)` 日志路径，而是 `managed_break_enabled` 的 managed 容器破坏路径（`enqueue_managed_placement` → `managed_placement_drain` → `apply_managed_break`，一次 `mc_itemdrop_batch` 发布“方块本体 + 内容物”），因此只门控 `tick_block_watches` 不够。补 `apply_managed_break` 同门控（仅跳过 block_item 条目、保留内容物）后 61/61。这条也说明容器破坏在本运行时确实由 managed 路径处理（与普通方块不同路径），并非逻辑缺陷。

## 3. 改动文件

- `native/src/net/acceptor.cpp` / `native/src/net/acceptor.h`（`g_do_tile_drops` 原子、两条破坏路径门控、C API）
- `native/src/host/jvm_host.cpp`（JNI getter/setter + RegisterNatives）
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`（`worldDoTileDrops`/`worldSetDoTileDrops`）
- `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java`（`isTileDropsRule` + get/isGameRule/set）
- `java/rt/src/com/mcchajian/rt/command/builtin/GameRuleCommand.java`（`doTileDrops`/`block_drops` query/set/tab + javadoc）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+2）
- `tools/server-bench/harvest_probe.py`（+17 `tiledrops.*`）
- 本审计、最终报告
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 原生变更：`acceptor.cpp`/`acceptor.h`/`jvm_host.cpp` → 须重建并部署 `mcchajian_host.exe`（`build/lite-host/heavy-r5/final/`）后再跑回归。

## 4. 回归

- **runner r217（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r218**：见 §4.1。
- 部署：B4-120 native（host.exe 重建 `11:58`）已复制到 `build/lite-host/heavy-r5/final/` 后再跑 runner/heavy。

### 4.1 重型 `--all`（round 140）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-120 native host.exe 已于 `11:58` 重建并部署到 `build/lite-host/heavy-r5/final/`；`12:18:07–12:48:32`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r218-evidence/join-r218-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：artifacts 127.1s、big-globe 242.6s（`forest_ok/pyramid_ok` true）、cc-tweaked 114.7s、decocraft 136.9s、farmers-delight 113.1s、fish-of-thieves 234.1s（`forest_ok/pyramid_ok` true）、friends-and-foes 126.3s、magic-vibe 109.7s、prefab 110.9s、roadweaver 115.7s（wire_only）、roguelikedungeons 115.4s、streams-reflowing 109.4s（wire_only）、the-graveyard-fabric 167.5s（`dropped_item_ids=[1114]`，`loot_retry=None`）；均 `root_init=True join=True`。
- 既有重型行为零回归：全部 `server.data_command`（含 `(4,100,4)` chest `Items` 写入/回读）、`server.loot_command`、`server.fillbiome_command`、`server.place_command`、`server.fillbiome_persist` 通过；模组方块破坏/掉落/拾取循环（doTileDrops 默认 true）、graveyard 击杀掉落、`tick_control`/`perf_report`/`jfr_recording` 均 PASS。

### 4.2 runner r217（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r217 --log build/tmp/lead17/rel-r217`（`11:59:19–12:17:56`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS（0 failure）、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **578/578**、rel-crafting 15、rel-container 71/71、rel-command **650/650**、rel-func-op 45、rel-func-nonop 36、rel-harvest **61/61**（40 项原有用例 + 17 项 `tiledrops.*` + 4 项 `ids.*`；含 doTileDrops 正反 + 容器内容物/本体）、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 669**。
- 证据：`build/tmp/lead17/r217-evidence/`（`runrel-full-r217.log`、`rel-r217/` 日志、`rel-r217-results/`、`harvest-r217c.log`、`selftest-r217a.log`）。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `fd9379b` B4-119）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① `keepInventory`（需先实现玩家死亡掉落/经验模型，较大）；② `/locate structure`（抽取 worldgen 结构选址，大）；③ `/place feature`；④ 容器长尾（砂轮/织布机/制图台/信标/末影箱/合成器）；⑤ `/execute store`；⑥ `doImmediateRespawn`（需死亡界面/自动重生流程）；⑦ 运行期 gamerule 持久化到 level.dat（跨轮共同差距）。
