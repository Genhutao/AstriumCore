# 第 36 轮审计：真实方块战利品表（数据包 + 模组 jar）接入 `/loot` 与 `/setblock|/fill ... destroy` 掉落

日期：2026-12-18
基线：`ccc5614`（第 35 轮）。
目标：把模组 jar 内 16,780 条 `loot_table`（其中 **4,255 张方块表**）真正接入玩法路径：
- 此前 `/loot` 只支持 `minecraft:item` 条目，而模组方块表主体使用 `minecraft:block` 条目（4,254 处）
  → 求值直接报 `loot entry type minecraft:block is not supported`；
- 此前 `/setblock ... destroy` / `/fill ... destroy` 破块只掉“方块自身物品”，模组方块因
  `BlockRegistry.materialOfState(state)` 对超出原版状态空间的运行时 state 返回 `Material.AIR`，
  被 `BlockStates.isAir(oldState)` 误判为空气 → **模组方块 destroy 完全无掉落**；且从未查方块战利品表。

## 实现（Java-only；无 native 改动，heavy-r16 / rel11 二进制沿用；仅 Java 类重建）

| 组件 | 说明 |
|---|---|
| `LootTables`（`command`） | ① 新增 `minecraft:block` 条目：方块 id → 其物品形态（模组命名空间 → `ModItemRegistry.runtimeIdFor` 同名运行时模组物品；原版 → `Material.matchMaterial`；无物品形态的方块/未注册物品 → 无产出），函数/数量语义与 `minecraft:item` 一致；② 物品函数：`set_count`、`limit_count`（上限截断），以及无爆炸/工具附魔/方块实体上下文下按文档语义为 no-op 的 `explosion_decay`、`apply_bonus`、`copy_name`、`copy_components`、`copy_state`（其它函数仍明确报错）；③ 条件：`random_chance`、`survives_explosion`（恒真）、`match_tool`（无工具上下文：空谓词通过、任何 items/enchantments/predicates 约束不匹配 → `alternatives` 走非精准采集分支）、`inverted`、`any_of`、`all_of`；其它条件（`block_state_property`、`table_bonus`、模组自定义）明确报错；④ `evaluateBlock(blockId)`：按 `data/<ns>/loot_table/blocks/<path>.json`（世界数据包 + 模组 jar）求值，**表不存在返回 null**（调用方回退自身物品），表存在但不支持则抛错。 |
| `BlockStates` | ① `isAir(state)`：先查 `RealShadowRuntime.runtimeBlockIdForState(state)`，运行时模组方块 state 不再被误判为空气；② 新增 `dropBlock(world,x,y,z,oldState,blockId)`：先按旧方块 id 查真实方块战利品表并逐栈 `World.dropItemNaturally` 生成真实掉落物，表不存在/不支持字段时回退旧路径；③ 旧 `dropBlock(world,x,y,z,oldState)` 增加模组方块自身物品回退（同名模组物品；无物品不产出）；④ `blockIdOfState(state)`：运行时 state→模组方块 id（`RealShadowRuntime` 的 `RUNTIME_BLOCK_BY_STATE` 反查），否则原版 `Material` 的 `minecraft:<name>`。 |
| `RealShadowRuntime` | 新增 `public static String runtimeBlockIdForState(int state)`（暴露既有 state→模组方块 id 反查表）。 |
| `SetBlockCommand` / `FillCommand` | `destroy` 分支按**被替换的旧方块** id（`blockIdOfState(oldState)`，不再是新方块/空气）查表；`/fill destroy` 的模组方块也可经运行时反查进入真实方块表。 |
| `heavy_join_probe` | `r19probe` 数据包新增 `data/minecraft/loot_table/blocks/diamond_block.json`（2 池：diamond x2 + emerald）与 `r19probe/loot_table/blocks/block_entry_test.json`（2 个 `minecraft:block` 条目：emerald_block + gold_block）；4b-sexies-ter 验证 `/loot give` / `/setblock destroy` / 模组 jar 方块表；新增检查 `server.loot_block_tables`、`server.loot_mod_block_tables`。 |

