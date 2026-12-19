# 第 60 轮（B4-5）审计：`@At("INVOKE")` 注入点（target 方法调用前 hook）

日期：2026-12-19
基线：`27834d1`（B4-4 影子命名空间 mixin 加载，`inject skipped=48`、`mixin skipped=403`、
`mixin handlers=164`）。本轮实现 Mixin 最常用的方法调用注入点
`@Inject(at = @At(value = "INVOKE", target = "..."))`，并按实测边界把 v1 限制为**观察型**
handler（`cancellable`/CIR 的提前返回在 INVOKE 点栈上可能有残留操作数，明确跳过）。

## 1. 实现
- **`MixinScanner`**：
  - `@At` 解析改为 `AtSpec{selector, target, ordinal}`：Mixin 默认 `value="INVOKE"`（
    `@At(target = "...")` 等价于 `@At(value = "INVOKE", target = "...")`）；`target` 与
    `ordinal` 仅对 `INVOKE` 放行（其它选择器仍按既有错误拒绝）；`shift`/`args` 仍拒绝；
    `selector` 允许 `HEAD/RETURN/TAIL/INVOKE`。
  - `INVOKE` 必须带 `target`（缺 target 明确报错 ∈ `mixin skipped`）。
  - `@ModifyVariable` 仍仅支持 `HEAD`（解析路径不变）。
- **`MixinInfo.InjectSpec`**：增加 `atTarget()`、`ordinal()`。
- **`MixinTransformer`**：
  - `parseAtTarget` 支持两种 Mixin target 写法：
    - `Lowner/internal;method(desc)ret`（如 `Lnet/minecraft/world/level/Level;helper(I)I`）
    - `owner.Class.name(desc)ret`（点分 owner，如 `net.minecraft.world.level.Level.levelEvent(...)`）
  - `findInvokePoints`：在目标方法指令流中查找 `MethodInsnNode`，owner+name+desc 精确匹配；
    `ordinal=-1` 注入全部匹配点，`ordinal>=0` 仅取该序号（越界/无匹配按 `require` 语义
    tolerant skip，`require=0` 允许缺失）。
  - 在匹配调用指令**之前**插入 hook（复用 `resolveInjectShape`/`emitDispatch`/`buildHeadHook`/
    `buildCIRHeadHook`），支持目标实参前缀 + CallbackInfo/CIR 形参；`<init>`/abstract 目标由
    `checkInjectable` 拒绝（未初始化 this）。
  - **v1 边界**：`cancellable=true` 或 CIR handler 在 INVOKE 点会带着栈上残留求值结果
    `xRETURN`（`invokeHelperSkip` 原型触发 verifier `return/athrow leaves 2 value(s) on the
    operand stack`）→ 变换期抛 `UnsupportedMixinFeatureException`（tolerant `inject skipped`），
    仅支持纯观察型 (`CallbackInfo`/实参观察) handler。
- **`MixinSelfTest`**（合成 shadow `Level`）新增 `invokeHelper(int)` + 嵌套 `helper(int)`：
  - `@Inject(method="invokeHelper", desc="(I)I", at=@At(value="INVOKE",
    target="Lnet/minecraft/world/level/Level;helper(I)I")) handler (int value, CallbackInfo ci)`：
    断言 handler 收到实参 4、在 `helper` 前运行、返回值仍为 9（观察不改写）；
  - 3 项 INVOKE 断言 PASS；CIR 9 项、参数化 5 项、TAIL 4 项不回归。

## 2. 实测
- **`MixinSelfTest`**：INVOKE 3 项 + 既有断言全 PASS；Case 3 仍为缺失 `compile-real` 的既有
  harness error。
