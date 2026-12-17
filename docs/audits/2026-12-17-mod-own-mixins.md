# 2026-12-17 模组自有类 mixin：通路已实现，GlitchCore 仍差构造器初始化

## 结论

真实 Mixin 允许 common mixin 目标**同 jar 的模组类**。此前 binder 只在影子树里找目标，这类
mixin 全部被丢弃（`target class ... not present in shadow tree`），模组随后在未被改写的
vanilla 行为上崩溃。

本轮实现了这条通路：模组自有类由 `ModClassLoader` 定义，因此在那里应用变换。通路本身工作
正常（日志可见 `own-target ... applied N mixin(s)`），但 GlitchCore 仍未能初始化，卡在
**构造器字段初始化**这一步。

## 实现内容

| 位置 | 改动 |
|---|---|
| `ModMixinBinder` | 目标是模组自有类时保留其 mixin（不再丢弃）；新增 `applicationsFor` |
| `ModClassLoader` | `findClass` 在 `defineClass` 前调用 `MixinTransformer.transformOwnTarget` |
| `MixinTransformer` | 新增 `transformOwnTarget`：模组自有类允许接口边（无加载器约束问题） |
| `@Overwrite` | 移植 `@Unique` 字段（类型可解析时）；移植被覆写体引用的 mixin 自有方法 |
| `@Overwrite` | 重定向方法体内对 mixin 类的 field/method owner 到目标类 |
| `@Overwrite` | 接口默认方法改 `invokeinterface`（原 `invokevirtual` 在方法搬移后解析不到） |
| 构造器 | 把 mixin 构造器里对贡献字段的初始化片段并入目标构造器 |

模组自有类的判定用包前缀：`net/minecraft/`、`com/mojang/`、`net/fabricmc/` 等平台包之外的
目标视为模组自有；平台包目标若影子树缺失仍按原逻辑**响亮失败**，不静默降级。

## 实测进展链（GlitchCore）

每次修复都推进一层，说明通路确实在生效：

| 阶段 | 结果 |
|---|---|
| 初始 | `target class ... not present in shadow tree`，mixin 被丢弃 |
| 通路打通 | `own-target ... applied 1 mixin(s)`，但 `@Overwrite` 因 `@Unique` 字段被跳过 |
| 允许 `@Unique` 字段 | 进到 `PacketHandler.register:39`，`NoSuchMethodError: createPayloadFactory` |
| 允许 mixin 自有方法 | 进到 `register:39`，`NoSuchMethodError` 指向接口默认方法 |
| 接口默认方法改 `invokeinterface` | 进到 `register:39`，`NullPointerException: factories is null` |
| 构造器初始化合并 | 仍 `NullPointerException: factories is null` |

## 真实阻塞（未解决）

`factories` 字段在 `MixinPacketHandler` 的**构造器**里初始化：

```
0: aload_0
1: invokespecial Object.<init>
4: aload_0
5: new HashMap
9: invokespecial HashMap.<init>
12: putfield factories
```

而 `PacketHandler` 的构造器签名是 `(Lnet/minecraft/class_2960;)V`，与 mixin 的无参构造器
不同。合并初始化片段本身已实现，但 `factories` 在 `PacketHandler` 里**已存在**（mixin 声明
的 `@Unique` 字段实际是对目标字段的重复声明），走「复用已有字段」分支时该字段不在
`fieldNodes` 里，初始化片段未被合并；改为把复用字段也记入后，`@Overwrite` 反而被跳过
（`@Unique field factories collides` 判定路径变化），`register` 回退到 vanilla 的
`UnsupportedOperationException`。

结论：**构造器初始化合并的逻辑尚未正确覆盖「字段已存在」这一情形**。这是实现缺陷，不是
设计阻塞，但目前状态是 GlitchCore 与 BiomesOPlenty 仍未初始化。

## 净收益与回归

大型包严格屏幕在整轮改动前后均为：

```
initialized=87 failed=8 mixin-targets=246
strict root-init=12/19
ok = roadweaver, cc-tweaked, streams-reflowing, farmers-delight-refabricated,
     friends-and-foes, the-graveyard-fabric, roguelikedungeons, decocraft,
     artifacts, repurposed-structures-fabric, magic-vibe-decorations, prefab
failed-or-missing = big-globe, moderner-beta, fish-of-thieves, biomes-o-plenty,
                    oh-the-biomes-weve-gone, frostiful, critters-and-companions
```

即：新通路对已初始化的模组**行为中性**（无回归），但尚未让任何模组越过根门禁。

## 下一步（具体）

1. 修正「字段已存在于目标」时的构造器初始化合并：不要因字段复用而跳过 `fieldNodes`，
   同时让 `@Overwrite` 的跳过判定只针对**类型不同**的冲突。
2. 用 `MixinPacketHandler` 做单元级验证：直接构造一个带构造器初始化的最小 mixin/目标对，
   断言 `factories` 在目标实例上非 null，再回到整包屏幕。

## 剩余 7 个根模组的阻塞分类

| 模组 | 根因 |
|---|---|
| `glitchcore` / `biomes-o-plenty` | 本文档：构造器字段初始化合并缺陷 |
| `frostiful` | 接口 mixin LinkageError（`docs/audits/2026-12-17-interface-mixin-linkage.md`） |
| `critters-and-companions` | `arch$tab` 接口 mixin（architectury `@ExpectPlatform` 桥） |
| `fish-of-thieves` | `ClassTinkerers.getEnum`：运行时向已有 enum 追加常量 |
| `moderner-beta` | 并发初始化路径 `UnsupportedOperationException` |
| `big-globe` | `ClassCastException: BigGlobeConfig`（配置类跨加载器身份） |
