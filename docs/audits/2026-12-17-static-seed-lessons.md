# 2026-12-17 影子层静态种子：两条真实教训

## 净收益（已验证）

| 指标 | 基线 | 现在 |
|---|---|---|
| `initialized` | 87 | **89** |
| `failed` | 8 | **6** |
| `strict root-init` | 12/19 | **13/19** |

新解锁：`glitchcore`、`biomes-o-plenty`（后者依赖前者）。

## 教训一：`<clinit>` 种子会摧毁整包

`class_7923`（BuiltInRegistries）生成后没有 `<clinit>`，`LOADERS`（`field_41169`）恒为 null，
GlitchCore 的 `postRegisterEvents` 做 `LOADERS.keySet()` 直接 NPE。

第一版修复是加 `static {}` 块种子化。结果：

```
initialized=65 failed=30
strict root-init=0/19
```

全部 19 个根模组失败，错误统一为「缺 net.minecraft.class_7923」。

原因：`<clinit>` 在宿主绑定 `ShadowMemory` native 之前被触发，初始化器失败，
该类的 `ExceptionInInitializerError` 让后续所有引用都报「类缺失」。

**对照实验**（关键证据）：去掉种子的控制构建回到 `initialized=87`、`root-init=12/19`。
这就把原因锁定在 `<clinit>` 本身，而不是树或映射的变化。

正确做法：**惰性种子**。在生成的 getter 里装：

```java
public static java.util.Map getField_41169() {
    ShadowMemory.ensureStaticRef(S_66F70D97, java.util.LinkedHashMap::new);
    return (java.util.Map) ShadowMemory.readRef(S_66F70D97);
}
```

`ensureStaticRef(slot, supplier)` 首次读取时安装、之后复用同一实例。读取发生在模组真正
初始化时，宿主已就绪。

空 `LinkedHashMap` 是**真实**值（尚无 loader 注册），不是伪造内容。

## 教训二：`primaryName()` 与生成命名空间不同

惰性种子第一版注入不生效，`getField_41169` 生成后仍是裸 `readRef`。两个匹配 bug：

1. `f.primaryName()` 返回 **named** 命名空间名（`LOADERS`），不是 `field_41169`；
2. `c.name(ns)` 随生成命名空间变化，`ns` 是动态索引而非固定值。

改为匹配**实际生成的字段名**（`fname`，即 `field_41169`）+ `c.canonicalName` 包含
`BuiltInRegistries` 后生效。

这是一个通用陷阱：想给某个生成成员加特例时，用生成侧的标识（`fname`、`canonicalName`），
不要用映射侧的（`primaryName`、`name(ns)`）。

## 附带发现：static-seeds.tsv 是死代码

`run_fabric_shadow.sh` 的 `[1c/6]` 步骤调用 `static_seed_plan.py` 生成
`$OUT_ROOT/static-seeds.tsv`（6192 个字段），但**没有任何消费方**——生成器不读该文件。
所有真实静态种子都是 `ShadowGenerator.java` 里的硬编码 `static {}` 块。

这条路径要么补上消费方（让 6192 个种子真正生效），要么删掉。当前状态会误导维护者以为
静态种子是数据驱动的。

## `WRITABLE_REGISTRY` 仍未种子化（真实缺口）

`field_41170`（`WRITABLE_REGISTRY`）需要真实的 `(ResourceKey, Lifecycle)` 构造器，
而影子 `class_2370`（MappedRegistry）只生成 `()`、`(int)`、`(long)` 三个影子构造器。

用伪造 registry 填充等于制造假状态，本仓库明确禁止。当前 GlitchCore 不读它，所以不阻塞；
但任何依赖 `BuiltInRegistries.REGISTRY` 遍历的模组仍会失败。

## 剩余 6 个根模组的真实阻塞

| 模组 | 当前错误 | 类别 |
|---|---|---|
| `frostiful` | `ClassCastException: class_12279 → RuleCategoryExtensions`（跨加载器） | 加载器架构 |
| `critters-and-companions` | `arch$tab` 接口 mixin | 加载器架构 |
| `fish-of-thieves` | `ClassTinkerers.getEnum` 找不到枚举常量 | MixinExtras 特性 |
| `big-globe` | `ClassCastException: BigGlobeConfig`（跨加载器） | 加载器架构 |
| `moderner-beta` | `FoliagePlacer#foliagePlacerParts` 需 `RecordCodecBuilder$Instance` 参数 | 参考 ABI 限制 |
| `oh-the-biomes-weve-gone` / `biomeswevegone` | `WeightedList$Builder#add` 泛型擦除成无参方法 | 生成器泛型缺陷 |

其中 `moderner-beta` 与 `biomeswevegone` 的缺口是**可修的生成器/ABI 缺陷**，但每个都需要
多层实现（如 `IntProvider.codec` → `MapCodec` → `fieldOf` → `forGetter`），不是单点修补。

## 验证命令

```
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/<out>
python -B tools/codegen/gen-nms/netty_buffers.py build/<out>/mappings/*.tiny \
  J:/MC-chajian/build/tmp/server-1.21.11.jar build/<out>/classes-real-intermediary \
  --libraries J:/MC-chajian/_testserver/libraries
python -B tools/server-bench/screen_heavy.py build/<out>/classes-real-intermediary \
  build/lite-host/heavy-r5/final/mcchajian_host.exe --pinned \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named --only large --require-roots
```

目录名必须是 `classes-real-intermediary`，否则回落到旧树（`initialized` 掉到 45）。
