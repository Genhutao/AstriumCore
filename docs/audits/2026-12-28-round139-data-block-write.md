# round 139：`/data merge|modify|remove block` 容器 `Items` 写回（快照 → 现有 Snbt 操作 → 校验 → native 槽位 diff 写入）

- 日期：2026-12-29 10:00–11:05 +08:00
- 目标：objective 第 1 项（剩余原版命令 / `/data` 写入）。基线（`1b78107` B4-118）：`/data get block` 容器只读（round 134），`merge/modify/remove block` 明确报 `Block-entity NBT writes are not implemented ...`，`modify ... from block` 不支持。本轮复用 round 134 的容器快照（`readBlockNbt`）、既有 `Snbt` merge/remove/modify 路径/操作引擎（`Snbt.remove`/`setAt`/`append/prepend/insert`）与 round 138 的真实槽位写入（`worldContainerSetSlot` → `mc_container_set_slot`），实现容器 `Items` 的受控读-改-写。
- 分支/提交：`protocol-393-play-verifier`（父提交 `1b78107` B4-118；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 139。

## 0. 结论（先看）

| 项 | 基线（`1b78107` B4-118） | **本轮（B4-119）** |
| --- | --- | --- |
| `/data merge block <pos> <nbt>` | 明确未实现 | **真实写入**：读容器快照 → `mergeCompound` → 校验仅改 `Items` → 槽位 diff 写回 native → `Modified block data of x, y, z`（未变化 → `Nothing changed...`） |
| `/data modify block <pos> <path> <op> <source...>` | 明确未实现 | **真实写入**：`set/merge/append/prepend/insert` 全部复用现有 `Snbt` 实现（含 `value`/`from entity`/`from storage`/`from block <x> <y> <z> [path]`）；写完回读为真实状态 |
| `/data remove block <pos> <path>` | 明确未实现 | **真实写入**：`Snbt.remove` → 槽位 diff 写回；路径不存在 → `Can't get <path>; tag doesn't exist` |
| 写入范围（诚实边界） | — | **仅容器 BE 的 `Items`**：任何非 `Items` 字段（`id`/`x`/`y`/`z`/计时字段/`CustomName` 等）被改动 → 明确报 `Block-entity NBT writes other than Items are not supported by this runtime (cannot change '<key>'; nothing was modified)`，**一个槽都不写**；非容器 BE（告示牌等）→ `has no NBT view...`；普通方块 → `The target block is not a block entity`；未加载区块 → `Failed to read block entity data at ...: chunk not loaded` |
| `Items` 条目约束 | — | 必须恰为 `{Slot,id,count}` 三键（组件/额外 tag 明确不支持）；`Slot` 整数且 0..容器槽数-1、不重复；`id` 字符串（`namespace:path` 小写模式；无命名空间补 `minecraft:`）；`count` 整数 1..64（空槽省略）；任一非法 → 明确报错且不写任何槽 |
| 支持容器 | — | round 134 暴露的 8 类：chest/trapped_chest/barrel/shulker_box（17 色）27 槽、hopper 5、dispenser/dropper 9、furnace 族 3、brewing_stand 4；槽位约束由 native 真实执行（如酿造台非可酿物品写入失败 → 明确报错） |
| 自测 | 572/572 | **576/576**（+4：merge/remove/modify/from-block 无宿主明确报错 + modify 非法路径；旧 merge 占位断言替换） |
| 命令运行时 | command_probe 622 | **command_probe 650/650**（+28 `data.block.write.*`：chest merge→SNBT 回读、modify count/id/append、`from block` 复制、remove `Items[1]`/`Items`、furnace 槽写 + 计时只读、非 Items 字段/坐标字段/计时字段拒绝、缺 count/额外 tag/越界槽/重复槽/Items 非列表/非 BE/告示牌 拒绝） |
| 回归 | r211 33/33；heavy r212 13/13 | **runner r213 33/33 PASS**（`10:07–10:26:27`；worldgen 160/160、command 650、selftest 576、container 71/71、mob 16/16、worldsim PASS、redstone 26、worldtime 24、harvest 44、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469/RSS 660）；**heavy r214 中止**（重型探针旧占位断言 + artifacts 偶发 socket 抖动）→ **r215 11/13**（decocraft/big-globe 两处 mod tick 卡顿导致 bridge 超时“命令未执行”）→ 探针瞬时未执行重试修复 → **r216 13/13 首跑全绿**（`11:13–11:44:27`，`failed=[]`，13/13 data/loot/place/fillbiome/重启持久化全真；graveyard `drops=[1114,1549]` 未触发重试）；原生零改动（纯 Java + 探针；复用 B4-118 native） |