## 实测证据

### 1. big-globe（`server.loot_block_tables` 8/8、`server.loot_mod_block_tables` 6/6 PASS）

| 项目 | 实际结果 |
|---|---|
| 数据包覆盖方块表（`minecraft:blocks/diamond_block` → diamond×2 + emerald） | `/loot give HeavyProbe minecraft:blocks/diamond_block` → `Gave 2 item stack(s) (3 item(s)) from loot table minecraft:blocks/diamond_block to 1 player(s) [HeavyProbe]`；背包同步含 emerald（item id 899）。 |
| `/setblock ... destroy` 真实方块表掉落 | `/setblock 33 100 3 minecraft:diamond_block` → `Changed the block at 33, 100, 3`；`/setblock 33 100 3 minecraft:air destroy` → `Changed the block at 33, 100, 3`，在 (33.5,100.5,3.5) 附近收到 **2 个 item 实体 Add Entity(type=71)**（(33.40,100.46,3.59)×2；两池各 1 栈；旧的自身物品回退只会生成 1 个 diamond_block）；随后 `/execute if block 33 100 3 minecraft:air` 命中。 |
| `minecraft:block` 条目 | `/loot give HeavyProbe r19probe:blocks/block_entry_test` → `Gave 2 item stack(s) (2 item(s)) from loot table r19probe:blocks/block_entry_test ...`；背包同步含 emerald_block 与 gold_block 两种物品（方块 id 解析为其物品形态）。 |
| 模组 jar 方块表（`minecraft:item` 条目） | `/give HeavyProbe bigglobe:rough_quartz 1` 得到 item id **1592**；`/loot give HeavyProbe bigglobe:blocks/budding_quartz` → `Gave 1 item stack(s) (1 item(s)) from loot table bigglobe:blocks/budding_quartz ...`，背包同步 item_id=1592（`bigglobe:rough_quartz`）——表把 `bigglobe:budding_quartz` 映射到 `rough_quartz` 而非自身。 |
| 模组方块 `/setblock destroy`（双池表） | `/setblock 34 100 3 bigglobe:potted_charred_sapling` → `Changed`，`/execute if block 34 100 3 bigglobe:potted_charred_sapling` 命中；`/setblock 34 100 3 minecraft:air destroy` → 在 (34.5,100.5,3.5) 附近收到 **2 个 item 实体**（(34.47,100.46,3.42)×2；`potted_charred_sapling` 两池 = `minecraft:flower_pot` + `bigglobe:charred_sapling`；旧行为因 `isAir(模组 state)` 误判为空气 → **0 掉落**）。 |

### 2. fish-of-thieves（174.6s，全部 PASS）

- `server.loot_block_tables` **8/8**：数据包 diamond_block 表（2 栈/3 物品）、`/setblock destroy` 2 个 item 实体、
  `minecraft:block` 条目表（emerald_block + gold_block）与前项一致全部命中。
- `server.loot_mod_block_tables` **3/3**：`/give HeavyProbe fishofthieves:coconut 1` → 运行时模组 item id **1512**；
  `/loot give HeavyProbe fishofthieves:blocks/coconut_sapling` → `Gave 1 item stack(s) (1 item(s)) from loot table
  fishofthieves:blocks/coconut_sapling ...`，背包同步 item_id=1512（`fishofthieves:coconut`；表把椰子树苗映射为椰子
  而非自身）；同表 0x14 槽位 count 由 2→3 合并。
- 既有手持闭环（`server.mod_block_hand_placement` / `server.mod_block_break_drop_pickup`）、`server.loot_command`、
  entity/place/recipe/data 持久化全部保持 PASS；仅 2 项静态注册表边界失败。

### 3. artifacts（96.5s，全部 PASS；无方块，通用数据包方块表 + block 条目检查 8/8）

