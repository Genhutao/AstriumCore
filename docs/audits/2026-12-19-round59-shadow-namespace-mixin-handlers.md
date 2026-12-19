# 第 59 轮（B4-4）审计：mixin 类在影子命名空间加载 + 延迟 handler 注册（解锁 75 个 MC 类型 handler）

日期：2026-12-19
基线：`cb104c4`（B4-3 实现 `CallbackInfoReturnable`，并把 MC 类型的目标实参/CIR 返回类型
门控跳过：`inject skipped=146`，其中 **107** 条是 shadow/app classloader 边界）。
本轮定位并按根因修复该边界：**mixin 类在影子命名空间加载**，handler 的
`net.minecraft.*` 参数/返回类型与目标实参/返回值成为同一类型身份；同时延迟 handler 解析，
使注册期不提前触发影子类装载。

## 1. 根因
- heavy 主机在 `--shadow` 能力下把影子树加入 **app classpath**（`jvm_host.cpp`
  `build_classpath`），因此 app loader 也有一份 `net.minecraft.*` 原始副本；
  `ShadowClassLoader` 另定义一份经过 mixin 变换的影子副本。
- `MixinRegistry.registerJar` 原先为每个 jar 建 `URLClassLoader(jar+兄弟jar, SPONGE_API→app)`：
  mixin 类的 `net.minecraft.*` 类型解析到 **app 副本**，而目标实参/CIR 返回值是
  **ShadowClassLoader 实例** → `IllegalArgumentException: argument type mismatch` /
  handler 内 `ClassCastException`（B4-3 审计记录的 prefab/bigglobe 与 graveyard/thermoo 失败）。
- 只把父链换成 ShadowClassLoader 会在 `registerJar` 扫描期触发影子目标类装载，早于全部
  mixin 注册与 tolerant 丢弃；因此必须把 handler 的真实解析/实例化推迟到目标类装载之后。

## 2. 实现
- **`MixinRegistry.attachShadowLoader` / `attachModClassLoader`**：`ModMixinBinder.openInternal`
  创建影子 loader 后立即挂上（`registerJar` 之前）；`ModLoader.loadMixins` 在共享
  `ModClassLoader` 建好后挂上（`finishRegistration` 之前）。
- **延迟 handler 解析**（仅挂上 shadow loader 时；独立/自测路径保持既有即时注册）：
  - 注册期：用旧 app-parent loader 加载 mixin 类做**存在性/方法签名/实例化校验**（保持
    tolerant skip 语义：abstract/interface 带实例 handler、缺无参构造、缺方法等仍在注册期
    跳过；**校验在分配 handler id 之前完成**，失败不产生 id 空洞）。
  - 目标类仍按既有流程在 `ModMixinBinder.finishRegistration` 装载/变换（`MixinTransformer`
    只需要已分配的 handler id，不需要 `Method`）。
  - 目标装载循环之后调用 `MixinRegistry.finishHandlers()`：用 shadow-aware loader 加载
    mixin 类、解析 handler `Method`、实例化并 `MixinDispatch.register`（按 id 顺序）。
- **`ShadowAwareMixinLoader`**（`finishHandlers` 内**所有 pending mixin 共用一个**）：
  - `net.minecraft.*` → `ShadowClassLoader.loadClass`（与目标同一份变换后的影子类）；
  - 全部已知 mixin 类（含内部类、跨 jar 的混入父类）→ 本 loader 从 jar URL 定义（修复
    `ImposterProtoChunkMixin extends AttachmentTargetsMixin` 跨 loader 继承的
    `IllegalAccessError`）；
  - 其它非 MC 类（模组类/依赖）→ 优先委托共享 `ModClassLoader`（保持单一类型身份与既有
    Accessor/字段改写/own-mixin 变换；修复 thermoo 属性被重复注册的
    `Adding duplicate key 'thermoo:min_temperature'`）；
  - 回退：`ModLoader.fabricApiStubBytes` 合成 `net.fabricmc.api.ModInitializer` 等入口点
    接口 + `SpongeApiSupport.bytesFor`（修复 graveyard 加载模组类时
    `ClassNotFoundException: net.fabricmc.api.ModInitializer`）。
  - 目标装载失败/容忍丢弃仍按 binder 既有逻辑处理；`finishHandlers` 对单个 mixin 解析失败
    采用 **tolerant**（记录 `handler skipped`、继续其余 mixin），与真实 Sponge mixin 语义一致。
- **`MixinDispatch` 稀疏注册**：`register` 允许空洞（`null` 占位），后续 id 仍可注册，不再级联
  `out of order`；`handler(id)` 命中空洞时给出明确 `MixinException`；`registeredCount()` 只数
  非空，新增 `slotCount()`；`describe()` 跳过空洞。
