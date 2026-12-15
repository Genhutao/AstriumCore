# 重型 Fabric 模组 strict 初始化 · 第三轮（2026-12-15）

承接 `2026-12-15-heavy-init-round2.md`（check62 基线：19 根 **19/19 load、strict 0/19 init**，large 95/51/44，
mixin 118；round2d：0/19、95/52/43）。本轮目标：突破根模组 `onInitialize`（strict），消除
"缺带参构造器 / 静态 Codec null" 两大类阻断，并把缺失的运行时库补齐到真实服务端口径。

## 0. 结论（先看这里）

| 口径（19 个根模组） | 基线 check62 | round2d | **本轮 round3l（最终）** |
| --- | --- | --- | --- |
| strict load | 19/19 | 19/19 | **19/19** |
| **strict 根 init** | 0/19 | 0/19 | **2/19（roadweaver、decocraft）** |
| large（110 模块）load / init / failed | 95 / 51 / 44 | 95 / 52 / 43 | **95 / 63 / 32** |
| mixin-targets（large） | 118 | 118 | 118 |
| curated 分派实现 / 表条目 | 686 / 38054 | 708 / 38054 | **872 / 38058**（cpp 233 + java_native 639） |
| init-safe 根 init（占位，不计达标） | 1/19 | 1/19 | **1/19（roguelikedungeons）**；large 95/53/42 |

**诚实结论**：本轮实现 **2/19 根模组 strict onInitialize**（roadweaver、decocraft），并让 geckolib 依赖在
strict 下完成初始化（其下游 the-graveyard / oh-the-biomes / critters / frostiful 均推进到依赖链下一环）。
large 模块 init 51→63、failed 44→32。**但 17/19 根仍未完成初始化，重型模组仍不可宣称"完全可玩"**：
当前阻断集中在下一层方法/静态字段（§3），且尚无根模组进服/世界内行为验证。

## 1. 本轮改动（可复现）

### 1.1 真实带参构造器生成（`tools/codegen/gen-nms/ctor_plan.py` 新增 + `ShadowGenerator --ctor-plan`）
- **数据源**：官方 1.21.11 server jar `<init>` 字节码 + 合并 tiny 映射（`build/fabric-intermediary/mappings/...tiny`）。
  `ctor_plan.py` 解析每个映射类的真实构造器描述符与字节码数据流：
  - 参数类型支持：基础类型、`net/minecraft/*` 影子类（嵌套 `$`→`.`）、`java/*`、`com/mojang/*`（DFU 等保证在
    重型运行 classpath 的库）；**跳过** netty/guava 等不保证在运行 classpath 的类型（避免 `ClassNotFoundException`）；
  - 字段赋值：PUTFIELD 中 `obj=this`、`src=参数槽` 的直接参数存储（含 long/double 宽槽映射）；若真实构造器只
    `super(...)` 链式调用，则回退到父类链上同 official 描述符字段；`EntityDimensions(FFZ)` 等链式 this(...)
    由 `SPECIAL_ASSIGNS` 手工校正；
  - 过滤：接口/enum/匿名类跳过；`(int)`/`(long)` 与影子分配构造器冲突的跳过；参数 >8 或含不支持类型跳过；
    去重（按参数类型）；真实 private 构造器也生成 public（对应 Fabric Access Widener `accessible <init>` 场景）。
- **规模**：`ctor_plan.py` → 3,947 类 / **4,569 个构造器**（跳过 89 个；构建耗时 ~1s）。
- **生成**：`ShadowGenerator` 新增 `--ctor-plan <tsv>`；在 shadow 分配构造器之后输出
  `public X(params) { super(instanceBytes); this.field = argN; ... }`，`run_fabric_shadow.sh` 新增 `[1b/6]`
  步骤自动生成计划并传入。
- **诚实边界**：构造器只执行"分配 + 直接参数→字段存储"；真实构造器里的计算/校验/派生字段**不执行**。
  例如 `Item(Properties)` 不会由 Properties 计算 maxStackSize/components；`SoundEvent(Identifier)` 只存 id；
  `LevelResource(String)`/`Activity(String)` 正确存 name/id。复杂构造器（依赖 getter 计算）仅保证对象可构造。

