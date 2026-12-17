# 第 14 轮审计：big-globe（AutoCodec / 接口混入 lambda / 环境接口剥离）

日期：2026-12-18
基线：`6095bb7`（第 13 轮，`strict root-init=17/19`，剩余 `big-globe`、`fish-of-thieves`）
目标：攻下 `big-globe` 的 `AutoCodec "Coder must have keys"` 及其后续真实链路；保持 17 个已通过模组与回归探针不回退。

## 方法：打开 AutoCodec 的真实 factory 日志

`BigGlobeAutoCodec` 用 slf4j `LoggerFactory.getLogger("Big Globe/Codecs")`，日志模式由系统属性
`bigglobe.codecs.logging.factory=verbose`（以及 `encoding`/`decoding`）控制（`BigGlobeAutoCodec$LoggingMode.get`）。
宿主原来不传 `JAVA_TOOL_OPTIONS`/`_JAVA_OPTIONS`，且 `screen_heavy.py` 过滤环境；本轮让 screen 透传这两个变量
（宿主自身已识别它们做 Lite 判定），并**临时**把 `log4j2-core`/`log4j-slf4j2-impl` 加入 extra 发现组做诊断
（只读诊断，最终全量屏幕已恢复干净 classpath）。日志为每条 `NoopStructure` 的 coder 创建提供了完整 factory 追踪，
随后所有根因都直接来自日志，而不是猜测。

## 根因链与修复

| # | 现象 / 根因 | 修复 |
|---|---|---|
| 1 | `IllegalArgumentException: Coder must have keys` @ `Auto2DFUMapCodec.<init>`。日志：`VerifyingCoder<NoopStructure> { coder: RecordCoder (1 fields), verifier: NotNullVerifier }`；inline 字段 `config` 的 coder 是 `DFU2AutoCoder[codec=Unit[]]`，`DFU2AutoCoder.getKeys()` 在包装的 Codec 不是 `MapCodecCodec` 时返回 null → `MultiFieldEncoder.getKeys()` null → `hasKeys()` false。原版 `StructureSettings.CODEC`（`class_3195$class_7302.field_38430`，`MapCodec`）被 bigglobe 通过 `mapCodec.codec()` 包进 `DFU2AutoCoder`；占位 `MapCodec.unit("")` 的 `.codec()` 返回 `MapCodec$11`（非 `MapCodecCodec`） | `ShadowCodecs.emptyMapCodec()`：不重写 `codec()` 的 `MapCodec` 子类（默认 `codec()` 返回真 `MapCodecCodec(this)`，`keys()` 是非 null 空 stream）；生成器 `MapCodec` 静态字段初始化改用它 |
| 2 | `UnsupportedOperationException: TerrainAdjustment#getSerializedName:()Ljava/lang/String;`：`EnumCoder$Factory` 经 `StringIdentifiableEnumName.getEnumName` 调用枚举 `getSerializedName()`；生成器对枚举 shell 的引用返回方法只能发 dispatch stub（String 不能过 ABI） | 生成器新增 `enumSerializedNameRule`：对枚举 shell 的 `getSerializedName()` 生成 `if (this == <常量>) return "<常量名小写>"; … return "";`（`c.enumConstantOrder` + `primaryName()`；真实 vanilla `StringRepresentable` 枚举即用小写常量名，如 NONE→"none"）。通用覆盖 `TerrainAdjustment`、`Heightmap.Types`、`Biome.TemperatureModifier` 等 |
| 3 | `VerifyError: Bad type on operand stack` @ `class_6874.bigglobe_getNearbyStartChunks`：`StructurePlacement_ImplementStreamableStructurePlacement`（实现 `StreamableStructurePlacement`）的 `bigglobe_getNearbyStartChunks` 经 `InterfaceMixinWeaver` 移植到 `StructurePlacement`（`class_6874`），但其 lambda 的 `invokedynamic` 捕获描述符与 bootstrap handle 仍指向 mixin 类（捕获 `this` 类型 = mixin 类），且 `lambda$…` 合成方法未复制 → 栈上 `class_6874` 不可赋给 mixin 类型 | ① `InterfaceMixinWeaver.references` 收集 indy/ldc 句柄引用的 mixin 方法 → lambda 合成方法进入移植闭包；② `retarget` 重写 indy 描述符/bsm/Handle/Type 常量与 `TypeInsnNode` 的 `L<from>;`→`L<to>;`；③ 被引用的 **abstract** mixin 方法（如 `method_41639` = `StructurePlacement#isStructureChunk`）视为目标实现：不复制、仅重定向调用；④ `MixinTransformer.collectOwnReferences`/`retargetOwnClassReferences` 同步扩展（覆盖 `@Overwrite`/`@Unique` 路径里的 lambda） |
| 4 | `NoClassDefFoundError: ClientPlayNetworking$PlayPayloadHandler is marked @Environment(CLIENT) on the server`：`BigGlobeNetwork` 同时实现 client 与 server 的 `PlayPayloadHandler`，client `receive` 已按 `@Environment(CLIENT)` 剥掉，但 `@EnvironmentInterface(value=CLIENT, itf=…)` 的接口边仍在 → `defineClass` 解析 client-only 接口 | `ShadowFieldAccessRewriter.stripClientInterfaces`：按 `@EnvironmentInterface`/`@EnvironmentInterfaces` 移除 CLIENT 接口边；并移除 `net/fabricmc/fabric/api/client/` 前缀的接口边（服务端不存在） |
| 5 | `NullPointerException: Cannot invoke "Map.get" because "restrictions" is null` @ `BigGlobeMod.onInitialize:123`：`SpawnPlacements.DATA_BY_TYPE`（`class_1317.field_6313`，static `Map`，真实 `<clinit>` 建表）在影子类是 null；bigglobe 做 `restrictions.putIfAbsent(EntityType.X, restrictions.get(EntityType.Y))` | 生成器显式 case：`class_1317.field_6313 -> new java.util.HashMap()` |

