# 第 133 轮（round 95）：roguelike `dungeon here` 真实生成并写入世界——结构集/随机/方块状态/形状/支撑链补齐

> **round 97 勘误（2026-12-24，B4-78）**：本文“虚空 fixture / 基岩 y=-4 / 335 diff / 228 非空气块 / y -4..7 / 地下层因 `Fill.SUPPORTED` 跳过”等数字与解释基于旧 `scan_region.py` 读取器 bug（把 Anvil section 的 `Y` 当世界 y，且每段仅读 1/16 顶层 256 格），**已作废**。fixture 实为平坦世界（原点列：草方块 y=-60、泥土 -61..-63、基岩 -64；676 chunks）；修正后的完整读取与重算见 `docs/audits/2026-12-24-round96-97-mod-world-content-verify.md` 与 `tools/server-bench/world_region_scan.py`。本文“首次真实世界写入、命令/结果捕获、结构集/随机/方块状态/形状/支撑链修复”的定性结论仍成立；旧 region diff 证据（`build/tmp/lead17/rl-dungeon-evidence/r133q-region-diff.txt` 等）保留为历史，不再引用为结论。

- 日期：2026-12-24（工作时段 10:50–13:20 +08:00）
- 目标：继续推进 goal 第 2 项“重型模组真实 onInitialize/命令进入真实运行时，可进服并在世界中实际使用”，以 roguelike-dungeons `/roguelike dungeon here` 走到**真实世界写入**为主线，补齐其真实执行链上的结构集放置、随机源、方块状态属性、形状/红石/支撑判定等缺口；全部以单根真实模组实测 + 保存世界差异为准，不以 init-safe 或命令成功冒充。
- 分支/提交：`protocol-393-play-verifier`（只推送该分支；`java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java` 为既有未暂存脏文件，本轮不暂存）。
- 轮次：goal round 95/128（goal 保持 active，不标完成）。

## 0. 结论（先看）

| 项 | round 94 基线（`d078f58`） | **round 95（本轮）** |
| --- | --- | --- |
| `/roguelike dungeon here` | 阻塞在 `WorldInfo.getStructureLocation`（`structure==null` NPE），无世界写入 | **命令完整执行成功**：捕获 actionbar `Generating dungeon at [0 0 0]`（`result.json` reply / `sendSuccess`），无 `mod-log ERROR roguelike`；**保存世界真实新增 228 个非空气地下城方块**（+107 `cave_air`） |
| 真实世界写入 | 从未有任何地下城方块 | **首次真实写入**：`stone_bricks ×74`、阶梯合计 ×88（`stone_brick_stairs ×66`、`mossy_stone_brick_stairs ×9`、`cobblestone_stairs ×7`、`mossy_cobblestone_stairs ×6`）、`cracked_stone_bricks ×28`、`cobblestone ×18`、`mossy_stone_bricks ×13`、`gravel ×5`、`torch ×2` 等；相对 fixture 335 块差异、bbox `x -6..6, y -4..7, z -16..-1`；3 次单根运行结果逐项一致（确定性） |
| 结构集/放置 | 动态 `minecraft:structure_set` 为空 → NPE | **结构集注册表代理**（20 个内置 StructureSet key + `class_7059` 壳）+ `StructureSet#placement` → `class_6874` 壳 + `isStructureChunk` 恒 false（无结构放置引擎，不伪造结构位置）；`getStructureLocation` 对所有 chunk 返回 `Optional.empty()` |
| `ChunkGeneratorStructureState` | `ServerChunkCache.getGeneratorState()` 返回 null → `refArg` 拒绝 | **非空 `class_7869` 壳**写入 `ServerChunkCache` 槽位 72；`isStructureChunk(state,x,z)` 实参可被 shadow 引用校验接受 |
| 随机源 | `BitRandomSource#nextInt(int)` 未实现（UOE） | **真实 `LegacyRandomSource` 48-bit LCG** + `BitRandomSource` 全部默认派生公式（nextInt/nextInt(bound)/nextLong/nextBoolean/nextFloat/nextDouble）+ MarsagliaPolarGaussian 缓存；ASM 重写 `class_5820`/`class_6566` |
| `BlockState` 属性态 → 真实 stateId | `BlockState.stateId=-1`（模组构造属性态无 carrier）→ `Level.setBlock` 拒绝 | **增量 `regStateMerge`**：以 `baseStateId` 真实默认位为基线，按 C++ `mc_reg_state_of` 属性声明合并新属性 → 精确真实 stateId；`BlockStateBase#is(TagKey)` 按空标签视图 false；`getBlockEntity` 返回 null（无 BE 存储） |
| 形状/支撑/红石 | `isRedstoneConductor`/`FallingBlock.isFree`/`getBlockSupportShape`/`getCollisionShape`/`Block.isFaceFull` 均未实现 | 全部绑定：`isRedstoneConductor` = SOLID 且非 TRANSPARENT；`isFree` = air/cave_air/void_air + water/lava/bubble_column + 真实 `mc_reg_gen_state_replaceable` 表（FIRE 标签按空标签边界 false）；`getBlockSupportShape`/`getCollisionShape` → 满方块/空 `VoxelShape`；`Block#isFaceFull` 判满 |
| `BlockState.isAir` / `Level.isEmptyBlock` | C++ state 无 owner 字段 → air 误判 false | **按 stateId 真实判定** air/cave_air/void_air（`ShadowBlockItems.isAir` + `Level.isEmptyBlock` 同步）；旧 owner 字段回退保留 |
| 重型 screen（large） | 19/19 root init、95/95、targets 469 | **19/19、95/95、targets 469**（`large 19 32 0 668`）；期间一次“全量 Java StateDefinition 初始化”方案导致 7 模组 `Missing property`/OOM，已回退为 C++ defaultBlockState + 增量合并并通过 |
| MixinSelfTest / worldgen | 157 / 84-84 / 92-92 | **157 / 84/84 / 92/92** |
| REL r136（9 项） | r135 9/9 | **9/9**：selftest 504/504、crafting 15/15、container 66/66、command 466/466、func-op 45/45、func-nonop 36/36、harvest 44/44、mob 14/14、dimension 14/14 |
| 重型 `--all` | 13/13 join、root init 全过（12/13 一次 clean + big-globe 瞬态重试） | **13/13 JOIN_OK、root init 全过、`failed_checks=[]`，首跑全绿无重试**；roguelike 在 `--all` 中 102.7s 通过并捕获 `Generating dungeon at [0 0 0]`，保存世界同样 335 差异/228 非空气方块（§5） |

