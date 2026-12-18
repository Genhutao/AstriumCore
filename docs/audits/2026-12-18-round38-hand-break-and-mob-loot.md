# 第 38 轮审计：生存破块与实体击杀接入真实战利品表（native→Java upcall）

日期：2026-12-18
基线：`1b466e8`（第 37 轮，目标第 30 轮）。
目标：把第 36 轮审计中明确列出的头号缺口——“玩家生存手持破块仍按原生物品掉落、未接入真实方块战利品表”
以及“模组实体击杀无真实掉落（内置 kDrops 只覆盖 19 种原版生物）”——用**真实战利品表**打通：

- 模组方块（4,255 张方块表）与模组实体表（`data/<ns>/loot_table/entities/<path>.json`；fish 11、graveyard 13、friends-and-foes 10、artifacts 1、big-globe 1 等）此前只被 `/loot` 与 `/setblock destroy` 使用；
  生存手持破块与击杀掉落完全绕过战利品表。
- 本轮新增 native→Java 两个 upcall：破块确认（`sweep_block_rollback_watches`）→ `InventoryBridge.evaluateBlockDrop`；
  生物死亡（`spawn_drops_for`）→ `MobLootBridge.evaluateEntityLoot`。

## 实现

### Java（`LootTables` / `InventoryBridge` / `MobLootBridge` / 自测）

| 组件 | 说明 |
|---|---|
| `LootTables.evaluateEntity(type, killedByPlayer, looting)` | 按 `data/<ns>/loot_table/entities/<path>.json`（兼容 `entity/`；数据包 + 模组 jar）求值。实体上下文（ThreadLocal：`entityType`/`killedByPlayer`/`looting`）仅在该路径生效。表不存在返回 `null`（调用方回退）；表存在但含不支持内容抛 `IllegalArgumentException`。 |
| 新条件 | `minecraft:killed_by_player`；`minecraft:random_chance_with_enchanted_bonus`（无抢夺用 `unenchanted_chance`；有抢夺按 `enchanted_chance` 数字或 `{type:"linear",base,per_level_above_first}`，等级 1 = base）；`minecraft:entity_properties`（空谓词通过；仅 `type` 谓词按击杀实体类型匹配；带 `flags`/`equipment`/`type_specific`/`components` 等无上下文谓词一律不匹配，如 `is_on_fire`、攻击者主手附魔）；`artifacts:config_value`（读取服务端工作目录 `config/artifacts/items.toml` 的 `[item].generateAsLoot`；文件/键缺失按模组生成默认 `true`，实测生成的 items.toml 47/47 项为 true）。 |
| 新函数 | 函数级 `conditions` 先求值（不满足跳过函数，如 `furnace_smelt` 的“着火/抢夺熔炼”条件）；`minecraft:enchanted_count_increase`（`looting=0` 不加；`looting>0` 按 `count` 区间追加 `0..max`，近似 vanilla）；`minecraft:set_custom_data`（自定义数据组件不随掉落物携带 → 保留物品本体）；`minecraft:furnace_smelt` 条件通过时仍明确报不支持（无熔炼映射）。 |
| `InventoryBridge.evaluateBlockDrop(state)` | 旧 state → 方块 id（在 `BlockStates.blockIdOfState`：运行时模组方块 state→id 表，否则原版 Material）→ `LootTables.evaluateBlock` → 交替 `{itemId, count}`（模组物品用运行时 id，原版用网络 item id）。`null` = 无方块 id/无表/表含不支持字段/注册表未挂载（回退旧自身物品路径）；空数组 = 表真实求值为无掉落。 |
| `MobLootBridge.evaluateEntityLoot(type, looting)`（新，`com.mcchajian.rt.loot`） | JNI upcall 入口：`LootTables.evaluateEntity(type, true, looting)` → `{itemId,count}` 数组或 `null`；表存在但含不支持字段时打印 `[loot] entity table fallback ...` 并返回 `null`（native 回退内置 kDrops）。 |
| `BlockStates.isAir` 等既有修正 | 沿用第 36 轮；本轮不改命令行为。 |

### Native（`native/src/world/mobs.cpp` + `native/src/net/acceptor.cpp`；无 ABI/协议变更）

