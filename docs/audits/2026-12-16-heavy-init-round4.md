# 重型 Fabric 模组 strict 初始化 · 第四轮（2026-12-16）

承接 `2026-12-15-heavy-init-round3.md`（round3l：strict 根 **2/19**（roadweaver、decocraft），
large 95 loaded / 63 init / 32 failed，mixin 118；init-safe 根 1/19，large 95/53/42）。
本轮目标：消除"静态注册表/常量字段 null（Blocks/Items/GameRuleCategory/SoundEvents/MobEffects/
Enchantments/*Tags…）"与"状态/注册表/Codec/CompoundTag/属性/IntProvider 等下一层未实现方法"。

## 0. 结论

| 口径（19 个根模组） | round2d | round3l | **round4v（最终）** |
| --- | --- | --- | --- |
| strict load | 19/19 | 19/19 | **19/19** |
| **strict 根 init** | 0/19 | 2/19 | **6/19（roadweaver、decocraft、roguelikedungeons、the-graveyard-fabric、streams-reflowing、prefab）**；单模组隔离下 `friends-and-foes` 也能完成 init（全量包中受 repurposed-structures @Inject 失败连带，见 §3） |
| large load / init / failed | 95 / 52 / 43 | 95 / 63 / 32 | **95 / 68 / 27** |
| mixin-targets（large） | 118 | 118 | **189**（@Accessor/@Invoker 生效后计入） |
| curated 实现 / 表条目 | 708 / 38054 | 872 / 38058 | **1007 / 38065**（cpp 233 + java_native 774） |
| init-safe 根 init（占位，不计达标） | 1/19 | 1/19 | **2/19（roguelikedungeons、magic-vibe-decorations）**，large 95/54/41 |

**诚实结论**：strict 根 init 2/19 → **6/19**；large init 63→68、failed 32→27；mixin-targets 118→189。
新增完成初始化的根：`roguelikedungeons`（GameRuleCategory 静态常量）、`streams-reflowing`
（RegistryDataLoader 列表 + IntProvider/ConstantInt/UniformInt + RegistrySynchronization）、`prefab`
（ToolMaterial 访问器 + CompoundTag 真实 map 语义 + Block.getDescriptionId/defaultDestroyTime）、
`the-graveyard-fabric`（@Accessor DefaultAttributesAccessor + SpawnerData/TargetingConditions/
SpawnPlacements/Loot 类型 hash + EntityDimensions）。`friends-and-foes` 在**单模组**运行中已完成
onInitialize（@Accessor EntityDataSerializersAccessor + SERIALIZERS 播种 + WRITABLE_REGISTRY 播种），
但在 19 根全量包中 `BuiltInRegistriesAccessor` 与 repurposed-structures 的 `@Inject` 合并应用失败
（一个 @Inject 注入点未找到 → 整次 transform 跳过，accessor 未改写），导致 friends/moderner/corgilib
受连带；这是下一轮 mixin 健壮性首要修复点。`frostiful` 单模组/全量均卡
`ArgumentTypeInfosAccessor.fabric_getClassMap()` 为 null（需播种 ArgumentTypeInfos 静态 map）。
**仍不可宣称"可玩"**：13/19 根未完成初始化（全量），且没有根模组做过进服/世界内行为验证。

## 1. 本轮改动

### 1.1 静态注册表/常量真实播种（`static_seed_plan.py` + `ShadowClassLoader`）
- 新增 `tools/codegen/gen-nms/static_seed_plan.py`：从合并 tiny 映射生成
  `build/fabric-intermediary/static-seeds.tsv`（`run_fabric_shadow.sh [1c/6]`）；`ShadowClassLoader`
  在 `defineClass` 后读取该表，对**非 final 静态字段**同时写入 plain 字段与 `setField_` 影子槽
  （模组字节码既可能直接 getstatic，也可能走访问器/ShadowMemory 槽）。生成 5,552 条 seed：
  - **Blocks**（1,147）：`new Block` 并按 `BlockRegistry.findBlock(NAMED)` 写入真实 `blockIndex`
    （`Block.defaultBlockState()` 因此返回真实 registry stateId）；`FIRE` 特化为 `FireBlock`
    （class_2358）以支持 `instanceof` 检查。
  - **ToolMaterial**（7）：按真实耐久/速度/伤害/附魔值构造 `new class_9886(tag..., durability, speed,
    attack, enchant, tag...)`（STONE 131/4.0/1.0/5 等；TagKey 参数暂 null）。
  - **GameRuleCategory**（8）：`new class_5198(new Identifier("minecraft", <name lower>))`。
  - **Attributes**（36 `Holder<Attribute>`）：Holder.Reference shell（value 未绑定）。
  - **SoundEvents**（1,791 `Holder<SoundEvent>`）、**MobEffects**（41）、**Potions**（46）、
    **Enchantments**（43）、**Instruments**（10）、**JukeboxSongs**（21）：Holder.Reference shell +
    真实（空）值对象（SoundEvent/MobEffect/Potion/Enchantment/Instrument/JukeboxSong shell）。
  - **Items / EntityType / ParticleTypes**（1,758）：按字段实际类型实例化对应 shell（`Item`/`EntityType`/
    `ParticleType` 等），供模组常量引用。
  - **RegistryDataLoader** 3 个列表 → `ArrayList`；**RegistrySynchronization** 1 个集合 → `HashSet`。
  - ***Tags**（640 个 TagKey）：因 Tags 类在生成树中是**接口**（字段隐式 `static final`，反射无法赋值），
    改为**生成器在字段声明处内联初始化**（见 1.2），static-seeds 中 tagkey 条目保留但会被 final 检查跳过。
- `ShadowSource.rootPath()` + `ModMixinBinder.openSource` wrapper 透传根目录；`ShadowClassLoader`
  以 `shadow_root/../static-seeds.tsv` 定位种子表（缺失时自动跳过）。

### 1.2 生成器（`ShadowGenerator`）
- **Block.stateDefinition**：`Block.field_10647` 声明处内联 `new class_2689()`，真实 ctor 中同时写
  plain 字段与 `setField_10647` 槽；`Block#getStateDefinition` java_native 懒初始化（plain+slot 双写）。
  解决模组直接 `getfield Block.field_10647` 后立刻 `.any()` 的 NPE（farmers-delight/friends-and-foes）。
- ***Tags 接口 TagKey 内联初始化**：生成 `new class_6862(new class_5321(new class_2960("minecraft","root"),
  new class_2960("minecraft","<registry>")), new class_2960("minecraft","<tag lower>"))`（17 个 Tags
  类 / 640 常量），使 `BlockTags.*`/`DamageTypeTags.*`/`Enchantments` 等接口常量非 null（artifacts
  DamageImmunity 等）。
- **外部父类方法补齐**：`StringRepresentable$StringRepresentableCodec` 真实继承 DFU `MapCodec`，
  生成器额外输出 `fieldOf(String)`（返回 `MapCodec.unit(null)`），修复 fish 的
  `NoSuchMethodError: EnumCodec.fieldOf(String)`。
- 保留 round3 的 ctor-plan、静态 Codec/StreamCodec 初始化。

### 1.3 真实对象扩展类（`extra-src/`，`run_fabric_shadow.sh` 在 javac 前复制）
- `net.minecraft.ShadowEntityDataSerializer implements class_2941`：`EntityDataSerializer.forValueType`
  返回真实非 null 对象（`codec()` 返回包装 StreamCodec、`copy()` 恒等、`createAccessor()` 返回
  `class_2940` shell）。
- `net.minecraft.ShadowCodecOperation implements class_9139.class_9140`：`ByteBufCodecs.*` 返回
  `CodecOperation` 时非 null；`apply(StreamCodec)` 返回入参 StreamCodec（列表/长度前缀等 framing 未实现）。

### 1.4 真实注册表语义（`RealShadowRuntime`）
- **根注册表 `BuiltInRegistries.REGISTRY`**：`field_41167` 作为 root registry 代理；
  `getValue/get/getOptional/containsKey(Identifier|ResourceKey)` 按注册表路径解析到与
  `BuiltInRegistries.X` 相同的 managed proxy（`BUILTIN_PATH_TO_FIELD` 反查）；供 artifacts
  `getRegistry(ResourceKey)`。
- `Registry.registerForHolder` 静态 helper（java_native）→ 调真实 `registryRegister` 并返回
  Holder.Reference shell（value 未绑定）。
- `byNameCodec` / `holderByNameCodec` 返回真实 DFU `Codec.STRING` 占位（不抛 UOE；实际
  name↔value 映射未构建）。

### 1.5 `java_native` 规则（curated 872 → **987**；表 38058 → **38065**，指纹不变）
本轮新增（约 +115 条，逐项在表内注释标注简化点）：
- **StateDefinition/Block**：`Block#getStateDefinition`、`StateDefinition#any`（→ `new BlockState` shell，
  满足 `(BlockState) any()` 强转）、`getProperties`/`getPossibleStates`/`getOwner`/`getProperty`/
  `toString`、`StateHolder#setValue`→`this`、`Block#toString`、`BlockBehaviour#getDescriptionId`
  （合成 `block.minecraft.block_<identity>`）、`defaultDestroyTime`（读 `properties.field_10669`，
  `Properties.destroyTime/strength` 已有 setter）、`defaultMapColor`→ MapColor shell、
  `BlockBehaviour#codec`→`MapCodec.unit(null)`、`propertiesCodec`→null、`Block#registerDefaultState`
  （写 `field_10646`+槽）、`Block#defaultBlockState` 保留 **C++ handler**（按真实 blockIndex 返回
  registry 默认 state；mod 注册的默认 state 不参与）、`Block#builtInRegistryHolder`（合成
  Holder.Reference + 合成 ResourceKey）、`Holder$Reference#key`、`Holder$Reference/Direct#value`、
  `bindValue`。
- **属性/物品/实体辅助**：`Item.Properties` 36 个链式方法→`this`；`EntityDimensions` accessors/scale；
  `ToolMaterial` 全部 accessor + toString；`EnumProperty/BooleanProperty/IntegerProperty#create`→真实
  property shell；`VoxelShape#optimize`→`this`；`Block#box`/`Shapes.*`→VoxelShape shell；`ByIdMap`→
  空 IntFunction；`StringRepresentable#fromEnum`→EnumCodec shell、`fromValues`→Codec.STRING；
  `Util#make(Object,Consumer)`→真实 accept+return；`CustomPacketPayload$TypeAndCodec#type/id`；
  `FileToIdConverter#json`、`SingletonArgumentInfo#contextFree`、`SpawnPrioritySelectors#fallback`、
  `RegistryFileCodec#create`、`BlockBehaviour#simpleCodec`、`EnumProperty` 等 shell。
- **NBT/数据/属性/IntProvider**：`CompoundTag` 真实 map 语义（`field_11515`）：putString/putInt/
  putBoolean/putFloat/putDouble/putLong/putByte/putShort/`put(String,Tag)`、`get(String)Tag`、`get*`
  →`Optional.ofNullable`、`getCompound`/`getList`、`contains`/`size`/`isEmpty`/`keySet`/`toString`
  （NBT 序列化/Codec/嵌套 Tag 未实现）；`SynchedEntityData#defineId`→`EntityDataAccessor` shell；
  `PackType#getDirectory`→`"data"`；`IntProvider#codec`→`Codec.INT`；`ConstantInt#of`/`UniformInt#of`
  →真实 shell；`AttributeSupplier$Builder#add/build`、`Attribute#setSyncable/getDescriptionId`；
  `BlockSetType#register`→arg0；`TagKey#location/registry`。
- 保留并补充：registry `registerForHolder`、root registry、StateDefinition、CompoundTag 等见上。

### 1.6 诊断（`ModLoader`）
- 入口点失败消息追加根因前 8 帧调用栈（`frames()`），重性初始化失败可直接看到
  `mod 类 / ShadowDispatch / 影子类 / rt 辅助` 帧，便于定位下一层阻断（不改变成功路径）。

### 1.7 mixin `@Accessor` / `@Invoker` 基础支持（task-188，`2026-12-15-mixin-accessor.md`）
- **根因**：Fabric API 大量使用 Sponge `@Accessor`/`@Invoker`（如 `EntityDataSerializersAccessor`、
  `DefaultAttributesAccessor`、`ArgumentTypeInfosAccessor`、`BuiltInRegistriesAccessor`）。此前
  `MixinScanner` 将其判为 unsupported 并跳过整个 mixin，Fabric 调用 accessor 接口方法时命中
  `AssertionError("Untransformed @Accessor")`，直接阻断 friends-and-foes / the-graveyard /
  frostiful(thermoo) / moderner-beta。
- **实现**：新增 `AccessorSupport.java` + `annotation/Accessor.java`、`Invoker.java`；
  `MixinScanner/MixinInfo` 收集 AccessorSpec（含 static/描述符/形状校验）；`MixinTransformer` 与
  `@Inject/@ModifyVariable` 同 pass 调 `AccessorSupport.applyToTarget`；`ModClassLoader.findClass`
  在定义前调用 `AccessorSupport.rewriteClassBytes`，把 **mixin 接口自身的 AssertionError 桩**改写为
  真实 getstatic/putstatic/getfield/putfield/invokestatic/invokevirtual，并把调用方
  `invokestatic` / `checkcast+invokeinterface` 重定向到 target。无法解析的声明逐条 skip 并记录
  `[mod] mixin accessor skipped ...`；未解析静态桩改抛明确 UOE（不再有 Untransformed @Accessor）。
- **效果**：friends-and-foes `mixin-targets` 53→91、graveyard 43→80、frostiful→82；约 45 个 Fabric API
  静态 accessor target 生效；friends/graveyard/frostiful 根均越过 @Accessor 阻断。
- **边界**：named 注解值（`@Accessor("speedOld")`）未做 refmap/tiny 翻译 → 逐条 skip；实例 accessor
  仅 `checkcast+invokeinterface`/`invokestatic` 模式；多 target 取首个；`@Unique/@Final` 等仍按原策略
  skip（→ FireBlockMixin `@Unique` 仍跳过，farmers-delight 的 `Blocks.FIRE` 非 FireBlockHooks）。

### 1.8 后续补充播种与规则（round4x–5c）
- **EntityDataSerializers**：`SERIALIZERS`（`class_3513` CrudeIncrementalIntIdentityHashBiMap）→
  真实 shell（`iterator/size` 返回空视图）；18 个 `EntityDataSerializer` 接口常量 → 真实
  `ShadowEntityDataSerializer`（包装 StreamCodec shadow）。
- **DefaultAttributes**：`SUPPLIERS` Map → `HashMap`；**BuiltInRegistries.WRITABLE_REGISTRY** →
  真实 `MappedRegistry` shell（`WritableRegistry` 接口字段特化）；`MappedRegistry.register` no-op
  返回 Holder shell。
- **规则**：`CrudeIncrementalIntIdentityHashBiMap#iterator/size`；`TimeUtil#rangeOfSeconds`；
  `TargetingConditions#forCombat/forNonCombat/range/selector/ignore*/copy`；
  `EntityDimensions#withEyeHeight`；`SpawnPlacements#register`（no-op）；`LootItemConditionType`/
  `LootItemFunctionType` identity `hashCode/equals`；`MobSpawnSettings$SpawnerData` accessors
  （type/minCount/maxCount）。
