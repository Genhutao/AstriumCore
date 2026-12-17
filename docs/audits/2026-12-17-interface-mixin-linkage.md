# 2026-12-17 interface mixin：受控移植已实现，但类加载器约束是真实阻塞

## 结论

`InterfaceMixinWeaver` 实现了「只移植接口方法及其依赖字段/helper」的受控方案（不是此前
失败的整类移植），逻辑自洽且编译通过。但启用后大型包仍从 `initialized=87` 回退到 75、
`strict root-init` 12/19 回退到 2/19，失败原因是：

```
java.lang.LinkageError: loader constraint violation in interface itable initialization
```

这是**类加载器约束**，不是移植逻辑的缺陷：目标类由 `ShadowClassLoader` 定义，而它被要求
实现的接口由 `ModClassLoader` 定义。JVM 要求接口 itable 初始化时同一接口解析到同一个
加载器，跨加载器必然抛错。因此该路径默认关闭（`INTERFACE_MIXINS_ENABLED = false`），
weaver 保留以便配合专门的加载器设计复用。

## 与前两次尝试的区别

`docs/audits/2026-12-17-shadow-mod-type-visibility.md` 记录过两次失败：

| 尝试 | 结果 |
|---|---|
| 只加接口边 | `ClassCastException` → `AbstractMethodError`，零模组推进 |
| 移植整个 mixin | `initialized` 87 → 74，`root-init` 12/19 → 2/19 |

本次第三次尝试的差异是**作用域**：只移植「真正实现接口方法的那些方法」，以及它们传递引用
的字段和 helper。`@Inject`/`@ModifyVariable` handler、`@Unique` 辅助方法、其余状态机一律
不进目标类。以 `fabric-game-rule-api-v1` 的 `GameRuleMixin` 为例，它有 16 个成员，但接口
只需要 6 个方法 + 3 个字段。

实测结果：`mixin-targets` 246 → 227（接口边被加上并生效），但仍因 LinkageError 全面回退。
**结论是类加载器层面的阻塞，与移植范围无关**——缩小范围解决了前两次的问题，却没有解决
根本矛盾。

## 日志证据

启用后屏幕日志可见接口边确实被写入：

```
[mod] mixin interface net.fabricmc.fabric.mixin.registry.sync.RegistryMixin -> net/minecraft/class_2378: interfaces=1 methods=0 fields=0
[mod] mixin interface net.fabricmc.fabric.mixin.tag.convention.TagKeyMixin -> net/minecraft/class_6862: interfaces=1 methods=0 fields=0
[mod] mixin interface net.fabricmc.fabric.mixin.blockview.BlockGetterMixin -> net/minecraft/class_1922: interfaces=1 methods=0 fields=0
```

`methods=0 fields=0` 说明这些接口的方法目标类已自带（只需边），而真正需要移植方法的
`GameRuleMixin` 场景才会触发 LinkageError。同时可见拒绝路径正确工作：

```
[mod] mixin interface skipped net.fabricmc.fabric.mixin.tag.MappedRegistryMixin -> net/minecraft/class_2370: field field_53687 already exists on the target
[mod] mixin interface skipped dev.architectury.mixin.inject.MixinBlock -> net/minecraft/class_2248: interface method arch$holder()Lnet/minecraft/class_6880; is not implemented by the mixin
```

拒绝而非半应用，符合「不静默伪造」的约束。

## 真正可行的方向（未实现）

要让 `target instanceof ModInterface` 成立，接口必须与目标类由**同一**加载器定义。可行路径
只有两条，都需要改加载器架构而不是改 transformer：

1. **影子加载器定义接口副本**：影子加载器自己 define 一份 `RuleCategoryExtensions`，目标类
   实现这份副本。但模组代码里的 `cast` 用的是 `ModClassLoader` 的那份，仍会
   `ClassCastException`——除非把模组的 cast 点也重写，代价是全量字节码改写。
2. **把影子类也交给 ModClassLoader 定义**：等于放弃影子加载器的隔离，影响面远超本项。

两者都超出「补一个 weaver」的范围，需要独立的加载器设计。

## 本轮真实净收益（与本项无关）

netty `FriendlyByteBuf` 修复（`tools/codegen/gen-nms/netty_buffers.py`）重新应用后：

| 指标 | 修复前 | 修复后 |
|---|---|---|
| `initialized` | 81 | **87** |
| `failed` | 14 | **8** |
| `mixin-targets` | 246 | 246 |
| `strict root-init` | 8/19 | **12/19** |

解锁的根模组：`cc-tweaked`、`farmers-delight-refabricated`、`friends-and-foes`、`artifacts`。

注意：该修复必须作用于目录名为 `classes-real-intermediary` 的树，否则
`MCCHAJIAN_SHADOW_DIR_INTERMEDIARY` 会回落到旧树，导致 mixin 目标类全部找不到
（实测 `initialized` 掉到 45、`root-init` 0/19）。

## 回归验证

| 项 | 结果 |
|---|---|
| 大型包严格屏幕 | `initialized=87 failed=8 mixin-targets=246`，`strict root-init=12/19` |
| `shadow_netty_probe.py` | `PASS checks=80`（普通 JVM）/ `PASS checks=81`（受限宿主） |

## 剩余 7 个根模组的真实阻塞

| 模组 | 根因 |
|---|---|
| `fish-of-thieves` | `ClassTinkerers.getEnum`：需要在运行时向已有 enum 追加常量（MixinExtras enum 扩展） |
| `frostiful` | 接口 mixin LinkageError（本文档） |
| `critters-and-companions` | `arch$tab` 接口 mixin 未生效（architectury 的 `@ExpectPlatform` 桥） |
| `glitchcore` / `biomes-o-plenty` | 网络包注册 `PacketHandler.register` 抛 `UnsupportedOperationException` |
| `moderner-beta` | `UnsupportedOperationException`（并发初始化路径） |
| `big-globe` | `ClassCastException: BigGlobeConfig`（配置类跨加载器身份） |