| 位置 | 说明 |
|---|---|
| `mobs.cpp` 实体表 upcall | 自包含 JNI 动态解析（`GetModuleHandleA("jvm.dll")` + `GetProcAddress("JNI_GetCreatedJavaVMs")`，**不静态导入 jvm.dll**，与 `bridge/itemdrop.cpp` 同款）；`FindClass("com/mcchajian/rt/loot/MobLootBridge")` + `evaluateEntityLoot` 缓存。`fetch_entity_loot()` 返回 true = 表已求值（可空 = 无掉落）。 |
| `spawn_drops_for` | 先 `fetch_entity_loot(m.def->name, 0, loot)`：成功 → 逐栈 `mc_itemdrop_spawn`（每个 `{itemId,count}` 生成真实掉落物实体）并 `log_mob` 记录；返回 false（原版生物无表 / 模组表含不支持字段 / JVM 不可用）→ 回退既有 `kDrops` 内置表（原版 19 种生物），模组生物则无掉落。 |
| `acceptor.cpp` `InventoryJni` | 新增 `evaluateBlockDrop (I)[I` 方法绑定 + `inventory_block_drop_stacks()`（attach/detach 成对；异常清零；`-1` 回退）。 |
| `sweep_block_rollback_watches` 破块确认 | 先 `inventory_block_drop_stacks(drop_state)`：`>0` → 每栈 `queue_itemdrop_spawn`（tick 线程生成真实 item 实体 + Add Entity/0x61 广播）并记录 `Block Break drop CONFIRMED from block loot table ... N stack(s) / M item(s)`；`==0` → 明确记录“表求值为无掉落”（不生成）；`<0` → 走原 `inventory_network_item_id_of_state` 自身物品回退（`coconut_door` 等 `block_state_property` 表保持既有行为）。`BlockBreakEvent#setDropItems(false)` 抑制与容器内容物掉落逻辑不变。 |

### 为什么保留回退而不是报错

- 模组方块表大量使用 `minecraft:block_state_property`（289 处）与 `table_bonus`（9 处）等需要方块状态/附魔上下文的字段；
  我们的模组方块是单状态运行时方块（无 `half=lower` 等属性），无法真实求值这些条件。回退“方块自身物品”保持既有可玩性
  （fish `coconut_door` 已有探针依赖），不让玩家破块零掉落；`/loot` 直接求值仍明确报不支持。
- 原版生物没有可读的 `data/minecraft/loot_table/entities/*.json`（原版数据不在模组 jar/数据包中）→ `evaluateEntity` 返回 null → 内置 `kDrops` 继续工作（`mob_probe` 13/13 回归）。

## 实测证据

### 1. 生存手持破块 → 真实方块表（big-globe，`server.hand_break_block_loot` 8/8）

流程：`/gamemode survival` → `/clear` → `/give HeavyProbe bigglobe:budding_quartz 2`（运行时 item id 1515）→ 选中 hotbar
→ 右键地面 (1,-60,1) 放置到 (1,-59,1)（Block Update state=29749，`/execute if block 1 -59 1 bigglobe:budding_quartz` 命中）
→ START/STOP 生存破块 → (1,-59,1) 变空气。

| 断言 | 实际结果 |
|---|---|
| 掉落物实体 | 破块后收到 Add Entity `{id=23, type=71, x=1.5, y=-58.54, z=1.5}`（真实 item 实体） |
| 掉落物品 = 真实表结果 | 0x61 Set Entity Data 解码 itemId **1592**（`bigglobe:rough_quartz`；第 36 轮 `/loot` 已证实该表 `blocks/budding_quartz` → `rough_quartz`）；主机日志：`Block Break drop CONFIRMED from block loot table: pos=(1,-59,1) state=29749 (bigglobe:budding_quartz) -> 1 stack(s) / 1 item(s) queued` |
| 拾取到背包 | 背包同步（0x12）`slot=37 count=1 item_id=1592`（rough_quartz）；`sync_bq` 仅 `slot=36 count=1 item_id=1515`（budding_quartz 剩 1，未被自身物品“回补”成 2） |
| 旧自身物品路径 | 若走旧路径会掉 `budding_quartz`(1515)；`not_own_item_regained` 与 `picked_rough_quartz` 同时成立，证明走的是真实方块表 |
| 回退路径实测 | 同一会话 earlier 手持闭环（`fishofthieves:coconut_door` 在 big-globe 为 `bigglobe:charred_door` state=29745，表含 `block_state_property`）日志：`[loot] hand-break block table fallback for state=29745: Loot table bigglobe:blocks/charred_door: condition type minecraft:block_state_property is not supported` → 回退自身物品，既有 `server.mod_block_break_drop_pickup` 仍 PASS |

### 2. 玩家击杀模组实体 → 真实实体表

#### 2a. the-graveyard-fabric（124.7s）：`graveyard:ghoul`（`server.mob_entity_loot` 7/7）

`data/graveyard/loot_table/entities/ghoul.json`：池 1 等权掉落 `minecraft:rotten_flesh`（1–2）或 `graveyard:corruption`（0–1）；
池 2 条件 `killed_by_player` + `random_chance_with_enchanted_bonus`（无抢夺 2.5%）掉 `minecraft:bone`。