`server.loot_block_tables` 8/8 PASS；`server.loot_mod_block_tables` 记 N/A；`server.loot_command`、
`server.mod_block_hand_placement`（N/A）、`server.entity_persist_summon` 等既有检查保持 PASS；仅 2 项静态边界失败。

> 探针顺序：方块战利品表测试段（会 `/give` 模组物品并 `/loot give` 物品）放在手持闭环之后（`4b-sexies-ter`），
> 避免改变背包内容扰动既有手持闭环的 hotbar 槽位启发式（首次放在 `/loot` 原测试后曾使 fish 的
> `give_hits[0]` 命中旧物品 → `hotbar_slot=-27`；移动后 fish/artifacts 全绿；该启发式本身为既有探针脆弱点，未改语义）。

## 回归（最终 Java 类；native 二进制沿用 heavy-r16 / rel11）

- 三目标 join：`fish-of-thieves`（174.6s）、`artifacts`（96.5s）、`big-globe`（114.8s）均 `JOIN_OK`，新增
  `server.loot_block_tables`（三目标均 8/8）与 `server.loot_mod_block_tables`（fish/big-globe PASS）及全部既有检查
  （仅剩 2 项静态注册表边界失败）。
- 自测：`CommandExecutionSelfTest` **489/489**、`CommandSelfTest` 35/35、`TabTrim` 12/12、`PermissionSelfTest` 54/54。
- 本轮 Java-only（无 native/协议/数据包 ABI 改动）：严格屏幕（heavy-r16；第 35 轮同二进制）`initialized=95 failed=0`、
  `strict root-init=19/19`，以及同二进制上的 worldgen 59/59、红石 44/44、流体 12/12、`mob_probe` pass、
  `functional_probe` 41/41 & 32/32、`container_round2` 57/57、`server.entity_persist` 等结果继续有效。

## 边界与未覆盖（如实）

- **玩家生存手持破块仍按原生物品掉落**（native `sweep_block_rollback_watches` 用 state→自身 item 映射；未接入 Java 战利品表）——本轮覆盖 `/setblock destroy`、`/fill destroy` 与 `/loot`（`give`/`spawn` / 方块表求值）；手持破块走真实方块表需 native 侧回调 Java 求值（列后续差距）。
- **无战利品上下文**：无工具/附魔/幸运/击杀者/爆炸上下文——`match_tool` 恒不匹配（精准采集分支不触发）、`apply_bonus`（时运）恒 0 加成、`explosion_decay` no-op；`block_state_property`（289 处，如作物 age/耕地湿度）与 `table_bonus`（9 处，如树叶树苗概率）以及模组自定义条件（computercraft/farmersdelight/fishofthieves）不支持：`/setblock destroy` 对这类表**回退方块自身物品**（不静默丢）；`/loot` 明确报 condition/function not supported。
- `copy_components`/`copy_state`/`copy_name` 为 no-op：方块实体组件（如箱子内容/告示牌文本）与方块状态不随掉落物携带。
- 无物品形态的方块（`minecraft:block` 条目指向空气/技术方块）不产出；模组方块若无同名物品同样不产出。
- `BlockStates.isAir` 修正同时影响其它调用点：运行时模组方块 state 不再被当作空气（`/setblock ... keep` 对非空气模组
  方块按原版语义失败；`/fill` 等判定一致）；原版 state 判定逐字不变。
- `/loot insert` 仍明确未实现（容器槽位在 native 侧）；`/loot give` 对每目标独立掷骰；`/loot` 列表补全上限 200 条（既有）。
- 本轮 Java-only：未重建 native；严格屏幕/红石/流体/mob/functional/container/worldgen 与 heavy-r16 二进制沿用第 35 轮同二进制回归结果（本轮未改 native/协议）；三目标 join + 自测在本轮 Java 类上重跑。
- 真实图形客户端不参与验证（以协议回执、背包同步、Add Entity 掉落实体与 `/execute if block` 为证据）。
