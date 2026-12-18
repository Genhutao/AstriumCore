# 第 58 轮（B4-3）审计：`CallbackInfoReturnable` 返回值改写 + 跨 classloader 实参边界门控

日期：2026-12-19
基线：`f564b00`（B4-2 参数化 `@Inject` handler）。上一轮支持了「目标实参前缀 + CallbackInfo」，
但 `CallbackInfoReturnable`（CIR，返回值改写）仍被拒绝；本轮实现 CIR（HEAD 提前返回 / RETURN/TAIL
改写返回值），并在实测中发现并显式门控了一个关键边界：**mixin 类与影子目标类不在同一
classloader 命名空间**，MC 类型的实参/返回值不能跨 handler 边界。

## 1. 实现
- **`CallbackInfoReturnable`**（新类，`com.mcchajian.rt.mixin`）：`CallbackInfo` 改为非 final；
  CIR 携带 `returnValue`/`returned`，提供 `setReturnValue(Object)` + 8 种基本类型重载、
  `getReturnValue()`、`isReturned()`。
- **`MixinScanner`**：`@Inject` handler 允许 0/1 个回调（CallbackInfo 或 CIR，自研或 Sponge），
  且 CIR/CallbackInfo 可在目标实参前缀的任意位置；混合/多个回调仍拒绝；handler 返回类型必须
  void；CIR 用于 void 目标在变换期拒绝。
- **`MixinTransformer`**：
  - `InjectShape` 增加 `returnable`/`returnType`；`kind=-2` 表示 CIR 形参；
  - `buildCIRHeadHook`：新建 CIR → 调 handler → 若 `isReturned()` 立即按目标返回类型
    cast/unbox 并 `xRETURN`（不执行方法体）；未设置则照常执行；`cancellable=true` 且仅
    `cancel()` 时走默认值返回；
  - `buildCIRReturnHook`（RETURN 与 TAIL 共用）：栈顶 [oldRet] → 存临时局部变量 → 以当前值
    初始化 CIR（让 Sponge 适配器 `getReturnValue()` 看到当前值）→ 调 handler → 取最终值
    cast/unbox 重新压栈（净效果 [oldRet]→[newRet]），可与既有 RETURN/cancellable hook 合并；
  - `emitLoadCIRValue`/`returnOpcode` 覆盖全部基本类型/引用/数组；HEAD/RETURN/TAIL 统一。
- **`MixinDispatch.invokeReturnable`**：从 `Object[]` 找到自研 CIR；若 handler 形参是 Sponge
  CIR 就地包装；RETURN 时把当前值写入 Sponge CIR；调用后把 Sponge `hasReturnValue/returnValue`
  回写自研 CIR。
- **`SpongeApiClassLoader` 两处既有缺陷修复**（此前 CIR 从未被应用，故潜伏）：
  1. Sponge `CallbackInfoReturnable` 改为继承 Sponge `CallbackInfo` 并用
     `super(CallbackInfo)` 构造（旧代码调用不存在的 `CallbackInfo.<init>()V`），委托方法
     `cancel/isCancelled/getTarget` 由基类统一提供；
  2. `setReturnValue` 的 8 种基本类型重载按参数类型正确加载（`ILOAD/LLOAD/FLOAD/DLOAD`）；
     旧实现一律 `ALOAD 1`，在 `setReturnValue(J)V` 上触发
     `VerifyError: Bad local variable type`（实测 prefab/graveyard 初始化失败根因）。
- **跨 classloader 边界门控 `isShadowBoundaryType`**：
  - 实测：mixin 类由 `MixinRegistry` 的 `URLClassLoader`（父链 Sponge→app）加载，其
    `net.minecraft.*` 参数/返回类型解析为 **app 侧副本**；而目标方法实参/CIR 返回值是
    `ShadowClassLoader` 定义的**影子实例**。原型运行中：
    - `bigglobe:Dev_NbtCompound_SanityCheckValues`（handler 实参含 `class_2520`）→
      `IllegalArgumentException: argument type mismatch`（prefab 初始化失败）；
    - `thermoo:EnvironmentAwareEntityMixin`（CIR 返回 `class_5132$class_5133`）→
      `ClassCastException: ... ShadowClassLoader ... vs 'app'`（graveyard 初始化失败）。
  - 门控：目标实参类型或 CIR 目标返回类型属于 `net/minecraft/*`、`net/minecraftforge/*`、
    `net/neoforged/*`（含数组元素）时，在变换期抛 `UnsupportedMixinFeatureException`，按
    tolerant 记为 `inject skipped`（不半应用、不运行期炸）；仅放行基本类型/JDK/共享库
    （如 String、`java.*`、`com.mojang.*`）与无 MC 实参的 handler。
  - 这是 B4-2 参数化 handler 的同类边界（此前未暴露）；彻底修复需让 mixin 类在影子命名空间
    加载（或把 handler 合并进目标类后派发），列入后续。
