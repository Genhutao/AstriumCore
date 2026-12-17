# 2026-12-17 第 11 轮：biomeswevegone 逐层推进与剩余阻塞清单

## 结论

`oh-the-biomes-weve-gone`（biomeswevegone）**仍未修好**，`onInitialize` 仍抛异常、严格根门禁
仍不过。本轮把它的失败点从 `WeightedList$Builder#build()` 一路推进到 vanilla data-gen 辅助层
`VegetationPlacements#treePlacement(PlacementModifier)`，中途修掉 15 类真实缺口（WeightedList
构造链、BlockSetType record 构造器、noise codec、placement/height-provider 工厂、VerticalAnchor
工厂、PlacementUtils 静态字段、countExtra）。

**不把「失败点后移」当成功汇报**，但每项修复都是通用的、可独立验证的。

全量严格屏幕无回归：

```
large 19 32 0 533 ['[mod] summary discovered=110 skipped=15 loaded=95 initialized=89
                   failed=6 jar-errors=0 mixin-targets=249'] True
strict root-init=13/19   （与基线完全一致，13 个 ok 模组不变）
```

## 本轮修掉的真实缺口（按 biomeswevegone 撞上的顺序）

| # | 失败点 | 修复 |
|---|---|---|
| 1 | `WeightedList$Builder#build()` UOE | 新增 `ShadowWeightedList`：实现真实构造逻辑（`List.copyOf`、`totalWeight`、`Flat`/`Compact` 阈值），直接填 selector 数组 |
| 2 | `Builder.build()` NPE（`field_29926` 为 null） | `field_29926` 是 slot-backed（`getField_29926`/`setField_29926` 读写 `ShadowMemory` ref slot `S_10FBDE77`），`Builder.add` 已用 `ensureInstanceRef` 放同一 slot；`build()` 改读 `getField_29926()` 并惰性 `setField_29926` |
| 3 | `WeightedRandom#getTotalWeight` UOE | `java_native` 真实体（long 求和 + `<= Integer.MAX_VALUE` 校验） |
| 4 | `Blocks#wallVariant(Block,boolean)` UOE | `java_native`：`Properties.of().overrideLootTable(...)` + 可选 `overrideDescription(...)` |
| 5 | `BlockSetType.<init>(14 参)` 缺失 | `ctor_plan.py` 默认参数上限 8 把 14 分量 record 的规范构造器跳过了；把 `class_8177` 加入上限表（首个需要提上限的 record ctor） |
| 6 | `WeightedList#of()` UOE | 补 `of()`/`of(E)`/`of(List)`/`of(E[])`/`builder()`，都走 `initList` |
| 7 | `NoiseBasedStateProvider#noiseCodec` / `NoiseProvider#noiseProviderCodec` UOE | 新增 `ShadowStateProviderCodecs`（`Instance` 参数，与 `*Parts` 同形） |
| 8 | `NoiseThresholdCountPlacement#of(DII)` UOE | `new class_3003(arg0,arg1,arg2)` |
| 9 | `CountPlacement#of(I)` UOE | 走 `ShadowDispatch.ref_*` 而非 `cannotDispatch`，首次扫描漏掉；`new class_6793(ConstantInt.of(arg0))` |
| 10 | `RandomOffsetPlacement#of/vertical/horizontal`、`SurfaceRelativeThresholdFilter#of` | 构造转发 |
| 11 | `HeightProvider` 工厂（`UniformHeight.of` 等）与 `VerticalAnchor.bottom/top/aboveBottom/belowTop/absolute` | VerticalAnchor 是接口无 shadow 存储，工厂是 `cannotDispatch`；实现为真实 `AboveBottom`/`Absolute`/`BelowTop` record ctor |
| 12 | `PlacementUtils.HEIGHTMAP_TOP_SOLID` 等 10 个静态字段为 null → `List.of(...)` NPE | 生成类不跑真实 `<clinit>`；在 `ShadowGenerator` 的静态字段初始化处补 10 个 `PlacementModifier` 常量 |
| 13 | `PlacementUtils#countExtra(IFI)` UOE | 新增 `ShadowPlacementUtils.countExtra`（复用 WeightedList builder + `WeightedListInt`） |
| 14 | `RarityFilter.onAverageOnceEvery`、`BiomeFilter.biome`、`InSquarePlacement.spread`、`NoiseBasedCountPlacement.of` | 构造/单例转发 |

## 两个系统性失误（已纠正，值得记录）