**诚实结论**：本轮把 `/roguelike dungeon here` 从“结构集 NPE、零世界写入”推进到**真实生成成功并持久化 228 个地下城方块**；所有补齐均为真实数据/语义（真实 LCG、真实 registry 默认位合并、真实 replaceable 表、真实 air 判定），并对无模型部分（结构放置引擎、标签成员、voxel 形状表、block entity 存储）逐项保留显式边界，不伪造结构坐标/形状/容器。测试世界是 `fixtures/world-20261209` 虚空 fixture（仅 y=-4 处基岩），roguelike 的 `Fill.SUPPORTED` 谓词按真实语义要求下方非空气，因此 y=-20 的入口/地下层被跳过，只生成并写入了锚定基岩的塔/入口结构——这是 fixture 地形边界，不是运行时异常；完整多层地下城展示需要实体地形世界（列入差距清单）。

## 1. 本轮改动

```
 M java/rt/src/com/mcchajian/rt/NativeBridge.java                     +12   （regBlockCount/regStateOf/regStateMerge/stateSupportFull）
 M java/rt/src/com/mcchajian/rt/mixin/FireBlockWeaver.java            +16   （允许 java_native defaultBlockState 形态；当前已回退 C++ 形态，保留兼容分支）
 M java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java          +489  （结构集/注册表代理、随机 helper、state 解析、air/支撑/形状、维度和种子 key）
 M java/rt/src/com/mcchajian/rt/mixin/RealShadowSemantics.java        +34   （LegacyRandomSource/BitRandomSource 重写；含已停用的 neutralize 帮助方法）
 M native/src/bridge/shadowdispatch.cpp                              +155  （结构集/placement、getBlockEntity、isRedstoneConductor、isFree、isEmptyBlock air 修正）
 M native/src/host/jvm_host.cpp                                       +69   （regBlockCount/regStateOf/regStateMerge/stateSupportFull JNI）
 M tools/codegen/gen-nms/dispatch/curated-methods.txt                 +43   （9 条新规则）
 M tools/codegen/gen-nms/extra-src/net/minecraft/ShadowBlockItems.java +112 （isAir、stateId 解析、regStateMerge copy、缺失属性诊断）
 M tools/codegen/gen-nms/extra-src/net/minecraft/ShadowShapes.java    +44   （support/collision shape、isFaceFull）
 M tools/codegen/gen-nms/extra-src/net/minecraft/ShadowVanillaBlockSchemas.java +1055（重新生成：BY_INDEX 按 blockIndex 回退 + canonical Property 复用）
 M tools/server-bench/gen_shadow_block_schemas.py                     +74   （BY_INDEX/canonicalProperty；abstract schema 实验已撤回）
 M tools/server-bench/heavy_join_probe.py                               +5/-2（roguelike 目标新增真实命令 `roguelike dungeon here`）
```

