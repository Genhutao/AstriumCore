# round 137：`/execute if items entity|block` 真实背包/容器槽位 + 物品谓词（`*` / 物品 id / `#物品标签`）

- 日期：2026-12-29 07:58–09:05 +08:00
- 目标：objective 第 1 项（剩余原版命令 / `/execute` 条件）。round 136 后 `if` 已支持 `block|blocks|score|entity|biome|dimension|loaded|function|data`，剩余 `if items`/`if predicate`；本轮补齐 `if items entity <targets> <slot> <item_predicate>` 与 `if items block <pos> <slot> <item_predicate>`，复用 `/item` 的真实背包槽位读取、`NativeBridge.itemTagContains`（真实 item tag 表）与 round 134 的容器 BE 只读快照。
- 分支/提交：`protocol-393-play-verifier`（父提交 `6cf0f67` B4-116；只推该分支；`FabricApiClassLoader.java` 既有脏文件不暂存）。
- 轮次：goal round 137。

## 0. 结论（先看）

| 项 | 基线（`6cf0f67` B4-116） | **本轮（B4-117）** |
| --- | --- | --- |
| `if items` | 不支持（`Unsupported execute condition: items`） | **真实支持**：`if|unless items entity <targets> <slot> <item_predicate>`（任一目标玩家该槽位匹配即真；空槽/无目标 → 假）与 `if|unless items block <x> <y> <z> <slot> <item_predicate>`（容器 BE 槽位匹配即真；非 BE 方块 → 假；非容器 BE → 明确报错） |
| 槽位 | — | **实体**：`weapon.mainhand`/`weapon.offhand`/`armor.head|chest|legs|feet`、`mainhand/offhand/head/chest/legs/feet/hotbar.N/inventory.N/0..40`、`container.0..35`（`ItemCommand.parseSlot` 扩展为共享解析器，`/item` 同时获得 vanilla 别名支持）；**方块**：`container.N` 或裸 `0..53` |
| 物品谓词 | — | `*`（任意非空物品）；物品 id（`minecraft:oak_log` 或 `oak_log`，`Material.matchMaterial` 校验，未知 → `Unknown item: ...`）；`#物品标签`（`#minecraft:logs` / `#logs`，真实 `NativeBridge.itemTagContains` 198+ 标签表）；**组件/数量谓词（`[...]`/`{...}`）明确不支持**并报 `if items: item predicate components/count are not supported ...` |
| 方块数据源 | — | 复用 round 134 `DataCommand.readBlockNbt` → `{Items:[{Slot:Nb,id:"...",count:N}]}` 快照；按 `Slot` 精确匹配；未知/空槽 → 假 |
| 错误 | — | 缺参 usage（entity/block/items 各自）；未知槽位 → `Unknown item slot: ...`；未知物品 → `Unknown item: ...`；未知 source → `Unsupported execute items source: ... (supported: block, entity)`；标签查询不可用（无宿主）→ 明确报错；实体背包不可用 → 明确报错 |
| tab | `if` 条件表无 `items` | `if`/`unless` 加 `items`；`if items ` → `block`、`entity` |
| 自测 | 561/561 | **569/569**（+8：空目标 → 条件失败、entity usage、未知槽位、未知物品、组件不支持、block 需位置、block usage、未知 source） |
| 命令运行时 | command_probe 571 | **command_probe 587/587**（+16：真实背包 oak_log `weapon.mainhand` 精确/`#minecraft:logs`/`*` 命中；错误物品/错误标签 → 条件失败；`@a` 任一命中；offhand bread 命中；清空主手后 `*` 假 / `unless` 真；无目标假；未知槽位/物品；组件不支持） |
| 容器运行时 | container_round2_probe 68 | **71/71 PASS**（+3：真实 hopper `container.2 minecraft:stone` 命中；hopper 空 `container.0` → 条件失败；真实 chest `container.0 minecraft:stone` 命中） |
| 回归 | r207 33/33；heavy r208 13/13 | **runner r209 33/33 PASS**（`08:07–08:25:01`；worldgen 160/160、command 587、selftest 569、container 71/71、mob 16/16、worldsim PASS、redstone 26、worldtime 24、harvest 44、managed-early 9、dimension 14、end-portal 17、screen 19/19 95/95 469/RSS 676）；**heavy r210 13/13 首跑全绿**（`08:25–08:54:46`，B4-117 命令层 + B4-116 原生二进制，`failed=[]`；graveyard `drops=[1114]`；fillbiome/重启持久化全真）；**原生零改动**（纯 Java 命令层 + 探针） |

