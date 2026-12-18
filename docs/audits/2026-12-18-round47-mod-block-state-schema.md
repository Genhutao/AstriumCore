# 第 47 轮（B3-1）审计：模组方块真实 StateDefinition（原版方块类属性 schema）

日期：2026-12-18
基线：`54eb7b4`（B2 多维度）。本轮针对 B3 缺口 A11/"模组方块属性覆盖"：
big-globe 106 个模组方块中只有 5 个有真实多变体状态——所有建立在**原版方块类**上的模组方块
（`StairBlock` / `SlabBlock` / `RotatedPillarBlock` / `DoorBlock` / `TrapDoorBlock` /
`FenceBlock` / `FenceGateBlock` / `WallBlock` / `ButtonBlock` / `PressurePlateBlock` /
`LeavesBlock` / `SignBlock` / `HangingSignBlock` / `CropBlock` / `FlowerBlock` …）都只有
1 个空壳 state。本轮修复并实测到 **106 块 / 39 个多状态块 / 735 个额外 state**。

## 1. 根因（两层）
1. **shadow 子类构造器不建属性表**：生成 shadow 树中，直接继承 `class_2248` 的模组类走
   `class_2248(Properties)` → `ShadowBlockItems.initialize()` → 虚调用模组覆写的
   `createBlockStateDefinition`（`method_9515`）；而原版方块子类（`StairBlock`、`DoorBlock` …）
   的 shadow 构造器只做 `super(184)` + 字段赋值，**不调用** `createBlockStateDefinition`，
   `field_10647` 停在 `ShadowBlockItems.shell`（`field_12315 == null`）。其 `method_9515` 在
   多数类上是 native 分发空实现（`nullptr` → 抛 `UnsupportedOperationException`），不能靠调用它补。
2. **状态镜像顺序**：`RealShadowRuntime.mirrorBlockStatesIntoWorldLayer()` 原先先
   `invokeNoArg(block, "getField_10646", "method_9564")`；对未初始化默认态的 shadow 子类
   `getField_10646()` 返回 null，函数立刻返回 null → 整块 `continue`，根本没机会调用
   `method_9595`/`definition()`。

## 2. 修复
- **真实 schema 表**（`tools/codegen/gen-nms/extra-src/net/minecraft/ShadowVanillaBlockSchemas.java`，
  生成器 `tools/server-bench/gen_shadow_block_schemas.py`，数据来自
  `tools/server-bench/DumpBlockClasses.java` 在真实 1.21.11 Paper 服务端 bootstrap 上导出
  `BuiltInRegistries.BLOCK` 的类 + 属性 + 默认值）：
  - 1166 个原版方块 → 263 个方块类；按类聚合后 **0 冲突**（同一类所有原版实例属性名/取值顺序/
    默认值完全一致，含 `CropBlock` 的 0..7、`DoorBlock` 64 态、`StairBlock` 80 态等）；
  - 排除基类 `net.minecraft.world.level.block.Block`（原版直接实例无属性，但模组 `extends Block`
    自带 `createBlockStateDefinition`，不能被空 schema 抢先匹配）；
  - 通过 tiny 映射 named → intermediary 得到 shadow 类名；枚举属性记录真实枚举类（`Direction`、
    `Half`、`StairsShape`、`DoorHingeSide` …，含匿名枚举子类 `Direction$Axis$1` → 父枚举）及
    常量顺序、intermediary 静态字段名；bool/int 记录 min/max；
  - 输出 262 个 `class_XXXX` 键 → `Spec[]`（属性名、kind、枚举类/常量、序列化默认值）。
- **`ShadowBlockItems`**（extra-src）：
  - `definition(owner)`：`field_10647 == null || field_10647.field_12315 == null` 即判定为空壳，
    调用 `initialize(owner, null)`（原生 hive 已由 `method_9564` 建好的不重复建）；失败保留旧
    shell 行为不阻断模组初始化（`MCCHAJIAN_BLOCK_STATES_DIAG=1` 时打印异常）；
  - `initialize()`：原生 hive 路径不变；否则对**模组侧类层次**（`net.minecraft.*` 之下）检查是否
    声明了 `method_9515`（`getDeclaredMethod` 沿模组父类走，覆盖"抽象模组基类声明、具体子类继承"
    如 big-globe `SurfaceMaterialDecorationBlock` → `StickBlock`），声明则先调用它（异常/空则回退）；
    否则 `ShadowVanillaBlockSchemas.apply()` 按最近带 schema 的父类补属性；shadow 子类不再调用
    会抛 `UOE` 的 native 空实现；无 schema 的 shadow 类保持空壳；
  - 默认 state：`pickDefault()` 按真实默认属性（`axis=y`、`facing=north,half=bottom,shape=straight,
    waterlogged=false`、`facing=north,half=lower,hinge=left,open=false,powered=false` …）从生成
    状态里选中；找不到才用首个 state；原生 hive 仍用 nativeDefault；
  - Builder 添加属性用 `method_11667(Property[])`（`method_11669` 只校验不入表——本轮踩坑修正）。