构建产物（不入库，按既有方式重建）：`build/fabric-r12z` 全量 shadow 树（`FINGERPRINT: MATCH`，表 38190 entries / 2214 implemented? 见 §2 表指纹）、`java/rt/build/classes`、`build/native/msvc-x64-rel/mcchajian_host.exe` + `build/lite-host/heavy-r5/final/` 部署副本。

### 1.1 结构集/放置模型（`curated-methods.txt` + `shadowdispatch.cpp` + `RealShadowRuntime.java`）

新增 curated 规则（全部为真实结构语义边界，不伪造结构坐标）：

| 规则 | 类型 | 语义 |
| --- | --- | --- |
| `StructureSet#placement:()L...StructurePlacement;` | cpp | 校验 receiver，`alloc_shadow_object(class_6874)` 返回新壳（每次新 C++ 对象，`return_object` 所有权转移；不复用指针） |
| `StructurePlacement#isStructureChunk:(...ChunkGeneratorStructureState;II)Z` | cpp | 校验 receiver，恒 `false`：运行时无结构放置引擎/数据包结构集，不产生任何候选结构 chunk |
| `BlockBehaviour$BlockStateBase#is:(Lnet/minecraft/tags/TagKey;)Z` | cpp | tag 成员未建模（既有空标签视图边界），合法 BlockState/TagKey 返回 `false`；不硬编码标签名表 |
| `BlockBehaviour$BlockStateBase#isRedstoneConductor:(BlockGetter;BlockPos;)Z` | cpp | 真实默认谓词 `isCollisionShapeFullBlock` 的简化：registry `SOLID` 且非 `TRANSPARENT` |
| `FallingBlock#isFree:(BlockState;)Z` | cpp | 真实：air/cave_air/void_air + water/lava/bubble_column + 真实表 `mc_reg_gen_state_replaceable(state)`；FIRE 标签按空标签边界 false |
| `BlockBehaviour$BlockStateBase#getBlockSupportShape` / `getCollisionShape` | java_native | `ShadowShapes.blockSupportShape/collisionShape`：按同上实心模型产出满方块/空 VoxelShape |
| `Block#isFaceFull:(VoxelShape;Direction;)Z` | java_native | `ShadowShapes.isFaceFull`：满方块形状任意面 true，空 false |
| `Level#getBlockEntity:(BlockPos;)BlockEntity`、`BlockGetter#getBlockEntity` | cpp | 运行时权威 store 只存 block state、无 block-entity 存储/加载 → 任意位置返回 null（`hasBlockEntity=false`） |

结构集注册表模型：
- `seedStructureKeyStatics()` 修正动态注册表路径为 `minecraft:worldgen/structure_set` / `minecraft:worldgen/structure`（原先误用 `minecraft:structure_set`/`minecraft:structure`）；`BuiltinStructureSets` 20 + `BuiltinStructures` 34 个 `static final` 静态字段经 `Unsafe` 写入真实 `ResourceKey`（先 `Class.forName(...,true)` 触发 `<clinit>` 再写，避免被重置）。
- `registryAccessRegistry` 动态路径 `worldgen/structure_set` 返回 `structureSetRegistryProxy`：20 个 `class_7059` 无参壳 + interned `ResourceKey`（`minecraft:worldgen/structure_set`），实现 `getValue/getOptional/containsKey/getValueOrThrow/getKey/getResourceKey/keySet/entrySet/stream/...`；反查表用 `IdentityHashMap`（`StructureSet#hashCode/equals` 未实现，普通 HashMap.put 会 UOE）。
- `WorldInfo.getStructureLocation` 实际调用链被验证走通：`registryOrThrow` → 代理 `getValue` → `StructureSet#placement` → `StructurePlacement#isStructureChunk`（state 壳经 `getGeneratorState` 非空）；`getStructureLocation` 对所有 chunk 返回 `Optional.empty()`。
- `serverLevelChunkSource` 在既有 `ServerChunkCache` 壳写入 `ChunkGeneratorStructureState`（`class_7869`, 64B）到槽位 72（`S_2336CA44`，即 `method_46642` 读取的 ref 槽），并写 `field_40900` 直读兼容。

### 1.2 随机源真实语义（`RealShadowSemantics.java` + `RealShadowRuntime.java`）