**诚实边界**：① 实体仅在线玩家（`CommandSupport.playerTargets`），任一目标命中即真；非玩家实体/多选中的非玩家不支持；② 槽位：不支持 `player.cursor`、`player.crafting.N`、`horse.*`、`villager.*`、`enderchest.*` 等（无对应状态模型）；`container.0..35` 映射到玩家本地槽 0..35（热键 0-8 + 主背包 9-35）；③ 物品谓词不支持组件/数量（`minecraft:stone[count=1]` 等直接明确报错）；`#tag` 未做标签存在性校验（未知标签 `itemTagContains` 返回 0 → 恒假）；④ `if items block` 仅容器 BE（非容器 BE 明确报错、普通方块 → 假）；读取的容器物品仅 `Slot/id/count`（round 134 快照无额外 NBT 载荷），谓词按 id/tag 匹配；槽位越界（>容器槽数）→ 视为空 → 假；⑤ `if predicate`、`execute store/align/in/on/summon` 仍未支持；⑥ 物品 id → `Material.matchMaterial`（vanilla 物品；模组物品无 Bukkit Material 常量时无法用 id 谓词，`*` 仍可匹配非空槽）。

## 1. 实现

### 1.1 `ItemCommand.java`（共享槽位解析）

- `parseSlot(String)` 与 `getSlot(Player,int)` 由 `private` 放宽为包内可见（`ExecuteCommand` 同包复用，不复制槽位逻辑）。
- `parseSlot` 新增 vanilla `SlotArgument` 别名：`weapon.mainhand`→-1、`weapon.offhand`→40、`armor.head`→39、`armor.chest`→38、`armor.legs`→37、`armor.feet`→36、`container.N`（N 0..35）→ 本地槽 N；既有 `mainhand/offhand/head/chest/legs/feet/hotbar.N/inventory.N/0..40` 保持不变。`/item` 同时因此支持这些 vanilla 别名（未改其错误文案/其余行为）。

### 1.2 `ExecuteCommand.java`

- 导入 `Material`、`ItemStack`；类注释补 `items` 条件与边界。
- `parseCondition` 新增 `case "items"`：
  - `block <x> <y> <z> <slot> <predicate>`：
    - `parseContainerSlot`：`container.N` 或裸 `0..53`，否则 `Unknown item slot: ... (expected container.N or 0..53 for if items block)`；
    - `requireLocation` + `resolvePosition`（绝对/`~`/`^`）；`DataCommand.readBlockNbt` 读容器快照；非 BE → 假；非容器 BE/读失败 → `if items block: ...` 报错；
    - 遍历 `Items` 列表，`Snbt.numericValue(Slot).intValue() == slot` 的条目取 `id` → `ItemPredicateSpec.matches(normalizeItemId(id))`。
  - `entity <targets> <slot> <predicate>`：
    - `ItemCommand.parseSlot(slotToken)`（null → 带别名列表的 `Unknown item slot:`）；`CommandSupport.playerTargets(resolver, token)`（`as` 上下文优先）；对每个目标用 `ItemCommand.getSlot(target, slotIndex)`，空槽（null / `Material.AIR`）跳过；命中任一 → 真；无目标/无命中 → 假。
  - 物品谓词 `ItemPredicateSpec`：`*` → 任意非空；物品 id → `Material.matchMaterial`（剥 `minecraft:` 前缀）→ 归一化 id 精确比较；`#tag` → 剥 `#`、补 `minecraft:` → `NativeBridge.itemTagContains(itemId, tagId) > 0`（不可用 → `ConditionError`）；含 `[`/`]`/`{` → 明确不支持。
