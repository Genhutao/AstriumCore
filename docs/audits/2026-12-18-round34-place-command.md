# 第 34 轮审计：`/place`（结构模板真实放置：数据包 + 模组 jar；最后一个占位命令清零）

日期：2026-12-18
基线：`77d29eb`（第 33 轮；执行器 82，占位 1：`place`）。
目标：实现原版 `/place` 的最后占位——真实放置结构模板（`/place template`），并让**重型模组自带的
结构模板**（如 fishofthieves 的 `guardian_fruit_tree_*`、graveyard 的祭坛/地穴等）能真正落入世界；
`feature` / `jigsaw` / `structure` 分支如实报未实现（本运行时无对应注册表/数据源）。完成后 86 个
已知命令名**全部**有真实执行器或原生实现（占位命令 0 个）。

## 实现

| 组件 | 说明 |
|---|---|
| `PlaceCommand`（新，`command/builtin`） | 语法对齐原版：`/place template <template> [pos] [rotation] [mirror] [integrity] [seed] [strict]`；另有 `feature` / `jigsaw` / `structure` 分支明确报未实现。权限 `minecraft.command.place`；补全动作/模板 id（数据包+模组 jar，≤60）/rotation/mirror/strict。 |
| 模板来源 | ① 世界数据包 `<world>/datapacks/<pack>/data/<ns>/structure/<path>.nbt`（也兼容 `structures/`；world 目录取 `MCCHAJIAN_LEVEL_DAT` 父目录 → `NativePlayerData.serverDir()`）；② **已加载模组 jar**（`ModLoader.loadedJarPaths()` 扫描 `data/<ns>/structure/<path>.nbt`，进程内缓存索引）——可放置模组自带结构。 |
| 模组模板盘点 | 三目标 heavy-join 模组目录中 5 个模组 jar 共 **296 个 distinct 结构模板**：graveyard 217、friendsandfoes 50、roadweaver 17、fishofthieves 7、farmersdelight 5（按目标目录重复计数 1654 条 `.nbt` 条目 / 15 jar）；`/place template` 均可按 `<ns>:<path>` 直接放置（本机实测 fish 模板）。 |
| 模板格式 | gzip NBT（1.21.11 模板）：`size`、`palette`（`Name` + 可选 `Properties`）、`blocks`（`pos`/`state`/可选 `nbt`）、`entities`；`Nbt.fromNamedBytes`（回退 `fromBytes`）解析；校验尺寸（≤512³）、palette 上限 4096、blocks 上限 20000、pos 在 size 内、state 索引合法。 |
| 放置语义 | 原点 `pos`（绝对整数 / 玩家 `~`/`~N`；省略 = 玩家方块位置或世界出生点；控制台省略且无世界 → 明确报错）；模板包围盒所有区块必须已装载（`BlockStates.positionError` → `That position is not loaded` / `That position is out of this world!`）；逐方块经 `McBlock.setBlockState(state, false)` 真实写入世界（StoreView/存档/Block Update 0x08/BlockPlaceEvent 语义），dirty 区块随存档写回。 |
| rotation / mirror | `rotation`：`none`/`clockwise_90`/`180`/`counterclockwise_90`；`mirror`：`none`/`left_right`/`front_back`。先镜像后旋转、按包围盒归一化；同步变换方块状态属性：`facing`（水平四向镜像+旋转；上下不变）、`axis`（90/270 交换 x↔z）、`rotation`（0..15 告示牌/旗帜，镜像与旋转公式）、`shape`（楼梯直形保持；楼梯角形状左右互换近似；铁轨拐角未单独映射）；其它属性原样保留。模组方块：`BlockStates` 的命名空间路径忽略 palette 属性并落到运行时默认 state（单状态模组方块，见边界）。 |
| integrity / seed / strict | `integrity` 0..1 默认 1.0：按模板 blocks 顺序用 `java.util.Random(seed)` 逐块抽样，`nextFloat() > integrity` 的块跳过（不写，保留原方块；附注丢弃数）；`seed` 默认 0；`strict` 字面量（须在 seed 后）：palette 预解析发现无法解析的方块状态 → 整条失败且不写任何方块；非严格模式跳过未知块并在成功行后附注。 |
| 文案 | 成功：`Loaded template "<id>" at x, y, z`（原版 en_us `commands.place.template.success`）；未知模板：`There is no template with id "<id>"`；失败：`Failed to place template`；附注行用括号列明跳过/未写/integrity 丢弃/未应用 block-entity NBT/未生成 entities。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 82→83；删除最后一个 `place` 占位分支；`missingReason` 仅保留防御默认（86 个已知命令名现全部有执行器/原生实现）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 83；13l：usage/name/permission/未知动作、`feature`/`jigsaw`/`structure` 明确未实现、`template` 参数校验（rotation/mirror/integrity/seed/位置/strict 字面量/过多参数/无世界）；删除 `gap.place` 占位断言。 |
| `heavy_join_probe` | 新增 `write_place_template_pack`（`r19place` 数据包含 `place_test` / `place_bad`，base64 内嵌，生成器 `tools/codegen/gen-place-probe-templates.py`）；4b-tricies：`/place` 全流程；5b 重启后校验旋转后的楼梯块仍在（`server.place_persist`）。 |

## 实测证据（fish-of-thieves；`server.place_command` 17/17、`server.place_mod_template` PASS）