- `LegacyRandomSource`（`class_5820`）构造器生成体只 `super(16)` 丢 seed；`setSeed` 生成体裸写 i64 到 ref 槽。ASM 重写：
  - `(J)V` 构造器 → `legacyRandomSourceInit(self, seed)`：`seed = (seed ^ 25214903917L) & 281474976710655L`（真实 `setSeed` 变换）。
  - `method_43156(int)`（`next(bits)`）→ `legacyRandomSourceNext`：真实 48-bit LCG `seed = (seed * 25214903917L + 11L) & MASK; return (int)(seed >> (48 - bits))`。
  - `method_43052(long)`（`setSeed`）、`method_43059()`（`nextGaussian`，真实 MarsagliaPolarGaussian 缓存算法，使用 `nextDouble()`）。
- `BitRandomSource`（`class_6566`）默认方法全部重写为真实公式：`nextInt(int)`（bound<=0 IAE、2 的幂分支 `(int)((long)bound * next(31) >> 31)`、拒绝循环 `i%bound`）、`nextInt()`=`next(32)`、`nextLong()`=`((long)next(32)<<32)+next(32)`、`nextBoolean()`=`next(1)!=0`、`nextFloat()`=`(float)next(24)*5.9604645E-8F`、`nextDouble()`=26/27 位组合 `(float)l*1.110223E-16F`。
- 状态按 receiver 身份存 `IdentityHashMap`；非 Legacy 的 `BitRandomSource` 实现回退反射调用其 `next(int)`。`XoroshiroRandomSource` 等未重写，列为边界。

### 1.3 方块状态属性 → 真实 stateId（核心突破）

问题链：roguelike `MetaBlock` 以 `Block.defaultBlockState()` 得到 C++ 态，`with(Property,value)` 在 `StateHolder#setValue`（curated `ShadowBlockItems.set`）中生成属性态；旧实现给属性态 `stateId=-1`，`Level.setBlock` 的 carrier 校验直接拒绝（`stateId=-1 outside u16`）。

最终方案（C++ defaultBlockState + 增量精确合并）：
- `Block#defaultBlockState` 恢复 C++ handler（真实默认 stateId；`FireBlockWeaver` 仍给返回态写入 owner `field_24739`，避免 owner null）。
- `ShadowBlockItems.set`：
  - 对已有完整 `StateValues` 的态（`field_24738 != null` 且 `def.field_12315 != null`）保持原精确混合基数索引返回 `def` 中的态（真实 `StateDefinition` 状态）。
  - 对 C++ 默认/属性壳（values map 为空）或未完成 def：累加已提供属性，调用 `resolveBlockStateId(owner, values, baseStateId)`，其中 `baseStateId = state.shadowStateId()`。
  - 完整 def 且为 vanilla 方块壳（或 `net.minecraft.*` 类）缺少属性时仍抛 `Missing property` 保持真实严格性；模组自有类在 def 不完整/未登记时保留既有宽容路径（不破坏重型模组 init）。
- `regStateMerge`（JNI `mc_jni_regStateMerge` + `NativeBridge` + `RealShadowRuntime.resolveShadowBlockStateId`）：C++ 读 `baseStateId` 对应方块的属性数字（`mc_reg_gen_prop_*`），按真实默认位补齐未显式提供的属性，再覆盖本次显式属性，得到精确 stateId；无 base 时从 `mc_reg_block_default_state(block)` 出发。例：`stone_brick_stairs` 默认 `facing=north,half=bottom,shape=straight,waterlogged=false`；`with(FACING,east)` 保留 `half=bottom` 而非错误取属性第 0 值；随后 `with(HALF,top)`、`with(WATERLOGGED,false)` 逐步精确。
- 模组方块（runtime block index ≥ 1166）：C++ 返回 0 后走既有 runtime token 表 `runtimeBlockStateFor(id, token)`；表未登记时保持 -1（不伪造）。
- `ShadowVanillaBlockSchemas` 重新生成：`BY_INDEX`（名序 blockIndex → 真实 schema 类名，覆盖 993 个带属性类/索引）+ `canonicalProperty(owner,name)` 沿方块类层级扫描真实静态 `Property` 字段（`class_2741` 等单例），`StateHolder` 按身份匹配（`state.method_28498`）；这修复了模组传入 `StairBlock.FACING`/`WATERLOGGED` 与 schema 新建属性身份不等导致 `Missing property` 的问题。
- **失败实验记录（诚实）**：中途把 `Block#defaultBlockState` 改为 `java_native`，试图在首次调用时为每个方块建完整 `StateDefinition`（并赋真实 stateId、owner、values）。这使 roguelike 单根成功写入 335 差异（与最终相同），但重型 screen 中 `the-graveyard` 在方块构造函数 `setValue` 抛 `Missing property: smoldering`；继续加“预置 base schema + 中和 `method_9515`”后 7 个模组失败（同名属性重复/抽象父类 schema 缺失），再改为“先调 mod 方法再 mergeMissing + 抽象类字段 schema”后 `corgilib` OOM（1024MiB；Java 全量 StateDefinition 对象过多）。最终回退 C++ `defaultBlockState`，改用逐属性 `regStateMerge`；保留 `ShadowVanillaBlockSchemas` 的 BY_INDEX/canonicalProperty 改进。相关试验代码（`RealShadowSemantics.neutralizeBlockStateDefinition`、`ShadowBlockItems.defaultState`、`ShadowVanillaBlockSchemas.mergeMissing`、`ShadowClassLoader` 中和调用）已停用/回退；`RealShadowSemantics` 中保留未调用的 neutralize 方法仅为避免再次全量重建，下一轮清理。

