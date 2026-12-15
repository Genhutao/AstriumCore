# 重型 Fabric 模组 strict 初始化 · 第二轮（2026-12-15）

承接 `2026-12-15-heavy-mod-compat.md`（check62 基线：19 根模组 **19/19 load、strict 0/19 init**，
large 95 loaded / 51 init / 44 failed，mixin-targets 118；init-safe 1/19 根）。本轮目标：让根模组
真实完成 `onInitialize`（strict、非占位），并继续定位下一层阻断。

## 0. 结论（先看这里）

| 口径 | 基线 check62 | 本轮 round2d（最终） | 变化 |
| --- | --- | --- | --- |
| 19 个根模组 strict load | 19/19 | **19/19** | — |
| 19 个根模组 **strict init** | **0/19** | **0/19** | 未突破根级初始化（见 §3：10/19 卡缺构造器） |
| large（110 模块）strict load/init/failed | 95 / 51 / 44 | **95 / 52 / 43** | init +1、failed −1 |
| mixin-targets（large） | 118 | **118** | — |
| init-safe（占位，非真实语义）根 init | 1/19 | 1/19（roguelikedungeons） | 仍不计达标；large 95/53/42 |

**诚实结论**：本轮把 Fabric API 里一批纯初始化入口（lifecycle / lookup / convention-tags-v2 /
resource-conditions / loot-v2 等）从"缺初始化器/缺 map key"推进到可初始化，并新增 12 条真实
`java_native` 初始化器；但 **19 个根模组仍没有一个在 strict 下完成 onInitialize**，因此
"重型模组完全可玩"**仍不成立**。当前根阻断高度集中在两类可修复项：
**(a) 缺带参构造器（10/19 根）** 与 **(b) 静态 Codec/注册表字段为 null（5/19 根）**。

## 1. 本轮改动

### 1.1 新增 `java_native` 初始化器（`tools/codegen/gen-nms/dispatch/curated-methods.txt`）

由队友 heavy2 追加 12 条（组注释 `round2 init initializers`）：
- `TagKey#create(ResourceKey, Identifier)` → 真实 TagKey 影子对象（写 `comp_326`/`comp_327`）；
- `SoundEvent#createVariableRangeEvent(Identifier)` → 真实 SoundEvent（写 `comp_3319`）；
- `DataComponentType#builder()` 及 `Builder#persistent/networkSynchronized/cacheEncoding/ignoreSwapAnimation/build`；
- `Item$Properties#setId(ResourceKey)`、`FeatureFlagSet#of()` / `of(FeatureFlag)` / `of(FeatureFlag, FeatureFlag...)`。

由 lead 追加 12 条（组注释 `round2b/round2d initializers`）：
- `TagKey#hashCode()` / `equals(Object)`：record 风格（`comp_326`/`comp_327`），修复
  fabric-convention-tags-v1 的 `TagKey#hashCode` 缺失；
- `CustomPacketPayload#codec(StreamMemberEncoder, StreamDecoder)` → 返回真实 StreamCodec 影子对象
  `new net.minecraft.class_10185._1()`（class_10185._1 实现 `class_9139`）。**边界**：对象存在以支撑
  fabric-networking-api-v1 注册/初始化；自定义 payload 的真实线缆编解码**未实现**；
- `StringRepresentable#fromEnum(Supplier)` / `fromEnumWithMapping(Supplier, Function)` → 返回真实
  EnumCodec 影子对象 `new net.minecraft.class_3542.class_7292()`。**边界**：EnumCodec 的 value 表为空
  （未求值 Supplier），只支撑初始化期建对象；
- `Util#make(Supplier)` → `arg0.get()`（真实语义）；
- `Direction#toString()`、`Direction$Axis#toString()` → `name().toLowerCase(Locale.ROOT)`；
- `SoundEvent#hashCode()` / `equals(Object)`：record 风格（`comp_3319`/`comp_3320`），修复 farmers-delight
  的 `SoundEvent#hashCode` 缺失。

### 1.2 影子树/分发表重建（可复现）
`SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh`：
- 源 4,376、javac 0 error、6,831 classes；
- `TABLE_FINGERPRINT = 0x55807477F5213032`、`entries = 38054`、`layout = 0x6BECA8462D450A65`（**与 check62 宿主一致**，
  因此无需重建 native 宿主即可联调；最终产物路径 `build/fabric-intermediary/{classes-real-intermediary,cpp,...}`）。
- 生成/编译日志：`build/heavy-init/round2c-gen.log`、`round2d-gen.log`。

