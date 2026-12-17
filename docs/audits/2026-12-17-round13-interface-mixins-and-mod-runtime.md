# 2026-12-17 第 13 轮：接口混入全局启用（loader 递归修复）→ frostiful 通过，14/19

## 结论

- **接口混入（`INTERFACE_MIXINS_ENABLED`）在本轮全局开启并稳定**：上一轮记录的「开启即回退到
  `initialized=75`、`strict 2/19`」的根因不是移植逻辑，而是 `InterfaceMixinWeaver.interfaceMethods`
  用反射 `getDeclaredMethods()` 扫描接口方法，解析方法签名时**递归加载正在变换的目标类**
  （`FabricBlockState` 的 default 方法返回 `BlockState` → 正在变换的 `class_2680`）。
  `ShadowClassLoader` 的递归保护抛 `ClassNotFoundException`，而 `ClassLoader.loadClass` 把
  父加载器的 CNFE 当「找不到」，于是 `FabricLoaderApiClassLoader` / `FabricApiClassLoader`
  回退到 `NmsStubs` **合成了第二份 `class_2680`** → 所有模组方块子类在链接时抛
  `LinkageError: loader constraint violation ... different Class objects for class_2680`。
- 修掉该递归后，接口混入全局开启**无回归**，并且 `frostiful` 从 CCE 一路推进到通过：
  `initialized=90 failed=5`，`strict root-init=14/19`（原 13 个 ok 全部保持 + frostiful）。
- 其余 4 个非 Fabric-ASM 的失败模组都推进了多个真实缺口（见下）。
- `fish-of-thieves` 仍是真实阻塞：Fabric-ASM 的 `Plugin` 深度依赖 Sponge Mixin 内部
  （`MixinEnvironment.getActiveTransformer()` 私有字段、`ExtensionClassExporter`、动态生成
  mixin blob / 枚举扩展），不在本轮可支持范围。

## 本轮修掉的真实缺口（按撞上顺序）

### A. 接口混入（3 个模组共用）

| # | 问题 | 修复 |
|---|---|---|
| 1 | 接口方法扫描反射触发递归 → 子加载器合成重复 shadow 类 | `ShadowClassLoader.rawClassBytes()`（影子树→绑定 mod loader）；`InterfaceMixinWeaver.interfaceMethods()` 改为 ASM 字节码扫描（只取 abstract/default 实例方法，不解析类型） |
| 2 | 只移植 abstract 接口方法；Architectury `InjectedItemPropertiesExtension.arch$tab` 是 default 抛 UOE | mixin 声明了同名方法（非 `@Shadow`）就移植（覆盖 default）；default 未被覆盖则继承；abstract 未实现才拒绝 |
| 3 | `MappedRegistryMixin` 的 `@Shadow abstract createTag()` 被当 helper 移植 → `ClassFormatError: Duplicate method method_40562`；`BlockEntityType_AddBlockHook` 的 `@Shadow @Mutable field_19315` 被当「字段冲突」 | `@Shadow` 方法不移植、不当 helper（调用重定向到目标）；`@Shadow` 字段不冲突、不复制 |
| 4 | 字段级 `@Mutable` 被当未知注解跳过（上一轮已修） | `@Mutable` 与 `@Final` 一样接受并忽略（shadow 字段本就非 final） |

### B. 方块/物品/注册表运行时

| # | 问题 | 修复 |
|---|---|---|
| 5 | `BuiltInRegistries.WRITABLE_REGISTRY` 种子失败 | 表面是 `new class_2370()` 的 duplicate method（见 #3 的 `MappedRegistryMixin` @Shadow 方法）；修后种子成功，`FabricRegistryBuilder.buildAndRegister` 可用 |
| 6 | GlitchCore 反射 `BuiltInRegistries.class.getFields()` 匹配所有 `Registry` 字段（`RegistryMixin` 给 `Registry` 加了 `FabricRegistry` 接口）→ plain static 字段为 null → NPE | `ShadowClassLoader.syncBuiltinRegistryFields`：define 后把改写 accessor 的值复制到 plain static 字段（class_7923 无 `<clinit>` 重置） |
| 7 | Item description id：`Item.getDescriptionId` 运行时 helper 只按注册表 id 拼 `item.<ns>.<path>`（BlockItem 的 `useBlockDescriptionPrefix()` 被忽略） | 新增 `ShadowItemBehaviour`：`effectiveDescriptionId` 实现 `overrideDescription`/`useBlockDescriptionPrefix`/`useItemDescriptionPrefix`/`setId`；`RealShadowRuntime.itemDescriptionId` 优先读 `field_8014` |
| 8 | `Item(Properties)` 子类（BlockItem 等）不跑父构造器 → `field_8014` 未设 | 生成器 ctor 钩子：Item 继承体系内带 `Item.Properties` 参数的构造器都写 `field_8014`（`isItemHierarchy`） |
| 9 | 大把 `Item.Properties` 方法原为 `expr:this` no-op（overrideDescription/useBlockDescriptionPrefix/useItemDescriptionPrefix） | 改为调用 helper；`setId` 原本已正确写 plain+slot |
| 10 | `Block.asItem()` 对无 BlockItem 的方块返回 null（biomeswevegone compostables 对全部方块调 `asItem().getDefaultInstance().is(Items.AIR)`） | `blockAsItem` 无关联时回退 `Items.AIR`（`class_1802.field_8162` 种子） |