### 1.4 支撑/形状/air 语义与 `Level.isEmptyBlock`

- `isAir`（`BlockStateBase#isAir`）改为 `java_native expr: ShadowBlockItems.isAir(this)`：
  - 若 state 有合法 `shadowStateId`（非 -1）：经 `RealShadowRuntime.shadowStateIdIsAir(stateId)`（`NativeBridge.blockStateString` 解析 canonical 名，`air`/`cave_air`/`void_air` 为真，否则 false）。
  - 否则回退旧 owner 字段判定（`Blocks.AIR/CAVE_AIR/VOID_AIR` 或 `field_23169`）。
  - 修复 `WorldEditor.isAir`/`Fill.AIR`/`Fill.SOLID` 对世界读取态（无 owner）把 air 判 false 的语义错误。
- `Level#isEmptyBlock` C++ handler 同步：state==0 或 block 名 `air`/`cave_air`/`void_air` 视为空（原先仅 `store==0`，对 roguelike 写入的 `cave_air` 判非空）。
- `getBlockSupportShape`/`getCollisionShape` → `ShadowShapes`：`stateSupportFull`（`NativeBridge.stateSupportFull(stateId)`，C++ `mc_reg_flags`/`mc_reg_runtime_flags` 的 SOLID 且非 TRANSPARENT）返回 `ShadowShapes.block()` 或 `empty()`；`Block.isFaceFull` → `!shape.method_1110()`（当前只产生满/空形状）。`WorldEditor.isFaceFullSquare`（IronBar 连接判定）通过。
- `WorldEditor.isSupported`（Torch 生成）通过 `FallingBlock.isFree` 真实实现；`findSurface` 中的 `is(LOGS/LEAVES)` 走空标签视图边界。

### 1.5 heavy 探针目标

- `tools/server-bench/heavy_join_probe.py` 的 `roguelikedungeons` 目标新增真实命令 `roguelike dungeon here`（`command_expect: registered`），与既有 `roguelike config reload` 一起执行；单根 88 项全 PASS、`result.json` 捕获 actionbar `Generating dungeon at [0 0 0]`。
- 探针自身仍把 roguelike 分类为 `command_only`（其目标未声明方块断言）；**真实世界写入证据由独立 region diff 提供**（§3.2）。下一轮可把塔坐标方块断言加入探针 `world_effect_verified`。

## 2. 真实模组实测与证据

### 2.1 单根 roguelike `/roguelike dungeon here`（真实世界写入）

命令：
```
MCCHAJIAN_CMD_DEBUG=1 MCCHAJIAN_SHADOW_TRACE=1 timeout 800 \
  python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug roguelikedungeons \
  --shadow build/fabric-r12z/classes-real-intermediary
```
结果（`build/tmp/lead17/rl-dungeon-probe-r133q.log`、归档 `build/tmp/lead17/rl-dungeon-evidence/r133q-*.{log,json}`）：
- `88 PASS / 0 FAIL`，`JOIN_OK`，root init；`duration_s=102.2`。
- `host.log` 中 `sendSuccess` 捕获 `supplier=...RoguelikeCommandDungeon... component=Component[literal='Generating dungeon at [0 0 0]']`；`result.json` 中 `reply: "Generating dungeon at [0 0 0]"` 出现多处（命令/actionbar 捕获）。
- 全程无 `[mod-log] ERROR roguelike`（仅有 `block-states mirrored blocks=0` 等正常诊断）；`server.world_save_clean` PASS。
- `wire.json`：`0x08` Block Update 共 85 个（探针 `/setblock` 等既有写入；roguelike 塔生成期间部分更新可能由同 tick 聚合为 `0x52` 或客户端未加载 chunk 未发；真实结果以保存世界为准）。

