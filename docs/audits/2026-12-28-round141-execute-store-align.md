# round 141：`/execute align` + `/execute store (result|success)`（score / bossbar / storage 真实写回；命令输出值通道）

- 日期：2026-12-29 12:45–14:00 +08:00
- 目标：objective 第 1 项（剩余原版命令：`/execute` 子命令）。基线（`f8f6b9c` B4-120）：`/execute` 明确报 `Unsupported execute subcommand: store/align`；无命令输出值（result）通道；`store result/success` 全缺。
- 分支/提交：`protocol-393-play-verifier`（父提交 `f8f6b9c` B4-120；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 141。

## 0. 结论（先看）

| 项 | 基线（`f8f6b9c` B4-120） | **本轮（B4-121）** |
| --- | --- | --- |
| `/execute align <axes>` | 不支持 | **真实生效**：对当前执行位置按 `x`/`y`/`z` 的非重复子集向下取整（任意顺序、`xyz`/`xz`/`y` 等；保留锚点/朝向/维度）；非重复校验/缺参/无位置源明确报错 |
| `execute store (result\|success) score <targets> <objective>` | 不支持 | **真实写分**：写主计分板（`McScoreboard`，真实 0x6C 同步）；`targets` 支持选择器（按分支执行者解析 `@s`/`@a`）与字面记分持有者；objective 不存在明确报错 |
| `execute store (result\|success) bossbar <id> (value\|max)` | 不支持 | **真实写 bossbar**：写 `KeyedBossBar` 真实 progress/max（0x09 更新）；`value` 夹到 `0..max`，`max` 至少 1 且当前值夹到新 max；缺失 bossbar 明确报错 |
| `execute store (result\|success) storage <id> <path> <type> <scale>` | 不支持 | **真实写 CommandStorage**：`byte/short/int/long/float/double` + `scale`；嵌套路径写入（`Snbt` 路径/`DataCommand.setAt`）；`CommandStorage.save` 原子落盘；storage 不存在自动创建；越界/非法 type/scale/路径明确报错 |
| 命令输出值（result） | 无 | **新增 `CommandResults` 通道**：`CommandRegistry.dispatch` 逐帧收集；命令可 `report(int)` 精确结果，否则 vanilla `SINGLE_SUCCESS` 约定（成功=1/失败=0）；失败命令 result 强制 0；嵌套 `dispatch`（`/execute run`、`/function`）通过调用帧隔离 |
| 精确 result 已建模 | — | `/fill`（方块数）、`/clone`（方块数）、`/random`（取值）、`/scoreboard players get`（分数）、嵌套 `/execute store ... run`（分支 result 和） |
| `store` 语义 | — | 记录在链中、分支执行完后逐分支应用（同位置后执行分支覆盖前值）；`execute` 自身 result = 各分支 result 之和（任何分支/store 失败则 0）；`store` 必须后接最终 `run`（store without run 明确报不支持，不写任何值） |
| 自测 | 578/578 | **610/610**（+32：align 错误、store 解析错误、score result/success/失败 0、storage int×scale/double×0.5/byte success/nested long/byte 越界/非法路径、cleanup） |
| command_probe | 650 | **704/704**（+54：align xyz/y/xz 经嵌套 `if block ~ ~ ~` 验证 + 非法 axes；score result 7/success 1/失败 0/嵌套 execute 9 与失败 0/`@a` 多目标/fill=2；storage int 5、×3=12、double=3.0d、success byte=1b、nested `{x:6L}`、byte 越界 200 拒绝；bossbar value 30/max 50/value 保持 30/success 1/missing；未知 objective、无 run、block/entity 不支持、非法 type/scale/mode/target） |
| 回归 | r217 33/33；heavy r218 13/13 | **r219 32/33**（仅 `worldgen` 155/158：`/locate biome desert` 1.024s tick 卡顿触发 bridge 1s 超时 `NOT EXECUTED`；单跑 worldgen **160/160 PASS** 复验，见 §4.2）→ **r221 33/33 PASS**（`13:25:56–13:44:27`；worldgen 160/160、command 704、selftest 610、harvest 61/61、container 71/71）；**heavy r222 13/13 首跑全绿**（`13:44:35–14:14:54`，`failed=[]`，无重试；13/13 data/loot/place/fillbiome/重启持久化全真；graveyard `drops=[1114,1549]`）；**纯 Java 改动，原生零改动**（复用 B4-120 host.exe） |

