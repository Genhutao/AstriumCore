# round 134：`/data get block` 容器方块实体只读 NBT 视图（native 快照 → SNBT → 复用路径/缩放引擎）

- 日期：2026-12-29 04:48–06:05 +08:00
- 目标：objective 第 1 项（剩余原版命令 / 容器/BE）。round 133 最终报告 §2.5 真缺第 1 条：`/data get block` → `Block-entity NBT access is not implemented by this runtime`。本轮利用已有 `native/src/bridge/blockentity.*`（容器 8 类权威快照）实现只读视图：native 快照 → SNBT → Java `Snbt.parseCompound` → 复用现有 `Snbt.get` 路径/scale 引擎与文案。
- 分支/提交：`protocol-393-play-verifier`（父提交 `921277f` B4-113；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 134。

## 0. 结论（先看）

| 项 | 基线（`921277f` B4-113） | **本轮（B4-114）** |
| --- | --- | --- |
| `/data get block` | 明确报 `Block-entity NBT access is not implemented by this runtime...` | **真实只读视图**：解析坐标 → native `mc_be_data_snbt` 读取容器 BE 权威快照 → SNBT → `Snbt.parseCompound` → 与 storage/entity 共用 `Snbt.get` 路径、`scale`、`tag doesn't exist`、`only numeric tags are allowed`、`This argument accepts a single NBT value` 等语义；支持 `[path]` 与 `[scale]` |
| 覆盖 BE | 无 | 容器 **8 类**：`chest`/`trapped_chest`/`barrel`/`shulker_box`（含 17 色变体，id 用实际方块名）/`furnace`/`blast_furnace`/`smoker`/`hopper`/`dispenser`/`dropper`/`brewing_stand`；输出 `{id:"...",x:..,y:..,z:..,Items:[{Slot:Nb,id:"...",count:N},...],<计时字段>}`；hopper `TransferCooldown`、dispenser/dropper `Triggered:0b/1b`、熔炉族 `BurnTime/CookTime/CookTimeTotal`、酿造台 `BrewTime/Fuel` |
| 非容器 BE / 非 BE | 统一 unsupported | 非容器 BE（告示牌等）：`Block entity <id> at x, y, z has no NBT view in this runtime (only container block entities are exposed)`；普通方块：`The target block is not a block entity`（vanilla 文案） |
| 写入（merge/modify/remove block） | 不支持 | 仍明确不支持：`Block-entity NBT writes are not implemented by this runtime (only the read-only /data get block container view is available); nothing was modified.` |
| 自测 | 538/538 | **541/541**（无宿主 block get 报 `data source unavailable`；usage/非法坐标/非法路径；merge 新文案） |
| 命令运行时 | command_probe 537 | **command_probe 548/548**（+11：chest 空容器完整 SNBT、`id`、`Items`、`Items[0]` 缺失、`x` scale、普通方块非 BE、告示牌 BE 不支持、merge 只读） |
| 容器运行时 | container probe 66 | **container_round2_probe 68/68 PASS**（+2：真实 hopper `Items:[{Slot:2b,id:"minecraft:stone",count:64}],TransferCooldown:0`；真实 chest `Items:[{Slot:0b,id:"minecraft:stone",count:6}]`） |
| 回归 | r201 33/33；heavy r202 13/13 | **runner r203 33/33 PASS**（`04:55:56–05:14:03`；worldgen 160/160、command 548、selftest 541、container 68/68、mob 16/16、worldsim PASS、redstone 26、worldtime 24、harvest 44、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469/RSS 669）；**heavy r204 13/13 首次运行全部通过**（`05:26:30–05:56:05`，B4-114 二进制，`failed=[]`，全部 `server.data_command` 通过；graveyard `drops=[1114,1549]`，fillbiome/重启持久化全真） |

**诚实边界**：① 只读（`get`）；`merge/modify/remove block` 仍明确不支持；② 只暴露**容器方块实体**；告示牌/头颅/横幅/唱片机/讲台/蜂巢等非容器 BE 明确报 "has no NBT view"（native 仅存 `mc_be_info` 统计，未建通用 NBT 视图）；③ 物品只输出 `Slot`/`id`/`count`——药水等额外 NBT 载荷（`payload`）暂不输出；④ 容器计时字段以 int 输出（`BurnTime/CookTime/CookTimeTotal/BrewTime/Fuel/TransferCooldown`），`Triggered` 为 byte 语义；⑤ 空容器/尚未物化 BE 的快照输出 `Items:[]` + 计时 0（不虚构物品）；非容器 BE 识别用 `g_be` 持久列表 + 方块名启发式（`_sign/_banner/_head/_skull` 等及常见 BE 名），未被识别的新放置非容器 BE 可能落入 "not a block entity" —— 已知近似边界；⑥ 未加载区块 → `ERROR:chunk not loaded` 明确报错；⑦ `/execute if data block` 仍未接入（既有 gap）；⑧ 不写 level.dat / 不改变任何 BE 状态。

