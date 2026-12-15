# 重型 Fabric 模组 strict 初始化 · 第五轮（2026-12-16）

承接 `2026-12-16-heavy-init-round4.md`（round4v：strict 根 6/19；large 95/68/27；init-safe 根 2/19）。
本轮：mixin 健壮性（@Accessor 后的注入点失败隔离）、静态注册表/常量继续补齐、Identifier/ResourceKey 槽
同步、EnumCodec/RegistryFileCodec 真实 Codec 接口、通用异常类 Throwable 化、不可变 registry 回退、
以及更多下一层规则；同时交付 **真实进服探针**（见 `2026-12-16-heavy-join.md`）。

## 0. 结论

| 口径（19 根） | round2d | round3l | round4v | **round5 最终（final7）** |
| --- | --- | --- | --- | --- |
| strict load | 19/19 | 19/19 | 19/19 | **19/19** |
| **strict 根 init** | 0/19 | 2/19 | 6/19 | **8/19**：roadweaver、decocraft、roguelikedungeons、magic-vibe-decorations、the-graveyard-fabric、repurposed-structures-fabric、streams-reflowing、prefab |
| large load / init / failed | 95/52/43 | 95/63/32 | 95/68/27 | **95 / 73 / 22** |
| mixin-targets | 118 | 118 | 189 | **193** |
| curated 实现 / 表条目 | 708/38054 | 872/38058 | 1007/38065 | **1055 / 38065**（cpp 233 + java_native 822） |
| init-safe 根 init（占位不计达标） | 1/19 | 1/19 | 2/19 | **2/19**（roguelikedungeons、magic-vibe-decorations），large 95/55/40 |

**诚实结论**：strict 根 init 6/19 → **8/19**；large init 68→73、failed 27→22；mixin-targets 189→193。
新增完成初始化的根：`magic-vibe-decorations`（FoodProperties.Builder/Consumable 等）、
`repurposed-structures-fabric`（mixin 容错 + unmanaged registry + StructurePlaceSettings/ExtraCodecs 等）。
**仍不可宣称"可玩"**：11/19 根未 init；进服探针显示 6/7 根可进服、但**模组内容 0 进入运行时**
（见 `2026-12-16-heavy-join.md`；C++ 静态原版表 + 无 Java→C++ 注册桥 + 命令回调未派发）。

## 1. 本轮改动

### 1.1 mixin 健壮性（task-189，`2026-12-15-mixin-robustness.md`）
- 同一 target 合并多 mixin 时，**逐 mixin/逐注入点失败隔离**（仅 tolerant Sponge mixin）：@Shadow 校验失败只
  skip 该 mixin；每个 @Inject/@ModifyVariable spec 独立 try/catch，失败只 skip 该注入点并记录
  `[mod] mixin inject skipped ...`；hook 先暂存、checkRequire 通过才并入全局表（不留半截字节码）；同 target
  上其它 mixin（尤其 @Accessor）保留。非 tolerant 自研 mixin 保持严格语义。
- 效果：`BuiltInRegistriesAccessor` 与 repurposed-structures `BuiltInRegistriesMixin` 在 class_7923 上共存
  （repurposed 的 `<clinit>` RETURN 注入点逐条 skip，不再连坐 accessor）；`getWRITABLE_REGISTRY`/
  `Untransformed @Accessor` UOE 级联归零（3→0）；friends/moderner/corgilib 越过 mixin 层。
- 边界：`@Unique`/FireBlockMixin 仍未实现（需字段+接口合并、target 作为 `this`、CallbackInfoReturnable、
  构造器注入 4 项；farmers-delight 仍 `Not a hookable fire block`）；named @Accessor refmap 未做（28 条 skip）。

### 1.2 静态种子继续补齐（`static_seed_plan.py` + `ShadowClassLoader`）
- 新增/修正：`ArgumentTypeInfos.BY_CLASS` Map、`DefaultAttributes.SUPPLIERS` Map、
  `BuiltInRegistries.WRITABLE_REGISTRY` → 真实 `MappedRegistry` shell、`EntityDataSerializers.SERIALIZERS` +
  18 个 serializer（真实 `ShadowEntityDataSerializer`）、**Enchantments 43 个 ResourceKey**（registry
  `minecraft:enchantment`，plain+slot 双写）、`RegistrySynchronization` set、`Direction.CODEC` 等枚举
  static EnumCodec 初始化（`new class_3542$class_7292()`）。
- *Tags（17 类 640 TagKey）内联初始化保留；TagKey/ResourceKey/Identifier 构造器槽同步（见 1.3）。