**诚实边界**：
1. **`store` 必须后接 `run`**：`execute store ... if <condition>`（以条件输出作为最终输出值的 store）不支持 → 明确报 `execute store requires a final run <command> in this runtime`，不写任何值；`store` 之前的条件仍正常过滤分支。
2. **`store block` / `store entity` 明确不支持**：`store block` 报 `execute store block is not supported by this runtime (block-entity NBT writes are limited to container Items via /data ... block)`；`store entity` 对玩家报 `Unable to modify player data`（玩家 NBT 只读；命令层实体仅玩家）。
3. **结果值建模范围**：`/fill`/`/clone`/`/random`/`/scoreboard players get`/嵌套 `execute` 报告精确 result；其余命令（`/setblock`、`/give`、`/item`、`/loot`、`/data`、`/locate`、`/function` 等）使用 vanilla `SINGLE_SUCCESS` 默认（成功=1/失败=0）；`/function` 的 void / `return <value>` 输出值未建模（默认 1/0）；失败命令一律 result=0、success=0。
4. **storage 数值转换**：`byte/short/int/long` = `floor(result × scale)`，越界明确报错（不静默回绕/截断；与 vanilla 溢出细节的差异是诚实边界）；`float/double` = `(float)/(double)(result × scale)`；`scale` 为任意可解析 double；路径语义同 `Snbt` 写入（中间 compound 自动创建、列表下标必须存在、`[]` 写入拒绝）；不写 player NBT。
5. **score**：仅玩家选择器（`@s/@a/@p/名字...`）与字面记分持有者；`@e` 等非玩家实体不在命令层；objective 必须先存在；写入走既有 `McScoreboard` 真实包；同分支多目标（如 `@a`）全部写同一值。
6. **bossbar**：`value` 夹到 `[0, max]`；`max` 取 `max(1, value)` 且旧 value 夹到新 max（store max 时旧值保留）；缺失 bossbar 报 `No bossbar exists with id '<id>'`；不创建 bossbar。
7. **`align`**：需要位置源（玩家/`positioned`/`as`/`at` 后的上下文）；`||` 不改变锚点、朝向、维度；`positioned` 之后 `align` 的取整作用于当前坐标；未支持 `positioned over <heightmap>`/`in/on/summon/if predicate/slots/stopwatch` 仍明确报错。
8. **execute 自身 result**：分支 result 之和（`execute as @a run random value 3` 的 result = 6；某分支失败则 result=0）；无 store 时也报告（供嵌套 `store ... run execute` 使用）；纯条件结尾的 execute（无 run）仍按既有 `Condition failed` 报错路径、result=0。

## 1. 实现

### 1.1 命令输出值通道

- **新增 `java/rt/src/com/mcchajian/rt/command/CommandResults.java`**：
  - ThreadLocal 栈（每层 `CommandRegistry.dispatch` 一帧，`int[1]` 存显式 report，-1=未报告）；`begin()`/`end(success)`：弹出帧 → 显式值或 `success?1:0` → 写入 `LAST`；`report(int)` 写当前帧；`last()`/`lastOrDefault(success)` 供 `ExecuteCommand` 读取内层命令输出。
- **`CommandRegistry.dispatch`**：包裹 `CommandResults.begin()` / `finally { CommandResults.end(ok) }`；嵌套 `execute run`、`/function`、`/execute store ... run` 均经此入口，内层结果不污染外层帧。
- 显式 report：`FillCommand`（`filled` 方块数）、`CloneCommand`（`cloned`，仅 `cloned>0` 且返回 true 时）、`RandomCommand`（`result` 随机值）、`ScoreboardCommand` players get（`score.getScore()`；未设置时 0）、`ExecuteCommand.dispatchAll`（分支 result 之和，失败=0）。

### 1.2 `ExecuteCommand`