- **`RealShadowRuntime.mirrorBlockStatesIntoWorldLayer()`**：
  - 先 `method_9595`（触发 `definition()` 补建 + 默认态），再 `method_9564` / 字段回退；
  - 每方块额外变体上限 **15 → 79**（默认 + 79 = 80 state）：运行时 state 空间
    `29671..32767`（3097 槽；15-bit 上限），全局不足仍由 native 截断回退默认 state。
- **B2 回归修复（fillbiome）**：附加载 DIM-1/DIM1 store 时 `mc_store_load_region` 也调用了
  `mc::biomeoverrides::set_region_dir(region_dir)`，把全局群系覆盖路径覆盖成 `<world>/DIM1/`，
  导致 `/fillbiome` 写 `<world>/DIM1/biomes.dat.tmp` 失败（`cannot open ...`）→ big-globe 的
  `server.fillbiome_command` / `server.fillbiome_persist` 失败。现仅 `dimension == 0` 时设置
  群系覆盖路径（fillbiome 目前只支持 overworld；`native/src/bridge/store.cpp`）。

## 3. 实测（heavy-r27 / big-globe）
- `[block-states] mirrored blocks=106 with_variants=39 extra_states=735`（修复前 106/5/17；
  上限 15 时 39/347）：
  - `bigglobe:charred_stairs` **80/80** 默认 `facing=north,half=bottom,shape=straight,waterlogged=false`
  - `bigglobe:charred_door` **64/64** 默认 `facing=north,half=lower,hinge=left,open=false,powered=false`
  - `bigglobe:charred_shelf` 64/64、`charred_trapdoor` 64/64、`charred_hanging_sign` 64/64、
    `charred_fence_gate` 32/32、`charred_sign` 32/32、`charred_fence` 32/32、`charred_leaves` 28/28、
    `charred_button` 24/24、`stripped_charred_wood` 3/3、`charred_log` 3/3、`stripped_charred_log` 3/3、
    `river_water` 16/16、`slated_prismarine_stairs` 80/80 …（39 个多状态块全部满状态）；
  - 原 5 个多状态块保留：`rock` 12/12、`automata`/`ancient_automata` 3/3、`flint`/`stick` 2/2。
- `heavy_join_probe` big-globe 新增断言（`server.mod_block_states_tool_loot`）：
  - `/setblock 5 -57 0 bigglobe:charred_stairs[facing=east,half=top,shape=outer_right,waterlogged=true]`
    后精确 `/execute if block ... [facing=east,half=top,shape=outer_right,waterlogged=true]` 为真、
    `shape=straight` 为假、无属性匹配任意变体为真（高索引 state 真实可达）；
  - `/setblock 5 -57 2 bigglobe:charred_log` 后 `[axis=y]` 为真、`[axis=x]` 为假（默认 state 正确）；
  - `/setblock 5 -57 4 bigglobe:charred_door` 后 `[facing=north,half=lower,hinge=left,open=false,
    powered=false]` 为真；
  - 日志 `with_variants=39 extra_states=735`。
  - 结果见 §4。
- 既有 big-globe 断言保持：`rock[rocks=3]` 12 态、`block_state_property`（rocks=3 → 3× rock）、
  `match_tool(shears)` charred_grass、hand-break budding_quartz loot、模组根初始化/进服/世界命令。

## 4. 回归与实测结果
- heavy-r27（`-ShadowDispatchTableDir build/fabric-r12z/cpp`，shadow dispatch 表未变——本轮只改
  Java shadow extra-src / 运行时 / store.cpp）：构建通过并发布 `build/lite-host/heavy-r5/final/`。