**诚实边界**：① 只写容器 `Items`；其它 NBT 字段（容器名、锁定、战利品表、计时、酿造时间等）**只读**并在任何改动尝试时明确拒绝、不落任何槽；② `Items` 条目限 `Slot/id/count`；物品组件/额外 NBT（药水 payload、附魔、自定义名等）不支持（写回时仅 id+count；读回也仅这些——round 134 既有边界）；③ 写入按槽位 diff 调用 `mc_container_set_slot`；校验在写入前完成，但若 native 写中途失败（如酿造台槽位规则拒绝），已写槽保留并明确报 `Failed to write container slot N ...; K slot(s) were already written`（不谎报全成/全败）；④ 不写计时字段/不触发方块/容器 tick 逻辑（写槽后由真实 tick 决定后续行为；如 hopper 会正常搬运）；⑤ `/data remove` 的 `Items[N]` 按 Snbt 列表语义移除元素（槽号由剩余条目的 `Slot` 字段决定，不重排槽号；读回按槽位升序）；⑥ `modify` 的 `string` 源、`[]` 写路径、内联 `{...}` 过滤路径仍不支持（既有边界）；⑦ 容器外字段/玩家 NBT 仍只读；非容器 BE 无 NBT 视图；⑧ 无 `loot`/`/data` 以外扩展。

## 1. 实现（`DataCommand.java`）

- 常量/导入：`ITEM_ID_PATTERN = [a-z0-9_.-]+:[a-z0-9_./-]+`；`BLOCK_WRITE_FIELD_UNSUPPORTED = "Block-entity NBT writes other than Items are not supported by this runtime"`；`HashSet/LinkedHashMap/Map/Objects/Set/Pattern`。
- 新增 block 写辅助（复用现有 `mergeCompound`/`Snbt.remove`/`setAt`/append/prepend/insert 代码不变）：
  - `snapshotBlock(root)`：由 `id` 得容器类型/槽数（`containerSlotCount`：hopper 5、dispenser/dropper 9、furnace 族 3、brewing 4、chest/储物 27）；记录非 `Items` 字段的 `Snbt.stringify` 指纹；解析当前 `Items` 到 `ids[]/counts[]`（`parseItemsInto`）。
  - `applyBlockItems(t, root, snap)`：比较修改后非 `Items` 字段指纹（发现变化 → 定位首个变化/新增 key → 返回明确拒绝文本，未写任何槽）；用同一 `parseItemsInto` 校验/解析新 `Items`（空/缺失 → 全空）；逐槽 diff，仅对变化的槽调用 `NativeBridge.worldContainerSetSlot(x,y,z,slot,count>0?id:"",count)`（清空传 count=0）；native rc≠0 → 明确报错含槽号、rc、已写槽数。
  - `mergeBlock`：读根 → 快照 → `mergeCompound`（未变化 → `Nothing changed...`）→ `applyBlockItems` → `Modified block data of x, y, z`。
  - `removeBlock`：读根 → 快照 → `Snbt.remove`（0 → `Can't get ...`）→ `applyBlockItems` → 回复。
  - `parseItemsInto` 错误文案：`Block-entity Items must be a list of {Slot,id,count} compounds`；`Block-entity Items entries must contain exactly Slot, id, and count (item components/extra tags are not supported)`；`Invalid slot in block Items: <v> (container has N slots)`；`Duplicate slot in block Items: N`；`Block-entity Items entry id must be a string`；`Invalid item id in block Items: <raw>`；`Invalid count in block Items: <v> (expected 1..64; omit empty slots)`。
- `modify`：
  - `from block <x> <y> <z> [path]` 读源：坐标整数校验（`Invalid block coordinates: expected integer x y z.`）→ `readBlockNbt`（错误沿用统一文案）→ 后续既有可选 `fromPath` 逻辑；
  - 目标根：`entity` 仍 `Unable to modify player data`；`block` → `readBlockNbt` + 快照；`storage` → `storageRoot(true)`；现有 `switch(op)` 原样作用于根；block 目标在操作后 `applyBlockItems` → `Modified block data of x, y, z`；storage 仍 `CommandStorage.save` + `Modified storage <id>`。
- 类 javadoc/`明确不支持` 更新；`BLOCK_UNSUPPORTED` 移除（不再有“block 一律不支持”的占位）。

## 2. 验证

### 2.1 自测（独立 JVM，无 native；`10:03`）
- `CommandExecutionSelfTest`：**576/576 PASS**（旧 572；+4）：`data.block merge no-host explicit`（`/data merge block 0 100 0 {a:1}` → `Block-entity NBT data source unavailable`）、`data.block remove no-host explicit`、`data.block modify no-host explicit`、`data.block modify from-block no-host explicit`、`data.block modify invalid path explicit`（`bad[` → `Invalid NBT path:`）；旧 `data.block merge explicit unsupported` 断言移除；`data.block get no-host` 等保留。