## 1. 原生实现

### 1.1 `native/src/bridge/blockentity.{h,cpp}`

- 新增 C API（`blockentity.h` 声明、`blockentity.cpp` 末尾 `extern "C"` 实现）：
  ```c
  int mc_be_data_snbt(const struct mc_chunk_store* store, int x, int y, int z,
                      char* out, int cap, char* id_out, int id_cap,
                      char* err_out, int err_cap);
  ```
  返回：`0` 成功（`out` = SNBT）；`1` 该坐标不是方块实体；`2` 是 BE 但本运行时不暴露 NBT（`id_out` = BE id）；`-1` 参数/未加载区块/读取失败（`err_out` 原因）；`-2` 输出缓冲不足。
- 辅助（匿名 namespace）：`be_container_kind_id`（Kind→`minecraft:...`）、`be_container_slot_count`（hopper 5 / dispenser·dropper 9 / furnace 族 3 / brewing 4 / 其余 27）、`be_looks_like_other_block_entity`（非容器 BE 方块名启发式）、`be_snbt_string`（引号/反斜杠转义）。
- 流程：
  1. `mc_store_has_chunk` 检查；`mc_store_get` 读方块状态；`mc::containers::kind_of_state(state)` 判容器类型；
  2. 非容器：`g_be`（`mc_be_load` 的持久 BE 表）按坐标匹配 id；否则按方块名启发式（`_sign`/`_hanging_sign`/`_banner`/`_head`/`_skull` 及 jukebox/lectern/beehive/campfire/command_block/...）→ `2` + id；否则 `1`；
  3. 容器：`mc::containers::read(store, {x,y,z}, kind, snap)`（内部按需从 chunk NBT 惰性加载；`absent` 视为空容器），生成 SNBT：
     `{id:"...",x:..,y:..,z:..,Items:[{Slot:Nb,id:"...",count:N},...]}`，`Items` 仅含非空槽（按槽位升序），空则 `[]`；随后按类型附计时字段；`shulker_box` 的 id 用实际方块名（如 `minecraft:red_shulker_box`）。
- 不改任何 BE 状态/存档；只读快照。

### 1.2 `native/src/host/jvm_host.cpp`

- `#include "../bridge/blockentity.h"`。
- JNI `worldBlockData(III)Ljava/lang/String;`：`world_data_for_java` 取当前 `wd->store`（tick 线程约定与 locate/biome 相同）；调用 `mc_be_data_snbt`（8 KiB 缓冲，`-2` 时重试 64 KiB）；返回 `"OK:<snbt>"` / `"NOT_BE"` / `"UNSUPPORTED:<id>"` / `"ERROR:<msg>"`；越界坐标/无 store 返回 `null`。加入 RegisterNatives 主表。

## 2. Java 接线（`NativeBridge` + `DataCommand`）

- `NativeBridge.worldBlockData(int x, int y, int z)` → `String`。
- `DataCommand.java`：
  - `Target` 增加 `blockX/blockY/blockZ`；`parseTarget("block")` 解析并保存坐标（非法坐标沿用 `Invalid coordinate: <tok>`）。
  - `get()`：`block` 不再直接 unsupported，改为 `blockNbt(t, berr)`：
    * `OK:` → `Snbt.parseCompound(snbt)`（解析失败明确报 `Failed to parse block-entity NBT at x, y, z: ...`）；
    * `NOT_BE` → `The target block is not a block entity`（vanilla 文案）；
    * `UNSUPPORTED:<id>` → `Block entity <id> at x, y, z has no NBT view in this runtime (only container block entities are exposed)`；
    * `ERROR:<msg>` → `Failed to read block entity data at x, y, z: <msg>`；
    * 纯 JVM/native 未绑定 → `Block-entity NBT data source unavailable (requires a running host; no block data was read)`。
  - 路径/缩放：`block` 复用 `Snbt.get`；scale 文案按 vanilla en_us：`<path> on block x, y, z after scale factor of <scale> is <result>`；根/路径查询文案：`x, y, z has the following block data: <snbt>`。
  - `query()` 新增 `block` 分支；`merge/modify/remove block` 仍 `BLOCK_UNSUPPORTED`（新文案：只读 get 视图可用，写入不支持）。
  - 类注释更新（block 只读视图、容器范围、载荷/非容器边界）。