- **`MixinSelfTest`**（合成 shadow `Level`）新增 9 项 CIR 断言：
  - `compute(int)` HEAD CIR `setReturnValue(42)` → 返回 42 且 body 不执行；
  - `passthrough(int)` HEAD CIR 不设置 → body 执行、返回原值 15；
  - `label(int)` RETURN CIR `(CallbackInfoReturnable, int value)`：看到当前值 `v3` 与实参
    `value=3`，改写为 `v3!3`，在 body 后运行。

## 2. 实测
- **`MixinSelfTest` Case 1/2**：9 项 CIR + 5 项参数化 + 4 项 TAIL 全部 PASS；Case 3 仍因缺失
  `tools/codegen/gen-nms/build/tmp/compile-real` 报既有 harness error。
- **严格屏幕（`large` 19 roots，`--require-roots`）**：
  - `large 19 32 0 625`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`；
  - `mixin-targets` **273 → 318（+45 目标类）**；已应用 mixin **423 → 508（+85）**；
    `mixin skipped` **483 → 403（-80）**；`inject skipped` **23 → 146**，其中：
    **107 = shadow/app classloader boundary**、31 = injection point not found、8 = constructor
    injection（均 tolerant，不半应用）；
  - 新应用 mixin 覆盖 Fabric `MinecraftServerMixin`（message/dimension/event interaction/
    item/recipe/resource 条件/biome/networking 等）、thermoo/artifacts/fish/farmers-delight/
    graveyard/repurposed-structures/roadweaver/critters/architectury/frostiful 等大量
    CIR/参数化 handler；`Dev_NbtCompound` 与 thermoo 的注入被门控跳过，mixin 类本身仍应用。
- **heavy_join 全 13 目标（r58）**：11 PASS（big-globe 227.9 s、graveyard 154.8 s、fish
  220.8 s、artifacts 119.0 s、friends 120.7 s、farmers 105.3 s、magic-vibe 103.3 s、
  decocraft 120.6 s、roadweaver 101.6 s、roguelike 101.6 s、prefab 104.3 s）；失败仍为
  round55 的 2 个真实缺口：cc-tweaked 104.5 s（`Server cannot be null`）、streams-reflowing
  102.2 s（模组授权门控未注册方块）。**无新增失败**。
- **REL 回归**：见 §3。

## 3. REL 回归（全绿）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2` **66/66**；
  `command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** / nonop **32/32**；
  `harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe` **14/14**。

## 4. 边界与未覆盖（如实）
- **CIR 仅支持基本类型/JDK/共享库目标返回类型与实参**：MC 类型（`net.minecraft.*`）的 CIR
  返回值或目标实参在变换期跳过（本轮 107 条 `inject skipped`）；原因是 mixin 类在 app 侧
  解析 MC 类型、而目标实参/返回值/返回对象是影子类实例。真正修复需影子命名空间加载 mixin
  类或 target-merged handler 派发（后续 B4-4）。
- **`ci.getTarget()` 与 `@Shadow` 字段的同类风险**：handler 若把 `ci.getTarget()` 强转为
  MC 类型或直接读写 `@Shadow` 字段，仍可能在运行期 ClassCastException/NPE；门控只检查目标
  实参类型与 CIR 返回类型，不分析 handler 方法体。当前 screen/heavy 全绿，但未逐一覆盖所有
  handler 触发路径。
- **未支持**：`CallbackInfoReturnable` 用于构造函数/`<clinit>` TAIL、非 void handler 返回、
  泛型协变（handler `setReturnValue` 类型与目标返回类型不匹配会在 hook 处 ClassCast，真实
  Mixin 也只做擦除后检查）、CIR `cancel()` 在 RETURN 处（本实现忽略，仅 HEAD 且
  `cancellable=true` 时按默认值返回）、多 CIR/混合 CallbackInfo。
- **其它注入点**：`at.target`/`@Redirect`/`@ModifyArg`/`@ModifyConstant`/`@At.ordinal/shift`/
  多目标 method 数组/`@Local` 捕获仍未实现；`@Inject into constructor` 仍拒绝。
- **验证口径**：screen 全根初始化 + 13 目标 heavy 探针 + REL 证明无回归；新应用 85 个 mixin
  的具体玩法行为（如 Fabric 事件交互/配方、artifacts/fish 效果）未逐一行为断言。
