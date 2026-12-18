# 第 42 轮审计：模组方块真实多变体 state / 属性 / 工具上下文与方块状态条件

日期：2026-12-18
基线：`4251fc3`（第 39/40 轮）。
目标：补齐模组方块长期缺失的真实属性/状态语义：
1. 此前模组方块一律只有 1 个默认 state（`BlockStates.resolve` 忽略 `[props]`），无法表达 `facing/half/rocks/waterlogged/...`；
2. `block_state_property` 条件不支持 → 所有依赖方块状态的模组方块表（`charred_door`、`rock`、`mango_fruit`、
   `coffin` 等 35+ 张）报错回退；
3. `match_tool` 只有空谓词；`table_bonus` / `apply_bonus` 缺失 → 剪刀/精准采集/时运掉落分支无法真实求值；
4. 破块战利品求值不带破坏者主手工具上下文（第 38 轮只有 looting/smelts 的实体上下文）。

## 实现

### 1. 运行时方块多变体 state（native：`regstate_runtime.cpp` + `jvm_host.cpp`；Java：`RealShadowRuntime`）

- `RuntimeBlock` 增加 `state_count`；全局 `g_next_state` 顺序分配 15-bit state（29671..32767）。
  默认 state 仍随 `regRegisterRuntimeBlock` 分配（行为不变）；新增 `mc_reg_runtime_extend_states(block_index, count)`
  → 返回 `(alloc<<16)|first_state`（空间不足按剩余截断，至多 256/次）；`mc_reg_runtime_state_count`。
  所有 state（含变体）都进入 `g_state_to_block`（`block_of_state` 正确）；`mc_reg_runtime_reset` 重置计数。
- JNI `regExtendRuntimeBlockStates(II)I`、`regRuntimeBlockStateCount(I)I`；`NativeBridge` 声明。
- `RealShadowRuntime.mirrorBlockStatesIntoWorldLayer()`（在 `ModContentBridge.onModsInitialized` 中、标签扫描之后调用一次）：
  - 对每个已镜像模组方块，读取真实 shadow `Block` 的 `getField_10646()`（defaultBlockState）与
    `getField_10647()`（StateDefinition）：`method_11662()` 枚举可能 state；每个 state 经 `method_11656()`
    （兜底 `field_24738`）读 `Property -> value`，`method_11899()` 取属性名、`method_11901(Comparable)` 取值名；
  - 默认 state：登记属性表/硬度（`field_23172` destroySpeed）/`requiresCorrectToolForDrops`（`field_25184`），
    并以默认 state 的 `lightEmission`（`field_23167`）作为运行时方块发光值注册；
  - 变体：每方块至多 15 个额外 state（含默认共 16）；分配成功才登记（`stateId -> props token` / `Map` /
    `blockId -> token -> stateId` / `stateId -> blockId` 反向表）；与默认 state 属性相同的组合不重复分配。
  - `[block-states] mirrored blocks=... with_variants=... extra_states=... variants=[...] props=[...]` 日志
    （`MCCHAJIAN_BLOCK_STATES_DIAG=1` 时逐块输出 hardness/requires_tool/light/tool）。
- `RealShadowRuntime` 查询 API：`runtimeBlockStateFor(blockId, token)`（默认属性为基准合并显式属性 → 精确查表；
  未知属性/未知值回退默认 state，兼容既有模板）、`runtimeBlockStateProps`/`runtimeBlockStatePropsMap`、
  `runtimeBlockStateHardness`、`runtimeBlockStateRequiresTool`、`runtimeBlockToolType`。
- `BlockStates.resolveInternal` 模组分支：解析 `[props]` → `runtimeBlockStateFor`；`statePropsOf(state)` /
  `statePropsKnown(state)`：运行时 state 属性已知 = 已登记；shadow StateDefinition 为空壳的模组方块返回 unknown。
- `ExecuteCommand` `if block`：模组方块（`resolved.material == null`）无属性 token 时按方块类型匹配任意变体
  （`runtimeBlockIdForState(raw) == resolved.blockId`）；带属性时精确 state 比较；原版方块保持既有精确 state 比较。

### 2. 工具上下文与方块状态战利品（Java：`LootTables` / `InventoryBridge` / `BlockStates`）