### 1.3 生成器（`ShadowGenerator`）
- **Identifier / ResourceKey / TagKey 构造器槽同步**：ctor-plan 的直接字段赋值后同时调用
  `setField_13353/13355`、`setField_25137/25138`、`setComp_326/327`（plain 字段与 ShadowMemory 槽一致；
  修复 `ResourceKey` helper 读取 `null:null`、fish 重复键等）。
- **真实 Codec 接口**：`StringRepresentable$StringRepresentableCodec`（EnumCodec）与
  `RegistryFileCodec` 生成 `implements com.mojang.serialization.Codec` + 占位 parse/encode
  （decode 用生成体）；修复 `IncompatibleClassChangeError`（artifacts/thermoo/fish）。
- **异常类 Throwable 化**：生成器检测真实父类为 JDK Exception/RuntimeException/Throwable/Error 的类
  （22 个，写 `build/fabric-intermediary/throwables.txt`），`RealShadowSemantics` 将其重建为
  `extends RuntimeException` 并保留公开构造器描述符（如 `FunctionInstantiationException(Component)`）；
  修复 thermoo `catch (FunctionInstantiationException)` 的 VerifyError。
- **Registry.addAlias**：tiny 缺 1.21.11 `Registry.addAlias(Identifier,Identifier)`，为接口生成
  `default void addAlias(...) {}`，代理增加 `addAlias` no-op；修复 thermoo NoSuchMethodError。
- 保留：Block.stateDefinition、*Tags TagKey、外部父类方法（fieldOf/optionalFieldOf/listOf/xmap/...）、
  静态 Codec/StreamCodec/EnumCodec 初始化、`blockBehaviour#defaultBlockState` C++ handler 等。

### 1.4 `java_native` 规则（1007 → **1055**）与运行时
- 规则：`HolderSet#empty`→ListBacked shell、`ExtraCodecs#nonEmptyList/nonEmptyMap/nonEmptyHolderSet`、
  `Registry#byNameCodec/holderByNameCodec`、`Equippable#builder` + Builder 全部链式 setter/build、
  `BlockItem/StandingAndWallBlockItem#registerBlocks` no-op、`ResourceKey#codec/streamCodec`、
  `RegistryCodecs#homogeneousList` ×4、`StructurePlaceSettings` 链式 setter（addProcessor/setRotation/
  setBoundingBox/setLiquidSettings/setIgnoreEntities/setKnownShape）、`EntityType#toShortString`、
  `DataComponentMap#makeCodec`、`Consumables#defaultFood`、`RegistryFixedCodec#create`、
  `FoodProperties.Builder#saturationModifier`、`LootItemConditionalFunction#commonFields`→null、
  `CrudeIncrementalIntIdentityHashBiMap#iterator/size`、`MappedRegistry#register`（no-op Holder shell）、
  `TimeUtil#rangeOfSeconds`、`TargetingConditions`、`EntityDimensions#withEyeHeight`、
  `SpawnPlacements#register`、`LootItemConditionType/FunctionType` identity hash/equals、
  `MobSpawnSettings$SpawnerData` accessors、`Enchantments` ResourceKey 等。
- `RealShadowRuntime`：**unmanaged registry 回退**（`WeakHashMap` 侧表，支持 mod 自建 MappedRegistry 的
  `Registry.register/getValue`；repurposed 根 init 依赖）；`byNameCodec/holderByNameCodec` 与 proxy
  `addAlias`；root registry 查询；`Registry.registerForHolder`。
- 静态 Codec 占位从 `MapCodec.unit(null)` 改为 `MapCodec.unit("")`（避免 DFU 取 Supplier 时 NPE；
  thermoo 因此越过 `MapCodec` NPE，后续到 `StringRepresentable#keys`）。

## 2. 最终全量结果（final7；`build/heavy-pack/screen-3l6hjnmm`）

- strict：`discovered=110 skipped=15 loaded=95 initialized=73 failed=22 jar-errors=0 mixin-targets=193`
  （`build/heavy-init/final7-strict.log`）。
- init-safe：`95 loaded / 55 init / 40 failed`，根 2/19（`screen-b4x5ky5i`）。
- 逐根 strict：