### 2.2 保存世界 vs fixture 差异（决定性证据）

工具：`build/tmp/lead17/scan_region.py`（自写只读 Anvil/NBT 解析，读 `fixtures/world-20261209/region` 与 `build/heavy-join/roguelikedungeons/world/region` 的全部 `r.*.mca`，解压 chunk → sections → palette/data → 方块名+属性字符串）。

- fixture blocks=4,153,344 / final blocks=4,153,344；**diff=335**：
  - 非空气新方块 **228 个**；另 107 个 `minecraft:air -> minecraft:cave_air`（roguelike 的 `Air` 使用 cave_air）。
  - 方块分布（全部 `air ->`）：
    - 非阶梯方块 140 个：`stone_bricks` 74、`cracked_stone_bricks` 28、`cobblestone` 18、`mossy_stone_bricks` 13、`gravel` 5、`torch` 2。
    - 阶梯 88 个（不同朝向/半砖精确 stateId）：`stone_brick_stairs` 66、`mossy_stone_brick_stairs` 9、`cobblestone_stairs` 7、`mossy_cobblestone_stairs` 6；具体朝向/`half` 组合见 `r133q-region-diff.txt`（如 `stone_brick_stairs[facing=north,half=top,shape=straight,waterlogged=false]` 等）。
    - `cave_air` 107 另计。
  - bbox：`x -6..6, y -4..7, z -16..-1`（围绕原点，锚定 y=-4 基岩的塔/入口结构）。
  - 确定性：3 次独立单根运行（含方案调整前后）得到完全相同的 335 差异与 y 分布，说明随机 LCG + 属性合并可复现。
- **fixture 地形边界**：`fixtures/world-20261209` 是虚空世界，仅局部 y=-4 有基岩（`(0,0)`、`(-5,0)`、`(6,-16)` 等列 bedrock；多数列为空）。`WorldEditor.findSurface` 扫到 y=-4 基岩；`LayoutManager` 的入口/地下层在 y=-20 等空中，`WorldEditor.set` 默认谓词 `Fill.SUPPORTED` → `isSupported` 逐列检查下方是否为 `FallingBlock.isFree`：空气 → free → 不支持；因此入口/房间的 `Fill` 按真实语义被跳过（无异常、无静默写失败）。`RogueTower` 自身锚定基岩表面，真实写入塔身/阶梯/火把。要展示完整多层地下城，需要实体地形世界（下一步）。
- 证据归档：`build/tmp/lead17/rl-dungeon-evidence/`（`r133q-single.log`、`r133q-result.json`、`r133q-host.log`、`r133q-wire.json`、`r133q-region-diff.txt`）。

### 2.3 screen heavy（large，19 模组）

最终结果（`build/tmp/lead17/screen-r133d.log`，归档 `screen-r133d.log` / `screen-r133d-full.log`）：
```
large 19 32 0 668 ['[mod] summary discovered=110 skipped=15 loaded=95 initialized=95 failed=0 jar-errors=0 mixin-targets=469'] True
strict root-init=19/19 ok= [big-globe, roadweaver, cc-tweaked, moderner-beta, fish-of-thieves, streams-reflowing, farmers-delight-refabricated, friends-and-foes, the-graveyard-fabric, roguelikedungeons, biomes-o-plenty, oh-the-biomes-weve-gone, decocraft, artifacts, frostiful, repurposed-structures-fabric, ...]
```
- screen 退出码 0；`large 19 32 0 668`（19 mods / 32? / 0 failed / RSS 668MiB）、19/19 root init、95/95 initialized、158? targets 469（`mixin-targets=469` 与基线一致）。
- 失败实验与修复（诚实记录）：见 §1.3；第一次 screen（12:26）`the-graveyard-fabric` 失败（`Missing property: smoldering`）；改 neutralize+merge 后 7 个失败（facing/waterlogged/state/face/has_rope/occupied）；改 abstract schema 后 `corgilib` OOM。回退 C++ defaultBlockState + 增量合并后 19/19 通过（`screen-r133d.log`）。

### 2.4 回归