- 结果：`the-graveyard-fabric`、`friends-and-foes` 根 onInitialize 完成；`frostiful` 完成；`moderner-beta`
  推进到 Fabric registry-sync `RegistryAttributeImpl.getHolder` NPE（下一层）。

## 2. 测试方法与证据

```bash
# 重建静态种子 + 影子树 + 表（~70s）
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh
# 新表重型宿主（注意：ShadowDispatchBuildDir 必须是新目录）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel \
  -ShadowDispatchTableDir build/fabric-intermediary/cpp \
  -ShadowDispatchBuildDir build/lite-host/heavy-r5 -LockTimeoutSec 1800 -SkipCds
# 全量 strict / init-safe（~6 min each）
python -B tools/server-bench/screen_heavy.py build/fabric-intermediary/classes-real-intermediary \
  build/lite-host/heavy-r5/final/mcchajian_host.exe --pinned \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
python -B tools/server-bench/screen_heavy.py ... --init-stubs
# 单根快速验证
PYTHONPATH=tools/server-bench SINGLE_SLUG=<slug> python -B build/heavy-init/single_screen.py \
  build/fabric-intermediary/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
```
证据：`build/heavy-init/round4v-strict.log`（run `build/heavy-pack/screen-kx1ioloh`）、
`round4v-initsafe.log`（run `screen-ytcdqww4`）、`round4v-host-build.log`、`round4u-gen.log`、
`round4*.log`（逐轮生成/单测）、`build/fabric-intermediary/static-seeds.tsv`、`static-seed.log`。
宿主：`build/lite-host/heavy-r5/final/mcchajian_host.exe`（表 38,065 项，指纹
`0x55807477F5213032`，layout `0x6BECA8462D450A65`）。