流程：`/gamemode creative` → `/clear` → `/give graveyard:corruption 1` 学到运行时 item id **1549** → `/clear` → 选 hotbar 0 →
creative slot 36 放钻石剑（936）→ `/summon graveyard:ghoul` ×3（1.5,-59,0.5 / -0.5,-59,0.5 / 0.5,-59,1.5）→ 每只 0x19 Use Entity ATTACK
（7.0 伤害 × 3 击 = 20 HP，日志 `damage=7.000 -> HIT hp=13.00 / HIT hp=6.00 / KILL hp=0.00`）→ 3 只全部 `Remove Entities(0x4B)` 命中。

| 断言 | 实际结果 |
|---|---|
| 击杀成功 | 3/3 `removed=true`；`killed_all` |
| 掉落物实体 | 3 个 item 实体：`{24,type=71}`, `{25,type=71}`, `{26,type=71}`（ghoul 被动游荡，位置为死亡时坐标） |
| 0x61 物品解码 | `{24: count=2, item_id=1114 (rotten_flesh)}`、`{25: count=1, item_id=1549 (graveyard:corruption)}`、`{26: count=2, item_id=1114}` |
| 表语义 | 池 1 两次抽到 rotten_flesh（1–2 数量：2 与 2）、一次抽到 corruption（0–1 数量：1）；全部 ∈ 允许集合 `{1114, 1549, 1083}`；池 2 bone 2.5% 未触发（3 次击杀）；`drops_from_table`；7 项断言（`summoned_all`/`killed_all`/`item_entity_dropped`/`item_meta_decoded`/`allowed_ids_known`/`drops_from_table`/`no_unexpected_items`）全 true |
| 无原生来源 | 内置 `kDrops` 只有 zombie/skeleton/creeper/spider/cow/pig/sheep/chicken 等原版名，无 `graveyard:ghoul` → 这些掉落只能来自真实实体表（`1549 graveyard:corruption` 是证明） |

#### 2b. artifacts（113.7s）：`artifacts:mimic`（`server.mob_entity_loot` 7/7）

`data/artifacts/loot_table/entities/mimic.json` → 嵌套 `artifacts:artifact` → 各 `artifacts:items/<item>`（`artifacts:config_value` 门控）
→ `config/artifacts/items.toml` 中 `generateAsLoot = true`（47/47）→ 随机 1 件 artifacts 物品。

流程：creative + 钻石剑 → `/summon artifacts:mimic 1.5 -59 0.5` → 3 击击杀（`KILL hp=0.00`）→ 1 个 item 实体。

| 断言 | 实际结果 |
|---|---|
| 掉落物品 | 本次运行：item 实体 `{id=22,type=71}`，0x61 `item_id=1533, count=1`；artifacts 共 49 件物品，运行时 item id 连续分配自 1505（`/mod-content` 报 `item (49)`，采样 1505..1550）→ 1533 ∈ [1505,1553] 的 artifacts 物品（两次运行分别掉 1548 / 1533，均在该区间内，符合随机抽取一件） |
| 表链路 | 无原生 `kDrops` mimic 条目；掉落只能来自 `artifacts:entities/mimic` → 嵌套 `artifacts:artifact`（加权 47 个 `artifacts:items/<x>` 表）→ `artifacts:config_value` 条件求值（`config/artifacts/items.toml` 中 `generateAsLoot = true`；若条件为 false 则 `alternatives` 落到 `minecraft:empty` 无掉落）→ `artifacts:items/<x>` → 对应物品 |
| 7 项断言 | `summoned_all` / `killed_all` / `item_entity_dropped` / `item_meta_decoded` / `allowed_ids_known` / `drops_from_table` / `no_unexpected_items` 全 true |

### 3. 回退保持（原版生物）

`mob_probe`（rel12 标准二进制）：13/13 PASS；zombie 击杀掉落 `mob_drop_item_entity`（type 71）仍走 `kDrops`（无 `data/minecraft/loot_table/entities/zombie.json` → `evaluateEntity` 返回 null）。

## 回归（最终源码 + heavy-r17 / rel12 二进制）

### heavy join（新探针；全部 `JOIN_OK`，仅剩 2 项既有静态注册表边界失败）