### 1.2 静态 Codec / StreamCodec 常量真实初始化（`ShadowGenerator`）
- 生成树中 `com.mojang.serialization.Codec` / `MapCodec` / `net.minecraft.class_9139`（StreamCodec）静态字段
  原先恒为 `null`（且接口字段隐式 `static final`，运行期反射无法播种）。本轮在**字段声明处直接输出真实初始化**：
  - `Codec` → `com.mojang.serialization.Codec.STRING`（真实 DFU Codec；`fieldOf/optionalFieldOf` 可链式调用）；
  - `MapCodec` → `com.mojang.serialization.MapCodec.unit(null)`；
  - `class_9139` → `new net.minecraft.class_10185._1()`（真实 StreamCodec 影子对象；实现 `class_9139`）。
- **边界**：这些是**真实对象但简化语义**——`Codec.STRING` 的编解码形状不是原版 BlockPos/SoundEvent 等实际 codec；
  StreamCodec 的 payload 线缆编解码未实现。仅支撑初始化/注册期构建 codec 链，不能据此宣称网络编解码可用。

### 1.3 `java_native` 初始化器（`tools/codegen/gen-nms/dispatch/curated-methods.txt`，+186 条）
本轮新增的规则组（curated 实现 686 → **872**；表条目 38054 → **38058**，指纹仍 `0x55807477F5213032`，
layout `0x6BECA8462D450A65`）：

| 规则组 | 内容 | 语义/边界 |
| --- | --- | --- |
| StreamCodec factories（21） | `StreamCodec#of/ofMember/unit/composite(×11)/map/mapStream/dispatch/recursive/apply/cast` | 返回真实 StreamCodec 影子对象（`class_10185._1`）；参数忽略、编解码未实现 |
| BlockBehaviour$Properties（~57） | `of()/ofFullCopy/ofLegacyCopy/air()` → 新 Properties 影子对象；链式 setter（strength/sound/noOcclusion/lightLevel/…）→ `return this`；`effectiveDrops`→空 Optional、`effectiveDescriptionId`→占位 key | builder 属性值不跟踪（下游读取属性默认值），仅支撑 mod 建 Block 链 |
| EntityType$Builder（~24） | `of()/createNothing()`→builder shell；setter→`this`；`build(ResourceKey)`→`new EntityType()` shell | 自定义实体未注册进 C++ 实体注册表；对象存在 |
| MappedRegistry（~12） | `key()`→`this.field_41126`（ctor 存 ResourceKey）；`registryLifecycle()`→`field_26732`；`freeze()`→this；空集合/空 Optional 视图 | **register/get 条目存储未实现**（自定义注册表仍不能存值） |
| ByteBufCodecs（~30） | 返回 StreamCodec 的工厂→StreamCodec 影子对象；返回 `CodecOperation` 的→null | 参数忽略；CodecOperation 仅作 composite 实参 |
| 其它 | `CustomPacketPayload$Type#id/toString`；`TagKey#toString/codec/hashedCodec/streamCodec/isFor/cast`；`Activity`/`LevelResource` 身份；`EntityDimensions` accessors/`scale`/`scalable`/`fixed`；`Block#box`、`Shapes.*`→VoxelShape shell；`ByIdMap`→空 IntFunction；`StringRepresentable#fromValues`→Codec.STRING；`Util#make(Supplier)`→`arg0.get()`；`Direction`/`Axis` toString | 逐项在表内注释标注简化点（VoxelShape 无碰撞几何、ByIdMap 不建表、TagKey codec 为占位等） |

### 1.4 重型运行 classpath 补全（`tools/server-bench/screen_heavy.py`）
- 之前重型探针只把 DFU/logging/authlib 加入运行 classpath，缺 netty/guava/gson/slf4j/brigadier/fastutil，
  导致真实模组/Fabric API 在 `io.netty.buffer.ByteBuf`、guava 等类上 `ClassNotFoundException`（并非模组/影子层缺陷）。
- 现从本机 `_testserver/libraries` 只读追加：`com/mojang/{datafixerupper,logging,authlib,brigadier}`、
  `io/netty`、`com/google/{guava,code/gson}`、`org/slf4j`、`it/unimi/dsi/fastutil`（与真实 Fabric/Paper 服务端
  classpath 一致；缺失组自动跳过）。该项使 large init 56→62、failed 39→33，并让 cc-tweaked/geckolib 等越过 netty 缺类。

## 2. 测试方法与证据

