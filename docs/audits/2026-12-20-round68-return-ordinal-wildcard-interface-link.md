# 第 68–69 轮（B4-13/14）审计：accessor 接口链接修复、`@Inject.locals` 诊断、`@At("RETURN", ordinal)`、前缀通配方法名

日期：2026-12-20
基线：`ff6e9e3`（B4-10/11/12）。本轮两批改动：

| 轮次 | 改动 | 屏幕变化（`large` 19 roots） |
| --- | --- | --- |
| r68 / B4-13 | 具体类静态 accessor 不再把 mixin 类塞进 `target.interfaces`；`@Inject.locals` enum 解析成可识别诊断 | 应用 636、跳过 283→281、目标 374→375、handler 322 |
| r69 / B4-14 | `@At("RETURN", ordinal=N)`；`method="prefix*"` 尾部前缀通配 | 应用 636→641、跳过 281→277、目标 375→376、handler 322→327、inject skipped 108→113 |

当前严格屏幕（r69）：`large 19 32 0 664`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`。

## 1. B4-13：accessor 接口链接修复与 locals 诊断
- **`AccessorSupport.applyToTarget`**：原实现对任何含静态 accessor 的混入类都执行
  `target.interfaces.add(mixinClass)`；当混入类是**具体类**（而非 interface）时，JVM 在加载
  目标类时抛 `IncompatibleClassChangeError: class X can not implement MixinClass, because it is
  not an interface`。修复为仅 `info.mixinInterface()` 时才建立接口边；具体类/抽象类 mixin 的
  静态 accessor 由 `rewriteStaticAccessorBodies` 在 mixin 类自身改写，调用方
  `invokestatic <mixin>.<method>` 命中改写后的方法体，无需目标类实现该 mixin 类。
  - 实测：fish `MixinGameRuleRegistryFix` 与 frost `GameRuleRegistryFixMixin` 此前在
    `class_12255` 上 transform failed；r68 起两者 `mixin transform` 成功，`class_12255` 首次
    完成变换并计入目标（374→375），`skipped 283→281`，`failed=0`。注意 fish 该混入只有
    `@Shadow` + MixinExtras `@ModifyReturnValue`（尚未实现语义），frost 的 1 个
    `@Accessor/@Invoker` 真实生效。
- **`MixinScanner` `@Inject.locals`**：ASM 对 `locals = LocalCapture.CAPTURE_FAILHARD` 以
  `visitEnum` 给出字符串，旧 `listValue` 抛通用 `MixinException("annotation value is not an
  array")` 并被记为 `cannot scan`；改为 `listOrSingle` 后对非 `CAPTURE_NONE` 值抛
  `UnsupportedMixinFeatureException("@Inject.locals", ...)`。r68 起 7 个混入
  （farmersdelight `CuttingBoardDispenserMixin`、architectury `MixinBlockItem`/`MixinBucketItem`/
  `MixinServerPlayerGameMode`、artifacts `ItemStackMixin`、repurposedstructures
  `LocateCommandMixin`、bigglobe `MobSpawnerLogic_SpawnLightning`）由模糊 `cannot scan` 变为
  明确 `@Inject.locals` 缺口；本地捕获语义仍未实现（§5）。

## 2. B4-14：`@At("RETURN", ordinal=N)` 与前缀通配
- **`MixinScanner.singleAt`**：允许 `RETURN` 携带 `ordinal >= -1`（此前仅 INVOKE 允许）；
  `HEAD`/`TAIL` 仍拒绝 `ordinal`；target 仍仅 INVOKE；`ordinal < -1` 报错。
- **`MixinTransformer.applyReturn`**：按方法收集 `xRETURN` 指令序列，`ordinal >= 0` 只取该
  方法第 N 个 return（0 起，按字节码出现顺序），越界则本方法不命中；`ordinal=-1` 维持全部
  return。`require`/`expect` 按实际注入点数校验。
- **尾部前缀通配**：`methodAndDesc` 允许 `prefix*`（单个 `*` 且位于末尾、前缀非空）并拒绝
  其它部分通配（`<init>*`？——`<init>*` 是尾部前缀，现允许；多个 `*`/中间 `*`/`*` 后接
  描述符之外的形态仍拒绝）；`findMethods` 对 `prefix*` 按 `startsWith` 匹配。`*`（全部方法）
  维持原语义。
- **自测**：shadow `Level` 新增 `ordinalReturnProbe(int)`（两个 return：n>0 提前返回 n；否则
  返回 n+1）、`wildProbeA()`/`wildProbeB()`；`MixinLevel` 新增：
  - `@Inject(method="ordinalReturnProbe", at=@At(value="RETURN", ordinal=1))` handler
    `(CallbackInfoReturnable)` 打印旧值并 `setReturnValue(99)`：断言首次 return 路径不触发
    （结果 5）、第二次 return 触发（old=1，结果 99）——4 项断言 PASS；
  - `@Inject(method="wildProbe*", at=@At("HEAD"))` handler：断言 A/B 两方法都命中、方法体
    各执行一次——1 项断言 PASS。
  - 自测总数 **80 项 PASS**；既有 ModifyVariable 自动/ordinal、ModifyConstant、ModifyArg、
    Redirect、CIR、TAIL、INVOKE 等不回归（Case 3 仍为既有 standalone 限制）。

## 3. r69 屏幕增量（如实：登记/应用增加，但有效注入点仍为 0）
r69 新增 4 个混入登记应用（fish `MixinBee`、modernerbeta `LevelUtilsMixin`、Fabric
`DefaultAttributesMixin`、cca `world.common.MixinServerWorld`），`+5` handler，但它们的注入点
全部跳过（`inject skipped 108→113`）：
- fish `MixinBee`：`attractsBees` 在生成树中是 C++ dispatch 桩，方法体只有 1 个 `ireturn`；
  `ordinal=2` 找不到第 3 个 return → `inject skipped`（真实环境该目标方法有 3 个 return；
  当前生成树无法提供）；
- modernerbeta `LevelUtilsMixin`：目标 `LevelUtils.initializeBiomes` 真实存在，但 handler 第 6 个
  参数（在 `CallbackInfo` 之后）是 MixinExtras `@Local` 捕获，`@Inject handler signature` 跳过；
- Fabric `DefaultAttributesMixin`：`@Inject.method("<clinit>*()V")` 已能匹配 `<clinit>` 并登记，
  但注入点未找到；
- cca `MixinServerWorld`：`@Inject.method("<init>*(...)")` 能匹配 `<init>` 类方法但描述符不符，
  且 `<init>` 注入本身未实现 → `inject skipped`；
- `friendsandfoes RecipeManagerMixin`（`apply*`）从「部分通配拒绝」变为 `ExceptionInInitializerError:
  null`（扫描/初始化阶段加载失败，未定位到新入口）；farmersdelight `RecipeManagerMixin` 仍为
  `TAIL on <clinit>` 边界；Fabric `RecipeManagerMixin` 仍为 abstract `this` 门控。
因此本轮**没有新增有效运行期 hook**；收益是消除了 2 个 transform 失败（fish/frost datafix）、
修正了一个会导致 JVM 加载失败的接口链接 bug、把 7 个 locals 混入的诊断从模糊变为可操作，并
为 RETURN ordinal 与前缀通配建立自测与真实样本诊断。剩余大头仍是结构性边界（dispatch 桩无
原方法体、abstract target-merged dispatch、MixinExtras、无无参构造）。

## 4. 回归
### 4.1 屏幕计数（统一按日志行数口径）
| 轮次 | 应用行 | 跳过行 | 目标类 | handler | inject skipped |
| --- | --- | --- | --- | --- | --- |
| r67 | 636 | 283 | 374 | 322 | 108 |
| r68 | 636 | 281 | 375 | 322 | 108 |
| r69 | 641 | 277 | 376 | 327 | 113 |

（r67 审计中的 609/628 行数来自早期脚本按 unique 名的不同口径；本表为
`[mod] mixin mixin` / `[mod] mixin skipped` 行直接计数。r63→r69 应用 585→641、跳过 322→277。）

### 4.2 heavy_join 全 13 目标（r69）
- PASS（11）：big-globe 230.2 s、graveyard 157.0 s、fish 223.7 s、artifacts 120.7 s、
  friends-and-foes 123.3 s、farmers-delight 108.6 s、magic-vibe 104.8 s、decocraft 124.9 s、
  roadweaver 101.3 s、roguelikedungeons 101.5 s、prefab 104.7 s；
- 2 个既有真实缺口：cc-tweaked 105.0 s（`content.command_expectations_met` /
  `mod_commands_usable`）、streams-reflowing 首轮 115.5 s（除既有 `content.mod_blocks_visible`/
  `mod_blocks_recognized` 外多出 `server.data_command`）。
  - `server.data_command` 额外失败为瞬时通道抖动：host.log 显示 `/data get bogus x` 与
    `/data get block 0 100 0` 两次尝试均 `Java executeFromNetwork 返回 null（tick 线程未运行/
    超时/队列满：命令未执行）`（每次等待约 1 s），导致 reply 文本未匹配；与模组/注入无关。
  - 清空并发负载后单独重跑 `streams-reflowing-r69b` **123.6 s，仅剩既有的 2 个失败项**，
    确认非回归。

### 4.3 REL 全量（r69）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2`
  **66/66**；`command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** /
  nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe`
  **14/14**。

## 5. 边界与未覆盖（如实）
- **`@Inject.locals` 本地捕获**（7 混入）仍不支持：需要按注入点构建局部变量表/数据流；
  当前明确拒绝，不半应用。
- **`RETURN ordinal`**：仅 HEAD 注入里 `RETURN` 可按方法内 xRETURN 序号选择；`TAIL` 仍固定
  最后一个 return；HEAD 的 `ordinal` 仍拒绝。r69 的两个真实样本（fish `MixinBee`、
  modernerbeta `LevelUtilsMixin`）分别因 dispatch 桩只有 1 个 return 与 MixinExtras `@Local`
  handler 而最终未注入。
- **前缀通配**：只支持单个尾部 `*`；`<init>*`/`<clinit>*` 可匹配但 `<init>` 注入本身不支持、
  `<clinit>` 注入点能否命中取决于目标方法体；`friendsandfoes RecipeManagerMixin` 现报
  `ExceptionInInitializerError: null`（未定位）。
- **accessor 接口链接**：仅 interface mixin 建立 target 接口边；静态 accessor 在具体/抽象类
  mixin 上依赖 `rewriteStaticAccessorBodies` 改写自身；若调用方以 `checkcast MixinClass;
  invokeinterface` 形式访问具体类静态方法则不受影响（非 interface 本就不允许
  invokeinterface）。`GameRuleRegistryFixMixin` 的 MixinExtras `@ModifyReturnValue` 仍未执行。
- **目标方法体为 dispatch 桩**：`INVOKE`/`FIELD`/`@ModifyArg`/`@ModifyConstant`/`RETURN ordinal`
  的命中仍受限于桩方法体；`RETURN`/`TAIL`/`HEAD` 可在桩上工作，但很多样本的 handler 依赖
  MixinExtras `@Local` 或目标状态。
- 其余未实现大头：abstract `this`/`@Shadow` 目标状态（75）、MixinExtras（`@WrapOperation`/
  `@ModifyReturnValue`/`@ModifyExpressionValue`/`@Local` 等）、无无参构造 abstract 混入（45）、
  `TAIL <clinit>`（20）、`@At("FIELD")`（17 处）、`STORE/LOAD/NEW/INVOKE_ASSIGN/JUMP` 选择器、
  目标类缺失（13）与部分 transform/verify 失败（StairsBlock verifier、fabric-transfer
  ClassCircularity、若干缺失兼容模组 ClassNotFound）。
