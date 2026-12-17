# 2026-12-17 影子类加载器：模组类型可见性（真实修复）与 interface mixin 阻塞

基线 `393da99` → 本轮 `e2f5413`（已推送 `protocol-393-play-verifier`）。

## 1. 已修复并验证：影子加载器可以解析模组类型

**症状**：影子类加载器完全无法解析模组类型。任何链接到模组私有类型的目标类都
`ClassNotFoundException`。

**这是三个此前"看起来坏掉"的路径的真正根因**：
- interface mixin 边（frostiful `RuleCategoryExtensions`）
- `@Unique` 成员合并
- `@Overwrite` 移植

三者都表现为目标类加载失败，之前被误判为"复制成员不安全"。

**真正的陷阱**：模组加载器链把影子加载器作为**祖先**
（`ModClassLoader` → `FabricApiClassLoader` → `FabricLoaderApiClassLoader` →
`ShadowClassLoader`）。因此朴素委派会递归到 `StackOverflowError`，整个模组屏幕
**不产出任何 summary**。实测：`large 19 32 0 177`，模组屏幕根本没跑起来。

**修复**（`ShadowClassLoader`）：
- 线程本地重入守卫（`inModLookup`），嵌套调用直接落到父加载器；
- 平台类白名单（JDK / `net.minecraft` / `com.mojang` / ASM / Mixin / 自身运行时）不委派；
- `ModLoader` 在首次 define 之前绑定共享模组加载器。

**验收**：19 模组大型包 `initialized=87 failed=8 mixin-targets=246`，
`strict root-init=12/19`——与基线**完全一致**，证明委派本身行为中性。

## 2. 已实测排除（不可用，未启用）

### 2.1 只加接口边
`classNode.interfaces.add(iface)` 单独启用后：`mixin-targets` 246 → 245，
frostiful 仅从 `ClassCastException` 变成 `AbstractMethodError`，**没有任何模组推进**。
已移除。

### 2.2 移植接口实现方法
真实 Mixin 会把 mixin 中实现接口的方法复制进目标类。实现了该路径后：

- 首先发现 `keys=[]`：用 context class loader 解析接口拿到的是**空合成桩**，
  必须用影子加载器解析才能拿到真实接口的 4 个方法
  （`fabric_getCustomCategory` / `fabric_setCustomCategory` /
  `fabric_getType` / `fabric_setType`）。
- 拿到方法后复制，出现 `VerifyError: Bad type on operand stack in putfield`：
  字段所有者仍是 mixin 类名，而字段已被搬到目标类。改为把 `FieldInsnNode.owner`
  重定向到目标类。
- 修完后仍然回归：`initialized 87 → 74`（随后 73），`mixin-targets` 246 → 214，
  `strict root-init` 12/19 → 2/19。

**结论**：移植会把 mixin 的私有状态机搬进 vanilla 类，破坏原有模组的链接闭包。
代价远大于收益，已**完全回退**。这是真实阻塞，不是未尝试。

## 3. 保留的中性基础设施

- `MixinScanner` 记录 mixin 类声明的接口 → `MixinInfo.interfaces()`
- `MixinRegistry.needsBytes` 为声明接口的 mixin 保留字节
- `ShadowClassLoader.modLoader()`

三者在接口边未启用时都是惰性的，为后续正确方案（例如由影子加载器定义 mixin 接口副本）
留出接口。

## 4. 回归验证

| 项 | 结果 |
|---|---|
| 大型包严格屏幕 | `initialized=87 failed=8 mixin-targets=246`，`strict root-init=12/19` |
| 值语义探针 | `PASS checks=3403`（基线 2112，本轮新增 Style/TextColor/BlockSetType 检查） |
| `CommandExecutionSelfTest` | `PASS (285/285)` |
| `CommandSelfTest` | `PASS (35/35)` |
| `TabTrimSelfTest` | `PASS (12/12)` |
| `MixinSelfTest` | 用例 1/2 全 PASS；用例 3 需要 `tools/codegen/gen-nms/build/tmp/compile-real` 目录（本机不存在），**环境缺失，非本轮改动导致** |

## 5. 命令缺口（精确统计）

真实命令名 **86**（`BuiltinPermissions` 权限表），已实现执行器 **68**，仍为占位 **20**：

```
attribute data datapack debug fillbiome forceload function jfr loot perf
place publish recipe return schedule setidletimeout spectate tick timings transfer
```

每个都在 `BuiltinCommandRegistry.missingReason()` 里写明了具体缺什么（chunk ticket、
数据包 function 执行上下文、NBT 读写视图、loot table 数据源、结构模板放置、配方发现写路径、
旁观镜头包、tick 冻结接口、跨服转移通道等），**没有静默空操作**。

## 6. 仍未达成

- 剩余 8 个模组的 interface mixin / `@Overwrite` 路径：需要影子加载器定义 mixin 接口副本
  的专门设计，不能靠复制成员绕过。
- ARM64 100 模组 / 20 玩家持续吞吐：仍未实测。
- 本报告只覆盖注册/初始化与命令执行器计数，不代表模组内容在世界中实际可用。
