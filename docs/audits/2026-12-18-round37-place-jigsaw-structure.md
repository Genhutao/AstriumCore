# 第 37 轮审计：`/place jigsaw` + `/place structure` 真实拼图装配（模组 jar 模板池 / 结构 JSON / 模板）

日期：2026-12-18
基线：`8254204`（第 36 轮）。
目标：补齐第 34 轮遗留的 `/place jigsaw` 与 `/place structure` 两个显式“未实现”分支——用**真实原版拼图语义**
装配模组 jar / 世界数据包里的 template_pool + structure 模板，使模组结构内容（如 `the-graveyard-fabric` 的
祭坛/地穴）真正生成进世界并可验证。

## 此前缺口

- `/place jigsaw <pool> <target> <max_depth> [pos]` → `Jigsaw placement is not implemented ...`
- `/place structure <id> [pos]` → `Structure placement is not implemented ...`
- 模组 jar 中存在真实结构数据：`the-graveyard-fabric` 70 个 template_pool / 23 个 worldgen structure（如
  `graveyard:altar` = 1 片 `altar_01`（16×10×16，625 实心块）；`graveyard:crypt` = `crypt/start_pool/start_room`
  （27×20×27，6,949 实心块，16 个可滚转 jigsaw）+ 32 元素 `crypt/corridor_pool`；`large_walled_graveyard/
  small_crypt_pool` = `small_crypt`（18×11×10，1,447 实心块，锚点 jigsaw `graveyard:small_crypt`，
  `final_state=minecraft:ladder`））；`friends-and-foes` 31 池 / 5 结构。这些数据此前完全不可用。

## 实现（Java-only；无 native/协议改动，heavy-r16 / rel11 二进制沿用）

`PlaceCommand.java`：

