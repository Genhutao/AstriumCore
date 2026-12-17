# 2026-12-17 模组自有类 mixin：GlitchCore 的 register 已打通

## 结论

上轮记录的两个实现缺陷已修复，`glitchcore.network.PacketHandler.register` 现在执行的是 mixin
的 `@Overwrite` 体而不是 vanilla 抛 `UnsupportedOperationException` 的体。GlitchCore 的
`onInitialize` 因此推进到下一个真实缺口（`BuiltInRegistries.LOADERS` 为 null），不再是
mixin 问题。

## 修复的两个缺陷

### 1. 构造器初始化合并崩溃

上轮实现把属于 mixin `InsnList` 的指令直接 `add()` 到新 list，ASM 抛
`NullPointerException: Cannot assign field "index" because "insnNode" is null`，导致整个
transform 失败、`@Overwrite` 被跳过。

重写为：扫描 mixin 构造器 super() 之后、以 `PUTFIELD` 到贡献字段结尾的**完整语句**，逐条
`clone()` 后收集；插入目标构造器时再 clone 一次，从不共享节点所有权。同时删掉了一个只扫描
不使用的死循环。

### 2. 复用字段导致 ClassFormatError

字段在目标类已存在时，上轮把它也放进 `fieldNodes`，而 `fieldNodes` 既用于「添加字段」又用于
「合并初始化」，于是同一个字段被添加两次：

```
java.lang.ClassFormatError: Duplicate field name "factories" with signature "Ljava/util/Map;"
```

改为两个列表：`fieldNodes`（需要添加）与 `initialiseOnly`（已存在、只参与初始化合并），
合并初始化时取二者并集。

## 实测进展

```
[mod] mixin mixin own-target glitchcore/network/PacketHandler: applied 1 mixin(s)
```

`register` 通过后的新阻塞：

```
java.lang.NullPointerException: Cannot invoke "java.util.Map.keySet()" because the return value of
"net.minecraft.class_7923.getField_41169()" is null
    at glitchcore.fabric.core.GlitchCoreFabric.postRegisterEvents
```

## 新发现的影子层缺口：BuiltInRegistries 无静态初始化

`class_7923`（BuiltInRegistries）生成后**完全没有 `<clinit>`**，两个静态表都是 null：

| intermediary | official | 真实初始化方式 |
|---|---|---|
| `field_41169` | `LOADERS` | `<clinit>` 里 `registerSimple()` 逐个 put |
| `field_41170` | `WRITABLE_REGISTRY` | `<clinit>` 里 `new MappedRegistry<>(...)` |

影子类不执行 `<clinit>`，所以二者恒为 null。任何遍历 `LOADERS` 的模组都会 NPE。

本轮为 `LOADERS` 加了种子：

```java
static { setField_41169(field_41169 = new java.util.LinkedHashMap<>()); }
```

空 `LinkedHashMap` 是**真实**状态（尚未 bootstrap），`keySet()` 合法且如实报告「还没有任何
loader 注册」，不伪造条目。

`WRITABLE_REGISTRY` **未种子化**：它需要真实的 `(ResourceKey, Lifecycle)` 构造器，而影子
`class_2370` 只生成 `()`、`(int)`、`(long)` 三个影子构造器，没有真实参数版本。用伪造
registry 填充等于制造假状态，本仓库明确禁止。这是一个需要单独处理的缺口。

## 附带发现：static-seeds.tsv 是死代码路径

`run_fabric_shadow.sh` 的 [1c] 步骤调用 `static_seed_plan.py` 生成
`$OUT_ROOT/static-seeds.tsv`，但**没有任何消费方**——生成器不读它。实际的静态种子全部是
`ShadowGenerator.java` 里的硬编码 `static {}` 块。这条路径要么补上消费方，要么删掉，否则会
误导后续维护。

## 剩余 7 个根模组的阻塞分类（更新）

| 模组 | 根因 | 类别 |
|---|---|---|
| `glitchcore` / `biomes-o-plenty` | `BuiltInRegistries.LOADERS` 为 null（本轮已种子化，待验证） | 影子层静态初始化 |
| `frostiful` | 接口 mixin LinkageError | 加载器架构 |
| `critters-and-companions` | `arch$tab` 接口 mixin | 加载器架构 |
| `fish-of-thieves` | `ClassTinkerers.getEnum` 运行时扩展 enum | MixinExtras 特性 |
| `moderner-beta` | 并发初始化 `UnsupportedOperationException` | 待查 |
| `big-globe` | `ClassCastException: BigGlobeConfig` 跨加载器身份 | 加载器架构 |

## 验证方法

```
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r9
python -B tools/codegen/gen-nms/netty_buffers.py build/fabric-r9/mappings/*.tiny \
  J:/MC-chajian/build/tmp/server-1.21.11.jar build/fabric-r9/classes-real-intermediary \
  --libraries J:/MC-chajian/_testserver/libraries
python -B tools/server-bench/screen_heavy.py build/fabric-r9/classes-real-intermediary \
  build/lite-host/heavy-r5/final/mcchajian_host.exe --pinned \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named --only large --require-roots
```

注意：目录名必须是 `classes-real-intermediary`，否则
`MCCHAJIAN_SHADOW_DIR_INTERMEDIARY` 会回落到旧树，mixin 目标全部找不到（实测
`initialized` 掉到 45、`root-init` 0/19）。