### C. 常量表/工厂/种子

| # | 问题 | 修复 |
|---|---|---|
| 11 | `Biomes`（class_1972）65 个 `ResourceKey<Biome>` 常量未初始化（critters `CACSpawnConfig`） | `ShadowRegistryKeys.biomeKey` + 生成器为 class_1972 静态 `ResourceKey` 字段生成初始化器 |
| 12 | `EntityType` 常量种子（critters `EntityType.DROWNED.getDefaultLootTable().orElseThrow()`） | `static_seed_plan` 对 class_1299 发 `entity_type` 行（带常量名）；`ShadowClassLoader` 造 shell 并写入 `field_16526`：默认 `Optional.of(ResourceKey(LOOT_TABLE, entities/<name>))`，65 个真实 `noLootTable` 实体为 `Optional.empty()`（集合从 1.21.11 `EntityType.<clinit>` 提取） |
| 13 | `EntityType.getDefaultLootTable()` 生成体读了错误的槽（生成器按 `get<Field>` 约定找不到 `defaultLootTable`→按返回类型取第一个 Optional 字段=slot 3，而 lootTable=field_16526=slot 9） | 规则：`field_16526` plain → slot → `Optional.empty()` |
| 14 | `ArmorMaterials`（class_1740）9 个常量未初始化（critters 用 `ArmorMaterials.IRON`） | 生成器初始化 `new class_1741(0, Map.of(), 0, null, 0f, 0f, null, null)`；补 `ArmorMaterial#equals/#hashCode` |
| 15 | `VillagerType.BY_BIOME`（class_3854.field_17078）为 null（biomeswevegone `setVillagerBiomes(BY_BIOME::put)`） | 生成器初始化 `new HashMap()` |
| 16 | 温度/高度/放置 provider 工厂 stub：`FloatProvider#codec`、`UniformFloat#of`、`BiasedToBottomInt#of`、`ConstantFloat#of`、`ClampedNormalFloat#of`、`TrapezoidFloat#of`、`ClampedInt#of` | 规则（`FloatProvider#codec` = `Codec.FLOAT`，其余 `new class_...(...)`）；frostiful、biomeswevegone 各推进一截 |
| 17 | `VegetationPlacements#treePlacement`、`SurfaceWaterDepthFilter#forMaxDepth` | 规则（`List.of(arg, spread, forMaxDepth(0), HEIGHTMAP_OCEAN_FLOOR, biome)` / `new class_5934(arg0)`） |
| 18 | `EntityType` 15 参完整构造器缺失（bigglobe `new EntityType(...)`） | `ctor_plan` 对 class_1299 放开 16 参上限 + 允许 `ImmutableSet` 参数；生成行含全部字段赋值 |

### D. moderner-beta codec 形状

| # | 问题 | 修复 |
|---|---|---|
| 19 | `MapCodec$11 cannot be cast to MapCodec$MapCodecCodec`：`MapCodec.unit("").codec()` 返回的是 unit 匿名 Codec（`MapCodec$10` 重写了 `codec()`），不是 `MapCodecCodec` | `codecFieldInitializer(Codec)` 改为 `new MapCodec.MapCodecCodec(MapCodec.unit(""))` |
| 20 | `RegistryOps.retrieveGetter/retrieveElement` ABI 不可分发（返回 `RecordCodecBuilder`） | `ShadowCodecs.retrieveContext()` = `MapCodec.unit(null).forGetter(o -> null)`（真实 `RecordCodecBuilder`，getter 值 null） |
| 21 | `ExtraCodecs.retrieveContext(Function)` 不可分发 | 规则 → `ShadowCodecs.retrieveContextMap(arg0)` = `MapCodec.unit(null)` |

### E. 运行环境