### 重要教训：不要给有 `<clinit>` mixin 注入的类新增 `<clinit>`

曾尝试通用的「静态集合字段默认初始化」（`Map`→`LinkedHashMap` 等）。它给 `class_7923`（BuiltInRegistries）的
`LOADERS` 字段加上了字段初始化器，于是 `class_7923` 第一次有了 `<clinit>`。此前 Repurposed Structures 的
`@Inject(method="<clinit>", at=@At("RETURN"))`（`repurposedstructures_initCustomRegistries`）因目标方法
不存在而被跳过；现在 hook 被激活，在 `seedStaticFields` 触发 `<clinit>` 时执行自定义注册表创建，抛出
`ExceptionInInitializerError` → `NoClassDefFoundError: Could not initialize class net.minecraft.class_7923`
→ 全包 30 个模组失败（全量屏幕 `initialized=65 failed=30`）。

因此**只做显式种子**（`class_1317.field_6313` 的类上没有 `<clinit>` 注入：只有 bigglobe 的
`@Accessor` 混入），不引入通用的字段初始化器；新增任何静态初始化前先确认目标类没有被 `@Inject("<clinit>")`
混入（`[mod] mixin transform net/minecraft/<cls> <- …` 日志 + `@Inject(method="<clinit>")`）。

## 进服与运行时验证（big-globe）

`heavy_join_probe.py` 新增 `big-globe` 目标（archive + `bigglobe:charred_door` /
`bigglobe:ashen_netherrack` 方块、`bigglobe:charred_door` / `bigglobe:ball_of_string` 物品）。
首次运行 `JOIN_OK`，但命令桥失败（`/mod-content` 未注册、物品识别 0/2），逐项定位并修复：

1. `ResourceOrTagKeyArgument.resourceOrTagKey` 是 dispatch stub（`BigGlobeLocateCommand` 建树时调用）
   → 规则 `new class_7066(arg0)`；顺带补 `ResourceKeyArgument.key`、`ResourceArgument.resource`、
   `ResourceOrTagArgument.resourceOrTag`。
