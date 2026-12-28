# round 135：`/execute if data <block|entity|storage> <path>` 真实数据条件（复用容器 BE 快照 / 玩家 NBT 子集 / 命令存储 + 单标签路径语义）

- 日期：2026-12-29 05:58–07:10 +08:00
- 目标：objective 第 1 项（剩余原版命令 / `/execute` 条件）。round 134 最终报告 §2.5 真缺第 1 条：`/execute if data block` 未接入；`if` 仅支持 `block|blocks|score|entity|biome|dimension`（`if data` → `Unsupported execute condition: data`）。本轮复用 round 134 的容器 BE 只读 NBT 视图、既有玩家 NBT 只读子集与命令存储，一次补齐 `if|unless data block|entity|storage <path>`。
- 分支/提交：`protocol-393-play-verifier`（父提交 `d6d3eff` B4-114；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 135。

## 0. 结论（先看）

| 项 | 基线（`d6d3eff` B4-114） | **本轮（B4-115）** |
| --- | --- | --- |
| `if data` | 不支持（`Unsupported execute condition: data`） | **真实支持** `if|unless data block <x> <y> <z> <path>`、`if|unless data entity <target> <path>`、`if|unless data storage <id> <path>`；逐上下文求值，命中则保留上下文并 `run`，否则 `Condition failed: if|unless data ...`（`unless` 取反） |
| `data block` | — | 复用 round 134 容器 BE 快照 + `Snbt` 路径；坐标支持绝对/`~` 相对/`^` 局部（需位置源）；容器 BE 路径存在 → 真；普通方块/空气（非 BE）→ **条件为假**；非容器 BE（如告示牌）→ 明确报 `if data block: Block entity ... has no NBT view ...`；未加载区块/无宿主 → 明确报错；不伪造 |
| `data entity` | — | 复用 `/data get entity` 玩家 NBT 只读子集（Health/Pos/Rotation/UUID/Dimension 等）；目标必须唯一玩家（缺失 → `No entity was found: <token>`；多选 → `Only one entity is allowed, but the provided selector allows more than one`） |
| `data storage` | — | 复用 `CommandStorage`；不存在的存储按空复合标签处理（与 `/data get storage` 一致） |
| 路径语义 | — | `Snbt.parsePath` + `Snbt.get`；**路径恰好命中 1 个标签为真（`size() == 1`）**，0 个或多于 1 个为假（与 `/data get` 单标签语义一致；如空箱子 `Items`（列表本身）真、`Items[]` 假、`Items[0]` 假；两元素列表 `b` 真、`b[]` 假）；非法路径 → `Invalid NBT path: ...` |
| 其它错误 | — | 未知数据源 → `Unsupported execute data source: <x> (supported: block, entity, storage)`；缺参 → 明确 usage；`if data` 仍不支持 `store/align/...` 等，沿用既有明确报错 |
| tab 补全 | `if` → `block,blocks,score,entity,biome,dimension` | 加 `data`；`if data ` → `block,entity,storage` |
| 自测 | 541/541 | **551/551**（+10：data block 需位置/usage、data usage、未知源、entity not found、storage setup/hit/missing/多命中/invalid path） |
| 命令运行时 | command_probe 548 | **command_probe 563/563**（+15：`execute.if.data.*`：容器 chest 命中/列表/空列表/缺失/空气非 BE/告示牌 no-view/unless、entity hit/missing/not-found/multi、storage setup/hit/multi/miss） |
| 回归 | r203 33/33；heavy r204 13/13 | **runner r205 33/33 PASS**（`06:13:1x–06:31:22`，幂等修复后重跑；worldgen 160/160、command 563、selftest 551、container 68/68、mob 16/16、worldsim PASS、redstone 26、harvest 44、screen 19/19 95/95 469/RSS 671）；**heavy r206 13/13 首跑全绿**（`06:31–07:01:13`，原生 B4-114 未变，`failed=[]`；graveyard `drops=[1114,1549]`；fillbiome/重启持久化全真）；原生代码本轮**零改动**（纯 Java 命令层 + 探针） |

**诚实边界**：① `if data block` 仅能读取**容器 BE** NBT（沿用 round 134 只读快照：8 类容器；物品仅 `Slot/id/count`；非容器 BE 明确报错不伪装）；② 路径必须恰好命中 1 个标签（0 或多于 1 → false）；③ `if data entity` 仅支持**单个玩家**目标与玩家 NBT 只读子集（非玩家实体/多目标不支持并明确报错）；④ 不支持 NBT 复合/列表内联匹配器（`{...}`/`[...]` 作为路径谓词，属 `Snbt.parsePath` 既有边界）——只支持键路径、`[n]`、`[]` 通配；⑤ `if function/items/loaded/predicate`、`execute store/align/in/on/summon` 仍未支持（既有 gap）；⑥ `unless data` 仅对条件结果取反；条件求值错误（非容器 BE、非法路径、无宿主）不会被 `unless` 吞成真，而是直接报错。

## 1. 实现