| 项目 | 实际结果 |
|---|---|
| 错误/边界 | `/place` → `Usage: /place ...`；`/place bogus` → `Unknown place action: bogus ...`；`/place feature|jigsaw|structure` → 明确 `... placement is not implemented ... only /place template is implemented`；未知模板 → `There is no template with id "r19place:nope"`；`(2000,100,2000)` → `That position is not loaded`；`bad`/`2.0`/`abc`/`abc 100 2` → `Invalid rotation/mirror/integrity/seed/position ...`。 |
| 6 组 rotation/mirror 场景（`place_test` 9 块，`/execute if block` 逐块校验 54/54） | `none/none`@(2,100,2)、`clockwise_90`@(8,100,4)、`left_right`@(2,100,10)、`front_back`@(8,100,10)、`counterclockwise_90`@(14,100,4)、`clockwise_90+front_back`@(20,100,2) 全部 9/9 命中：`oak_stairs[facing=north]`→`east`/`south`/`north`/`west` 等、`oak_log[axis=x]`→`axis=z`（90/270）、位置按尺寸交换（3×2×2→2×2×3）。 |
| 非严格 vs 严格（`place_bad`：stone + `minecraft:no_such_block`） | 非严格@(26,100,2)：`Loaded template ...` + `(1 block(s) skipped: unsupported block state (minecraft:no_such_block))`，stone 写入、另一格保持空气；严格@(30,100,2)：`Failed to place template`，两格都保持空气（未写任何方块）。 |
| integrity/seed | `place_test`@(34,100,2) `none none 0.5 42`：`(5 block(s) dropped by integrity=0.5 (seed=42))`；按 `java.util.Random(42).nextFloat()` 序列独立复算，4 块命中（stone/log/stairs 各按位置校验）、5 块保持空气。 |
| 模组 jar 模板（fish） | `/place template fishofthieves:guardian_fruit_tree_1 2 100 20` → `Loaded template "fishofthieves:guardian_fruit_tree_1" at 2, 100, 20 \| (3 block-entity NBT payload(s) not applied)`；13×8×13、88 块真实落盘：`(4,100,24)`=`minecraft:prismarine`、`(8,101,26)`/`(5,104,26)`=`fishofthieves:prismarized_log`、`(4,104,26)`=`fishofthieves:budding_prismarized_log` 全部 `/execute if block` 命中（模组方块进入世界并可被查询/破坏）。 |
| 重启持久化 | 重启重连后 `/execute if block 9 100 5 oak_stairs[facing=east]` 命中（`clockwise_90` 放置结果，`server.place_persist` PASS）；落盘 region 由原生存档写回。 |

## 回归

- 三目标 join：`fish-of-thieves`（170.1s）/ `artifacts`（92.8s）/ `big-globe`（108.2s）均 `JOIN_OK`；`server.place_command` /
  `server.place_mod_template`（fish）/ `server.place_persist` + 既有 recipe/data/fillbiome 等全部 PASS；仅剩 2 项
  静态注册表边界失败。
- 全量严格屏幕（heavy-r12 + r12z）：`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。
- 本轮 Java-only + probe/生成脚本（无 native 改动）；native 相关回归沿用第 31 轮同一二进制
  （`worldgen_probe` 59/59、红石 44/44、流体 12/12、`mob_probe` pass、`functional_probe` 41/41 & 32/32、
  `container_round2` 57/57）。
- 自测：`CommandExecutionSelfTest` **489/489**（472 + 17 项 `/place` 断言）、`CommandSelfTest` 35/35、
  `TabTrim` 12/12、`PermissionSelfTest` 54/54。

## 边界与未覆盖（如实）

- **`/place feature|jigsaw|structure` 未实现**：运行时没有原版 configured-feature、template-pool、structure-start
  注册表/数据源，命令明确报未实现并提示仅 `/place template` 可用（不伪造放置）。需要真实原版世界生成
  结构/特征系统才能补齐（大缺口，见差距清单）。
- **模板内容降级**：① `blocks[].nbt`（block-entity NBT：箱子内容/告示牌文本/结构方块元数据等）不应用（fish
  模板 3 个 structure_block 的 NBT 被忽略并附注）；② `entities` 不生成（附注数量）；③ 模组方块 palette 属性
  被忽略（命名空间方块落运行时默认 state；`BlockStates` 模组路径不解析属性）；④ 部分方块状态属性未变换
  （楼梯角形状仅左右互换近似；铁轨拐角/`orientation`/`rail_shape` 等未映射；`waterlogged`/`open`/`half`/
  `type`/`hinge` 等原样保留）。
- **integrity 语义偏差**：Paper 1.21.11 `PlaceCommand` 字节码里 `integrity >= 0` 时跳过 `BlockRotProcessor`
  （0..1 范围内疑似不生效）；本运行时按文档语义真实按概率丢弃并附注；`Random` 抽样顺序为模板 blocks 顺序。
- **strict 语义**：原版 `strict` = `setKnownShape`；本运行时解释为"palette 有无法解析的方块状态则整条失败且不
  写任何方块"，非严格跳过未知块并附注。
- **模板来源**：仅世界数据包 + 已加载模组 jar（`data/<ns>/structure|structures/*.nbt`；三目标模组共 296 个 distinct 模板）；不含原版内置
  模板（服务端无 vanilla 模板 jar 可读）与客户端资源包。
- **未验证**：真实图形客户端渲染放置后的结构（以 `/execute if block` 与落盘 region 解析为证据）；超大模板
  （>20000 块）明确拒绝；跨区块边界模板未单独实测（鱼模板 13×8×13 跨 3 区块已覆盖装载检查路径）。

## 命令清单现状（86 个已知命令名）

- 真实执行器 **83** 个（`IMPLEMENTED`）+ `setworldspawn`（原生世界更新/广播/持久化，`worldspawn_probe` 验证）
  + 其余 2 个由既有注册路径（权限表/别名/native）覆盖；`registerInto` 实测 86 个名字全部可分发，
  **显式占位命令 0 个**。
- `/place` 为最后一个被清除的占位；`/recipe` 于第 33 轮清除。