## 3. 验证

### 3.1 自测（独立 JVM，无 native）
- `CommandExecutionSelfTest`：**541/541 PASS**（旧 538；+3）：`data.block get no-host explicit`（`/data get block 0 100 0` → `Block-entity NBT data source unavailable`）、`data.block get usage explicit`、`data.block get invalid coord explicit`、`data.block get invalid path explicit`；`data.block merge explicit unsupported` 更新为新只读文案。

### 3.2 命令运行时（`command_probe.py`，真实 host+bot；`04:51:10–04:52:15`）
- **548/548 PASS**（旧 537；+11）：
  - `data.block.place chest/sign/air`：`/setblock 20 100 20 chest`、`/setblock 20 100 21 oak_sign`、`/setblock 20 100 23 air`；
  - `data.block.chest.query`：`/data get block 20 100 20` → `20, 100, 20 has the following block data: {id:"minecraft:chest",x:20,y:100,z:20,Items:[]}`；
  - `data.block.chest.id`：`/data get block 20 100 20 id` → `... : "minecraft:chest"`；
  - `data.block.chest.items`：`Items` → `[]`；
  - `data.block.chest.missing`：`Items[0]` → `Can't get Items[0]; tag doesn't exist`；
  - `data.block.chest.scale`：`x 2` → `x on block 20, 100, 20 after scale factor of 2.00 is 40`；
  - `data.block.not_be`：`/data get block 20 100 23`（空气）→ `The target block is not a block entity`；
  - `data.block.sign.unsupported`：`/data get block 20 100 21`（`oak_sign`）→ `Block entity minecraft:oak_sign at 20, 100, 21 has no NBT view in this runtime`；
  - `data.block.write read-only`：`/data merge block 20 100 20 {a:1}` → `Block-entity NBT writes are not implemented`。

### 3.3 容器运行时（`container_round2_probe.py`，真实 host+bot+GUI 操作；`04:52:24–04:55:45`）
- **68/68 PASS**（旧 66；+2）：
  - `data_get_block.hopper_items`：hopper GUI 中把 64 石头放入槽 2 后，bot 发 `/data get block 0 -59 0` → `0, -59, 0 has the following block data: {id:"minecraft:hopper",x:0,y:-59,z:0,Items:[{Slot:2b,id:"minecraft:stone",count:64}],TransferCooldown:0}`；
  - `data_get_block.chest_items`：箱子 GUI 中放入 6 石头（槽 0）后，`/data get block 0 -58 0` → `0, -58, 0 has the following block data: {id:"minecraft:chest",x:0,y:-58,z:0,Items:[{Slot:0b,id:"minecraft:stone",count:6}]}`。
  - 证明 `Items` 来自真实容器 BE 状态（经 GUI 事务写入），非伪造。

### 3.4 调试记录
- 本轮自定义探针一次通过：native/java 构建、自测 541/541、command_probe 548/548、container_round2_probe 68/68。
- **heavy r204 首跑中止（探针过期，非运行时回归）**：`05:14–05:26` 首跑中前 5 个 slug（cc-tweaked/artifacts/farmers-delight/magic-vibe/graveyard）全部仅 `server.data_command` 失败，原因：
  - heavy 探针（round 32 写入）仍断言 `/data get block 0 100 0` 与 `/data merge block 0 100 0 {a:1}` 的旧文案 `Block-entity NBT access is not implemented`；
  - round 134 后：heavy 世界 `(0,100,0)` 为空气 → `/data get block` 诚实返回 `The target block is not a block entity`（cc-tweaked 结果：`block="The target block is not a block entity"`）；`/data merge block` 返回新只读文案 `Block-entity NBT writes are not implemented ...`。
  - 已终止首跑（避免 13 个 slug 空耗 ~30min），更新 `tools/server-bench/heavy_join_probe.py`：
    `block_get_readonly` 接受四类诚实结果（非 BE / `has the following block data: {` / `has no NBT view in this runtime` / `Failed to read block entity data`）；`block_merge_readonly` 断言 `Block-entity NBT writes are not implemented`；同时更新该段注释。
    随后从干净进程状态重跑 `--all`（结果见 §4.1；以重跑为准，首跑失败结果不保留作证据）。

## 4. 回归

- **runner r203（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r204**：见 §4.1。
- 部署：B4-114 native 二进制（`04:50` 构建）已复制到 `build/lite-host/heavy-r5/final/` 后再跑 runner/heavy。