### 1.1 `DataCommand.java`（复用根读取，不重复逻辑）

- 抽出 `private static Nbt.CompoundTag blockNbtAt(int x, int y, int z, String[] err)`（原 `blockNbt(Target, err)` 逻辑逐字迁移：`NativeBridge.worldBlockData` → `OK:`/`NOT_BE`/`UNSUPPORTED:`/`ERROR:` 文案）；`blockNbt(Target, err)` 委托之；新增包内可见：
  ```java
  static Nbt.CompoundTag readBlockNbt(int x, int y, int z, String[] err);
  ```
- `storageRoot(String, boolean)` 由 `private` 放宽为包内可见；`playerNbt(McPlayer)` 原即包内可见。ExecuteCommand 与 DataCommand 同包（`com.mcchajian.rt.command.builtin`）。

### 1.2 `ExecuteCommand.java`

- 导入 `McPlayer`、`Snbt`、`Nbt`；类注释更新（`data` 条件语义 + 边界）。
- `parseCondition` 新增 `case "data":`（位于 `biome` 前）：
  - 公共：`parseDataPath(pathRaw)`（`Snbt.parsePath`，非法 → `ConditionError("Invalid NBT path: ...")`）；`dataPathMatches(root, path, pathRaw)`（`Snbt.get` → `tags.size() == 1`）。
  - `block`：`p + 5` 检查（`<x> <y> <z> <path>`）；`test`：`requireLocation(src, ctx, "if data block")` → `resolvePosition`（绝对/`~`/`^`）→ `DataCommand.readBlockNbt`；`root == null` 时：`err == "The target block is not a block entity"` → `false`，否则 `ConditionError("if data block: " + err)`；成功 → `dataPathMatches`。`describe() = "data block <x> <y> <z> <path>"`。
  - `entity`：`p + 3` 检查（`<target> <path>`）；`test`：`CommandSupport.playerTargets(resolver, token)`；空 → `No entity was found: <token>`；多 → `Only one entity is allowed, but the provided selector allows more than one`；非 `McPlayer` → not found；`DataCommand.playerNbt((McPlayer) found.get(0))` → `dataPathMatches`。
  - `storage`：`p + 3` 检查（`<id> <path>`）；`test`：`DataCommand.storageRoot(id, false)`（异常 → `Failed to read command storage: ...`）→ `dataPathMatches`。
  - 未知源：`Unsupported execute data source: <x> (supported: block, entity, storage)`。
- `tabComplete`：`if`/`unless` 条件表加 `"data"`；`previous == "data"` → `List.of("block", "entity", "storage")`。

## 2. 验证

### 2.1 自测（独立 JVM，无 native；`06:00`）
- `CommandExecutionSelfTest`：**551/551 PASS**（旧 541；+10）：
  - `execute.if data block needs position`（`/execute if data block 0 100 0 id run tps` → `requires a position source`）；
  - `execute.if data block usage`（`/execute if data block 0 100` → `Usage: if|unless data block <x> <y> <z> <path>`）；
  - `execute.if data usage`（`/execute if data` → `Usage: if|unless data <block|entity|storage> ...`）；
  - `execute.if data unknown source`（`/execute if data bogus x run tps` → `Unsupported execute data source: bogus`）；
  - `execute.if data entity not found`（`Nobody` → `No entity was found: Nobody`）；
  - `execute.if data storage setup`（`/data merge storage exec:cond {a:1,b:[1,2]}`）；
  - `execute.if data storage hit -> inner runs`（`/execute if data storage exec:cond a run tps` → TPS）；
  - `execute.if data storage missing -> condition failed`（`... nope ...` → `Condition failed: if data storage exec:cond nope`）；
  - `execute.if data storage multi-match -> condition failed`（`... b[] ...`，2 个匹配 → false）；
  - `execute.if data storage invalid path`（`bad[` → `Invalid NBT path:`）。

### 2.2 命令运行时（`command_probe.py`，真实 host+bot；`06:00:12–06:01:19`）
- **563/563 PASS**（旧 548；+15）：
  - **block（容器/非 BE/非容器 BE）**：在 6g-2 放置的 chest `(20,100,20)`、oak_sign `(20,100,21)`、air `(20,100,23)` 上：
    - `execute.if.data.block.hit`：`/execute if data block 20 100 20 id run data get block 20 100 20 x` → 内层执行并输出 `20, 100, 20 has the following block data: 20`；
    - `.list`：`Items`（列表本身，1 个标签）→ 真；
    - `.empty_list`：`Items[]`（空箱 0 个）→ `Condition failed: if data block 20 100 20 Items[]`；
    - `.missing`：`nope` → `Condition failed: ...`；
    - `.not_be`：空气 `(20,100,23)` → `Condition failed: if data block 20 100 23 id`；
    - `.sign_no_view`：告示牌 → `if data block: Block entity minecraft:oak_sign at 20, 100, 21 has no NBT view`（明确报错，不伪装 false）；
    - `.unless`：`unless data block 20 100 20 nope` → 内层执行；
  - **entity**：`.hit`（`ProbeA Health` → 内层 `data get entity ProbeA Dimension` → `"minecraft:overworld"`）、`.missing`（`ProbeA NoSuch` → Condition failed）、`.not_found`（`Nobody`）、`.multi`（`@a` 匹配 2 人 → `Only one entity is allowed, but the provided selector allows more than one`）；
  - **storage**：`.setup`（`exec:cond = {a:1,b:[1,2]}`）、`.hit`（路径 `a` → 内层 `data get storage exec:cond a` → `1`）、`.multi`（`b[]` 2 个 → Condition failed）、`.miss`（`nope` → Condition failed）。