```powershell
# 重建影子树/构造器/表（~60s）
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh
# 用新表构建重型验证宿主（私有目录；~2-4 min 增量）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel `
  -ShadowDispatchTableDir build/fabric-intermediary/cpp -ShadowDispatchBuildDir build/lite-host/heavy-r3 -LockTimeoutSec 1800 -SkipCds
# 全量 strict / init-safe（~6 min；run dir 在 build/heavy-pack/screen-*）
python -B tools/server-bench/screen_heavy.py build/fabric-intermediary/classes-real-intermediary `
  build/lite-host/heavy-r3/final/mcchajian_host.exe --pinned `
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
# 单根快速验证：build/heavy-init/single_screen.py（SINGLE_SLUG=...）
```
证据：`build/heavy-init/round3l-strict.log`（run `build/heavy-pack/screen-g4nikmk9`）、`round3l-initsafe.log`、
`round3b-strict.log`（libs 补全前对照）、`round3-gen.log`、`round3l-gen.log`、`ctor-plan.tsv`、`ctor-plan.log`、
`build/heavy-init/single*-*.log`；宿主 `build/lite-host/heavy-r3/final/mcchajian_host.exe`。

## 3. 逐根 strict 结果（round3l；`build/heavy-pack/screen-g4nikmk9/large/screen.log`）

**根 init 2/19**：`roadweaver`、`decocraft`。`geckolib` 依赖也在 strict 下完成 onInitialize。
其余 17 根分类：UOE/缺初始化器 10、NPE（静态字段 null）5、依赖缺类 1、ClassCast 1。

| 根模组 | 状态 | 直接根因（下一层阻断） | 下一层类别 |
| --- | --- | --- | --- |
| roadweaver | **INIT ✅** | — | — |
| decocraft | **INIT ✅** | — | — |
| cc-tweaked | FAIL | `CustomPacketPayload$TypeAndCodec#type()L...$Type;` 缺 handler | UOE：record accessor |
| fish-of-thieves | FAIL | `SpawnPrioritySelectors#fallback(I)L...;` 缺 handler | UOE |
| farmers-delight-refabricated | FAIL | `C++ dispatch cannot carry BlockBehaviour#simpleCodec(Function)MapCodec` | UOE（reference param） |
| the-graveyard-fabric | FAIL | 依赖 `villagertradingplus`：`FileToIdConverter#json(String)` cannotDispatch | UOE（reference param） |
| oh-the-biomes-weve-gone | FAIL | 依赖 `ohthetreesyoullgrow`：`Util#make(Object,Consumer)` cannotDispatch | UOE（reference param） |
| frostiful | FAIL | 依赖 `thermoo`：`SingletonArgumentInfo#contextFree(Supplier)` cannotDispatch | UOE（reference param） |
| artifacts | FAIL | `Registry#registerForHolder(Registry,ResourceKey,Object)` cannotDispatch | UOE（真实注册表语义） |
| repurposed-structures-fabric | FAIL | `real-shadow registry minecraft:block: Registry.method_39673 is not implemented` | 真实注册表/Holder |
| biomes-o-plenty | FAIL | 依赖 `glitchcore`：`UnsupportedOperationException`（真实注册表/代码路径） | 深层语义 |
| moderner-beta | FAIL | `UnsupportedOperationException`（MappedRegistry 注册/存储语义未实现） | 真实注册表 |
| friends-and-foes | FAIL | `NPE: Cannot invoke StateDefinition.method_11664() because this.field_10647 is null` | 静态/字段初始化 |
| magic-vibe-decorations | FAIL | 同上（`class_2689.method_11664()` / `this.field_10647` null） | 静态/字段初始化 |
| streams-reflowing | FAIL | `NPE: Blocks.AIR (class_2246.field_10369) is null` | 静态方块注册表 |
| prefab | FAIL | `NPE: class_9886.field_52586 is null`（`comp_2931()`） | 静态常量 |
| roguelikedungeons | FAIL | `NPE: GameRule category cannot be null`（GameRuleCategory 静态字段 null） | 静态常量 |
| critters-and-companions | FAIL | 依赖 `architectury`：`缺 net.minecraft.class_1132` | 缺类（mapping/生成） |
| big-globe | FAIL | `ClassCastException: builderb0y.bigglobe.config.BigGlobeConfig...`（AutoCodec/反射） | AutoCodec 深层语义 |