- `KEYWORDS` 增 `align`、`store`；javadoc 更新（支持清单/边界）。
- `align`：校验 axes（非空、长度 ≤3、仅 `x/y/z` 且不重复；否则 `Invalid axes: <raw> (expected a non-repeating combination of x, y, z)`）；`requirePlayerContexts`（console 无位置 → `execute align requires a player executor ...`）；对每 ctx `currentLocation` clone 后 `Math.floor` 指定轴，保留 `base/anchoredEyes/dimension`。
- `store`：`parseStore(args, idx)` 解析 `(result|success)` + 目标：
  - `score <targets> <objective>`；
  - `bossbar <id> (value|max)`；
  - `storage <id> <path> <type> <scale>`（解析 path → `Snbt.parsePath`，type 六选一，scale `parseDouble`）；
  - `block <x> <y> <z> <path> <type> <scale>`（完整解析，apply 时明确报不支持）；
  - `entity <target> <path> <type> <scale>`（完整解析，apply 时 `Unable to modify player data`）；
  - 非法 mode/target/type/scale/路径/坐标均明确报错（`Unknown store mode/target`, `Invalid store type/scale`, `Invalid NBT path: ...`）。
  - 解析后存入 `stores` 列表；`run` 把 `stores` 传给 `dispatchAll`；链结束仍有 store → `execute store requires a final run <command> ...`。
- `dispatchAll(sender, contexts, commandLine, stores)`：
  - `contexts == null`（单分支）：`dispatch` → `ok`；`result = ok ? max(0, CommandResults.lastOrDefault(true)) : 0`；应用各 store（`applyStore(sender, spec, ok, result)`）；失败 store 发错误并把分支判失败；`CommandResults.report(ok && storeOk ? result : 0)`；返回 `ok && storeOk`。
  - 多分支：逐 ctx 执行（含 `in` 维度分支）；每分支取 `ok`/`branchResult`（tp 维度分支 result=1/0）；`summed += branchResult`；有 store 时逐 store 以 `ctx.base` 为选择器解析者应用；任何分支/store 失败 → `failed=true`；最后 `CommandResults.report(failed ? 0 : summed)`；返回 `handled && !failed`（保持既有）。
- `applyStore`：按 `success ? successValue : resultValue`（result 模式取命令 result，成功分支；失败分支两值均 0）写目标：
  - **score** → `ScoreboardCommand.storeScore(resolver, targets, objective, value)`；
  - **bossbar** → `BossBarCommand.storeBossBar(id, isMax, value)`；
  - **storage** → `CommandStorage.normalizeId` → `storageNumericTag(type, value, scale)` → `CommandStorage.open(id)` → `DataCommand.setAt(root, pathNodes, tag, pathRaw)` → `CommandStorage.save(id)`；
  - **block/entity** → 明确错误文本（见 §0 边界）。
- `storageNumericTag`：`scaled = value * scale`；byte/short/int/long：`(long)Math.floor(scaled)` + 范围校验（越界抛 `Scaled value <d> is out of range for type <t> (...)`）；float/double：`(float)scaled` / `scaled`。

### 1.3 其他

- `ScoreboardCommand`：新增包内 `storeScore(resolver, targetsToken, objectiveName, value)`（选择器解析/字面持有者/真实 `Objective.getScore(entry).setScore`；不发送聊天，返回错误文本或 null）；`players get` 报告分数 result。
- `BossBarCommand`：新增包内 `storeBossBar(idToken, max, value)`（`parseKey`/`BossRegistry`/`McKeyedBossBar`；value 夹 `[0,max]`；max 取 `max(1, value)` 且旧值夹到新 max；`MAX_BY_KEY`/`bar.setProgress` 真实更新）。
- `DataCommand.setAt` 改包内可见（供 store storage 复用路径写入）。
- 无原生/协议层改动。

## 2. 验证

### 2.1 自测（`12:59`）
- `CommandExecutionSelfTest`：**610/610 PASS**（旧 578；+32）：`execute.align` 非法 axes/非法字符/缺参/无玩家位置；store 非法 mode/target/type/scale/block/entity/无 run；score result 7→readback 7、success→1、失败命令 result/success→0、cleanup；storage `a int ×3=12`、`b double ×0.5=3.0d`、`ok byte success=1b`、`nested.x long ×2=6L`、byte 越界 200.0 拒绝、非法路径 `a[` 拒绝；`r141:store` 在自测临时存储目录中运行（不污染仓库）。