1. **只扫 `cannotDispatch` 会漏掉 `ShadowDispatch.ref_*` 路径**。`CountPlacement.of(int)`、
   `InSquarePlacement.spread()`、`PlacementUtils.countExtra` 都是 ABI 分发（无 handler 时返回
   0/null），不是 `cannotDispatch`，第一轮扫描没发现，导致连续多轮重建。后续扫描需同时覆盖两种。
2. **手写规则 key 少括号/分号会静默不匹配**。`#noiseCodec:Lcom/...`（漏了参数括号）和
   `...(L...Anchor;L...Anchor)L...`（第二个参数漏分号）都让规则从未命中。
3. 为此写了小工具 `build/tmp/lead13/jar-refs.py`（scratch，未入库）：解析 class 文件常量池，
   列出模组引用某影子类的全部成员。用它一次拿到 biomeswevegone 对 `PlacementUtils` 的完整引用：
   `field_36078/36079/36080/36081`、`countExtra`、`filteredByBlockSurvival`、`onlyWhenEmpty`、
   `inlinePlaced(Feature,FC,PlacementModifier[])`、`isEmpty`。

## biomeswevegone 的剩余阻塞（下一轮入口）

当前失败：

```
UnsupportedOperationException: shadow: C++ dispatch cannot carry
net/minecraft/data/worldgen/placement/VegetationPlacements#treePlacement:
(Lnet/minecraft/world/level/levelgen/placement/PlacementModifier;)Ljava/util/List;
```

它进入的是 vanilla **data-gen 辅助类**（`data/worldgen/placement/*`）。真实实现（反编译）：

```java
private static final PlacementModifier TREE_THRESHOLD = SurfaceWaterDepthFilter.forMaxDepth(0);

private static Builder<PlacementModifier> treePlacementBase(PlacementModifier placement) {
    return ImmutableList.builder()
        .add(placement)
        .add(InSquarePlacement.spread())
        .add(TREE_THRESHOLD)
        .add(PlacementUtils.HEIGHTMAP_OCEAN_FLOOR)
        .add(BiomeFilter.biome());
}
public static List<PlacementModifier> treePlacement(PlacementModifier placement) {
    return treePlacementBase(placement).build();
}
public static List<PlacementModifier> worldSurfaceSquaredWithCount(int count) {
    return List.of(CountPlacement.of(count), InSquarePlacement.spread(),
                   PlacementUtils.HEIGHTMAP_WORLD_SURFACE, BiomeFilter.biome());
}
```

其中 `InSquarePlacement.spread`、`PlacementUtils.HEIGHTMAP_OCEAN_FLOOR`、`BiomeFilter.biome`、
`CountPlacement.of(int)` 本轮已修好；**还缺**：

| 缺什么 | 说明 |
|---|---|
| `SurfaceWaterDepthFilter.forMaxDepth(int)` | `TREE_THRESHOLD` 需要它；实现是 `new SurfaceWaterDepthFilter(maxDepth)`（需查 ctor/映射） |
| `VegetationPlacements.treePlacement` / `treePlacementBase` / `worldSurfaceSquaredWithCount` 等 data-gen 静态方法 | 纯 `ImmutableList.builder()` 组装，`java_native` 可做 |
| `PlacementUtils.filteredByBlockSurvival` / `isEmpty` | 需要 `BlockPredicateFilter.forPredicate` + `BlockPredicate.wouldSurvive` / `ONLY_IN_AIR_PREDICATE` |
| `PlacementUtils.onlyWhenEmpty` / `inlinePlaced` | 需要 `Holder.direct`（`class_6880.method_40223`）、`new PlacedFeature(Holder,List)`、`new ConfiguredFeature(Feature,FC)`；类已生成、构造器存在 |
| `BlockPredicate` 工厂（`solid`/`anyOf`/`allOf`/`not`/`hasSturdyFace`/`wouldSurvive`…） | 接口无 shadow 存储，全是 stub；实现类已存在（`TrueBlockPredicate`=class_6680 等），需逐个接 |

注意：`VegetationPlacements`/`OrePlacements`/`TreePlacements` 这类 data-gen 类**不止一个**，模组
很可能还会撞上下一个。逐方法补会继续长尾；更合适的做法是盘点模组对这组类的全部引用（用
`jar-refs.py`），一次性按清单补。

## 其余 5 个失败模组的最新真实原因（全量屏幕 `screen-81ior0q7`）