| 组件 | 说明 |
|---|---|
| `LootTables.ToolInfo` + 私有 `BlockContext`（ThreadLocal） | `evaluateBlock(blockId, props, tool, propsKnown)`：破坏方块时的真实属性 + 主手工具（原版 Material 小写名 / 模组物品 id + `fortune`/`silk_touch`）；`evaluateBlock(blockId)` 仍为无上下文（`/loot`）。 |
| `minecraft:block_state_property` | 有方块上下文时：`block` 匹配 + `properties` 全部等于被破坏 state 的真实属性；`/loot` 无上下文 → 明确报错；模组方块属性未知（shadow StateDefinition 为空壳）→ 明确报错（消息含 `shadow StateDefinition is a shell`），调用方回退自身物品（不伪造属性、不静默零掉落）。 |
| `minecraft:match_tool` | 谓词 `items`（字符串/数组；`minecraft:shears` 等原版 → 主手 Material 名；`ns:path` → 模组物品 id；`#tag` 不支持）与 `predicates.minecraft:enchantments`（`silk_touch` / `fortune`，`levels.{min,max}`；数组/对象/字符串形式）；无工具上下文且谓词非空 → false；空谓词 → true。 |
| `minecraft:table_bonus` | `chances[level]`（level = 主手时运等级；无工具/无时运 = 0 → `chances[0]`）；`enchantment` 非 fortune → level 0。 |
| `minecraft:apply_bonus` | `uniform_bonus_count`（时运>0 时追加 `0..bonusMultiplier*level`）与 `ore_drops`（`max(1, random(0..level+1))` 倍增）；无时运 = no-op；未知公式明确报错。 |
| `minecraft:set_count`/其他函数 | 函数级 `conditions` 先求值（如 `rock` 的多个 `set_count` 分别以 `block_state_property rocks=N` 门控）。 |
| `InventoryBridge.heldToolInfo(entityId)` | 主手 `ItemStack` → `ToolInfo`（附魔 `FORTUNE`/`SILK_TOUCH`；模组物品 id；原版 Material 名）。 |
| `InventoryBridge.evaluateBlockDrop(blockState, entityId)` | 生存破块：`blockIdOfState` + `statePropsOf` + `statePropsKnown` + `heldToolInfo(entityId)` → `evaluateBlock(...)`；JNI 签名 `(II)[I`，native `inventory_block_drop_stacks(..., actor_entity_id, ...)` 从 `entry.payload_entity_id` 传入。表含不支持字段/属性未知 → 返回 null → 旧自身物品回退（不静默丢）。 |
| `BlockStates.dropBlock(..., oldState, blockId)` | `/setblock|/fill ... destroy`：同样带入 `statePropsOf(oldState)` / `statePropsKnown(oldState)`，无工具上下文（空手语义）；回退自身物品。 |
| `ModRegistrySync` | 扫描 `minecraft:block` 的 `mineable/<tool>` 标签 → `RealShadowRuntime.setRuntimeBlockToolType(blockId, tool)`（供后续挖速/工具需求判定；本轮已登记未用于计时）。 |

## 实测证据（`big-globe`，169.5s，`failed_checks=[]`；新增 `server.mod_block_states_tool_loot` 13/13）

`[block-states] mirrored blocks=106 with_variants=5 extra_states=17 variants=[bigglobe:flint:2/2; bigglobe:rock:12/12;
bigglobe:automata:3/3; bigglobe:ancient_automata:3/3; bigglobe:stick:2/2]
props=[bigglobe:flint[waterlogged=false]; bigglobe:rock[rocks=1,waterlogged=false]; bigglobe:automata[state=0];
bigglobe:ancient_automata[state=0]; bigglobe:stick[waterlogged=false]; bigglobe:rope_anchor[has_rope=false]]`

| 断言 | 实际结果 |
|---|---|
| 多变体精确解析 | `/setblock 3 -57 0 bigglobe:rock[rocks=3,waterlogged=false]` → `Changed the block at 3, -57, 0`；`/execute if block 3 -57 0 bigglobe:rock[rocks=3,waterlogged=false]` **命中**；`[rocks=1,waterlogged=false]` **不命中**（精确 state 不同）；`/execute if block 3 -57 0 bigglobe:rock`（无属性）**命中**（任意变体）；`/setblock 3 -57 2 bigglobe:rock[rocks=6,waterlogged=true]` 后 `[rocks=6,waterlogged=true]` 命中（12 态中另一变体） |
| `block_state_property`（真实属性 → 数量） | 生存空手破 `rock[rocks=3,waterlogged=false]`：块变空气；掉落物实体 0x61 = `{item_id=1589 (bigglobe:rock), count=3}`（`rock` 表 `set_count` 3 由 `block_state_property rocks=3` 门控；`rocks=1` 时 count 1） |
| `match_tool`（剪刀） | 主手 `minecraft:shears`（hotbar 0）生存破 `bigglobe:charred_grass`：块变空气；掉落物实体 0x61 = `{item_id=1520 (bigglobe:charred_grass), count=1}`（`alternatives` 首分支 `match_tool items=[minecraft:shears]`；空手时走 12.5% 灰烬分支） |
| 空壳模组方块回退 | `bigglobe:charred_door`（blockstate JSON 有 32+ 属性组合，但 shadow StateDefinition 为空壳）：`[loot] hand-break block table fallback for state=29745: ... block_state_property needs block-state properties, but block bigglobe:charred_door has no mirrored state definition (shadow StateDefinition is a shell)` → 回退自身物品；既有 `server.mod_block_break_drop_pickup` / `server.hand_break_block_loot` 保持 PASS（`budding_quartz` 表不含 block_state_property → `rough_quartz` 由 `hand_break_block_loot` 验证） |

