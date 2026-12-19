# 第 63 轮（B4-8）审计：`@ModifyArg` 注入点（INVOKE 实参替换）

日期：2026-12-19
基线：`ae21ee3`（B4-7 refmap 重映射）。上一轮后仍有 **26 个 mixin 因 `@ModifyArg` 整条跳过**。
本轮实现 `@ModifyArg` 的 INVOKE 形态：在匹配的调用指令前把实参溢出到局部变量、调用 handler
得到替换值写回对应实参、再把实参按原顺序压回栈，原调用按原语义执行。

## 1. 实现
- **`MixinInfo.ModifyArgSpec`**（新）：handlerName/Desc、methodName/Desc、atTarget、ordinal、
  index（默认 0）、require/expect、handlerId；`MixinInfo` 增加 `modifyArgs()` 与带
  `modifyArgs` 的构造重载（既有构造委托空表）。
- **`MixinScanner`**：
  - 识别自研与 Sponge `@ModifyArg`（不再作为 unsupported 拒绝）；
  - `buildModifyArg`：解析 `method`/`desc`（应用 refmap `remapMethod`）、
    `at = @At(value="INVOKE", target=...)`（应用 refmap `remapAtTarget`，`ordinal` 支持；
    非 INVOKE 明确拒绝）、`index`（默认 0，负数报错）、`require`/`expect`；
  - `validateModifyArgHandler`：v1 只接受 `(arg[, CallbackInfo]) -> arg` 形态（1 个值参数 +
    可选 1 个自研/Sponge CallbackInfo；拒绝 CIR、void 返回、多值参数）。
  - 其余限制：`@Overwrite`/`@Unique`/`@Mutable` 冲突检查同步覆盖 `@ModifyArg`。
- **`MixinTransformer.applyModifyArg`**：
  - 用与 `@Inject(INVOKE)` 相同的 `parseAtTarget`/`findInvokePoints` 定位调用（target 必须是
    方法调用 `owner+name+desc` 精确匹配；`ordinal=-1` 全部、`>=0` 取第 N 个）；
  - `buildModifyArgHook`（在匹配 `MethodInsnNode` 之前插入）：
    1. 校验 `index` 在调用实参范围内；handler 值参数类型 = 实参类型（或 `Object`），返回类型
       = 实参类型（或 `Object`）；`<init>` 调用点（uninitialized object 栈）明确拒绝；
    2. 分配局部变量槽并把栈顶 `[receiver?, arg0..argN-1]` 逆序弹出（receiver 用 `ASTORE`，
       实参按各自大小/load-store opcode）；
    3. 按 handler 形参顺序构造 `Object[]`（被替换实参值，基本类型装箱；若 handler 有
       CallbackInfo 则新建 `CallbackInfo` 并放入对应位置）；
    4. `MixinDispatch.invokeModifyArg(id, Object[]) -> Object`；
    5. 结果按实参类型 unbox / `CHECKCAST` 后写回该实参的局部变量槽；
    6. 按原顺序重新压回 receiver + 全部实参 → 原调用执行。
  - 校验/匹配失败按既有 tolerant 语义记 `modifyArg skipped`（不半应用、不崩溃）；
    `<init>` 目标方法、抽象/native 目标明确报错跳过；`require`/`expect` 与其它注入点一致。
- **`MixinDispatch.invokeModifyArg`**：适配 Sponge CallbackInfo 形参（与 `invokeArgs` 相同），
  调用 handler 并返回反射结果（基本类型已装箱）。
- **`MixinRegistry`**：handler 解析/延迟注册支持第三种类型：`ResolvedHandler` 增加
  `modifyArg` 字段；`PendingSpec` 改为 `kind`（0=@Inject, 1=@ModifyVariable, 2=@ModifyArg）；
  `registerMixinScanned`/`finishHandlers` 按 kind 解析与注册；`findModifyArg` 辅助。
- **`@ModifyArg` 自研注解**：`index()` 默认 0，新增 `desc()`/`require()`/`expect()`。

## 2. 实测
- **`MixinSelfTest`**：合成 shadow `Level` 新增 `modArgProbe`（调用 `add(x, 5)`）、
  `modArgStringProbe`（调用 `greet(s)`）、`add(int,int)`、`greet(String)`；`MixinModifyArg`：
  - `@ModifyArg(index=1)` handler `(int b) -> b + 10`：断言收到原实参 5、调用前变为 15、
    `add(3, 15)` 输出 `a=3 b=15`、结果 18；
  - `@ModifyArg(index=0)` reference 形态 handler `(String who, CallbackInfo ci) -> who + "!"`：
    断言 `ci` 非空、`greet` 收到 `world!`、调用方局部变量仍为 `world`（只改调用实参）；
  - 6 项新断言 PASS；既有 refmap/abstract/CIR/参数化/TAIL/INVOKE 全不回归（Case 3 仍为
    standalone 既有 harness 限制）。
