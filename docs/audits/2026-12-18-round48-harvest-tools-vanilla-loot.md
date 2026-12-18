# 第 48 轮（B3-2）审计：真实采集规则（硬度/工具掉落门控/挖掘进度）+ 内置原版战利品表

日期：2026-12-18
基线：`0b045af`（B3-1 模组方块 StateDefinition）。本轮补齐 B3 中"硬度/工具"与"原版掉落保真"
两块：
1. 正确工具门控：`requiresCorrectToolForDrops` 方块在工具不对时**不再掉落**（原版行为；
   石镐以下挖钻石矿、铁镐挖黑曜石、徒手挖石头等）；
2. 真实挖掘耗时：`0x05` 破坏进度动画按真实公式 `ceil(hardness*(canHarvest?30:100)/speed)`
   推进（石徒手 7.5 s、木镐 1.15 s、铁镐挖钻石矿 0.75 s、钻石镐挖黑曜石 9.4 s、铁镐挖黑曜石 41.7 s）；
3. **内置原版战利品表**：运行时此前没有原版 `data/minecraft/loot_table/**`，徒手/工具破原版方块
   全部回退"方块自身物品"（石头掉石头、钻石矿掉钻石矿、黑曜石掉黑曜石），原版生物/钓鱼/箱子表
   也缺失。现随 `java/rt/build/classes/vanilla-data.zip`（535 KB，1324 张表）发布。

## 1. 真实数据（全部从 1.21.11 服务端 bootstrap 导出，非手写表）
- `tools/server-bench/DumpHarvest.java`（真实 Paper 服务端）：
  - 1166 个方块：`requiresCorrectToolForDrops`（411 个为真）+ `destroySpeed` 硬度（含 -1 不可破坏、
    0 瞬间破坏）；
  - 38 个带 TOOL 组件的原版工具（木/石/铜/铁/金/钻/下界合金 × 镐/斧/锹/锄/剑 + 剪刀/锤/三叉戟）：
    `defaultMiningSpeed` + 有序规则（`blocks` 为 tag 或直接方块列表、`speed` 可选、`correctForDrops` 可选）。
- `tools/server-bench/gen_block_harvest_data.py`：读取 `DumpHarvest` JSON + Paper jar 内
  `data/minecraft/tags/block/**.json`（含数据生成标签 `incorrect_for_*`/`needs_*_tool`/`mineable/*`/
  `sword_efficient`/`leaves`/`wool` 等），把规则展开成方块集合（**7056 条引用**），并生成
  `java/rt/src/com/mcchajian/rt/inventory/BlockHarvestData.java`（211 KB：硬度 CSV、411 个
  requiresTool、38 工具规则、每方块 mineable 类型与 needs_* 层级）。
  - 修复踩坑：`#minecraft:needs_iron_tool` 引用曾拼成 `minecraft:minecraft:...` → 标签展开为空，
    导致木镐/铁镐被误判"正确工具"（钻石矿掉钻石矿、黑曜石掉黑曜石、耗时 45/250 tick）。修复后
    规则非空并可验证。

## 2. 运行时规则（`BlockHarvest.java`）
- `Held`：主手物品视图——原版物品按名称取 `BlockHarvestData.TOOLS` 规则；模组物品只有运行时 id，
  按 id 形状识别工具类型（`*pickaxe`/`*axe`/`*shovel`/`*hoe`/`*sword`/`shears`/`mace`/`trident`）
  与材质层级（wood/gold=0、stone/copper=1、iron=2、diamond=3、netherite=4），明确为启发式近似。