2. `EntityArgument.players()`（`BigGlobe` 的 `RespawnCommand`）→ 4 个工厂规则
   `entity/entities/player/players` → `new class_2186(single, playersOnly)`；顺带
   `EntityAnchorArgument.anchor()`、`IdentifierArgument.id()`。

复测：`command-bridge status=fired ... commands=5
labels=bigglobe:locate,bigglobe:respawn,bigglobe:evaluate,bigglobe:dumpRegistries,mod-content`；
`verdict.bridge_ok=true`；`/mod-content` 输出含 bigglobe 的 106 个方块、1 个 block_entity_type、
1 个 command_argument_type、实体类型等；`mod_blocks_visible` 2/2、`mod_blocks_recognized` 2/2、
`mod_items_recognized` 2/2、`mod_entities_recognized` PASS、`mod_content_command_works` PASS、
`mod_commands_registered` PASS；`/setblock 12 100 11 bigglobe:charred_door` → `Changed the block`。

**仍存在的真实缺口（世界层物品）**：`/give HeavyProbe bigglobe:charred_door` 返回
`The give target 'bigglobe:charred_door' is registered by mod in the Java registry ...` →
`mod_items_visible` 0/2（`java_only=2`）。宿主世界层的物品栈只认原生 1166 方块/物品表，
尚未把模组物品（`BuiltInRegistries.ITEM` 的 mod 命名空间项）桥接进 `/give`/背包/容器；
与 `artifacts` 等现有模组一致（`content_state=java_only`），属于后续世界层工作项，不是本轮
big-globe 初始化/注册的阻塞。

## 结果（r12u / 与 r12s 相同）

- 全量干净屏幕（r12s 与 r12u 一致）：`initialized=94 failed=1`，`strict root-init=18/19`，
  `mixin-targets=254`。
  - ok：**big-globe**, roadweaver, cc-tweaked, moderner-beta, streams-reflowing,
    farmers-delight-refabricated, friends-and-foes, the-graveyard-fabric, roguelikedungeons,
    biomes-o-plenty, oh-the-biomes-weve-gone, decocraft, artifacts, frostiful,
    repurposed-structures-fabric, critters-and-companions, magic-vibe-decorations, prefab。
  - 仅剩 `fish-of-thieves`（Fabric-ASM / `ClassTinkerers.getEnum` 枚举扩展，依赖 Sponge Mixin
    内部，见第 13 轮审计）。
- 基线（r12n）：`initialized=93 failed=2`，`strict 17/19`。本轮把 `big-globe` 13 个真实阻塞点
  （AutoCodec keys → 枚举 getSerializedName → 接口混入 lambda VerifyError → 环境接口 →
  SpawnPlacements 静态表）全部推进并实测通过。
- 回归（r12u）：`heavy_join_probe --slug artifacts` → `JOIN_OK`；`redstone_round3_probe` 44/44 PASS；
  `fluids_round2_probe` 12/12 PASS；`heavy_join_probe --slug big-globe` → `JOIN_OK`，
  `verdict.bridge_ok=true`，5 条命令注册（含 `/mod-content` 与 bigglobe 的 locate/respawn/
  evaluate/dumpRegistries）。

## 复现

```bash
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r12r
python -B tools/codegen/gen-nms/netty_buffers.py \
  build/fabric-r12r/mappings/fabric-1.21.11-official-intermediary-named.tiny \
  J:/MC-chajian/build/tmp/server-1.21.11.jar build/fabric-r12r/classes-real-intermediary \
  --libraries J:/MC-chajian/_testserver/libraries
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12r/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only large --require-roots
```

诊断 big-globe 时可加 `_JAVA_OPTIONS="-Dbigglobe.codecs.logging.factory=verbose"`（需要 slf4j 实现类在
classpath 上才能看到 `[AC]` 日志；正常屏幕不加 logging 绑定）。