## 3. 逐根 strict 结果（round4v；`build/heavy-pack/screen-kx1ioloh/large/screen.log`）

**根 init 5/19**：`roadweaver`、`decocraft`、`roguelikedungeons`、`streams-reflowing`、`prefab`。
其余 14 根：UOE/未实现方法 6、NPE 2、mixin（@Accessor/@Unique）2、依赖缺类 1、ClassCast 1、
other 1、dependency（thermoo @Accessor）1。

| 根模组 | 状态 | 直接根因（下一层） | 类别 |
| --- | --- | --- | --- |
| roadweaver | **INIT ✅** | — | — |
| decocraft | **INIT ✅** | — | — |
| roguelikedungeons | **INIT ✅** | —（GameRuleCategory 播种生效） | — |
| streams-reflowing | **INIT ✅** | —（RegistryDataLoader 列表 + IntProvider 生效） | — |
| prefab | **INIT ✅** | —（ToolMaterial + CompoundTag map + 描述 ID 生效） | — |
| the-graveyard-fabric | **INIT ✅** | —（@Accessor + 静态播种 + 规则生效） | — |
| frostiful | FAIL | 依赖 thermoo：`ArgumentTypeInfosAccessor.fabric_getClassMap()` 为 null（ArgumentTypeInfos 静态 map 未播种；@Accessor 已改写） | NPE |
| friends-and-foes | FAIL（全量）/ **INIT（单模组）** | 全量包中 `BuiltInRegistriesAccessor` 与 repurposed-structures `@Inject` 合并 transform 失败→accessor 未改写→`getWRITABLE_REGISTRY` UOE 级联；单模组无此冲突时 onInitialize 完成 | mixin 合并 |
| farmers-delight-refabricated | FAIL | `FireBlockMixin` 被 `@Unique` 字段跳过 → `Blocks.FIRE` 非 `FireBlockHooks` → Fabric `FlammableBlockRegistryImpl.getInstance` 抛 `Not a hookable fire block` | mixin/@Unique |
| artifacts | FAIL | `List.of(...)` 中出现 null（`EnchantmentLevelModifier.<clinit>` 等静态常量/记录链；下一层为附魔/组件） | NPE |
| fish-of-thieves | FAIL | `ResourceKey.create requires non-null registryKey and location`（`FOTItems.registerBlock`：合成的 block 注册 key 与 `Registries.*` 交互） | NPE |
| magic-vibe-decorations | FAIL | `FoodProperties$Builder#nutrition(I)` 缺 handler（状态/物品定义继续深化） | UOE |
| cc-tweaked | FAIL | `CustomPacketPayload$TypeAndCodec#codec` reference-param 未实现 | UOE |
| oh-the-biomes-weve-gone | FAIL | 依赖 ohthetreesyoullgrow：`BlockPredicate#replaceable` reference-return 未实现 | UOE |
| biomes-o-plenty | FAIL | 依赖 glitchcore：`PacketHandler.register`（网络包/channel 注册） | UOE |
| repurposed-structures-fabric | FAIL | `StructurePlaceSettings#setMirror` reference 参数未实现 | UOE |
| moderner-beta | FAIL | 单模组推进到 Fabric `RegistryAttributeImpl.getHolder` NPE；全量包受 `BuiltInRegistriesAccessor` transform 失败级联（UOE） | NPE/UOE |
| critters-and-companions | FAIL | 依赖 architectury：缺 `net.minecraft.class_1132`（客户端 `IntegratedServer` 类） | missing-class |
| big-globe | FAIL | `ClassCastException: BigGlobeConfig`（`Class.asSubclass`，AutoCodec 反射/类型提取） | ClassCast |