### 1.3 未完成（原计划 A 项）
带参构造器生成（`ShadowGenerator` 当前只生成无参 + shadowBytes/existingPtr 构造器）**未落地**：
队友 heavy-init 完成了原型 `build/heavy-init/ctor_scan.py`（解析 server jar `<init>` 字节码 → 7163 类 /
6721 构造器；5 个外部类型不在 classpath 将跳过）与基线日志，但生成器改动/重建/重测在中断前未写入。
**这是下一轮第一优先级**（见 §3）。

## 2. 测试方法与命令

```powershell
# 影子树/表重建（约 50s）
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh

# strict 全量（19 根 + 依赖闭包；约 5-6 分钟；run dir 在 build/heavy-pack/screen-*）
python -B tools/server-bench/screen_heavy.py build/fabric-intermediary/classes-real-intermediary `
  build/lite-host/check62-fabric/final/mcchajian_host.exe --pinned `
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named

# init-safe 对照（加 --init-stubs；占位，非真实语义）
# 单根模组快速验证：build/heavy-init/single_screen.py（SINGLE_SLUG=farmers-delight-refabricated）
```
日志：`build/heavy-init/round2d-strict.log`（全量 strict，run `build/heavy-pack/screen-8wq5kv3j`）、
`build/heavy-init/round2d-initsafe.log`、`build/heavy-init/round2c-strict.log`（`screen-vr53jx0s`）、
`build/heavy-pack/screen-nwf71x9w`（round2d farmers-delight 单测）。

## 3. 逐根 strict 结果与根因（round2d；run `build/heavy-pack/screen-8wq5kv3j/large`）

19 根模组全部 load；**0/19 init**。失败分类统计：**缺方法/构造器 10、静态 Codec/注册表 null 5、UOE 2、
ClassCast 1、其它 1**。

| 根模组 | 结论 | 直接根因（日志原文摘要） | 下一层修复类别 |
| --- | --- | --- | --- |
| cc-tweaked | FAIL | `NoSuchMethodError: 'void net.minecraft.class_5218.<init>(java.lang.String)'` | 缺带参构造器 |
| moderner-beta | FAIL | `NoSuchMethodError: 'void net.minecraft.class_3545.<init>(java.lang.Object, java.lang.Object)'` | 缺带参构造器 |
| friends-and-foes | FAIL | `NoSuchMethodError: 'void net.minecraft.class_4168.<init>(java.lang.String)'` | 缺带参构造器 |
| decocraft | FAIL | `NoSuchMethodError: 'void net.minecraft.class_1792.<init>(net.minecraft.class_1792$class_1793)'` | 缺带参构造器（Item(Properties)） |
| artifacts | FAIL | `NoSuchMethodError: 'void net.minecraft.class_1826.<init>(net.minecraft.class_1792$class_1793)'` | 缺带参构造器（Item 子类） |
| magic-vibe-decorations | FAIL | `NoSuchMethodError: 'void net.minecraft.class_1761$class_7913.<init>(net.minecraft.class_1761$class_7915, int)'` | 缺带参构造器 |
| the-graveyard-fabric | FAIL | 依赖 geckolib：`NoSuchMethodError: 'void net.minecraft.class_8710$class_9154.<init>(net.minecraft.class_2960)'` | 缺带参构造器（CustomPacketPayload.Type(Identifier)） |
| oh-the-biomes-weve-gone | FAIL | 同上（geckolib 依赖） | 缺带参构造器 |
| critters-and-companions | FAIL | 同上（geckolib 依赖） | 缺带参构造器 |
| frostiful | FAIL | 依赖 thermoo → cardinal-components-entity：同上 `class_8710$class_9154.<init>(Identifier)` | 缺带参构造器 |
| roadweaver | FAIL | `NPE: Cannot invoke "Codec.fieldOf(String)" because "net.minecraft.class_2338.field_25064" is null`（BlockPos.CODEC） | 静态 Codec null |
| fish-of-thieves | FAIL | `NPE: ... "net.minecraft.class_5699.field_41759" is null` | 静态 Codec null |
| streams-reflowing | FAIL | `NPE: ... "net.minecraft.class_2246.field_10369" is null`（`Blocks.AIR`） | 静态注册表字段 null |
| prefab | FAIL | `NPE: Cannot invoke "net.minecraft.class_9886.comp_2931()" because "net.minecraft.class_9886.field_52586" is null` | 静态注册表/常量 null |
| roguelikedungeons | FAIL | `NPE: GameRule category cannot be null! Consider using GameRuleCategory.MISC instead.` | GameRuleCategory 静态字段 null |
| biomes-o-plenty | FAIL | 依赖 glitchcore：`UnsupportedOperationException`（真实注册表/代码路径未实现） | 深层语义 |
| repurposed-structures-fabric | FAIL | `UOE: real-shadow registry minecraft:block: Registry.method_39673 is not implemented` | Registry/Holder/Codec 真实值 |
| big-globe | FAIL | `ClassCastException: class builderb0y.bigglobe.config.BigGlobeConfig...`（AutoCodec 反射/代理解析） | AutoCodec/反射层 |
| farmers-delight-refabricated | FAIL | round2c：`SoundEvent#hashCode` 缺 handler；round2d 修复后推进为 `IllegalArgumentException: shadow: null reference argument for BlockBehaviour$Properties#ofFullCopy(BlockBehaviour)`（`Blocks.*` 为 null） | 静态注册表字段 null |