- **移除 B4-3 的 `isShadowBoundaryType` 门控**：`MixinTransformer` 不再跳过 MC 类型实参/CIR
  返回类型（现在它们能正确跨 handler 边界）。

## 3. 实测
- **`MixinSelfTest`**（独立即时路径回归）：CIR 9 项 + 参数化 5 项 + TAIL 4 项全部 PASS；Case 3
  仍为缺失 `compile-real` 的既有 harness error。
- **严格屏幕（`large` 19 roots，`--require-roots`）**：
  - `large 19 32 0 617`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`；
  - `[mod] mixin handlers=164 targets=318`（B4-3 时 98 个 handler 成功注册，其余 107 条门控）；
  - `inject skipped` **146 → 48**（39 缺失注入点、8 构造函数注入、1 handler 实参个数过多；
    **shadow/app 边界跳过 107 → 0**）；`mixin skipped` 403（不变）；`handler skipped=0`；
  - 与 B4-3 相比 **75 个 mixin 的 MC 类型 handler 从「跳过」变为真正应用**（如
    bigglobe `Dev_NbtCompound_SanityCheckValues`、`FlowableFluid_DontFlowInRivers`、
    `MinecraftServer_InitializeSpawnPoint`、`AzaleaBlock_GrowIntoBigGlobeTree`；thermoo
    `EnvironmentAwareEntityMixin`；artifacts `PlayerListMixin`/`retaliation`；frostiful
    移动/生成；repurposed-structures 铁轨/feature；fish 等）。
- **heavy_join 全 13 目标（r59，新 Java）**：
  - PASS（11）：big-globe 227.1 s、graveyard 154.1 s、fish 221.9 s、artifacts 118.2 s、
    friends 122.4 s、farmers-delight 105.4 s、magic-vibe 104.2 s、decocraft 122.8 s、
    roadweaver 100.8 s、roguelike 101.1 s、prefab 103.3 s；
  - 仍为 round55 的 2 个真实缺口（未新增、未恶化）：cc-tweaked 104.6 s
    （`/computercraft dump` → `Server cannot be null`，`content.command_expectations_met` /
    `mod_commands_usable` 失败）、streams-reflowing 102.8 s（`streamsreflowing:stream`
    受模组授权门控未注册，`mod_blocks_visible`/`recognized` 失败）；
  - 说明 75 个新应用的 MC 类型 handler 未破坏 11 个可玩目标；prefab/graveyard/big-globe
    三个此前在原型中因 classloader 边界失败的根，现在均 PASS。
- **REL 回归**：见 §4。

## 4. REL 回归结果（全绿）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2` **66/66**；
  `command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** / nonop **32/32**；
  `harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe` **14/14**。

## 5. 边界与未覆盖（如实）
- **mixin 类在目标类装载之后才真正加载**：`finishHandlers` 在 `finishRegistration` 目标装载
  循环之后运行；若 mixin handler 解析依赖目标类静态初始化状态则时序与真实 Mixin 不同（当前
  handler 只做方法解析/实例化，不触发目标 `<clinit>`；`Class.forName(..., false)`）。
- **handler 仍运行在 mixin 实例上**：`this` 不是目标对象；`@Shadow` 字段直读仍是 mixin 类副本
  （静态 shadow 字段 null / 实例字段独立），本轮未改；`ci.getTarget()` 现在返回影子目标，
  handler 的 MC 类型（影子命名空间）强转可用。
- **mixin 类自身被共享 ModClassLoader 加载时的类变换**：由 mixin loader 定义的混入类不会经过
  `ModClassLoader` 的 Accessor/字段改写/own-mixin 路径；混入类若引用模组类则委托共享 loader。
  独立/自测路径（未挂 shadow loader）仍是旧 app-parent loader + 即时注册。
- **多命名空间 binder**：每个 `MixinRegistry` 有各自的 shadow-aware 共享 loader；跨 binder 的
  mixin 继承未验证（当前 heavy 包为 intermediary 单树）。
- **未支持**：`at.target`/`@Redirect`/`@ModifyArg`/`@ModifyConstant`/`@Local`/多目标方法、
  构造函数注入、`CallbackInfoReturnable` 用于非 void handler、跨 classloader 的 Target 合并
  等仍按各自错误跳过；本轮 `inject skipped=48` 即上述。
- **验证口径**：screen 19/19 根初始化 + 13 目标 heavy 探针 + REL 证明无回归；75 个新应用
  handler 的深层玩法行为未逐一断言（如 bigglobe NBT 校验、artifacts PlayerList、thermoo 属性）。