| # | 问题 | 修复 |
|---|---|---|
| 22 | `CheckClassAdapter` 缺失（bigglobe scripting `ExpressionParser.testForASMErrors`；AutoCodec 反射需要） | `java/rt/src/org/objectweb/asm/util/CheckClassAdapter.java`：继承 `ClassVisitor` 的直通实现（asm-util 不在运行时 classpath） |
| 23 | fastutil 版本：deps-cp 里 paper-api 的 8.5.15 缺 `Int2ObjectMap.forEach(IntObjectBiConsumer)`（MC 1.21.11 用 8.5.18） | deps-cp.txt 的 fastutil 换成 `_testserver/libraries` 的 8.5.18 |

### F. 后续推进（r12l）

| # | 问题 | 修复 |
|---|---|---|
| 24 | `StringRepresentable.fromEnum` 返回空 `class_7292` shell，`decode` 是 dispatch stub；生成器还用 `MapCodec.unit("")` 覆盖了 DFU `Codec` 的 `fieldOf`/`xmap`/`optionalFieldOf` 等真实默认方法 → `RecordCodecBuilder` 解码 `SeedMethod` 得到 `""` 再强转枚举（CCE） | 新增 `ShadowStringRepresentable`（`CodecImpl extends class_3542.class_7292` 实现 decode/encode/parse，按 `getSerializedName()` 解析）；`fromEnum`/`fromEnumWithMapping`/`fromValues`/`createNameLookup` 规则；删掉 `StringRepresentableCodec` 的 `fieldOf`/`optionalFieldOf`/`xmap`/`comapFlatMap`/`flatXmap`/`flatComapMap`/`listOf` 占位，让真实 DFU 默认方法生效（仅保留擦除桥 `encode(Object,...)`） |
| 25 | 实体 AI 常量类（MemoryModuleType/SensorType/Activity/PoiType）静态字段为 null（biomeswevegone `PumpkinWarden.<clinit>` `ImmutableList.of(...)`） | `static_seed_plan` 加 4 个 `SHELL_TARGETS` → `new class_XXXX()` 种子 |
| 26 | `Identifier#read(String) → DataResult` 是 dispatch stub | `RealShadowSemantics.rewriteIdentifier` 加 `method_29186 → identifierRead`；`RealShadowRuntime.identifierRead`（java/rt 无 DFU 编译依赖，用反射构造 `DataResult`） |
| 27 | `LinearCongruentialGenerator#next(JJ)J` 未实现 | 规则 `stmts:long left = arg0; left *= left * 6364136223846793005L + 1442695040888963407L; return left + arg1;` |
| 28 | `FileToIdConverter#idToFile/fileToId/registry` 是 dispatch stub（datapack 枚举路径） | 新增 `ShadowFilePath`（真实路径运算；`listMatchingResources*` 返回空 Map——宿主无 datapack 资源管理器，动态注册表不合并但初始化继续） |

## 当前状态（r12n 屏幕）

- 全量：`initialized=93 failed=2`，`strict root-init=17/19`。
  ok：roadweaver, cc-tweaked, **moderner-beta**, streams-reflowing,
  farmers-delight-refabricated, friends-and-foes, the-graveyard-fabric,
  roguelikedungeons, biomes-o-plenty, **oh-the-biomes-weve-gone**, decocraft, artifacts,
  **frostiful**, repurposed-structures-fabric, **critters-and-companions**,
  magic-vibe-decorations, prefab。
- 相对 r12f 基线（89/6、13/19）：`frostiful`、`critters-and-companions`、
  `oh-the-biomes-weve-gone`、`moderner-beta` 从失败转为通过，原有 13 个全部保持；
  只剩 `big-globe`（AutoCodec）与 `fish-of-thieves`（Fabric-ASM）。

### big-globe

已从接口混入墙推进到 **AutoCodec 世界生成结构注册**：
`BigGlobeBlocks.<clinit>` / `BigGlobeItems.<clinit>` / `BigGlobeEntityTypes.<clinit>` 全部通过，
当前失败 `IllegalArgumentException: Coder must have keys` @
`builderb0y.autocodec.integration.Auto2DFUMapCodec.<init>`，由
`NoopStructure.<clinit>` → `BigGlobeAutoCodec.AUTO_CODEC.createDFUMapCodec(NoopStructure.class)` 触发。
`NoopStructure` 自身无字段，`BigGlobeStructure` 上有 `@AddPseudoField(name="config", getter="getConfig")`；
AutoCodec 生成的 coder `hasKeys()` 为 false。已知线索：`BigGlobeAutoCodec$1` 用自定义
`ReflectionManager`（`$1$4`）/`CoderFactoryList`（`$1$1`）；`PseudoField.parse` 只读
`getDeclaredAnnotationsByType(AddPseudoField.class)`（不继承）；`ReflectionManager.getFields` 走
`TypeCache.inheritedFields()`。下一步：反编译 `$1$1`/`$1$4` 与 `TypeCache` 定位 NoopStructure 的
coder 为何没有 keys。