**与基线的变化**：
- fabric-convention-tags-v1、fabric-lifecycle-events-v1、fabric-api-lookup-api-v1、fabric-convention-tags-v2、
  fabric-resource-conditions-api-v1、fabric-loot-api-v2 等模块已真实初始化（large init 51→52、failed 44→43）；
  fabric-networking-api-v1 已越过 `CustomPacketPayload#codec`（不再报 cannotDispatch），下游依赖它的
  fabric-events-interaction / particles / recipe / registry-sync / object-builder / data-attachment /
  screen-handler / data-generation 仍因各自后续阻断失败（详见 `screen-8wq5kv3j/large/screen.log`）。
- 根因构成从"缺类/缺初始化器"收敛为**缺带参构造器 + 静态字段 null**两类；`TagKey`/`SoundEvent` 的
  record 身份（hashCode/equals）已真实实现并验证（farmers-delight 报错点前移）。

## 4. 为什么"不可玩"（诚实边界）
- strict 下 **19/19 根模组仍在 onInitialize 抛异常**：没有注册出模组方块/物品/实体/命令/事件，也没有
  进服或世界内行为可验证；本轮**没有**运行 `heavy_join_probe`（此前也没有可进入的 strict 根模组）。
- 12+12 条 `java_native` 中，`CustomPacketPayload#codec` / `StringRepresentable.fromEnum` 返回的是
  **真实影子对象但语义简化**（payload 编解码、EnumCodec 名称表未实现），只解决"初始化期对象存在"；
  不能据此宣称对应模组功能可用。
- `build/lite-host/check62-fabric/final/mcchajian_host.exe` 仍是旧跳表宿主（指纹与当前表一致），
  本轮未重建 native 宿主（无需：表指纹/条目数未变）。
- 全部实测为 Windows x64 本机 + 1 GiB / 4 核 Job Object；ARM64 1GiB 盒子、20 真人、100 模组未验证。

## 5. init-safe 对照（占位，非真实语义，不计达标）

`build/heavy-init/round2d-initsafe.log`（run `build/heavy-pack/screen-qseayx7g`）：
- 根模组 init-safe init：**1/19**（仅 `roguelikedungeons`；其余 18 根：NPE 12、UOE 3、缺构造器 2（artifacts/cc-tweaked）、
  ClassCast 1（big-globe））。
- large：95 loaded / **53 init** / 42 failed，mixin-targets 118（基线 95/54/41；模块失败分布略有变化）。
- init-safe 只是把缺失构造器/Codec/初始化器替换为占位，**不是真实 MC 语义**，不能作为"可玩"证据；
  与 strict 一致：根模组仍无可进服/世界内行为验证。

## 6. 下一轮可执行清单（按收益排序）
1. **生成器真实带参构造器**：利用 `build/heavy-init/ctor_scan.py` 的 server jar `<init>` 解析结果，在
   `ShadowGenerator` 按真实描述符生成 public 构造器（参数为影子类/基础类型；body：`this(instanceBytes)` +
   同名同类型字段赋值 + 必要时 `super(...)` 链），先覆盖 `class_8710$class_9154(Identifier)`、
   `class_5218(String)`、`class_3545(Object,Object)`、`class_4168(String)`、
   `class_1792(Properties)` / `class_1826(Properties)`、`class_1761$class_7913(class_7915,int)` 等；
   重建树（~1 分钟）+ 单根筛选（~1 分钟/根）迭代，预计可让 10 根越过构造器阻断。
2. **静态常量真实化**：`Blocks.AIR` 等静态 Block 字段、`BlockPos.CODEC`/`GameRuleCategory` 等静态
   Codec/常量（需与真实 Block/Registry 语义/`RealShadowRuntime` 协作）；可直接用 `java_native` 的静态字段
   初始化或在类加载时注入真实对象。
3. **注册表/代码深层语义**：`Registry.method_39673`（Holder/Codec/tag 类型）、GlitchCore UOE、
   BigGlobe AutoCodec 反射（`TypeReificationException`/`ClassCastException`）——属于重型模组完整运行时，
   需单独子任务与真实注册语义设计。
4. 完成后再跑 strict / init-safe 全量 + `heavy_join_probe.py`（进服、模组命令、模组内容使用），才可评估"可玩"。
