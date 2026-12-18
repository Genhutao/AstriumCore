# 第 57 轮（B4-2）审计：`@Inject` handler 支持目标方法实参（参数化 handler）

日期：2026-12-19
基线：`a537b6c`（B5-3 长稳 + ARM64 阻塞证据）。B4 缺口：`@Inject handler signature` 是重型包
跳过最多的 Mixin 类别（每包 50–60 条）；真实模组大量 handler 形如
`void onX(目标参数..., CallbackInfo ci)`（或 CallbackInfo 在前），v1 只接受 `()V` 与
`(CallbackInfo)V`。本轮实现**目标参数前缀 + CallbackInfo** 的 handler，其余形态仍明确跳过。

## 1. 实现
- **`MixinScanner`**：`@Inject` handler 允许「0 参 / 单 CallbackInfo / 目标实参前缀 + 单个
  CallbackInfo（`com.mcchajian...CallbackInfo` 或 Sponge `CallbackInfo`，位置任意）」；
  `CallbackInfoReturnable` 仍拒绝（专用错误）；无 CallbackInfo 但带实参、或 >1 个 CallbackInfo
  仍按 `@Inject handler signature` 拒绝。
- **`MixinTransformer`**：
  - 新增 `InjectShape` / `resolveInjectShape`：在变换期按目标方法 `desc` 校验 handler 非
    CallbackInfo 参数必须是目标参数**按顺序的前 k 个**（类型描述符精确匹配；k ≤ 目标参数数）；
    不匹配/参数过多/CIR → `UnsupportedMixinFeatureException`（真实 Sponge mixin tolerant 下
    记录 `inject skipped`，不半应用/不崩溃）。
  - 计算目标参数局部变量槽（static 从 0、实例从 1；long/double 占 2 槽），HEAD/RETURN/TAIL 三处
    统一用 `emitDispatch`：
    - 0 参数或仅 CallbackInfo → 既有 `MixinDispatch.invoke(id, ci)`（bytecode 不变）；
    - 带目标实参 → 构造 `Object[]`（按 handler 形参顺序：CallbackInfo 取 cb 槽；目标实参按槽
      加载、基本类型装箱）→ `MixinDispatch.invokeArgs(id, Object[])`。
  - `CallbackInfo` 可在参数任意位置（`(int,String,ci)` 与 `(ci,int,String)` 均支持）；
    `cancellable`/require/expect/TAIL/RETURN hook 合并逻辑沿用。
- **`MixinDispatch.invokeArgs`**：按 handler 形参顺序调用；若 CallbackInfo 形参是 Sponge 类型，
  用 `SpongeApiClassLoader` 的适配器（`<init>(CallbackInfo)`）就地包装；参数不匹配（如
  `@Local` 额外参数）抛带 handler 标识的 `MixinException`。
- **`MixinSelfTest`**（合成 shadow `Level.addScore(int,String)`）新增 5 项：
  - `@Inject(HEAD)` handler `(int a, String tag, CallbackInfo ci)`：收到 `a=5 tag=abc`，
    `ci.getTarget()` 非空（实例方法的 target），在 body 前运行；
  - `@Inject(RETURN)` handler `(CallbackInfo ci, int a, String tag)`（CallbackInfo 在前）：
    在 body 后运行并收到 `a=5 tag=abc`；返回值仍为 12。

## 2. 实测
- **`MixinSelfTest` Case 1/2**：上述 5 项 + TAIL 4 项全部 PASS；Case 3 仍因本 worktree 缺
  `tools/codegen/gen-nms/build/tmp/compile-real` 源目录报既有 harness error（真实类由
  screen/heavy 覆盖）。