| 组件 | 说明 |
|---|---|
| 模板模型 | `BlockEntry` 携带解析后的 `Nbt.CompoundTag`；`Template.jigsaws` 收集 `minecraft:jigsaw` 方块：palette `orientation` → front/top（12 种 `front_top` 方向，如 `north_up` = front north/top up；`east_up` = front east/top up），NBT `pool`/`target`/`name`/`final_state`/`joint`（默认 `minecraft:empty` / `minecraft:air` / `aligned`）。 |
| worldgen 数据源 | `data/<ns>/worldgen/template_pool/<path>.json` 与 `data/<ns>/worldgen/structure/<path>.json`：世界数据包（`world/datapacks/*/data/...`）+ 已加载模组 jar（懒索引 `modWorldgen`）；`worldgenIds()` 供 Tab 补全。 |
| 模板池 | `single_pool_element` / `legacy_single_pool_element`（`list_pool_element`/`feature_pool_element` 跳过并计入 `unsupported_elements`）；`weight` 加权随机（上限 32 份/元素、64 候选）；`fallback` 链（≤8 层，`minecraft:empty` 终止）；池不存在 → `There is no template pool with type "<id>"`。 |
| 装配 `assemble` | ① start：加权随机选元素 → 模板；**start 旋转固定 `none`**（确定性；原版随机）；若给出 target（`/place jigsaw` 的 `<target>` 或结构 JSON 的 `start_jigsaw_name`），取 start 模板中**模板顺序第一个** `name == target` 的 jigsaw，令其落在命令 pos：`origin = pos - jigsawLocal`；模板无该 jigsaw → `Failed to generate jigsaw`（附 `no starting jigsaw named ...`）；无 target 时 `origin = pos`。② 放置：实心块经 `McBlock.setBlockState(state,false)` 真实写入（BlockPlaceEvent / 存储 / Block Update 广播同 `/place template`）；**空气类 cell（air / cave_air / void_air / structure_void）跳过不挖空**（`air_cells_not_carved=true`）；`minecraft:jigsaw` 块按其 NBT `final_state` 替换（默认 air → 跳过；非 air 如 `gold_block` / `ladder` 真实写入）；palette 属性按旋转做既有 `transformProps` 变换 + 精确解析（unknown state 回退 base name，仍失败计入 `skipped_unknown`）。③ 子片扩展：对当前片每个 `pool` 非空且非 `minecraft:empty` 的 jigsaw（front/top 按片旋转变换）：取子池加权候选模板，按旋转序 `none → cw90 → 180 → ccw90` 找首个 `canAttach` 的子 jigsaw：`child.front == opposite(parent.front)` 且 `parent.joint=="rollable" || child.top == parent.top` 且 `child.name == parent.target`；子片原点 `= parentJigsawWorld + parentFrontVec - rotatedChildJigsawPos`（与 `StructureTemplate.transform` 归一化包围盒约定等价）；子片 bbox 必须完全在已装载区块/世界边界内（否则 `skipped_outside++` 尝试下一旋转/候选）；`maxDepth`：depth 0 的 start 在 `0 < maxDepth` 时扩展，子片 depth d 在 `d < maxDepth` 时继续扩展；上限 48 片 / 20,000 放置块（`capped=true`）。④ 回复：成功首行逐字原版 `Generated jigsaw at x, y, z` / `Generated structure "<id>" at x, y, z`；第二行括号注记 `(pieces=P, blocks=B[, skipped_outside=..][, unsupported_elements=..][, skipped_unknown=..][, air_cells_not_carved=true][, capped=true]; 0=<template>@x,y,z rot=..; ...)`，供协议侧独立核对片数/块数/锚定坐标/旋转。 |
| `/place jigsaw <pool> <target> <max_depth> [pos]` | `max_depth` 整数 0..8（否则 `Invalid max depth: <raw> (expected integer 0..8)`）；`target` 归一化；位置支持 `~`（仅玩家）/省略（玩家位置或世界出生点）；控制台无世界 → `No world is available.`；错误：`There is no template pool with type "<pool>"`、`Failed to generate jigsaw`（可附原因：无锚点 / start 片越界）。 |
| `/place structure <id> [pos]` | 只实现 jigsaw 结构：读 `worldgen/structure/<path>.json` 的 `start_pool`、`size`（clamp 0..8，作为 maxDepth）、可选 `start_jigsaw_name`；无 `start_pool` → 明确报 `Structure "<id>" (type "<type>") has no start_pool: /place structure only implements jigsaw structures ...`；缺 id → `There is no structure with type "<id>"`；失败 → `Failed to place structure`。 |
| `/place feature` | 仍明确未实现（无 configured-feature / 原版 feature 数据源）；文案说明 template/jigsaw/structure 已实现。 |
| Tab 补全 | `template`/`structure`/`jigsaw` 的 id 补全（数据包 + 模组 jar）；`jigsaw` 深度候选 `0..3`。 |

`heavy_join_probe.py`：
- `r19place` 数据包新增 4 个小模板（`tools/codegen/gen-place-probe-templates.py` 生成，gzip NBT/含 block entity NBT）：
  - `jig_start`（size 3×2×2：stone (0,0,0)、jigsaw `north_up` (1,0,0) `pool=jig_child_pool`/`target=r19place:attach`/`name=r19place:start`/`final_state=minecraft:gold_block`/`joint=rollable`、diamond_block (2,0,0)、stone (1,1,0)）；
  - `jig_child`（3×2×3：jigsaw `south_up` (1,0,2) `name=r19place:attach`/`final_state=air`/`joint=aligned`、emerald_block (1,0,1)、stone (0,0,0)/(2,0,0)/(1,1,0)）；
  - `jig_start_east`（同 start，`pool=jig_child_east_pool`）；`jig_child_east`（3×2×2：jigsaw `east_up` (2,0,1)，lapis_block (0,0,0)、stone (1,0,0)/(2,0,0)、stone (0,1,0)）；
  - 4 个 template_pool JSON（各单元素 `single_pool_element`）+ 2 个 structure JSON：`r19place:jig_struct`（`size:1`, `start_jigsaw_name:r19place:start`）、`r19place:jig_struct_plain`（无 `start_jigsaw_name`）。
- 检查改名/新增：`jigsaw_unknown_pool`、`structure_unknown`（旧 `jigsaw_not_implemented`/`structure_not_implemented` 删除）、`jigsaw_structure_all_ok`（27 项）、`graveyard_real_structures`（13 项）；仍归于 `server.place_command`。