- `requiresCorrectTool`：原版查 411 集合；模组方块查 `RealShadowRuntime.runtimeBlockStateRequiresTool`。
- `isCorrectTool`：
  - 原版方块 + 原版工具：按真实规则顺序（`incorrect_for_*` 先于 `mineable/*`）→ 石镐以下挖钻石矿
    false、铁镐挖黑曜石 false、木镐挖石头 true、钻石镐挖黑曜石 true、剪刀对树叶等按规则 null 继承；
  - 模组方块 + 原版/模组工具：`mineable/<kind>` 类型匹配 + `needs_stone/iron/diamond_tool` 层级
    （`ModRegistrySync` 新增从 Update Tags 收集 needs_* → `RealShadowRuntime.runtimeBlockToolTier`）；
  - 模组工具对原版方块：按启发式类型 + 层级。
- `miningSpeed`：原版按工具规则（无匹配用 defaultSpeed；有效速度 `max(1, speed)`）；模组方块在
  工具类型匹配时使用材质速度（木 2/石 4/铁 6/钻 8/下界合金 9/金 12/铜 5）。
- `breakTicks`：`ceil(hardness * (canHarvest ? 30 : 100) / speed)`；`hardness<0` → -1（不可破坏）；
  `hardness==0` → 0（瞬间）；与原版 `BlockBehaviour.getDestroyProgress` + `Tool.getMiningSpeed`/
  `isCorrectForDrops` 逐条对应。
- `InventoryBridge.evaluateBlockDrop(state, entityId)`：在查表前先做门控——`requiresCorrectTool`
  且 `!isCorrectTool` → 返回**空数组**（真实"不掉落"，且不落回方块自身物品回退）；`entityId<=0`
  的旧无操作者调用不门控。新增 `InventoryBridge.breakTicks(state, entityId)`（JNI `breakTicks`）。

## 3. 内置原版战利品表（`vanilla-data.zip`）
- `tools/server-bench/gen_vanilla_data_zip.py`：从 Paper jar 抽取 `data/minecraft/loot_table/**`
  （1324 张：blocks 1083 / entities 108 / chests 56 / gameplay 26 / shearing 22 / …）打确定性 zip
  （排序、固定时间戳、deflate 9）：535,454 B，sha256 `19843540…dc21c6`；
  产物 `java/rt/resources/vanilla-data.zip` 提交入库。
- `scripts/build-java-rt.ps1` 把 `java/rt/resources/*` 复制进 `java/rt/build/classes`。
- `CommandFunctions.readResource` 顺序：**世界数据包 → 模组 jar → 内置原版 zip**（数据包/模组仍可
  覆盖原版）；因此 REL 与 heavy 宿主无需数据包即可真实求值原版方块/实体表。
- 效果：石头→圆石、钻石矿→钻石（木镐被门控不掉）、黑曜石→黑曜石（铁镐被门控不掉）、泥土/橡木原木
  徒手正常掉落；原版生物/钓鱼/箱子等表可用（`/loot`、击杀掉落）。容器方块表含 `copy_components`
  （custom_name）→ 当前 `LootTables` 不支持该函数 → 捕获后回退旧"方块自身物品/容器内容"路径
  （不丢内容物；边界见 §6）。

## 4. native：真实挖掘进度（0x05）
- 新增 JNI `breakTicks(II)I` 绑定 + `inventory_block_break_ticks`。
- `PlayRuntime.dig_anim_total_ms`：生存 START 时读取起点 state（`mc_store_get`）→
  `inventory_block_break_ticks(state, entityId)` → `total_ms = ticks*50`（未知 -2 回退 1800 ms；
  0 → 50 ms）；`tick_play_break_animation` 改为 `stage = elapsed*10/total_ms`（封顶 9、单调），
  日志 `dig START; expected_ticks=… total_ms=…`。
- 未做：**提前 STOP 的防作弊拒绝**（服务端仍接受早于预期耗时的 STOP；真实客户端的挖掘动画由
  客户端按自身硬度/工具计算，服务端 0x05 进度现与真实耗时一致；`breakTicks` 已就绪，后续可接
  拒绝逻辑；许多既有探针以"即破"方式生存破块，强校验会破坏它们，需单独成轮迁移）。