### 4.1 重型 `--all`（round 134）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-114 二进制已于 `04:55` 部署到 `build/lite-host/heavy-r5/final/`；`05:26:30–05:56:05`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r204-evidence/join-r204-final.log` 与 `slugs/<slug>.json`。

- **13/13 首次运行全部通过**（`failed=[]`，无重试）：cc-tweaked 111.6s、artifacts 124.0s、farmers-delight 109.8s、magic-vibe 108.8s、graveyard 159.3s（`dropped_item_ids=[1114,1549]`，未触发 `loot_retry`）、streams-reflowing 106.9s（wire_only）、prefab 109.1s、friends-and-foes 124.5s、decocraft 129.2s、roadweaver 111.8s（wire_only）、roguelikedungeons 111.4s、big-globe 238.2s（`forest_ok/pyramid_ok` 均 true）、fish-of-thieves 228.6s（`forest_ok/pyramid_ok` 均 true）；均 `root_init=true join=true`。
- 全部 slug 的 `server.fillbiome_command`（含 round 126 tag 6 项）与重启持久化（big-globe/decocraft/fish：`forest_ok/pyramid_ok`）保持全真；`server.data_command` 按 round 134 更新后全 slug 通过（`block_get_readonly` / `block_merge_readonly` 均 true）；`server.tick_control`/`server.perf_report`/`server.jfr_recording` 均 PASS。
- 首跑中止与探针修正见 §3.4；重跑为干净进程状态下的最终结果。

### 4.2 runner r203（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r203 --log build/tmp/lead17/rel-r203`（`04:55:56–05:14:03`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS（0 failure；randomtickspeed/doFireTick/fire/observer 全 PASS）、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **541/541**、rel-crafting 15、**rel-container 68/68**（`data_get_block.hopper_items` PASS：`{id:"minecraft:hopper",x:0,y:-59,z:0,Items:[{Slot:2b,id:"minecraft:stone",count:64}],TransferCooldown:0}`；`data_get_block.chest_items` PASS：`{id:"minecraft:chest",x:0,y:-58,z:0,Items:[{Slot:0b,id:"minecraft:stone",count:6}]}`）、rel-command **548/548**（含 11 项 `data.block.*`）、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 669**。
- 证据：`build/tmp/lead17/r203-evidence/`（`runrel-full-r203.log`、`rel-r203/` 日志、`rel-r203-results/`、`selftest-r203a.log`）。

## 5. 边界（诚实）

1. **只读**：`/data get block` 可读容器 BE；`merge/modify/remove block` 仍明确 unsupported。不写 level.dat、不改 BE 状态。
2. **覆盖范围**：容器 8 类（chest/trapped_chest/barrel/shulker_box 17 色/furnace/blast_furnace/smoker/hopper/dispenser/dropper/brewing_stand）；非容器 BE 明确报无 NBT 视图（native `mc_be_info` 只有 id/坐标/计数，无通用 BE NBT 树）。
3. **物品载荷**：每槽仅 `Slot/id/count`；药水等额外 NBT 载荷未输出（诚实边界）。
4. **计时字段**：hopper `TransferCooldown`、dispenser/dropper `Triggered`、熔炉族 `BurnTime/CookTime/CookTimeTotal`、酿造台 `BrewTime/Fuel`；以 int 输出（与 vanilla NBT 的 short/byte 宽度不同，SNBT 值语义一致）。
5. **非容器 BE 识别**：`g_be`（存档内持久 BE）+ 方块名启发式；新放置且不在启发式列表内的非容器 BE 可能报 "not a block entity"（已知近似）。
6. `/execute if data block` 未接入；`/data` 玩家仍只读子集；`/loot insert` 等既有缺口不变。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `921277f` B4-113）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 入库：`native/src/bridge/blockentity.{h,cpp}`、`native/src/host/jvm_host.cpp`、`java/rt/src/com/mcchajian/rt/NativeBridge.java`、`java/rt/src/com/mcchajian/rt/command/builtin/DataCommand.java`、`java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`、`tools/server-bench/command_probe.py`、`tools/server-bench/container_round2_probe.py`、本审计、最终报告。
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先：① `/locate structure`（固定站点/哈希结构）；② 容器长尾（grindstone/loom/cartography/beacon/crafter/ender chest）；③ `keepInventory`（需先落地死亡掉落/经验惩罚模型）；④ `/place feature` 或 `/execute if data block` 扩展；⑤ 更新最终差距报告（`/data get block` 闭合，`/data` 写入/非容器 BE 仍缺口）。