- **严格屏幕（`large` 19 roots，`--require-roots`）**：
  - `large 19 32 0 639`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`；
  - `mixin-targets` **347 → 351**；`[mod] mixin handlers` **268 → 278（+10）**；
    已应用 mixin **583 → 591（+8）**；`mixin skipped` **329 → 321（-8）**；
  - 原 26 个 `@ModifyArg` 跳过混入去向：
    - **8 个应用**：artifacts `attribute.swimspeed.LivingEntityMixin`、friends-and-foes
      `RaidMemberMixin`、frostiful `FallingBlockEntityMixin`、Fabric
      `ServerWatchdogMixin`/`AbstractFurnaceBlockEntityMixin`/`WorldLoaderMixin`/
      `ServerboundSelectKnownPacksMixin`、terrablender `MixinNoiseBasedChunkGenerator`；
    - **9 个 `modifyArg skipped`**（其余 spec 仍应用）：7 个目标调用在生成树中不存在
      （artifacts swimspeed×2、terrablender `method_38327`、frostiful `List.forEach`、
      Fabric `ServerWatchdogMixin`/`WorldLoaderMixin`/`AbstractFurnaceBlockEntityMixin`）、
      1 个 `<clinit>` 目标（`ServerboundSelectKnownPacksMixin`）、1 个 `<clinit>` 中调用
      `<init>` 目标（`RaidMemberMixin`，我方明确拒绝 `<init>` 调用点，按 skip 记录）；
    - **10 个 MixinExtras `@Local` handler 仍被拒绝**（`@ModifyArg handler signature`）：
      farmers-delight `V3818_3Mixin`、cc-tweaked `DataFixersMixin`、Fabric `MobMixin`/
      `ReloadableServerResourcesMixin`/`SimpleReloadInstanceMixin`/`AxeItemMixin`/
      `ItemStackMixin`/`TagsProviderMixin`、bigglobe `PlayerManager_InitializeSpawnPoint`、
      critters `LeashableMixin`（另 `TagLoaderMixin` 因 MixinExtras 类加载失败跳过）；经字节码
      核对这些 handler 的额外参数均来自 `com.llamalad7.mixinextras.sugar.Local`，属于既有
      MixinExtras 未实现边界；
    - 其余为与 `@ModifyArg` 无关的既有跳过原因（abstract `this`/`@Shadow` 门控、无无参构造、
      `@Inject while @ModifyArg` 冲突等）。
- **heavy_join 全 13 目标（r63）**：见 §3。
- **REL 回归（全绿）**：见 §4。

## 3. heavy_join 结果（r63，全 13 目标）
- PASS（11）：big-globe 230.6 s、graveyard 155.6 s、fish 222.0 s、artifacts 120.5 s、
  friends-and-foes 122.5 s、farmers-delight 107.0 s、magic-vibe 103.1 s、decocraft
  122.1 s、roadweaver 101.7 s、roguelikedungeons 101.6 s、prefab 103.6 s；
- 仍仅 round55 的 2 个真实缺口（无新增、未恶化）：cc-tweaked 104.5 s（`/computercraft
  dump` → `Server cannot be null`）、streams-reflowing 101.6 s（模组授权门控未注册方块）。

## 4. REL 回归结果（全绿）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2` **66/66**；
  `command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** / nonop **32/32**；
  `harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe` **14/14**。

## 5. 边界与未覆盖（如实）
- **仅 `@At("INVOKE")` 方法调用**：`@ModifyArg` 的 `FIELD`/`NEW`/`INVOKE_ASSIGN`/常量选择器
  未实现；`@At.ordinal` 仅对 INVOKE 生效；`shift`/`args`/`slice` 仍拒绝。
- **handler 形态 v1 仅 `(arg[, CallbackInfo]) -> arg`**：MixinExtras `@Local`/LocalRef 等额外
  参数（10 个混入）仍拒绝；多值参数的目标方法实参形态（依赖 MixinExtras）不支持；CIR 拒绝。
- **`<init>` 调用点拒绝**：`new Foo(...)` 的 `<init>` 调用在栈上带 uninitialized object，
  v1 明确跳过（不半应用）；`<init>` 目标方法同样拒绝。`RaidMemberMixin` 的 `<clinit>` 中
  `<init>` 调用即按此跳过。
- **生成树 dispatch 桩目标**：`class_...` 方法体为 `cannotDispatch + ATHROW` 时没有调用指令，
  `@ModifyArg` 自然找不到注入点（7 个混入）——与 refmap/ModifyArg 无关的生成策略边界。
- **基本/引用类型**：严格同类型或 `Object`（装箱/接收）；不做子类/接口协变返回；数组按引用类型
  相等或 Object；`long`/`double` 槽大小/spill 已按 `getSize()` 处理（自测未覆盖 long/double，
  留待后续样例）。
- **验证口径**：screen 19/19 + 13 目标 heavy + REL 证明无回归；8 个新应用混入的 ModifyArg
  行为未逐一世界内断言（如 Fabric 配方/物品组件、terrablender 生物群系源、artifacts 属性）。