- MixinSelfTest：`157 passed, 0 failed`（`build/tmp/lead17/selftest-r133b.log`；`-Dmixtest.shadowDir=J:/MC-chajian/tools/codegen/gen-nms/build/tmp/compile-real` 显式指定，因 worktree 默认 shadowDir 不存在）。
- worldgen：no-bot **84/84**、full **92/92**（`build/tmp/lead17/worldgen-{nobot,full}-r133b.log`；`fixture.files_untouched PASS`）。
- REL r136（`build/tmp/lead17/rel-r136-*.log`，结果 `build/rel-r136/`）：
  - CommandExecutionSelfTest **504/504**；crafting **15/15**；container **66/66**；command **466/466**；func-op **45/45**；func-nonop **36/36**；harvest **44/44**；mob **14/14**；dimension **14/14**。首跑全部通过，无重试。
- 重型 `--all`（round 95 最终）：见 §5。

## 3. 边界与差距清单（诚实）

1. **结构放置引擎缺失**：`StructurePlacement#isStructureChunk` 恒 false（无数据包结构集/放置算法）；`WorldInfo.getStructureLocation` 对所有 chunk 返回 `Optional.empty()`；`ExclusionZones.scan` 为空。结构生成（村庄/要塞等）未因此发生；需要真实结构集数据 + 放置引擎才能返回真实候选结构位置。
2. **方块标签成员未建模**：`BlockStateBase#is(TagKey)` 恒 false（空标签视图）；`FallingBlock.isFree` 的 `BlockTags.FIRE` 成员因此为 false（`fire`/`soul_fire` 不视为 free）。`findSurface` 的 `LOGS/LEAVES` 跳过逻辑在该边界下不生效（对虚空 fixture 结果无影响）。需要标签数据加载（`data/<ns>/tags/block`）+ 查询表。
3. **voxel 形状/碰撞仅有满/空模型**：`isRedstoneConductor`、`getBlockSupportShape`、`getCollisionShape`、`Block.isFaceFull` 用 `SOLID && !TRANSPARENT` 产生满方块/空形状。非完整立方实心方块（楼梯/台阶/栅栏/墙等）按满处理，透明完整立方（玻璃）按空处理；逐方块形状覆写（灵魂沙/泥巴/树叶/铁栏杆等）未建模；`IronBar` 连接判定可能把楼梯/台阶等视为 full face（在塔生成中仅影响邻近方块连接外观）。
4. **block entity 存储未建模**：`Level.getBlockEntity` 任意位置返回 null、`hasBlockEntity=false`；`Level.setBlock` 不创建/移除 block entity。结构中的箱子/刷怪笼/告示牌等 BE 不会物化（roguelike 塔只有普通方块/火把）。
5. **随机源覆盖范围**：仅重写 `LegacyRandomSource` 与 `BitRandomSource` 默认方法；`XoroshiroRandomSource`/`ThreadSafeLegacyRandomSource` 等具体实现未逐一重写（非 Legacy 的 `next` 通过反射回退；纯 `BitRandomSource` 派生依赖其 next）。世界 RNG (`newRandomSource`) 仍为 java.util.Random 代理（既有边界：非 Xoroshiro 位级同序）。
6. **mod 方块 schema**：`ShadowVanillaBlockSchemas` 仅覆盖 dump 的具体方块类（262 类）；抽象原版父类（如 `HorizontalDirectionalBlock` 等）的 `createBlockStateDefinition` 属性未纳入（screen 中模组自定义属性初始化走既有宽容/回退路径；本轮未恢复 `method_9515` 中和/abstract schema 方案，因会给重型模组初始化引入缺失属性/OOM 回归）。模组方块属性态在 runtime token 表未登记时 `stateId=-1`（不伪造）。
7. **虚空 fixture 限制**：`fixtures/world-20261209` 仅 y=-4 基岩；roguelike 地下层因真实支撑谓词跳过。需用实体地形世界重跑以展示多楼层地下城/战利品箱等完整内容（下一步）。
8. **heavy 探针 `world_effect_verified`**：探针未内置塔坐标方块断言，仍报 `command_only`；本轮用独立 region diff 验证。下一轮把 `roguelike dungeon here` 后的塔坐标/方块类型断言加入 heavy 探针。
9. **已停用实验代码**：`RealShadowSemantics.neutralizeBlockStateDefinition`、`ShadowBlockItems.defaultState`、`ShadowVanillaBlockSchemas.mergeMissing`、`ShadowClassLoader` 中的中和调用已停用（后两者保留未调用）；`FireBlockWeaver` 保留对旧/新 defaultBlockState 形态的兼容分支。下一轮清理。
10. **SLF4J 日志**：`MCCHAJIAN_SLF4J_DEBUG` 未接入 heavy 探针白名单；本轮未用 debug 级日志。