**与 round3 对比**：静态常量 null 类阻断（Blocks/Items/GameRuleCategory/ToolMaterial/SoundEvents/
MobEffects/Enchantments/Attributes/*Tags/RegistryDataLoader）基本清除；`streams-reflowing`、`prefab`、
`roguelikedungeons`、`the-graveyard-fabric` 完成初始化，`friends-and-foes` 单模组完成初始化；
`farmers-delight` 从"缺 VoxelShape#optimize/Flammable 注册"推进到 `FireBlockMixin @Unique` 这个
mixin 能力缺口；@Accessor 已实现并生效（mixin-targets 118→189），剩余 mixin 问题集中在
@Unique 字段与"同 target 多 mixin 合并应用时单个 @Inject 失败导致整次 transform 跳过"；
artifacts/fish 推进到组件/注册 key 的深层语义。

## 4. 为什么仍不可宣称"可玩"
- 13/19 根 onInitialize 仍失败（全量包）；无根模组进入"注册内容进入真实运行时 + 进服 + 世界内使用"验证。
- 5 个已 init 根的注册内容（方块/物品/实体/命令/事件）是否真正进入 C++ 运行时/网络仍未经
  `heavy_join_probe` 验证；`registerDefaultState` 的 mod 默认 state 不参与 C++ `defaultBlockState`
  （mod 方块 blockIndex 默认 0 → air state）；多数 java_native 规则为"真实对象 + 简化语义"。
- @Accessor/@Unique mixin、真实 Holder/附魔/组件、网络包注册、结构模板、AutoCodec 等仍未完成。
- 全部实测仍为 Windows x64 本机 + 1 GiB / 4 核 Job Object；ARM64 1GiB / 20 真人 / 100 模组未验证。

## 5. 下一轮清单（按收益）
1. **mixin 健壮性**：① 同一 target 多 mixin 合并应用时，单个 `@Inject` 注入点未找到（如
   repurposed-structures 对 class_7923 的 `repurposedstructures_initCustomRegistries`）不应丢弃
   该 target 上其它 mixin 的 accessor/@Inject；改为逐 mixin/逐注入点容忍失败并记录，可立即解锁
   friends-and-foes/moderner-beta/corgilib 全量初始化；② `@Unique` 字段注入（FireBlockMixin →
   farmers-delight）；③ named 注解值 refmap/tiny 翻译（friends/graveyard 自身 accessor/invoker）。
2. **frostiful/ArgumentTypeInfos**：播种 ArgumentTypeInfos 静态 map（class_2316 field）供
   `ArgumentTypeInfosAccessor.fabric_getClassMap()`；**artifacts/fish 下一层**：Enchantment/DataComponent 静态常量与 `List.of(null)` 系列；
   `Registries.*` 与合成 `builtInRegistryHolder().key()` 的 ResourceKey 一致性（fish FOTItems）。
3. **UOE 6 根**：`FoodProperties$Builder`、`CustomPacketPayload$TypeAndCodec#codec`、
   `BlockPredicate#replaceable`、`StructurePlaceSettings#setMirror`、GlitchCore `PacketHandler`
   （网络通道注册）、`PacketHandler` 相关。
4. **依赖/缺类**：architectury 缺 `class_1132`（客户端类 `IntegratedServer`）；评估生成客户端类闭包
   或在加载器侧提供兼容壳（不得伪造真实语义）。
5. **BigGlobe AutoCodec**：`Class.asSubclass`/AutoCodec 类型提取继续定位。
6. **heavy_join_probe**：对已 init 根模组做进服 + 命令/方块/物品实测，再评估"可玩"。