**与基线的变化**：
- 构造器阻断（round2d 的 10/19 根 `NoSuchMethodError`）**全部消除**：cc-tweaked、moderner-beta、friends-and-foes、
  decocraft、artifacts、magic-vibe、geckolib（4 根依赖链）均越过了 `<init>` 缺失。
- `geckolib` 依赖 strict init 成功（此前卡 SoundEvent ctor/hashCode/Type#id/ByteBufCodecs/StreamCodec 等）。
- 根 init 从 0/19 → **2/19**；large init 51→63、failed 44→32；mixin-targets 保持 118。
- 下一层阻断已从"缺构造器/缺初始化器"推进到"**未实现的 reference-param 方法 / 真实注册表存储语义 /
  静态注册表字段（Blocks/GameRuleCategory/StateDefinition 字段）**"。

## 4. 为什么仍不可宣称"可玩"
- 17/19 根在 onInitialize 仍抛异常 → 没有完成方块/物品/实体/命令/事件注册；未运行进服/世界内行为探针
  （无 strict 可进服根模组）。roadweaver/decocraft 仅完成 onInitialize，尚未验证其注册内容是否进入运行时/可进服使用。
- 静态 Codec/StreamCodec 初始化、部分 java_native 规则（StreamCodec 工厂、Properties builder、EntityType.Builder、
  MappedRegistry 空视图、VoxelShape shell 等）是"真实对象 + 简化语义"，不能当作完整功能；`Registry.register`/
  `MappedRegistry.register` 等真实存储语义仍是主要下一层缺口。
- `screen_heavy.py` 补全 netty/guava 等只是让测试 classpath 更像真实服务端；不代表模组已可用。
- 全部实测为 Windows x64 本机 + 1 GiB / 4 核 Job Object；ARM64 1GiB、20 真人、100 模组未验证。

## 5. init-safe 对照（占位，非真实语义，不计达标）

`build/heavy-init/round3l-initsafe.log`（最终树 / 新宿主；run `build/heavy-pack/screen-zjomx16_`）：
- 根 init-safe init：**1/19**（仅 `roguelikedungeons`；其余仍 NPE/UOE/依赖链不满足）。
- large：95 loaded / **53 init** / 42 failed，mixin 118（同一树 strict 为 63/32；init-safe 占位不改善真实阻断）。
- init-safe 仍是占位，**不能**作为"可玩"证据。

## 6. 下一轮可执行清单（按收益）
1. **真实注册表/注册语义**（影响 artifacts、repurposed-structures、moderner-beta、biomes-o-plenty、glitchcore）：
   实现 `Registry#registerForHolder` / `MappedRegistry#register/get/getValue/freeze` 等（真实 Map + ResourceKey/Identifier
   键 + Holder 包装；与 `RealShadowSemantics` 的 Registry 字段惰性值协作），以及 `registry minecraft:block` 的真实
   值/Holder/Codec/tag 语义（`Registry.method_39673`）。
2. **静态方块/常量字段真实化**（streams-reflowing `Blocks.AIR`、roguelikedungeons `GameRuleCategory.*`、
   prefab `class_9886.field_52586`、friends-and-foes/magic-vibe `StateDefinition` 相关 `field_10647`）：为 `Blocks.*`
   创建真实 Block 影子对象（blockIndex/stateId carrier + `defaultBlockState()`），GameRuleCategory 常量等按 tiny
   字段名生成真实对象；可与生成器静态初始化器同一机制（按字段类型/所属类注入）。
3. **reference-param 方法补规则**（farmers-delight `BlockBehaviour#simpleCodec`、graveyard `FileToIdConverter#json`、
   oh-the-biomes `Util#make(Object,Consumer)`、frostiful `SingletonArgumentInfo#contextFree`、cc-tweaked
   `TypeAndCodec#type`、fish `SpawnPrioritySelectors#fallback`）：多数可返回真实影子对象/调用参数（`Util#make` 可直接
   `arg1.accept(arg0); return arg0;`）；逐项加 java_native 并标注语义。
4. **补缺类**（architectury 缺 `net.minecraft.class_1132`）：核对映射/生成闭包（是否 client-only 或映射缺失）。
5. **BigGlobe AutoCodec**：`TypeReificationException`/`ClassCastException` 需继续调查其 AutoCodec 反射/类型提取路径。
6. 达成更多根 init 后：构建 `heavy_join_probe.py`（进服、模组命令/方块/物品实测），再评估"可玩"。
