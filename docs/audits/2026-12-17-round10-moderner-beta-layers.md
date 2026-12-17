# 2026-12-17 第 10 轮：moderner-beta 逐层推进记录

## 结论

`moderner-beta` 本轮**仍未修好**，但失败点从第 1 层推进到第 4 层，中途修掉 3 个独立的生成器
缺陷，并确认严格屏幕无回归（`initialized=89 failed=6`、`strict root-init=13/19`，13 个 ok 模组
不变）。

**不把「失败点后移」当成功汇报**：模组的 `onInitialize` 仍然抛异常，根门禁仍然不过。

## 逐层推进的四个失败点

| 层 | 失败点 | 处置 |
|---|---|---|
| 1 | `FoliagePlacer#foliagePlacerParts` → `UnsupportedOperationException`（`RecordCodecBuilder$Instance` 参数被参考 ABI 拒绝） | **已修**：`extra-src` helper + `java_native` 规则 |
| 2 | `FoliagePlacerTypeAccessor#create` → `AssertionError`（`@Invoker("<init>")` 无法解析） | **已修**：构造器描述符 + 静态工厂 + 两处发射器 |
| 3 | `BlobFoliagePlacer#blobParts`、`TrunkPlacer#trunkPlacerParts`、`RootPlacer#rootPlacerParts` → 同类 `UnsupportedOperationException` | **已修**：同一 helper 模式 |
| 4 | `BetaCaveCarverConfiguration.<clinit>` → `ClassCastException: MapCodec$11 cannot be cast to MapCodec$MapCodecCodec` | **未修**，见下 |

## 三个已修的生成器缺陷

### 1. `RecordCodecBuilder$Instance` 参数的方法被整体跳过

`FoliagePlacer#foliagePlacerParts` 在生成的 `class_4647` 里**完全不存在**，因为参考 ABI 拒绝
`Instance` 参数。这类方法只做 codec 组装、不需要 native 状态，所以 `java_native` 是对的载体。

**第一版仍然失败**：把方法体内联进规则后，生成的仍是 `UnsupportedOperationException`。原因是
`rewriteSelfCalls` 把任何裸 `ident(...)`（前面不是 `.`/`:`）当作对本影子类的调用，解析不到就
整条规则丢弃；而这里需要的两个匿名 `Function` 子类恰好是 `public X apply(Y p)` 这种形状。

**解法**：把方法体放进普通类（`extra-src/net/minecraft/ShadowFoliagePlacerParts.java`），规则
退化成一次带接收者的静态调用，完全绕过重写。

顺带纠正上一轮的一个映射错误：`IntProvider` 是 **`class_6017`**，`class_6018` 是
`IntProviderType`。

### 2. `@Invoker("<init>")` 永远解析不到

mixin 方法 `static <P> FoliagePlacerType<P> create(MapCodec<P>)` 的返回类型是构造出的类型，而
构造器描述符以 `V` 结尾，逐字比对必然失败。修好描述符后又撞上第二条：静态 mixin 方法 vs 实例
构造器被判 `static mismatch`——但静态 `@Invoker` 落在 `<init>` 上就是工厂方法，这是合法用法。

两处发射器都改为按 `memberName == "<init>"` 识别，生成
`NEW owner / DUP / args / INVOKESPECIAL <init> / ARETURN`。`Resolved.isStatic` **保持 true**：
静态接口方法只能靠重写接口自身字节码满足，而 `rewriteMixinBodies` 只处理静态 accessor。

### 3. 静态 `Codec` 字段用 `Codec.STRING` 占位

vanilla 大多数静态 `CODEC` 是 `RecordCodecBuilder.mapCodec(...).codec()` 的产物，运行时类是
`MapCodec.MapCodecCodec`。模组对它链 `.fieldOf(...)` 再把结果 cast 回 `MapCodecCodec`；
`Codec.STRING` 产出普通 `MapCodec`，DFU 于是抛 `ClassCastException`。

改为 `MapCodec.unit("").codec()`：字段声明类型不变，运行时类与 vanilla 一致。**仍是占位**——
不建模真实 codec 形状，但至少是「对的种类」的占位。

## 第 4 层：未修的阻塞

```
ClassCastException: class com.mojang.serialization.MapCodec$11 cannot be cast to
class com.mojang.serialization.MapCodec$MapCodecCodec
  at BetaCaveCarverConfiguration.lambda$static$4(BetaCaveCarverConfiguration.java:18)
  at RecordCodecBuilder.create(RecordCodecBuilder.java:72)
  at BetaCaveCarverConfiguration.<clinit>(BetaCaveCarverConfiguration.java:17)
```

`MapCodec$11` 是 `MapCodec.unit("")` 的匿名实现。模组在 `instance.group(...)` 里把它当字段
codec 传入，DFU 的 `build` 路径要求 `MapCodecCodec`。

要真正修好，需要让 `MapCodec` 类型的占位也返回 `MapCodecCodec`——但 `MapCodecCodec` 是
`MapCodec.codec()` 的**产物**，本身不是 `MapCodec`，无法同时满足「字段声明类型是 `MapCodec`」
和「运行时类是 `MapCodecCodec`」。

正确方向不是继续调占位值，而是**建模真实 codec 形状**：为这些静态 `CODEC`/`MAP_CODEC` 生成
真正的 `RecordCodecBuilder` 组装代码。这是生成器的下一阶段工作，量级明显大于本轮，且需要逐类
确认字段清单——不适合在「占位」框架内继续打补丁。

## 回归证据

```
large 19 32 0 547 ['[mod] summary discovered=110 skipped=15 loaded=95 initialized=89
                   failed=6 jar-errors=0 mixin-targets=249'] True
strict root-init=13/19
ok = roadweaver, cc-tweaked, streams-reflowing, farmers-delight-refabricated, friends-and-foes,
     the-graveyard-fabric, roguelikedungeons, biomes-o-plenty, decocraft, artifacts,
     repurposed-structures-fabric, magic-vibe-decorations, prefab
```

与上一提交完全一致。

## 复现

```
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh \
  build/fabric-r11e
python -B tools/codegen/gen-nms/netty_buffers.py \
  build/fabric-r11e/mappings/fabric-1.21.11-official-intermediary-named.tiny \
  J:/MC-chajian/build/tmp/server-1.21.11.jar build/fabric-r11e/classes-real-intermediary \
  --libraries J:/MC-chajian/_testserver/libraries
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r11e/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only moderner-beta --require-roots
```

netty 修复不能漏：跳过它 initialized 会从 89 掉到 45。