### 2.2 命令运行时（`command_probe.py`，真实 host + 真实容器槽位；`10:05:47–10:07:02`）
- **650/650 PASS**（旧 622；+28 `data.block.write.*`）：
  - chest `(20,100,30)`：`/data merge block 20 100 30 {Items:[{Slot:0b,id:"minecraft:stone",count:5},{Slot:2b,id:"minecraft:oak_log",count:3}]}` → `Modified block data of 20, 100, 30`；`/data get block 20 100 30 Items` → 精确两槽 SNBT；
  - `/data modify block 20 100 30 Items[0].count set value 7` → 回读 `{Slot:0b,id:"minecraft:stone",count:7}`；
  - `/data modify block 20 100 30 Items append value {Slot:4b,id:"minecraft:bread",count:2}` → `Items[2]` 回读 bread×2；
  - `/data modify block 20 100 30 Items[0].id set value "minecraft:dirt"` → 回读 `{Slot:0b,id:"minecraft:dirt",count:7}`；
  - `/data modify block 20 100 30 Items set from block 20 100 24 Items`（从 chest 24 复制 conduit+`pumpkin_seeds`×4）→ `Items` 回读精确两槽且原 slot2/slot4 被清空；
  - `/data remove block 20 100 30 Items[1]` → 回读 `[{Slot:0b,id:"minecraft:conduit",count:1}]`；
  - `/data remove block 20 100 30 Items` → 回读 `{id:"minecraft:chest",x:20,y:100,z:30,Items:[]}`；
  - furnace `(20,100,31)`：`{Items:[{Slot:1b,id:"minecraft:coal",count:2}]}` 写入 → 回读 coal×2（计时字段不变）；
  - 拒绝（均不落盘）：`{CustomName:"x"}`（非 Items 新键）、`x set value 99`（坐标字段，`cannot change 'x'`）、`{BurnTime:100}`（计时字段，`cannot change 'BurnTime'`）；缺 count、额外 `tag:{}`、`Slot:99b`、重复 `Slot:0b`、`Items:5`、stone 非 BE、`oak_sign` 无 NBT 视图。

### 2.3 调试记录
- 首跑 650 项中 3 项失败均为断言滞后/截断：旧 `data.block.write read-only` 仍断言 round 134 的 `Block-entity NBT writes are not implemented`（现为 `writes other than Items are not supported`）；`coord_field_rejected`/`timer_rejected` 期望串漏了 `by this runtime`。修正断言后 650/650；运行时行为一次通过。
- 重型探针：首轮 r214 因 `server.data_command` 仍断言旧 `Block-entity NBT writes are not implemented` 失败（已改为真实 chest 写入/回读 + 拒绝路径 10 项）；r215 两处为 mod tick 卡顿导致的 bridge 超时“命令未执行”（见 §4.1），扩展 `run_cmd` 仅在瞬时未执行/空回复时重试（不重试真实回复）后 r216 验证。

## 3. 改动文件

- `java/rt/src/com/mcchajian/rt/command/builtin/DataCommand.java`（block 写回辅助 + merge/remove/modify 接线 + `from block` + javadoc）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+4 净增）
- `tools/server-bench/command_probe.py`（+28 `data.block.write.*`）
- 本审计、最终报告
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 原生零改动（复用 B4-118 `worldContainerSetSlot`）；`heavy_join_probe.py` 更新：`server.data_command`（旧 `block_merge_readonly` 占位断言 → `block_merge_non_container_honest` + 真实 chest 写/改/拒绝/删/回读 8 项新检查）与 `run_cmd` 瞬时“命令未执行”重试（见 §4.1/§4.2）。

## 4. 回归

- **runner r213（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r214**：见 §4.1。
- 部署：本轮仅 Java 变化；B4-118 原生二进制（`09:01` host.exe）仍在 `build/lite-host/heavy-r5/final/`，未变。

### 4.1 重型 `--all`（round 139）