| 目标 | 耗时 | 新增检查 | 既有检查 |
|---|---|---|---|
| the-graveyard-fabric | 124.7s | `server.mob_entity_loot` 7/7；`server.hand_break_block_loot` N/A | `server.loot_*`、`server.place_*`、`server.place_persist` 等全 PASS |
| artifacts | 113.7s | `server.mob_entity_loot` 7/7（mimic → 1533）；`server.hand_break_block_loot` N/A | 同上全 PASS |
| fish-of-thieves | 183.5s | `server.hand_break_block_loot` N/A；`server.mob_entity_loot` N/A | `server.mod_block_hand_placement` / `server.mod_block_break_drop_pickup`（`coconut_door` 表 `block_state_property` → 回退自身物品）、`server.loot_*`、`server.place_*`、`server.place_persist` 等全 PASS |
| big-globe | 136.6s | `server.hand_break_block_loot` 8/8；`server.mob_entity_loot` N/A | 既有全部 PASS |

各目标失败项均为 `content.registry_data_has_mod_namespace_entries`、`content.update_tags_has_mod_namespace`（第 36/37 轮已记录的静态 Registry Data/Update Tags 边界）。

### 标准 native rel12 探针（均使用本轮修改过的 `mcchajian_bridge.dll`/`mcchajian_host.exe`）

- `worldgen_probe`：**59/59** PASS（`build/wg-r38`）
- `redstone_round3_probe`：**44/44** PASS（piston_anim=on）
- `fluids_round2_probe`：**12/12** PASS
- `mob_probe`：**13/13** PASS（zombie 击杀：Use Entity ATTACK → hurt/remove → item drop via 内置 kDrops 回退；AI 追踪、自然刷怪、`/summon` 错误路径不变）
- `functional_probe`：op **41/41**、nonop **32/32** PASS
- `container_round2_probe`：**57/57** PASS

### 严格屏幕（heavy-r17）

`large 19` 通过：`[mod] summary discovered=110 skipped=15 loaded=95 initialized=95 failed=0 jar-errors=0 mixin-targets=254`，`strict root-init=19/19`。

### Java 自测

- `CommandExecutionSelfTest` **501/501**（新增 4 项：entity 表：`killed_by_player` + `type` 谓词 + 无抢夺概率；`killed_by_player=false` 跳过 bone 池；`looting=1` 启用 `enchanted_chance` arrow 与 `enchanted_count_increase`；未知实体/原版 `zombie` 返回 null）
- `CommandSelfTest` 35/35、`TabTrimSelfTest` 12/12、`PermissionSelfTest` 54/54。

## 边界与未覆盖（如实）

- **无抢夺上下文**：近战路径 `looting` 恒 0；`enchanted_count_increase` 与 `enchanted_chance` 的 looting>0 分支已在自测验证（`loot.entity looting=1 ...`），但真实击杀路径未带附魔等级（服务端未建模玩家主手附魔/抢夺）。
- **`killed_by_player` 恒 true**：仅玩家近战（`mc_mobs_player_attack`）会触发 `spawn_drops_for`；其它死因（摔落/火焰/命令/插件）目前不会结算掉落。`furnace_smelt`（着火/抢夺熔炼）条件永不满足（无着火状态/主手附魔上下文）→ 函数被跳过。
- **`entity_properties` 仅空谓词/`type` 谓词可用**：`flags.is_on_fire`、`direct_attacker` 装备、`type_specific`（鱼奖杯/变种）、`components` 均无上下文 → 不匹配；因此 fish 实体表（大量依赖变种/奖杯/位置）多数池不会产出，实际求值会因未支持条件报错回退 kDrops（fish 生物无 kDrops 条目 → 目前击杀 fish 模组生物无掉落；本轮未以 fish 实体表作为通过项）。
- **boss/特殊掉落、装备表（`entity_equipment`）、`set_custom_data` 组件、`copy_components`**：未实现；模组实体 AI/装备/生成仍为默认（0.6×1.8、20HP、被动游荡）。
- **破块回退**：表含 `block_state_property`/`table_bonus`/模组自定义条件（graveyard 方块表多数、fish `coconut_door`、computercraft 等）→ 回退方块自身物品；无精准采集/时运/工具耐久/方块状态属性；`BlockBreakEvent#setDropItems(false)` 语义保留。
- **掉落位置**：沿用方块中心 / 生物死亡坐标；mob 掉落同 `mc_itemdrop_spawn`（拾取延迟 10 tick、零初速）；entity 表 `rolls` 随机、多次击杀才覆盖不同池（2.5% 池 3 次未触发属正常概率）。
- **JNI 边界**：upcall 期间持 JVM attach；JVM 未创建/类缺失时回退（不阻塞 tick）；`log_mob` 诊断仍受 `MCCHAJIAN_MOBS_DIAG` 门控（默认零输出）。
- 真实图形客户端不参与验证；以 Add Entity(0x01)、Set Entity Data(0x61)、背包同步(0x12/0x14/0x6A)、`Remove Entities(0x4B)`、`/execute if block`、主机制日志为证据。