- `tabComplete`：`if`/`unless` 条件表加 `items`；`previous == "items"` → `List.of("block", "entity")`。

## 2. 验证

### 2.1 自测（独立 JVM，无 native；`08:01`）
- `CommandExecutionSelfTest`：**569/569 PASS**（旧 561；+8）：
  - `execute.if items entity empty target -> condition failed`（`Nobody` → `Condition failed: if items entity Nobody weapon.mainhand minecraft:stone`，不报错）；
  - `execute.if items entity usage`（`/execute if items entity Nobody` → `Usage: if|unless items entity <targets> <slot> <item_predicate>`）；
  - `execute.if items entity unknown slot`（`bogus` → `Unknown item slot: bogus (expected mainhand/offhand/head/chest/legs/feet...`）；
  - `execute.if items entity unknown item`（`notaitem` → `Unknown item: notaitem`）；
  - `execute.if items components unsupported`（`minecraft:stone[count=1]` → `item predicate components/count are not supported`）；
  - `execute.if items block needs position`（`requires a position source`）；
  - `execute.if items block usage`（`Usage: if|unless items block <x> <y> <z> <slot> <item_predicate>`）；
  - `execute.if items unknown source`（`bogus x` → `Unsupported execute items source: bogus (supported: block, entity)`）。

### 2.2 命令运行时（`command_probe.py`，真实 host + 真实背包/物品标签；`08:02:04–08:03:13`）
- **587/587 PASS**（旧 571；+16）：
  - setup：`/item replace entity ProbeA mainhand with oak_log 2` → `Replaced mainhand of ProbeA with 2 oak_log`；
  - `execute.if.items.mainhand_exact`：`entity ProbeA weapon.mainhand minecraft:oak_log` → 内层 `data get entity ProbeA Dimension` 输出 `ProbeA has the following entity data: "minecraft:overworld"`；
  - `.mainhand_logs_tag`：`#minecraft:logs` → 真（真实 item tag 表）；
  - `.mainhand_any`：`*` → 真；
  - `.mainhand_wrong_item`：`minecraft:stone` → `Condition failed: ...`；
  - `.mainhand_wrong_tag`：`#minecraft:planks` → `Condition failed: ...`；
  - `.multi_target_any`：`entity @a weapon.mainhand minecraft:oak_log`（A 有 oak_log、B 主手空）→ 任一命中即真；
  - setup offhand：`/item replace entity ProbeA offhand with bread 3`；`.offhand_hit`：`weapon.offhand minecraft:bread` → 真；
  - `/item clear ProbeA mainhand`；`.empty_any_false`：`weapon.mainhand *` → `Condition failed: ...`；`.unless.items.empty_any_true`：`unless ... *` → 内层执行；
  - `.no_target_false`：`Nobody ... *` → 条件失败；
  - `.unknown_slot`：`bogus` → `Unknown item slot: bogus`；`.unknown_item`：`notaitem` → `Unknown item: notaitem`；`.components_unsupported`：`minecraft:bread[count=1]` → 明确不支持。

### 2.3 容器运行时（`container_round2_probe.py`，真实 host + 真实 hopper/chest 物品；`08:03:19–08:06:40`）
- **71/71 PASS**（旧 68；+3）：
  - `if_items.hopper_slot2_stone`：hopper 槽 2 有 64 石头（经 GUI 真实放入）→ `/execute if items block 0 -59 0 container.2 minecraft:stone run data get block 0 -59 0 x` → 内层输出 `0, -59, 0 has the following block data: 0`；
  - `if_items.hopper_empty_slot0_false`：同 hopper 槽 0 为空 → `Condition failed: if items block 0 -59 0 container.0 minecraft:stone`；
  - `if_items.chest_slot0_stone`：chest 槽 0 有 6 石头（经 GUI 真实放入）→ `/execute if items block 0 -58 0 container.0 minecraft:stone run data get block 0 -58 0 x` → 内层输出 `0, -58, 0 has the following block data: 0`。