### 2.2 命令运行时（`command_probe.py`，真实 host + 协议；`13:04`）
- **704/704 PASS**（旧 650；+54）：
  - **align**：`/setblock 2 -59 3 minecraft:glass`；`execute positioned 2.7 -58.3 3.9 align xyz run execute if block ~ ~ ~ minecraft:glass run say r140-align-xyz` → `r140-align-xyz`；`align y`（2,-58.3,3 → 2,-59,3）同样命中；`/setblock 2 -58 3 glass` 后 `align xz` 命中 `r140-align-xz`；`align xx`/`align q`/`align` 明确报错。
  - **score**：objective `storeres`；`store result ... run random value 7` → ProbeA=7；`store success ... run random value 7` → ProbeB=1；失败命令 `setblock ... minecraft:notablock` → ProbeA=0；嵌套成功 `store result ... run execute if block 20 100 24 minecraft:chest run random value 9` → ProbeA=9；嵌套失败 `store success ProbeB ... run execute if block ... bedrock run say` → `Condition failed`、ProbeB=0；`@a` 多目标 → ProbeA=ProbeB=3；`/fill` → ProbeA=2（`Successfully filled 2 block(s)`）。
  - **storage**：`a int 1 ×5`→`5`；`b int 3 ×4`→`12`；`c double 0.5 ×6`→`3.0d`；`ok byte` success→`1b`；`nested.x long 2 ×3`→`{x:6L}`；byte 越界 `×100 ×2=200.0` → 明确错误。
  - **bossbar**：`/bossbar add r140:bar Store Bar`；`store result ... value` 30 → `value = 30`；`store result ... max` 50 → `max = 50` 且 `value = 30`；`store success ... value` → `value = 1`；`r140:nope` → `No bossbar exists with id 'r140:nope'`。
  - **错误**：未知 objective、无 run、block/entity 不支持、非法 type/scale/mode/target；cleanup objectives/bossbar。

### 2.3 调试记录
- 首跑 704 项中 6 项失败，均为可解释点：
  1. `setblock ~ ~ ~` 不支持相对坐标（`Invalid coordinate: ~`）→ align 验证改为 `/setblock` 绝对放置 + 嵌套 `execute if block ~ ~ ~`（`if block` 支持相对坐标且验证 align 后的整数坐标）；
  2. `setblock` 未知方块文案实际为 `Unknown block type 'minecraft:notablock'`（自动补命名空间）→ 修正断言；
  3. 嵌套 `execute` 的 result 恒为 1：`dispatchAll` 初始只在 `hasStores` 时报告 result，内层 `execute` 未报告 → 改为**所有路径**都报告（单分支/多分支/维度分支；失败=0），嵌套结果 9 正确。
- 修正后 704/704；运行时行为一次通过。

## 3. 改动文件

- 新增 `java/rt/src/com/mcchajian/rt/command/CommandResults.java`
- `java/rt/src/com/mcchajian/rt/command/CommandRegistry.java`（dispatch 帧）
- `java/rt/src/com/mcchajian/rt/command/builtin/ExecuteCommand.java`（align/store/输出值/边界）
- `java/rt/src/com/mcchajian/rt/command/builtin/ScoreboardCommand.java`（storeScore + get 报告）
- `java/rt/src/com/mcchajian/rt/command/builtin/BossBarCommand.java`（storeBossBar）
- `java/rt/src/com/mcchajian/rt/command/builtin/FillCommand.java` / `CloneCommand.java` / `RandomCommand.java`（结果报告）
- `java/rt/src/com/mcchajian/rt/command/builtin/DataCommand.java`（`setAt` 包内可见，无行为变化）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+32）
- `tools/server-bench/command_probe.py`（+54 `execute.align.*`/`execute.store.*`）
- 本审计、最终报告
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 原生零改动（复用 B4-120 `mcchajian_host.exe`，`11:59` 构建）；`heavy_join_probe.py` 无改动。

## 4. 回归

- **runner r219（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r220**：见 §4.1。
- 部署：本轮仅 Java 变化；B4-120 原生二进制（`11:59` host.exe）仍在 `build/lite-host/heavy-r5/final/`，未变。