- **严格屏幕（`large` 19 roots，`--require-roots`）**：
  - `large 19 32 0 586`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`；
  - `mixin-targets` **255 → 273（+18 目标类）**；`mixin mixin`（已应用 mixin）**381 → 423
    （+42）**；`mixin skipped` **523 → 483（-40）**；`inject skipped` 2 → 23（新接受的 handler
    中 21 个在变换期因构造函数注入/找不到注入点/参数不匹配被 tolerant 跳过——如实计数）；
  - 新应用的 42 个 mixin 包含：Fabric `MinecraftServerMixin`（gamerule）、`PacketEncoderMixin`、
    `BlockEntityTypeMixin`；fish `MixinPotionBrewing` / `MixinAxolotl` / datafix；big-globe
    `MinecraftServer_InitializeSpawnPoint` / `PlayerEntity_TrackWaypoints` / 树苗与草方块
    feature；graveyard `ServerPlayNetworkHandlerMixin`；prefab `SavePlayerDataMixin`；
    cc-tweaked `PlayerChunkSenderMixin` / `ItemStackComponentizationFixMixin`；farmers-delight
    `MinecraftServerMixin` / `KeepRichSoilUntrampledMixin`；artifacts `PlayerListMixin` /
    retaliation；frostiful/critters/architectury/glitchcore/cca 等。
- **heavy_join 全 13 目标（r57，新 Java）**：
  - PASS（11）：big-globe 226.6 s、graveyard 153.8 s、fish 220.9 s、friends 122.2 s、
    farmers-delight 105.3 s、artifacts 119.1 s、magic-vibe 103.8 s、decocraft 120.1 s、
    roadweaver 101.0 s、roguelike 101.3 s、prefab 104.6 s；
  - 仍为 round55 的 2 个真实缺口（未新增）：cc-tweaked 104.4 s（`/computercraft dump` 仍
    `Server cannot be null`）、streams-reflowing 102.4 s（`streaming:stream` 方块仍受模组
    授权门控未注册）；
  - 说明 42 个新应用 mixin 未破坏 11 个可玩目标（含 prefab 新 `SavePlayerDataMixin`、
    graveyard 新 `ServerPlayNetworkHandlerMixin`、farmers-delight 新 `MinecraftServerMixin` 等）。
## 3. REL 回归（全绿）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2` **66/66**；
  `command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** / nonop **32/32**；
  `harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe` **14/14**。

## 4. 边界与未覆盖（如实）
- **仅目标参数前缀**：handler 非 CallbackInfo 参数必须与目标参数**从头开始按顺序**匹配；
  只取后面部分参数、或用 `@Local`/`@Share`/`@Coerce`/MixinExtras `LocalRef` 等注入额外参数的
  handler 仍在变换期 tolerant 跳过（新 `inject skipped` 23 条即此类 + 构造函数/缺失注入点）。
- **`CallbackInfoReturnable` 仍未实现**：非 void 返回值改写（`setReturnValue`）仍扫描期拒绝；
  handler 返回类型必须 void。
- **构造函数注入（`<init>`）仍未实现**（既有 `@Inject into constructor` 跳过）；`<clinit>` TAIL
  仍按 B4-1 边界拒绝（本轮新增跳过中 `<clinit>, at=RETURN` 等属缺失注入点/tolerant skip）。
- **`@Shadow` 字段直读限制仍在**：handler 实例是 mixin 类实例（`this` 非目标对象）；目标状态需
  经实参或 `ci.getTarget()`；直接读写 `@Shadow` 字段会命中 mixin 类副本（静态字段 null）。
  本轮新应用 mixin 中若存在此类 handler 可能在运行期抛错；screen 19/19 与 11 个 heavy 目标
  未见回归，但未逐一覆盖全部 42 个新 mixin 的所有触发路径。
- **参数含泛型/数组/基本类型**：按 JVM 描述符精确匹配；基本类型装箱/`long`/`double` 双槽；
  引用类型直接传引用。Handler 声明 `Object` 代替具体目标类型会不匹配（真实 Mixin 允许协变？
  v1 不做放宽）。
- **其它注入点**：`at.target`（INVOKE/FIELD）、`@Redirect`、`@ModifyArg`、`@ModifyConstant`、
  `@At.ordinal/shift`、多目标 method 数组、`locals` 捕获仍未实现（扫描期明确拒绝）。
- **验证口径**：heavy 目标仍是单 bot + 空闲/专项探针；新 mixin 的深层玩法行为（如 Fabric
  gamerule/packet encoder、fish 药水酿造、artifacts PlayerList）未被逐一断言，仅以
  screen 全根初始化 + 13 目标 heavy 探针 + REL 回归证明无回归。