### moderner-beta（r12n 通过）

本轮依次越过（全部为通用修复）：
1. `MapCodecCodec` 构造（`MapCodec.unit("").codec()` 是 unit Codec 而非 `MapCodecCodec`）；
2. `RegistryOps.retrieveGetter/retrieveElement`、`ExtraCodecs.retrieveContext`（`ShadowCodecs`）；
3. `CaveGeneration` 解码 CCE（`ShadowStringRepresentable` 真实 `EnumCodec` + 删掉覆盖 DFU 默认
   方法的 `fieldOf`/`xmap` 占位）；
4. `Identifier#read(String) → DataResult`（`RealShadowSemantics.identifierRead`，反射构造 DataResult）；
5. `LinearCongruentialGenerator#next(JJ)J`（真实公式规则）；
6. `FileToIdConverter#idToFile/fileToId/registry` 与 `listMatchingResources*`（`ShadowFilePath`；
   宿主无 datapack 资源管理器，列表返回空 Map，动态注册表数据不合并但初始化继续）。

### oh-the-biomes-weve-gone（已通过）

本轮依次越过：compostables（Block.asItem 回退 Items.AIR）、trades（fastutil 8.5.18）、
`VillagerType.BY_BIOME`、`PumpkinWarden.<clinit>` 的 `MemoryModuleType` 常量（AI 常量类 shell 种子：
MemoryModuleType/SensorType/Activity/PoiType）→ 后续 init 全部通过。

### critters-and-companions（已通过）

本轮依次越过：Architectury `arch$tab` default UOE → `ArmorMaterials`/`ArmorItem` →
`Biomes` 常量（CACSpawnConfig）→ `EntityType.DROWNED` 的 `getDefaultLootTable`。

### fish-of-thieves（真实阻塞）

`ClassTinkerers.getEnum(GrassColorModifier, "FISHOFTHIEVES_TROPICAL_ISLAND")`：Fabric-ASM 的
`mm_kilt` 插件（`xyz.bluspring.fork.mm.Plugin implements IMixinConfigPlugin`）`onLoad` 里扫描
`silky.at`、调用 `MixinExtrasBootstrap.init()`、反射 `MixinEnvironment.getCurrentEnvironment().getActiveTransformer()`
的私有字段、用 `ExtensionClassExporter` 导出生成类，并通过动态 mixin blob 把 `ClassTinkerers` 的
枚举扩展应用到目标 enum。需要 Sponge Mixin 内部实现与 MixinExtras，超出当前自研 mixin 引擎范围。

## 回归验证

| 项 | 结果 |
|---|---|
| 全量严格屏幕（r12n） | `initialized=93 failed=2`，`strict root-init=17/19`，`mixin-targets=254` |
| 全量严格屏幕（r12l） | `initialized=92 failed=3`，`strict root-init=16/19` |
| 全量严格屏幕（r12k） | `initialized=91 failed=4`，`strict root-init=15/19` |
| `heavy_join_probe.py --slug artifacts` | （见本轮提交前探针记录）`JOIN_OK`，`/forceload` 5/5 |
| `redstone_round3_probe.py` | 44/44 PASS |
| `fluids_round2_probe.py` | 12/12 PASS |

注：接口混入全局开启后，`mixin-targets` 从 249 → 254~255（接口边/移植带来的额外目标）；
多出的 80 条 `mixin interface` 记录里大多数为 marker/纯适配接口（`interfaces=1 methods=0`）。

## 复现

```
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r12n
python -B tools/codegen/gen-nms/netty_buffers.py \
  build/fabric-r12n/mappings/fabric-1.21.11-official-intermediary-named.tiny \
  J:/MC-chajian/build/tmp/server-1.21.11.jar build/fabric-r12n/classes-real-intermediary \
  --libraries J:/MC-chajian/_testserver/libraries
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12n/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only large --require-roots
```

单类调试：`build/tmp/lead15/javac1.sh <tree> <source>` 用与整树构建相同的 classpath 重编一个类
（比整树重建快 ~6 分钟）；注意改完 `extra-src` 源后再拷贝，别把临时 `System.err.println` 留在源里。