## 5. 实测（`tools/server-bench/harvest_probe.py`，fixture 生存）— **44/44 PASS**
| case | 工具 | 掉落（`0x01`+`0x61` item id） | 预期 tick / total_ms |
|---|---|---|---|
| stone | 徒手 | 无掉落（门控） | 150 / 7500 |
| stone | wooden_pickaxe | cobblestone(35) | 23 / 1150 |
| diamond_ore | wooden_pickaxe | 无掉落（门控） | 150 / 7500 |
| diamond_ore | iron_pickaxe | diamond(898) | 15 / 750 |
| obsidian | iron_pickaxe | 无掉落（门控） | 834 / 41700 |
| obsidian | diamond_pickaxe | obsidian(321) | 188 / 9400 |
| dirt | 徒手 | dirt(28) | 15 / 750 |
| oak_log | 徒手 | oak_log(134) | 60 / 3000 |
- 每例同时断言：`/setblock` 成功、`0x08 state=0` 破块、`/execute if block ... air`、掉落实体与
  item metadata（正确工具/徒手可掉时存在且 count≥1；门控时既无实体也无 metadata）。
- 另附 `realShadow` diag：big-globe 全 106 方块硬度/requires_tool/tool 可见（ONE-STATE 行新增
  3 字段）；big-globe 所有观察方块 `requires_tool=false` → 既有手挖/剪刀探针不受门控影响。

## 6. 回归与边界
- REL 回归（rel 宿主 + 新 Java/内置 zip）：
  - `harvest_probe` **44/44**（§5）；
  - `command_probe` **466/466**；`functional` op **41/41**、nonop **32/32**；`mob_probe` **14/14**；
    `container_round2_probe` **66/66**；`dimension_probe` **14/14**；
  - `CommandExecutionSelfTest` **504/504**、`CommandSelfTest` 35/35：自测 #359 原断言
    `minecraft:zombie` 实体表不存在（返回 null）——内置原版表后该表真实存在，改为
    "未知 id 仍返回 null + 内置 zombie 表可求值" 两条（503 → 504 项）。
  - `mob_probe`：内置 zombie 表后，原版僵尸按真实表 `rotten_flesh 0..2` **可以合法地什么都不掉**
    （首跑亲历 `[loot] entity zombie -> empty (table evaluated to no drops)` → 旧断言"必掉 item
    entity"偶发失败）。现在把"实体掉落路径"用**猪**确定性验证（`porkchop 1..3` 必掉 ≥1）：
    僵尸掉落记入 `zombie_drop_entity` 证据，`pig_kill_remove` + `mob_drop_item_entity`（猪掉落实体）
    为断言 → 14/14。
- heavy 回归（heavy-r28/r29 + 新 Java + 新 shadow 类 + 内置 zip）：
  - B3-1 已过 4 目标重跑：big-globe `failed=[]`、fish-of-thieves `failed=[]`、
    friends-and-foes `failed=[]`；**the-graveyard-fabric 偶发失败** `server.mob_entity_loot`
    （ghoul 击杀无任何 item entity / 无 `[loot] entity` 日志）——根因定位见 §7；
  - 严格屏幕 heavy-r28：`large 19/32`、root-init **19/19**、`loaded=95 initialized=95 failed=0`。
- **与既有探针的兼容性**：原版 `requiresTool=false` 的方块（容器/功能方块、big-globe 全部观察
  方块）门控恒通过；`container_round2` / `brewing_menu` 等容器破坏走托管路径或 `copy_components`
  回退，行为不变；原版方块掉落从"方块自身物品"变为真实战利品表（圆石/钻石/黑曜石…）。