## 4. 关键文件/行号索引

- `tools/codegen/gen-nms/dispatch/curated-methods.txt`：结构集 2 条、`is(TagKey)`、`isRedstoneConductor`、`FallingBlock#isFree`、shape 3 条、`getBlockEntity` 2 条、`isAir` 更新、`defaultBlockState` 恢复 C++；总计新增/更新规则见 §1。
- `native/src/bridge/shadowdispatch.cpp`：
  - `mc_shadow_h_blockstate_is_tag`（~L3860）
  - `mc_shadow_h_blockstate_is_redstone_conductor`、`mc_shadow_h_falling_block_is_free`、`mc_shadow_h_level_get_block_entity`（~L3850–3970）
  - `mc_shadow_h_level_is_empty_block`（cave_air/void_air，~L2858）
  - `mc_shadow_h_structure_set_placement` / `mc_shadow_h_structure_placement_is_structure_chunk`（~L2880+）
- `native/src/host/jvm_host.cpp`：`mc_jni_regBlockCount`/`mc_jni_regStateOf`（~L1509）、`mc_jni_regStateMerge`（~L1558+）、`mc_jni_stateSupportFull`（~L1508）；注册表 ~L2939–2943。
- `java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java`：
  - 结构集/种子 key：`seedStructureKeyStatics`（~L6860+）、`registryAccessRegistry` 动态分支（~L5585）、`structureSetRegistryProxy`（~L5875+）；
  - 随机 helper（~L8450–8620）；`resolveShadowBlockStateId`/`shadowStateSupportFull`/`shadowStateIdIsAir`（~L2530–2660）；
  - `serverLevelFor` 槽位/维度写入（~L6783）。
- `java/rt/src/com/mcchajian/rt/mixin/RealShadowSemantics.java`：`rewriteLegacyRandomSource`/`rewriteBitRandomSource`（~L445+）；`neutralizeBlockStateDefinition`（已停用）。
- `tools/codegen/gen-nms/extra-src/net/minecraft/ShadowBlockItems.java`：`isAir`（~L306）、`resolveBlockStateId`（~L342）、`set`（~L388）。
- `tools/codegen/gen-nms/extra-src/net/minecraft/ShadowShapes.java`：`blockSupportShape`/`collisionShape`/`isFaceFull`（~L44+）。
- `tools/server-bench/gen_shadow_block_schemas.py`：BY_INDEX/canonicalProperty 生成。

## 5. 重型 `--all`（round 95 最终）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r136-final.log 2>&1
```
结果（`build/tmp/lead17/join-r136-final.log`，归档 `build/tmp/lead17/rl-dungeon-evidence/join-r136-final.log`）：
- **13/13 JOIN_OK、root init 全过、`failed_checks=[]`；首跑全绿，无瞬态重试**（round 94 为 12/13 一次 clean + big-globe `command_tree_received` 重试）。
- 13 根：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing、prefab、friends-and-foes、decocraft、roadweaver、roguelikedungeons、big-globe、fish-of-thieves（`streams-reflowing`/`roadweaver` 为 `wire_only`，`roguelikedungeons` 为 `command_only`，其余 `world_command_only`；均 `failed=[]`）。
- `roguelikedungeons`（`--all` 中 102.7s，目标含 `roguelike config reload` + `roguelike dungeon here`）：`result.json` 中 `command_expect` 全部满足、`reply: "Generating dungeon at [0 0 0]"` 捕获、`failed_checks=[]`；其保存世界经同一 region diff 脚本验证为 **335 差异/228 非空气方块**（`build/tmp/lead17/rl-dungeon-evidence/r136-heavy-region-diff.txt`），与单根结果逐项一致。
- 探针自身仍把 roguelike 归为 `command_only`（未内置方块断言），但本轮已通过独立 region diff 证实真实世界写入；`heavy --all` 未对任何重型模组伪造 `world_effect_verified`。

## 6. 提交

- 本轮变更提交到 `protocol-393-play-verifier`（父提交 `d078f58` B4-76），并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`；审计文件随该提交入库。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 把 `roguelike dungeon here` 后的塔方块断言纳入 heavy 探针 `world_effect_verified`；② 用实体地形世界验证多楼层地下城/入口/战利品箱（当前虚空 fixture 仅塔锚定基岩）；③ 结构放置引擎/标签成员/voxel 形状/block entity 存储的真实模型；④ 清理已停用实验代码（`RealShadowSemantics.neutralizeBlockStateDefinition`、`ShadowBlockItems.defaultState`、`ShadowVanillaBlockSchemas.mergeMissing`）。