### 4.1 重型 `--all`（round 141）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-121 为纯 Java 命令层改动；B4-120 原生 host.exe `11:59` 仍在 `build/lite-host/heavy-r5/final/` 未变；`13:44:35–14:14:54`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r222-evidence/join-r222-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：artifacts 128.0s、big-globe 240.5s（`forest_ok/pyramid_ok` true）、cc-tweaked 113.8s、decocraft 137.7s、farmers-delight 113.2s、fish-of-thieves 232.9s（`forest_ok/pyramid_ok` true）、friends-and-foes 126.7s、magic-vibe 111.2s、prefab 111.4s、roadweaver 116.1s（wire_only）、roguelikedungeons 113.6s、streams-reflowing 110.0s（wire_only）、the-graveyard-fabric 162.2s（`dropped_item_ids=[1114,1549]`，`loot_retry=None`）；均 `root_init=True join=True`。
- 既有重型行为零回归：全部 `server.data_command`（含 `(4,100,4)` chest `Items` 写回）、`server.loot_command`、`server.fillbiome_command`、`server.place_command`、`server.fillbiome_persist` 通过；模组命令/方块/掉落（doTileDrops 默认 true）与 `tick_control`/`perf_report`/`jfr_recording` 均 PASS。

### 4.2 runner r219（低负载）与 r221 干净重跑

- **r219（`13:04:41–13:24:08`，32/33 PASS）**：A 22 全 PASS、B 9 全 PASS（selftest **610/610**、command **704/704**、container 71/71、harvest 61/61、mob 16/16、dimension 14、func-op 45、func-nonop 36、crafting 15）、C screen-heavy PASS；**唯一失败 worldgen 155/158**：
  - `locate.desert_hybrid_coords_match` / `locate.absent_biome_not_found_within_1024` / `locate.run`（`ConnectionAbortedError 10053`）。host.log 铁证：`/locate biome desert -> NOT EXECUTED: Java executeFromNetwork 返回 null（tick 线程未运行/超时/队列满：命令未执行）(channel_ns=1024365100)` —— locate 混合搜索在该次运行中 tick 线程耗时 1.024s，略超 bridge 对命令的 1s 等待上限（前一条 `locate biome jungle` 146ms；命令本身随后正常执行，host `G1-OK` 干净退出、无 crash marker）。属 locate 时序抖动，非 round 141 逻辑（纯 Java 命令结果通道不参与 locate 搜索；其余 32 项全绿）。
  - 复验：单独重跑 `python -B -X utf8 tools/server-bench/worldgen_probe.py --out build/rel-r219/worldgen-retry`（`13:25:17–13:25:42`）→ **160/160 PASS，0 failure**；证据 `r219-evidence/worldgen-r219-retry.log`。
- **r221（干净全量重跑）**：`13:25:56–13:44:27`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**（worldgen **160/160** 正常；其余指标见 §4.3）。证据：`r221-evidence/`、`r219-evidence/`（r219 抖动现场 + worldgen 单跑复验）。


### 4.3 runner r221（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r221 --log build/tmp/lead17/rel-r221`（`13:25:56–13:44:27`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS（0 failure）、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **610/610**、rel-crafting 15、rel-container 71/71、rel-command **704/704**（含 54 项 `execute.align.*`/`execute.store.*` + 28 项 `data.block.write.*` + 35 项 `loot.insert.*` + 16 项 `execute.if.items.*` + 8 项 `execute.if.loaded.*` + 15 项 `execute.if.data.*`）、rel-func-op 45、rel-func-nonop 36、rel-harvest **61/61**、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 680**。
- 证据：`build/tmp/lead17/r221-evidence/`（`runrel-full-r221.log`、`rel-r221/` 日志、`rel-r221-results/`、`command-probe-704.log`、`selftest-r219c.log`）。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `f8f6b9c` B4-120）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① `keepInventory`（需先实现玩家死亡掉落/经验模型，较大）；② `/locate structure`（抽取 worldgen 结构选址）；③ `/place feature`；④ `/execute store ... if <cond>`（条件输出存储）/ `store block`（容器 Items 数值路径）；⑤ 容器长尾（砂轮/织布机/制图台/信标/末影箱/合成器）；⑥ `/execute in` 真实跨维度语义与 `on/summon`；⑦ 运行期 gamerule 持久化到 level.dat。