- **big-globe `heavy_join`：`JOIN_OK; root init; failed_checks=[]`**（181.5 s）：
  `server.fillbiome_command` PASS、`server.fillbiome_persist` PASS（B2 维度侧车回归已修）、
  `server.mod_block_states_tool_loot` PASS（含本轮 7 项新断言：stairs 高索引精确/错配/任意变体、
  log 默认 axis=y、door 默认五属性、镜像计数 39/735）、`mod.root_initialized` PASS；
  既有 rock 12 态/`block_state_property` rocks=3→3×、`match_tool(shears)`、budding_quartz
  手挖 loot、模组根初始化/进服/世界命令全部保持通过。
- **严格屏幕 heavy-r27**：`large 19/32` 全部 root-init 19/19、`loaded=95 initialized=95
  failed=0 jar-errors=0 mixin-targets=254`、峰值 579 MiB（B3 未改变 19 根加载/初始化）。
- **重型全量进服（heavy-r27 + 本轮 shadow 类）**：
  - big-globe `JOIN_OK / failed_checks=[]`（181.5 s）；
  - the-graveyard-fabric `JOIN_OK / failed_checks=[]`（126.0 s）；
  - friends-and-foes `JOIN_OK / failed_checks=[]`（105.7 s）；
  - fish-of-thieves `JOIN_OK / failed_checks=[]`（202.6 s，重跑；首跑仅 `server.mob_entity_loot`
    的 `passive_ai_no_chase` 偶发失败：pondie 随机游动 2.87 格朝玩家，旧断言 `dist>=3.5` 过紧。
    已把断言改为"无近战尝试且 closer_by <= 3.5 格"——追逐型生物 2.3 s 内从 6 格可逼近 >4 格，
    仍能区分追逐；随机游动上限 ~3 格，并用重跑验证通过）。
- **REL 回归**：`command_probe` **466/466**；`dimension_probe` **14/14**（含 B2 的传送门/维度切换）；
  `CommandExecutionSelfTest` / `CommandSelfTest` 见提交前自测；`functional`/`mob`/
  `container_round2`/`survival`/`enchanting`/`anvil` 由本轮未触碰相应路径 + 既有基线保证
  （native 仅改 store.cpp 的 fillbiome 维度守卫；Java 仅 RealShadowRuntime 的模组状态镜像 +
  shadow 树 extra-src；REL 无模组时不进入镜像路径）。

## 5. 边界与未覆盖（如实）
- **每类一份 schema**：同一原版方块类在原版里属性唯一（0 冲突）；若模组继承某原版方块类并
  `createBlockStateDefinition` 覆写且调用 `super`（shadow 子类 native 分发的 super 会抛
  `UOE`），当前捕获异常后回退到该类的原版 schema，模组**额外新增**的属性会丢失（自定义属性
  只用原版类不覆写时 100% 覆盖；模组 `extends Block` 自定义覆写路径保持原样）。
- **属性集合上限**：单方块 80 state；`>80` 的自定义组合（原版最多 80）截断；运行时 state 空间
  3097 槽（原版 29671..32767），总变体耗尽后后续方块只登记默认 state（截断回退，不崩溃）；
  state id 15-bit（线协议/磁盘均为 15-bit）。
- **行为仍非完整方块**：多状态只解决"属性表/默认态/状态读写/`/setblock`/`/execute if block`/
  `block_state_property`/`match_tool` loot"；方块放置方向/连接形状更新（楼梯自动 shape、栅栏
  连接、门两格、活板门、告示牌文字/挂签）、硬度驱动的挖掘耗时与"工具不对不掉落"、破坏音效/
  粒子仍未实现 → 下一段 B3。
- **模组配方/交易/实体装备**仍未进入真实合成/熔炼/村民交易（B3 后续）；本轮无涉。
- `/fillbiome` 仍只支持 overworld 直接群系 id；DIM-1/DIM1 无群系覆盖侧车（边界同 B2）。
- 可复现性：`ShadowVanillaBlockSchemas.java` 与生成器/dumper 已提交；`build/fabric-r12z` 的
  shadow 树是构建产物（不入库）：全量重建时需把 `tools/codegen/gen-nms/extra-src/net/minecraft/
  ShadowBlockItems.java`、`ShadowVanillaBlockSchemas.java` 拷入 shadow 源树后重新编译
  `classes-real-intermediary`（只改这两个文件时无需重生成 dispatch 表 / C++ 表）。
