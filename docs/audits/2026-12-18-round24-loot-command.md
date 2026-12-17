# 第 24 轮审计：`/loot` 战利品表真实求值 + `give`/`spawn`（`insert` 明确未实现）

日期：2026-12-18
基线：`f243bb4`（第 23 轮；执行器 72，占位 11；`/loot` 仍是"无 loot table 解析/上下文数据源"占位）。
目标：实现真实战利品表求值器，并把 `/loot give`（入包+同步）与 `/loot spawn`（真实掉落物实体）
接到真实数据源（启用的世界数据包 + 已加载模组 jar 的 `loot_table` JSON）。

## 结果

- 真实执行器 **72 → 73**；"明确报错"占位 **11 → 10**：
  `attribute data debug fillbiome place publish recipe setidletimeout spectate transfer`。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增检查 `server.loot_command` **PASS**（8 项子条件全真）。
- `CommandExecutionSelfTest`：**367/367 PASS**（350 + 17 项 `/loot` 断言：真实求值语义 + 错误路径）；
  `CommandSelfTest` 35/35、`TabTrim` 12/12（见回归）。
- 三目标 join 回归：`fish-of-thieves` / `artifacts` / `big-globe` 均 `JOIN_OK`、`server.loot_command` PASS
  （`loot_mod` 分别用 `fishofthieves:banana` / `artifacts:anglers_hat` / `bigglobe:charred_door`；
  入包合并后 `0x14` count=2；`content.mod_items_*` 含重连 reload 全部 PASS；仅剩 2 项静态注册表边界失败）。
- 严格屏幕与既有探针回归：全量严格屏幕（heavy-r8 + r12z）`initialized=95 failed=0`、`strict root-init=19/19`、
  exit=0；`functional_probe` op 41/41、nonop 32/32；`container_round2` 57/57；`CommandSelfTest` 35/35；
  `TabTrim` 12/12。
- **本轮发现并记录的真实存档边界（下一轮优先修）**：`heavy_join` 的 `/loot spawn` 与模组方块手持闭环
  都会在 `dirty` 区块留下运行时方块 state（29671..32767，超出原版注册表 0..29670）。宿主退出写回时
  region 写回报 `rc=-5: block stateId <29745/29752> ... not representable (registry states=29671)`，
  导致本次 `dirty` 区块（含普通方块改动）不落盘；玩家数据 `.dat` 在此前已保存（`mod_item_reconnect.saved=true`）。
  该错误在第 22 轮 fish 日志中已存在（当时仅影响世界方块改动，未被检查项覆盖）。修复方向：模组方块
  持久化（侧车记录 `(pos, mod_id)` 并在加载/模组注册后恢复）+ 无法表示 state 时的安全降级（不整块失败）。
- 探针修正（真实问题）：基线 `summon zombie` 原先在 (20,100,16)，运行较慢/较重的目标（big-globe）
  中僵尸会走到出生点把探针玩家打死（health=0 → 玩家数据写回校验失败、重连背包为空）；现召回到
  (2000,100,2000) 远离玩家（仍校验 `Summoned new` + Add Entity）；重连前 `pre_counts` 改为聚合全部
  背包帧（0x12/0x14/0x6A）最大数量（`/give` 与 `/loot give` 只发单槽 0x14）。

## 实测证据（fish-of-thieves join，`evidence.server_loot`）

数据包 `r19probe` 新增 `loot_table/loot_test.json`（`minecraft:diamond` ×2）与
`loot_table/loot_mod.json`（模组物品 `fishofthieves:banana`）：

| 命令 | 实际结果 |
|---|---|
| `/loot give HeavyProbe r19probe:loot_test` | 回复 `Gave 1 item stack(s) (2 item(s)) from loot table r19probe:loot_test to 1 player(s) [HeavyProbe]`；0x14 槽 41 count=2 itemId=898（diamond） |
| `/loot give HeavyProbe r19probe:loot_mod` | 回复 `Gave 1 item stack(s) (1 item(s)) from loot table r19probe:loot_mod ...`；0x14 槽 39 count=2 itemId=**1508**（`fishofthieves:banana`，与已有 1 个合并） |
| `/loot spawn 2 -59 1 r19probe:loot_test` | 回复 `Dropped 1 item stack(s) from loot table r19probe:loot_test at 2 -59 1`；收到 `Add Entity id=12 type=71 (item)` @ (2.45,-58.54,1.53) —— 真实 `World.dropItemNaturally` 掉落物实体 |
| `/loot insert 2 -59 1 r19probe:loot_test` | `Loot insert is not implemented: this runtime has no Java/native container slot write bridge ... /loot give and /loot spawn are real. Nothing was inserted.` |
| `/loot give HeavyProbe r19probe:nope` | `Unknown loot table: r19probe:nope` |

说明：`loot_mod` 的模组物品按目标声明的首个模组物品生成（fish：`fishofthieves:banana`；big-globe：
`bigglobe:charred_door`；artifacts：`artifacts:anglers_hat`），验证「数据包战利品表 → 运行时模组物品」
以及入包合并（`0x14` count=已有+1）。

## 自测证据（`CommandExecutionSelfTest`，临时数据包 8 张 loot table）