## 实测证据（`the-graveyard-fabric` join，109.9s，全部 PASS）

`server.place_command` 全 PASS（含 `jigsaw_structure` 27/27 与 `graveyard` 13/13）；`server.place_persist` PASS；仅 2 项静态注册表边界失败。

### 1. 数据包 jigsaw 链（27/27）

| 场景 | 命令 | 断言（全部命中） |
|---|---|---|
| 无起始锚点 | `/place jigsaw r19place:jig_start_pool r19place:nope 1 42 100 2` | `Failed to generate jigsaw` + `no starting jigsaw` |
| 深度 0（不扩展） | `/place jigsaw r19place:jig_start_pool r19place:start 0 42 100 10` | `Generated jigsaw at 42, 100, 10`；`pieces=1`；jigsaw 位置 (42,100,10) → `minecraft:gold_block`（final_state 替换）；diamond (43,100,10)；stone (41,100,10)；子片 emerald (42,100,8) 保持 `minecraft:air` |
| 深度 1（子片附着） | `/place jigsaw r19place:jig_start_pool r19place:start 1 46 100 10` | `pieces=2`；gold (46,100,10)、diamond (47,100,10)；子片 emerald (46,100,8)、stone (45,100,7)/(47,100,7)/(46,101,7) 命中（子片原点 = 父 jigsaw 前向格 − 子 jigsaw 旋转后局部坐标 = (45,100,7)） |
| 子片旋转（cw90） | `/place jigsaw r19place:jig_start_east_pool r19place:start 1 50 100 10` | `Generated jigsaw at 50, 100, 10`；gold (50,100,10)；`east_up` 子片按 cw90 旋转：lapis 从局部 (0,0,0) → (51,100,7)；stone (51,100,8)/(51,100,9)/(51,101,7)；未旋转错误位置 (52,100,7) 仍为 air |
| 结构（锚定 `start_jigsaw_name`） | `/place structure r19place:jig_struct 42 100 20` | `Generated structure "r19place:jig_struct" at 42, 100, 20`；gold (42,100,20)、diamond (43,100,20)、子片 emerald (42,100,18)、stone (41,100,17)/(43,100,17) |
| 结构（无锚点，origin=pos） | `/place structure r19place:jig_struct_plain 46 100 20` | `Generated structure "r19place:jig_struct_plain" at 46, 100, 20`；gold (47,100,20)、diamond (48,100,20)、子片 emerald (47,100,18) |

### 2. 真实模组 jar 数据（`the-graveyard-fabric`，13/13）

| 场景 | 实际回复（节选） | 方块断言（`/execute if block`） |
|---|---|---|
| `/place structure graveyard:altar 10 100 44` | `Generated structure "graveyard:altar" at 10, 100, 44` / `(pieces=1, blocks=625, air_cells_not_carved=true; 0=graveyard:altar/altar_01@10,100,44 rot=none)` | (10,100,45) `graveyard:tg_deepslate`；(10,100,44) `minecraft:cobbled_deepslate`；(11,107,46) `minecraft:polished_deepslate_slab`；(11,104,46) `graveyard:dark_iron_trapdoor`；(12,101,50) `minecraft:deepslate_bricks` |
| `/place jigsaw graveyard:large_walled_graveyard/small_crypt_pool graveyard:small_crypt 1 30 100 44` | `Generated jigsaw at 30, 100, 44` / `(pieces=1, blocks=1447, air_cells_not_carved=true; 0=graveyard:large_graveyard/small_crypt_pool/small_crypt@29,90,39 rot=none)` | 锚定 jigsaw (30,100,44) 被 `final_state` 替换为 `minecraft:ladder`（`up_east` 锚点 → origin (29,90,39)）；(29,99,39) `minecraft:stone`；(29,91,39) `minecraft:deepslate_bricks`；(30,90,41) `minecraft:basalt` |