## 回归（最终二进制 rel19 / heavy-r22）

- **big-globe**（169.5s，heavy-r22）：`failed_checks=[]`；`server.mod_block_states_tool_loot` 13/13，
  `server.mod_block_break_drop_pickup`、`server.hand_break_block_loot`、`server.loot_*`、`server.place_*` 等全 PASS。
- **fish-of-thieves**（201.8s）：`failed_checks=[]`；`server.mod_block_hand_placement`、
  `server.mod_block_break_drop_pickup`（`coconut_door` shell 表回退自身物品）、`server.hand_break_block_loot`
  （N/A）、`server.mob_entity_loot` 等全 PASS。
- **自测**：`CommandExecutionSelfTest` 503/503、`CommandSelfTest` 35/35、`TabTrim` 12/12、`PermissionSelfTest` 54/54。
- **标准 native rel19 探针**：worldgen 59/59；redstone-round3 44/44、round2 50/50；fluids 12/12；mob_probe 13/13；
  functional op 41/41、nonop 32/32；container_round2 57/57。
- **严格屏幕 heavy-r22**：`loaded=95 initialized=95 failed=0`，`strict root-init=19/19`。

## 边界与未覆盖（如实）

- **shadow 空壳 StateDefinition（核心技术阻塞）**：shadow 树的 `Block` 构造函数（`class_2248.<init>`）只调用
  `ShadowBlockItems.shell(this)` 建立空 StateDefinition，不调用模组 `Block` 子类覆写的 `createBlockStateDefinition`；
  且 `StateDefinition$Builder.create` 在 dispatch 表中为 `nullptr`（shadow 字节码 `cannotDispatch`）。因此**自定义模组
  `Block` 子类**（不经 shadow 原版方块子类）的属性集合/默认值无法从 Java 运行时获得：本轮 big-globe 106 个方块仅 5 个
  （通过 shadow 原版子类构造器）有真实状态定义；`charred_door`、`mango_fruit`、`coffin` 等 shell 方块仍为单 state，
  `block_state_property` 表回退自身物品。要覆盖全部模组方块属性，需在 shadow 生成/织入层为模组方块调用
  `createBlockStateDefinition` 并提供真实 `Builder.create` 实现（生成物改动，不在 Java 运行时范围内）。
- **硬度/工具本轮只提取与登记，尚未驱动挖速/工具需求**：`destroySpeed`（`field_23172`）、
  `requiresCorrectToolForDrops`（`field_25184`）、`mineable/<tool>` 标签（`runtimeBlockToolType`）已进入运行时状态表，
  但生存破块仍沿用既有即时破坏语义（未按硬度累积进度、未按正确工具门控掉落）；原版/模组矿速（木/石/铁/钻/金/下界合金
  与效率附魔）未接入。计划在后续轮次实现（需同步调整依赖生存 0.15s 破块的探针为按真实时长轮询）。
- **`bigglobe:rope_anchor`**：默认属性 `has_rope=false` 可读，但 `possible states` 仅 1 个（shadow 定义不完整）→ 无变体；
  `has_rope=true` 的 `spelunking_rope` 第二池无法触发（回退标准：仅 `rope_anchor` 自身）。
- 未覆盖：blockstate JSON 仅作辅助参考未用于属性推导（不伪造默认值）；`match_tool` 的 `#tag`/durability/components
  谓词不支持（无上下文 → false）；`apply_bonus` 其它公式明确报错；`copy_state`/`copy_components` 仍 no-op；
  `block_state_property` 在 `/loot give|spawn` 无方块上下文 → 明确报错（与旧"condition not supported"同为显式失败）。
- 真实图形客户端不参与验证；以命令回执、`/execute if block`、Block Update、0x61 掉落物物品元数据与宿主日志为证据。