- `test`（`alternatives` + `set_count`=3）→ 1 栈 3 个 `stick`；
- `roll2`（`rolls:2` + `{"min":2,"max":2}` 均匀）→ 2 栈各 2 个 `diamond`；
- `group`（`emerald` + `gold_ingot` `constant` 2）→ 1 emerald + 2 gold_ingot；
- `zerochance`（`random_chance` 0.0）→ 空结果；
- `badfun`（`minecraft:set_nbt`）→ 明确报错 `... loot function minecraft:set_nbt is not supported`；
- `badentry`（嵌套 `minecraft:loot_table` 指向不存在表）→ `Unknown loot table: r19test:nope`；
- `baditem`（`minecraft:not_an_item`）→ `... unknown item minecraft:not_an_item`；
- 命令错误路径：`/loot` 用法、未知动作、`/loot give Nobody r19test:test` → `Player not found: Nobody`、
  `/loot give Nobody r19test:nope` → `Unknown loot table: r19test:nope`、`/loot spawn` 非法坐标 / 无世界 /
  未知表、`/loot insert` 明确未实现。

## 实现

| 组件 | 说明 |
|---|---|
| `LootTables`（新，`com.mcchajian.rt.command`） | 数据源：启用世界数据包（`/datapack` 真实生效）与已加载模组 jar 的 `loot_table/`（兼容 `loot_tables/`）JSON（经 `CommandFunctions.readResourceText`）。求值：`pools`（`rolls` 整数/`{min,max}`/`{type:"constant"|"uniform"}`、`bonus_rolls` 非零明确报错）、加权抽取（`weight`；非零 `quality` 明确报错）、条目 `minecraft:item`/`empty`/`alternatives`/`group`/`loot_table`（嵌套深度 ≤8 + 环检测）、`set_count`（常量/区间/`add`）、条件 `random_chance`（`type`/`condition` 两种键）；物品解析：`minecraft:*` → `Material.matchMaterial`，模组命名空间 → `ModItemRegistry.runtimeIdFor`（未注册明确报错）；超堆叠自动拆栈；上限 512 栈。`listIds()` 扫启用数据包 + 模组 jar 供补全；不支持的函数/条件/条目类型/字段一律 `IllegalArgumentException` 带原因，不静默忽略。 |
| `LootCommand`（新） | `/loot give <@s\|@a\|player> <table>`（先校验表存在；每个目标独立掷一次；逐栈 `Player.getInventory().addItem` → 真实背包同步；满包报告未放入数量）；`/loot spawn <x y z> <table>`（`World.dropItemNaturally` 生成真实掉落物实体，模组物品走运行时 item id；失败带已生成数量报错）；`/loot insert` 明确未实现（无 Java/native 通用容器写入桥，不伪造插入）；补全：动作、玩家、启用数据包/模组 jar 的 loot table id。 |
| `CommandFunctions` | 新增 `readResourceText(ns, rel)` 与 `worldDatapackDirs()`（`/datapack` 启停/顺序真实生效）。 |
| `McItem.spawn` | 模组物品分支：`itemId` 取运行时 item id（`getModItemRuntimeId` 或 `ModItemRegistry.runtimeIdFor`），空组件补丁 → `World.dropItem / dropItemNaturally` 可生成模组物品掉落物实体（拾取走 `McItem.collectItem` 运行时 id 分支）。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 72→73；`missingReason` 删除 `loot` 占位（剩余 10）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 73；8 张临时 loot table + 17 项断言（上列）。 |
| `heavy_join_probe` | `write_probe_function_pack(world, mod_item)` 写 `loot_test`/`loot_mod`；4b-sexies 在模组物品/实体测试之后、手持方块测试之前执行（避免槽位与合并计数耦合）；按目标首模组物品校验；`server.loot_command`。 |

## 边界与未覆盖（如实）

- **`/loot insert` 未实现**：容器槽位在 native 侧，Java 无通用容器写入桥；命令明确报错且不插入任何物品。
- **求值子集**：不支持战利品上下文（无 luck/击杀者/附魔/抢夺/爆炸衰减/工具条件/位置条件/实体属性/记分板条件）、
  `bonus_rolls`（非零）、`quality`（非零）、`set_nbt`/`set_name`/`set_damage`/`set_potion`/`enchant_randomly`/
  `apply_bonus`/`explosion_decay` 等函数、`minecraft:dynamic`/`minecraft:tag`/`minecraft:sequence` 等条目类型；
  遇到这些字段明确报错（不静默忽略、不伪造结果）。
- 随机源为进程内 `ThreadLocalRandom`（不可复现、与 vanilla 的 `RandomSource` 派生不同）；`rolls` 不做幸运加成。
- `loot_mod` 依赖目标模组已注册对应物品；未注册的模组物品明确报 `unknown mod item`。
- 数据包启停（`/datapack`）真实影响 loot table 查找：禁用包含该表的包后 `/loot` 报 `Unknown loot table`。
- 本运行时没有原版 `minecraft:*` loot table 文件（不随运行时分发）；`/loot` 的表来自世界数据包或模组 jar
  （模组 jar 中带 loot_table 的模组可被直接使用）。
- **已确认的既有边界（与 `/loot` 无直接关系但被本轮探针暴露）**：已放置/`/setblock` 的模组方块
  （运行时 state ≥29671）目前无法写入 region 存档：退出写回时该 `dirty` 区块报
  `rc=-5 ... stateId ... not representable`，整块不落盘（玩家数据 `.dat` 已先保存）；模组方块与同区块
  方块改动在重启后丢失。已列入下一轮优先事项（模组方块持久化 + 安全降级）。