> 未纳入探针的重型真实结构：`graveyard:crypt`（`start_room` 6,949 实心块 / 16 jigsaw + 32 元素走廊池，size=6）与
> `haunted_house`（27,753 块模板）——单条命令写块/广播量超出当前命令回执预算（2s 等待）且会洪泛客户端更新，
> 列为后续性能/分批放置项；本轮真实模组证据用 altar（625 块）与 small_crypt（1,447 块）覆盖结构 JSON、池、
> 模板 NBT、锚点、final_state 与完整方块坐标。

## 回归（最终 Java 类；native 二进制沿用 heavy-r16 / rel11）

- 四目标 heavy join 全部 `JOIN_OK`，仅剩 2 项既有静态注册表边界失败
  （`content.registry_data_has_mod_namespace_entries`、`content.update_tags_has_mod_namespace`）：
  - `the-graveyard-fabric` 109.9s：`server.place_command`（含 27 项 datapack jigsaw/结构 + 13 项 graveyard 真实结构）
    与 `server.place_persist` 全 PASS；
  - `big-globe` 121.8s：`server.place_command`（通用 jigsaw/结构 27/27；graveyard N/A）、`server.loot_*`、
    `server.loot_block_tables`、`server.mod_block_*`、`server.place_persist` 全 PASS；
  - `fish-of-thieves` 180.8s：`server.place_command`、`server.place_mod_template`、`server.mod_block_*`、
    `server.loot_*`、持久化全 PASS；
  - `artifacts` 104.0s：`server.place_command`、`server.loot_*`、`server.mod_block_*`、持久化全 PASS。
- 自测：`CommandExecutionSelfTest` **497/497**（原 489；13l 中 2 项旧“未实现”断言替换为 10 项参数/世界/usage 断言）、
  `CommandSelfTest` 35/35、`TabTrim` 12/12、`PermissionSelfTest` 54/54。
- 本轮 Java-only（无 native/协议/数据包 ABI 改动）：严格屏幕（heavy-r16；`initialized=95 failed=0`、
  `strict root-init=19/19`）与同二进制上的 worldgen 59/59、红石 44/44、流体 12/12、`mob_probe` pass、
  `functional_probe` 41/41 & 32/32、`container_round2` 57/57 结果继续有效。

## 边界与未覆盖（如实）

- **`/place feature` 仍未实现**：无 configured-feature 注册表与 vanilla feature/地形源；模组 jar 中 `worldgen/configured_feature` 等数据未接入。
- `/place structure` 只支持 **jigsaw 结构**（`start_pool` 存在）；`start_height` / `project_start_to_heightmap` / `terrain_adaptation` / `biomes` / `spawn_overrides` / `use_expansion_hack` 均未模拟（命令 pos 即起点，不抬升到地表、不做地形贴附、不检查生物群系）。
- 拼图语义简化（文档化）：start 旋转固定 `none`（原版随机）；子片候选/旋转按加权随机候选 + 固定旋转序取首个可附着；**不做碰撞/重叠检测**（无 vanilla `free` VoxelShape 排斥）；`processors`（含 `JigsawReplacementProcessor` 的完整处理器链、`protected_block` 等）、`projection=terrain_matching`、`pool_aliases`、`liquid_settings`、`dimension_padding` 未实现（jigsaw 块仅按 NBT `final_state` 替换；无方块实体 NBT、无 processor 规则）；`list_pool_element` / `feature_pool_element` 跳过；`fallback` 仅单链（≤8）。
- **空气 cell 不挖空**（`air_cells_not_carved=true`）：仅写实心块与 final_state 非空气块；放置在地下/已有地形中时模板空气格不会清空周围方块（探针世界 y=100 为空气，不影响观测；真实洞穴/地穴嵌地生成会与地形重叠）。
- 子片 bbox 必须完全在已装载区块内，否则跳过（`skipped_outside`）；start 片越界直接失败；上限 48 片 / 20,000 块。
- 真实图形客户端不参与验证（以命令回执、`/execute if block`、服务端日志为证据）。
- Java-only：本轮未改 native/协议/数据包 ABI；heavy-r16 / rel11 二进制与第 35/36 轮一致，严格屏幕（95/0、19/19）与 worldgen/红石/流体/mob/functional/container 结果沿用；三目标 + graveyard join 与自测在本轮 Java 类上重跑。