| 模组 | 异常 |
|---|---|
| `bigglobe` | `ClassCastException: builderb0y.bigglobe.config.BigGlobeConfig` at `Class.asSubclass` ← `ClothConfigCompat$ClothCode.initCloth`（模组自己的 Cloth Config 兼容层，第三方库缺失/类型不匹配） |
| `moderner-beta` | `ClassCastException: MapCodec$11 cannot be cast to MapCodec$MapCodecCodec` ← 上一轮第 4 层，需建模真实 codec 形状 |
| `fish-of-thieves` | `IllegalArgumentException: Unable to find FISHOFTHIEVES_TROPICAL_ISLAND in class net.minecraft.class_4763$class_5486`（枚举值缺失） |
| `frostiful` | `ClassCastException: net.minecraft.class_12279 cannot be cast to net.fabricmc.fabric.impl.gamerule.RuleCategory...`（Fabric gamerule 兼容层的类型不匹配） |
| `critters-and-companions` | `NoSuchMethodError: 'class_1792$class_1793 class_1792$class_1793.arch$tab(...)'`（Architectury 注入的 Item.Properties 接口方法缺失） |
| `biomeswevegone` | 见上：`VegetationPlacements#treePlacement` |

## 新发现：frostiful 与 critters-and-companions 是同一个根因（接口注入受类加载器层级阻塞）

两家的异常不同，但根因一致：**Fabric/Architectury 的接口 mixin 给影子（原版）类添加接口边，但没有生效**。

| 模组 | 异常 | mixin 记录 |
|---|---|---|
| `frostiful` | `class net.minecraft.class_12279 cannot be cast to net.fabricmc.fabric.impl.gamerule.RuleCategoryExtensions` | `GameRuleMixin` 已匹配 `class_12279` 并 transform，但从未把 `RuleCategoryExtensions` 加到 `class_12279` 的 interfaces |
| `critters-and-companions` | `NoSuchMethodError: class_1792$class_1793.arch$tab(DeferredSupplier)` | `dev.architectury.mixin.inject.MixinItemProperties` 已匹配 `class_1792$class_1793` 并 transform，但同样没加接口边 |

根因在 `MixinTransformer`：

```java
if (interfaceEdges && !application.info().interfaces().isEmpty()) {
    InterfaceMixinWeaver.apply(...);
}
```

- `interfaceEdges` 只在 `transformOwnTarget`（目标类也由 `ModClassLoader` 定义）时为 true；
- 影子类走 `MixinTransformer.transform(...)`（默认 `interfaceEdges=false`），所以接口边永远不加。

为什么当初关掉：类加载器层级是
`ModClassLoader(全部 mod) -> FabricApiClassLoader -> FabricLoaderApiClassLoader -> ShadowClassLoader(影子树)`，
`ModClassLoader` 是 `ShadowClassLoader` 的**子**加载器。类加载器层级里，父加载器看不到子加载器定义的类：

- 目标 `class_12279` 由 **ShadowClassLoader** 定义；
- 接口 `RuleCategoryExtensions` 由 **ModClassLoader** 定义（异常信息里的 loader 名正好印证）。

所以影子类 `implements` 一个子加载器里的接口会触发 JVM 可见性/loader constraint 失败，不是简单把
`interfaceEdges` 打开就行。要真修，需要改加载器布局（例如让影子加载器对 mod/Fabric 包向后委托，或
把目标类改由能看到 mod 类的加载器定义），属于架构级改动、风险高，不宜在小轮里顺手改。

`bigglobe` 则是另一回事：`ClothConfigCompat$ClothCode.initCloth` 里 `Class.asSubclass` 抛
`ClassCastException: builderb0y.bigglobe.config.BigGlobeConfig`——模组自己的 Cloth Config 兼容层
（第三方库/接口形状）问题，不是 mixin 引擎问题。

## 复现

```
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh \
  build/fabric-r11v
python -B tools/codegen/gen-nms/netty_buffers.py \
  build/fabric-r11v/mappings/fabric-1.21.11-official-intermediary-named.tiny \
  J:/MC-chajian/build/tmp/server-1.21.11.jar build/fabric-r11v/classes-real-intermediary \
  --libraries J:/MC-chajian/_testserver/libraries
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r11v/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only oh-the-biomes-weve-gone --require-roots
```

注意两处坑：构建脚本偶发在第 5/6 步因 `javap | sed | head` 的 SIGPIPE 以 141 退出（日志没有
`== DONE ==`），需要重跑；netty 修复不能漏，否则 initialized 从 89 掉到 45。