- **严格屏幕（`large` 19 roots，`--require-roots`）**：
  - `large 19 32 0 641`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`；
  - `mixin-targets` **318 → 336（+18 目标类）**；`[mod] mixin handlers` **164 → 220（+56）**；
  - 已应用 mixin **508 → 545（+37）**；`mixin skipped` **403 → 366（-37）**；
  - `inject skipped` **48 → 92**：81 缺失注入点、10 构造函数、1 实参个数；其中 23 条为
    named 方法名（需要 refmap 重映射，见 §4 下一轮）、57 条为 intermediary 方法名在影子树中
    不存在/版本差异、12 条其它；新拒绝的 INOVKE cancellable/CIR 亦计入 tolerant skip
    （不半应用、不崩溃）；
  - 新应用 include：Fabric `RegistryDataLoaderMixin` / `CommandsMixin` / `MainMixin` /
    `CrafterBlockMixin` / `DropperBlockMixin` / `ServerPlayerGameModeMixin`；architectury
    `MixinServerPlayer` / `MixinPlayer` / `MixinServerLevel` / `MixinChunkMap` 等；bigglobe
    `ServerChunkLoadingManager_InitStructureManager` / `SlimeEntity_AllowSpawningFromSpawner`
    / `WorldGenProperties_LogLevelType` / `SaplingBlock_GrowIntoBigGlobeTree`；artifacts
    `TagLoaderMixin` / `NaturalSpawnerMixin`；friends `PatrolSpawnerMixin` /
    `StructureEntityProcessorMixin`；fish `MixinJukeboxPlayable` / `MixinGuardian`；
    prefab `AnvilScreenHandlerMixin`；graveyard/farmers-delight/repurposed-structures 等。
- **heavy_join 全 13 目标（r60）**：
  - PASS（11）：big-globe 228.3 s、graveyard 155.7 s、fish 222.4 s、artifacts 119.7 s、
    friends 121.6 s、farmers-delight 105.5 s、magic-vibe 103.1 s、decocraft 120.3 s、
    roadweaver 100.6 s、roguelike 100.4 s、prefab 102.8 s；
  - 仍为 round55 的 2 个真实缺口（无新增）：cc-tweaked 104.1 s（`/computercraft dump` →
    `Server cannot be null`）、streams-reflowing 106.2 s（模组授权门控未注册方块）。
- **REL 回归（全绿）**：`CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；
  `container_round2` **66/66**；`command_probe` **466/466**（`host_exit=0`）；`functional` op
  **41/41** / nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；
  `dimension_probe` **14/14**。

## 3. 下一步（本轮发现的可解锁面）
- **refmap 重映射**（B4-6 候选）：重型包 35 个 jar 带 `*.refmap.json`（262 个 mixin 条目），
  本轮 `inject skipped` 中 23 条是 named 方法名（`getDrops`、`canHoldAnyFluid`、`doPlace`…）；
  fish/graveyard/streams 等 named jar 的 `@Inject(method=...)`/`@At.target`/`@Shadow` 需按
  refmap 映射到 intermediary 后再匹配影子树。
- **abstract/interface mixin + 实例 handler（145 条 `mixin skipped` 最大类）**：真实 Mixin 的
  mixin 类几乎都是 `abstract class`，handler 为实例方法；v1 直接跳过。下一步可为不含
  `this`/静态 shadow 字段访问的 handler 生成具体子类实例（探针统计 98 个可加载的 abstract
  mixin 中 24 个 handler 不使用 `this`、14 个仅调用自身 helper，60 个访问/强转 `this` 为
  目标类型 → 后者需 target-merged dispatch）。
- `@Redirect`（40）/`@ModifyArg`（26）/`@ModifyConstant`（4）/`TAIL <clinit>/<init>`（18）/
  MixinExtras（19）/`@At("FIELD"/"LOAD"/"STORE"/"NEW")`；cc-tweaked `MinecraftServer` 上下文
  与 streams 模组门控两个真实缺口。

## 4. 边界与未覆盖（如实）
- **INVOKE 仅观察型**：`cancellable`/CIR 在 INVOKE 点不支持（需操作数栈深度分析/跳转重写）；
  `shift`（BEFORE/AFTER）、`args`（@At.args 常量）、`slice`、`INVOKE_ASSIGN`/`INVOKE_STRING`、
  `FIELD`/`LOAD`/`STORE`/`NEW`/`JUMP`、`@ModifyVariable` 的 INVOKE 点未实现。
- **仅按 target 精确字符串匹配**：named 注解值不经过 refmap 重映射（本轮 23 条）；重载需
  target 描述符完全匹配；目标 owner 为影子树中间名（intermediary），named target 不匹配。
- **`ordinal` 只对 INVOKE 生效**；`@At.target` 对非 INVOKE 选择器仍拒绝。
- **验证口径**：screen 19/19 + 13 目标 heavy + REL 证明无回归；37 个新应用 mixin 的深层玩法
  行为未逐一断言（如 Fabric 命令/配方事务、architectury 事件、bigglobe 结构生成）。