### 2.3 调试记录
- 首轮：Java 构建、自测 551/551（`06:00`）、command_probe 563/563（`06:00:12–06:01:19`）一次通过；原生无改动。
- **runner r205 首跑中止（自测幂等性缺陷，非运行时回归）**：`06:01–06:13` 首跑在 `rel-command-selftest` 失败：`selftest 110 FAIL execute.if data storage setup ... got=Nothing changed. The specified properties already have these values`。
  - 根因：新增的 `if data storage` 自测段位于既有 13j（把 `mcchajian.storage.dir` 指向临时目录）**之前**，使用默认持久化命令存储；`06:00` 的单独自测已把 `exec:cond={a:1,b:[1,2]}` 落盘，runner 内第二次运行 `/data merge storage exec:cond {a:1,b:[1,2]}` 因内容相同返回 `Nothing changed...`。
  - 修复：在该段 setup 前静默清理（`/data remove storage exec:cond a`、`... b`，`dispatch` 不校验输出），再 `/data merge ... {a:1,b:[1,2]}` 必为 `Modified storage exec:cond`；不改变任何既有存储/测试语义。
  - 验证：重新构建 Java 后**连续两次**运行自测均 **551/551 PASS**（`06:13`）；终止首跑并重跑 runner（结果见 §4.2）。

## 3. 改动文件

- `java/rt/src/com/mcchajian/rt/command/builtin/DataCommand.java`（blockNbtAt/readBlockNbt、storageRoot 包内可见）
- `java/rt/src/com/mcchajian/rt/command/builtin/ExecuteCommand.java`（`if data` 条件 + tab + javadoc）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+10）
- `tools/server-bench/command_probe.py`（+15 `execute.if.data.*`）
- 本审计、最终报告
- 原生/重型探针零改动；`FabricApiClassLoader.java` 不暂存。

## 4. 回归

- **runner r205（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r206**：见 §4.1。
- 部署：本轮仅 Java 变化（原生 B4-114 二进制仍在 `build/lite-host/heavy-r5/final/`，未变）。

### 4.1 重型 `--all`（round 135）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`06:31–07:01:13`，独立运行无并发，exit 0；本轮原生零改动，B4-114 二进制仍在 `build/lite-host/heavy-r5/final/`）；证据：`build/tmp/lead17/r206-evidence/join-r206-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：cc-tweaked 111.2s、artifacts 126.4s、farmers-delight 111.2s、magic-vibe 108.8s、graveyard 159.8s（`dropped_item_ids=[1114,1549]`，未触发 `loot_retry`）、streams-reflowing 107.8s（wire_only）、prefab 108.8s、friends-and-foes 123.5s、decocraft 132.4s、roadweaver 112.1s（wire_only）、roguelikedungeons 111.2s、big-globe 240.5s（`forest_ok/pyramid_ok` 均 true）、fish-of-thieves 230.4s（`forest_ok/pyramid_ok` 均 true）；均 `root_init=true join=true`。
- 全部 slug 的 `server.fillbiome_command`、`server.data_command`、重启持久化（big-globe/decocraft/fish）保持全真；`tick_control`/`perf_report`/`jfr_recording` 均 PASS。

### 4.2 runner r205（低负载，33 项：A 22 + B 9 + C 2；幂等修复后重跑）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r205 --log build/tmp/lead17/rel-r205`（重跑 `06:13:1x–06:31:22`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**；首跑因自测幂等缺陷中止，见 §2.3）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS（0 failure；randomtickspeed/doFireTick/fire/observer 全 PASS）、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **551/551**（幂等修复后 PASS）、rel-crafting 15、rel-container 68/68、rel-command **563/563**（含 15 项 `execute.if.data.*`）、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 671**。
- 证据：`build/tmp/lead17/r205-evidence/`（`runrel-full-r205.log`、`rel-r205/` 日志、`rel-r205-results/`、`selftest-r205b-1/2.log`）。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `d6d3eff` B4-114）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① `/execute if function` / `if items` / `if loaded`（复用 `/function`、背包、区块加载查询）；② `/locate structure`（结构站点）；③ 容器长尾（grindstone/loom/cartography/beacon/crafter/ender chest）；④ `keepInventory`（需先落地死亡掉落/经验惩罚模型）；⑤ 更新最终差距报告（`if data` 闭合，剩余 if function/items/loaded/predicate 与 `execute store/align/in/on/summon`）。