### 2.4 调试记录
- 本轮一次通过：Java 构建、自测 569/569、command_probe 587/587、container_round2_probe 71/71；原生零改动。

## 3. 改动文件

- `java/rt/src/com/mcchajian/rt/command/builtin/ItemCommand.java`（parseSlot/getSlot 包内可见 + vanilla 别名）
- `java/rt/src/com/mcchajian/rt/command/builtin/ExecuteCommand.java`（`if items` 条件 + 谓词 + tab + javadoc）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+8）
- `tools/server-bench/command_probe.py`（+16）
- `tools/server-bench/container_round2_probe.py`（+3）
- 本审计、最终报告
- 不暂存 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。

## 4. 回归

- **runner r209（低负载，33 项：A 22 + B 9 + C 2）**：见 §4.2；**heavy `--all` r210**：见 §4.1。
- 部署：本轮仅 Java 变化；原生 B4-116 二进制（`07:06` host.exe）仍在 `build/lite-host/heavy-r5/final/`，未变。

### 4.1 重型 `--all`（round 137）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`08:25–08:54:46`，独立运行无并发，exit 0；本轮原生零改动，B4-116 二进制仍在 `build/lite-host/heavy-r5/final/`）；证据：`build/tmp/lead17/r210-evidence/join-r210-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：cc-tweaked 110.7s、artifacts 124.5s、farmers-delight 111.7s、magic-vibe 108.2s、graveyard 160.5s（`dropped_item_ids=[1114]`，未触发 `loot_retry`）、streams-reflowing 104.7s（wire_only）、prefab 109.8s、friends-and-foes 124.3s、decocraft 130.4s、roadweaver 112.4s（wire_only）、roguelikedungeons 111.2s、big-globe 237.9s（`forest_ok/pyramid_ok` 均 true）、fish-of-thieves 230.0s（`forest_ok/pyramid_ok` 均 true）；均 `root_init=true join=true`。
- 全部 slug 的 `server.fillbiome_command`、`server.data_command`、重启持久化（big-globe/decocraft/fish）保持全真；`tick_control`/`perf_report`/`jfr_recording` 均 PASS。

### 4.2 runner r209（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r209 --log build/tmp/lead17/rel-r209`（`08:07–08:25:01`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17/17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26（红石回归 155）、cprobe-worldsim PASS（0 failure）、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **569/569**、rel-crafting 15、rel-container **71/71**（`if_items.hopper_slot2_stone` / `hopper_empty_slot0_false` / `chest_slot0_stone` 全 PASS）、rel-command **587/587**（含 16 项 `execute.if.items.*` + 8 项 `execute.if.loaded.*` + 15 项 `execute.if.data.*`）、rel-func-op 45、rel-func-nonop 36、rel-harvest 44/44、rel-mob 16/16、rel-dimension 14。
- **C 2**：worldgen **160/160**；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 676**。
- 证据：`build/tmp/lead17/r209-evidence/`（`runrel-full-r209.log`、`rel-r209/` 日志、`rel-r209-results/`、`selftest-r209a.log`）。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `6cf0f67` B4-116）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① `/execute if predicate`（数据包 predicate，无 datapack 谓词解析基础设施，需先建）；② `/locate structure`（结构站点）；③ 容器长尾（grindstone/loom/cartography/beacon/crafter/ender chest）；④ `keepInventory`（需死亡掉落/经验惩罚模型）；⑤ `/place feature`；更新最终差距报告（`if items` 闭合，剩余 `if predicate` 与 `store/align/in/on/summon`）。