- **r214（中止，10:28–10:40）**：首次全量运行中，`cc-tweaked/artifacts/farmers-delight/magic-vibe/graveyard` 均在 `server.data_command` 失败——重型探针仍断言 round 134 的旧占位文案 `Block-entity NBT writes are not implemented`（`/data merge block 0 100 0 {a:1}`）；`artifacts` 同时在后续 tick 阶段出现一次 `OSError(10038)` 偶发 socket 抖动（host.log 仍在正常 tick、无 crash marker、无 `crash_markers`）。故中止 r214：更新重型探针 `server.data_command`（保留 `(0,100,0)` 空位诚实判定 + 在 `(4,100,4)` 放真实 chest 做 merge/modify count/非 Items 拒绝/remove 写回 + `/data get block` 回读 8 项新检查），先单独跑 `--slug artifacts` 复验（`10:38:49–10:40:58`，**failed=[]、error=None**，10 项 block 写检查全 PASS，证明该 OSError 不可复现）。
- **r215（11/13，10:41–11:12:55）**：`artifacts 127.3s / cc-tweaked 114.4s / farmers-delight 115.2s / magic-vibe 110.8s / graveyard 167.7s / streams-reflowing 110.6s / prefab 114.2s / friends-and-foes 129.0s / roadweaver 121.2s / roguelikedungeons 117.5s / fish-of-thieves 240.8s` 全绿（含全部 `server.data_command` 新 block 写检查、`server.loot_command`、`fillbiome`/重启持久化）。2 个失败，均为 **mod 世界生成导致 tick 线程卡顿超过 bridge 等待上限、命令未执行**（host.log 铁证，非逻辑回归）：
  - `decocraft`：`server.fillbiome_command` 的 `relative_reply`/`relative_cell_jungle` 失败；host.log：`/fillbiome ~ ~ ~ ~ ~ ~ minecraft:jungle -> NOT EXECUTED: Java executeFromNetwork 返回 null（tick 线程未运行/超时/队列满：命令未执行） (channel_ns=7008953200)`（7.0s bridge 超时；随后命令 4ms 正常）。探针 `run_cmd(timeout=6.0)` 在 6.0s 提前返回空回复，未等到 7.0s 的 NOT EXECUTED 标记。
  - `big-globe`：`server.place_command` 的 `jigsaw_structure.struct_child_stones` 失败；host.log：jigsaw 子块检查 `/execute if block 41 100 17 minecraft:stone run say r37-sa-s1 -> NOT EXECUTED ... (channel_ns=101276850)`（10.1s bridge 超时；随后正常）。
- **探针修复（round 139）**：`heavy_join_probe.py` 的 `run_cmd` 瞬时未执行重试从仅 `命令未执行（命令通道失败）` 扩展为 `命令未执行`/`NOT EXECUTED` 标记，或期望文本命令得到空回复（短 timeout 早于 bridge 7–10s 超时标记返回）；最多 3 次尝试（retries=2），真实回复绝不重试，attempts 记录在返回 dict。该修复只影响探针重试，不改运行时/不伪造回复。
- **r216（13/13 首跑全绿，11:13:39–11:44:27，exit 0）**：`artifacts 128.1s、big-globe 245.7s、cc-tweaked 116.8s、decocraft 135.9s、farmers-delight 116.7s、fish-of-thieves 233.7s、friends-and-foes 134.7s、magic-vibe 113.3s、prefab 109.8s、roadweaver 117.2s、roguelikedungeons 115.0s、streams-reflowing 115.3s、the-graveyard-fabric 163.7s`；**`failed=[]`，无重试**（`retry=None`；`decocraft`/`big-globe` 在本轮一次通过，重试仅在真出现瞬时未执行时生效）。全部 slug：`root_init=True join=True`、`server.data_command` 全真（含 `(4,100,4)` chest `Items` 写入/计数修改/非 Items 拒绝/删除/回读 10 项）、`server.loot_command` 全真、`server.fillbiome_command` 与 `server_place_command` 全真、`server.fillbiome_persist` 全真；big-globe/decocraft/fish `forest_ok/pyramid_ok` 均 true；graveyard `dropped_item_ids=[1114,1549]`、`loot_retry=None`；`tick_control`/`perf_report`/`jfr_recording` 均 PASS。证据：`build/tmp/lead17/r216-evidence/join-r216-final.log`、`slugs/<slug>.json`；诊断留档 `r214-evidence/`（旧断言 + OSError 抖动、artifacts 单跑复验）、`r215-evidence/`（两处 tick 卡顿 `NOT EXECUTED` host.log 摘录）。

### 4.2 runner r213（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r213 --log build/tmp/lead17/rel-r213`（`10:07–10:26:27`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS（0 failure）、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **576/576**、rel-crafting 15、rel-container 71/71、rel-command **650/650**（含 28 项 `data.block.write.*` + 35 项 `loot.insert.*` + 16 项 `execute.if.items.*` + 8 项 `execute.if.loaded.*` + 15 项 `execute.if.data.*`）、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 660**。
- 证据：`build/tmp/lead17/r213-evidence/`（`runrel-full-r213.log`、`rel-r213/` 日志、`rel-r213-results/`、`selftest-r213a.log`）。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `1b78107` B4-118）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① `/locate structure`（需要从 worldgen 结构选址抽出扫描，中大型）；② 容器长尾（砂轮/织布机/制图台/信标/末影箱/合成器）；③ `keepInventory`（需死亡掉落/经验模型）；④ `/place feature`；⑤ 更新最终差距报告（`/data` 容器 Items 写入闭合，剩余非容器 BE/组件字段）。