| 根模组 | 状态 | 下一层阻断 |
| --- | --- | --- |
| roadweaver / decocraft / roguelikedungeons / magic-vibe-decorations / the-graveyard-fabric / repurposed-structures-fabric / streams-reflowing / prefab | **INIT ✅** | — |
| farmers-delight-refabricated | FAIL | `FireBlockMixin @Unique` 未实现 → `Blocks.FIRE` 非 FireBlockHooks → FlammableBlockRegistry `Not a hookable fire block` |
| frostiful | FAIL | 依赖 thermoo：`StringRepresentable#keys([LStringRepresentable;)String[]` 未实现（静态 keys 工具；下一层） |
| fish-of-thieves | FAIL | `Consumable$Builder#consumeSeconds(F)` 等 builder 方法（Consumable$Builder 链式；下一层） |
| biomes-o-plenty | FAIL | 依赖 glitchcore：`PacketHandler.register`（GlitchCore 网络通道；多加载器 payload 注册） |
| oh-the-biomes-weve-gone | FAIL | 依赖 biomeswevegone：`BWGSandSet` 访问 `class_8805.<init>(int)` protected 构造器（IllegalAccessError；下一层） |
| artifacts | FAIL | `LootItemConditionalFunction#commonFields` 返回 null → `Products$P1.and` NPE（DFU Products 构造；下一层） |
| friends-and-foes | FAIL | `Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`（fabric-registry-sync-v0 `VarInt#getByteSize` UOE 上游；mixin 级联已解除） |
| critters-and-companions | FAIL | 依赖 architectury：缺客户端类 `net.minecraft.class_1132`（IntegratedServer） |
| cc-tweaked | FAIL | `RegistryFixedCodec#xmap`（class_6899 需实现 Codec 接口/xmap；下一层） |
| moderner-beta | FAIL | Fabric registry-sync `RegistryAttributeImpl.getHolder` NPE（ConcurrentHashMap.computeIfAbsent） |
| big-globe | FAIL | `ClassCastException: BigGlobeConfig`（AutoCodec 反射/类型提取） |

## 3. 真实进服结果（`2026-12-16-heavy-join.md`，与 final6 同快照）
- `heavy_join_probe.py`：**7/7 进服成功；6/7 根 init**（必测 graveyard/streams-reflowing/prefab 均 init+进服；
  decocraft/roadweaver/roguelikedungeons init+进服；friends 进服但根 FAILED tracked_data_handler）。
- **模组内容 0 进入运行时**：模组方块/物品/实体/命令全 `Unknown`；`0x07` 23 帧/371 条仅 minecraft；
  `0x0D` 613 minecraft 令牌/0 mod；`0x10` 命令树 2660B 无 mod 令牌；每根固定 7 个 fabric-* 模块 FAILED。
- 根因：C++ 方块 1166/29671 state、物品 1505、mob 157、命令 83 均为编译期原版静态表；`0x07`/`0x0D`
  由 native 生成、无 Java→C++ 注册桥；`CommandRegistrationCallback` 从未派发。
- heavy-content（task-183）已交付运行时桥 WIP（`build/tmp/heavy-content-wip/` + `2026-12-15-heavy-content-round2.md`，
  含 19 根调用面审计、Registry/Holder/Item/Block/ItemStack 语义、Brigadier 命令桥、ModContentBridge
  设计）；本轮因时间窗未合入，下一轮从 `HANDOVER-glue.md` 合并并实现 `/mod-content`、mod 命令派发、
  `/give` `/setblock` `/summon` 三态回执。

## 4. 下一轮清单
1. **合并 heavy-content WIP**（HANDOVER-glue）：真实注册表/内容语义 + `CommandRegistrationCallback` 派发
   + `/roguelike config reload`→`Configurations reloaded` + `/mod-content` + `/give|setblock|summon` 三态；
   随后 `heavy_join_probe.py --all` 复跑对比（文档 §6.1 断言）。
2. **C++ 动态内容桥**（若继续追求"模组内容可玩"）：Java 注册的 block/item/entity 进入 C++ 表与
   `0x07` Registry Data/0x0D tags/0x10 命令树；否则明确"Java 注册、世界层仅原版"边界。
3. **mixin**：`@Unique`/FireBlockMixin（farmers）、named @Accessor refmap；fabric-registry-sync
   `VarInt#getByteSize`/tracked_data_handler。
4. **下一层规则**：`StringRepresentable#keys`、`Consumable$Builder`、`class_8805` protected ctor 访问、
   `LootItemConditionalFunction.commonFields`（DFU Products）、`RegistryFixedCodec` xmap/Codec、
   `moderner-beta` registry-sync、`big-globe` AutoCodec。
5. 容器 GUI（hopper/dispenser/brewing/enchanting/anvil/stonecutting/smithing）、动态世界生成、
   下界/末地、剩余命令 26 个（见 `2026-12-16-gameplay-round4.md` §4）。