- **边界（如实）**：
  - **模组工具**：无物品类/组件模型，按 id 形状 + 材质 token 猜测类型/层级（`bigglobe:*` 等若
    命名为 `...pickaxe` 生效；否则视为非工具）；模组工具对原版 `requiresTool` 方块的门控/速度
    为启发式；
  - **模组方块 `requires_tool=true` + `needs_*` 层级**：逻辑已实现（mineable/<tool> + needs_* 标签），
    但当前 5 个重型目标观察到的 big-globe 方块全部 `requires_tool=false`，未有真实重模方块触发
    "模组方块正确工具门控"路径；需要后续找/构造带 requires_tool + needs 标签的重模方块验证；
  - **提前 STOP 不拒绝**（见 §4）；`hardness<0`（基岩等）仍可按旧行为被生存/创造破坏（`breakTicks`
    返回 -1 仅使进度回退 1800 ms；未做成不可破坏）；
  - **`copy_components` 战利品函数不支持**：容器方块（箱/漏斗/酿造台/附魔台等）表求值抛错 → 回退
    旧"方块自身物品 + 容器内容"路径（自定义名不随掉落保留）；`/loot` 对含该函数的表会报错；
  - **战利品表物品 tag 谓词**（`match_tool` 的 `#tag` 物品）仍不支持（`toolItemMatches` 明确
    false）；`enchantment` 相关条件仅已支持部分（fortune/silk/looting/random_chance_with_enchanted_bonus）；
  - 附魔工具（效率/精准采集/时运）在探针中未实际附魔测试（`/give` 不写附魔组件；`ToolInfo` 从
    主手读取附魔，逻辑沿用既有基线）；效率附魔未参与 `breakTicks`（`miningSpeed` 未乘效率等级）；
  - 内置 zip 只含 `loot_table`（不含 tags/recipes/advancements 等）；`LootTables.listIds` 不列
    内置表（补全列表仍只扫数据包+模组）；数据包/模组同名表优先于内置原版表；
  - 容器表回退日志 `[loot] hand-break block table fallback ...` 可能每次破容器打印一行（未限流）。

## 7. 顺带修复：实体掉落 JNI 初始化一次性失败（graveyard 偶发 flake 根因）
- 现象：`the-graveyard-fabric` 某次 `heavy_join` 中 3 只 ghoul 被击杀后**没有任何掉落**（无 item
  entity、无 `[loot] entity` 日志），而 `hostile_ai` 追逐/攻击均正常；重跑通过 → 偶发。
- 根因（`native/src/world/mobs.cpp` `mob_loot_java_init`）：原实现在 `FindClass(".../MobLootBridge")`
  **之前**就置 `j.init_tried = true`；若首次调用（从附加的原生线程）`FindClass` 瞬时失败，之后
  `mob_loot_java_init` 直接返回旧的 `available=false`，**整局永久禁用实体战利品表** → 模组实体
  走"无表 → 不掉落"。首次调用可能来自连接/tick 线程；失败后无重试。
- 修复：
  - `init_tried` 仅在类 + 方法都解析成功后置真；失败保留可重试状态；
  - `FindClass` 失败时回退 `ClassLoader.getSystemClassLoader().loadClass(...)`（附加原生线程无
    Java 调用帧时的类加载器兜底）；
  - `MobLootBridge.evaluateEntityLoot` 增加诊断：`[loot] entity <id> -> null (no table)` /
    `-> empty (table evaluated to no drops)`（仅失败/空时打印）；
  - 重建 heavy-r29 并发布；**graveyard 连续 2 次 `heavy_join` 均 `failed_checks=[]`**
    （127.1 s / 126.7 s；首跑日志含 1 次 `[loot] entity graveyard:ghoul -> empty`——ghoul 表
    `set_count 0..2 / 0..1` 可合法掷出 0，其余 ghoul 正常掉落 → 探针通过；不再出现"全部无掉落
    且无 `[loot]` 日志"的旧失败形态）；fish-of-thieves `failed_checks=[]`（202.0 s）；
    `mob_probe` 中 `[loot] entity zombie -> empty` 日志同时证明 JNI 实体表求值已真实生效；
  - 严格屏幕 heavy-r29：`large 19/32`、root-init **19/19**、`loaded=95 initialized=95 failed=0`
    （峰值 577 MiB）。
