# 第 61 轮（B4-6）审计：abstract/interface 混入类的实例 handler（生成具体 holder 子类 + this/target 安全门控）

日期：2026-12-19
基线：`bd62c70`（B4-5 `@At("INVOKE")`）。上一轮后仍最大的 `mixin skipped` 类别是
**145 条 `abstract/interface but has instance handlers`**：真实 Mixin 的混入类几乎都是
`abstract class`（handler 为实例方法），v1 因无法实例化而整条跳过（连其中的静态 handler /
其他可用 spec 一起丢弃）。本轮为安全子集生成具体 holder 子类并实例化；对访问目标状态
（`this` 强转/传递、`@Shadow` 字段）的 handler 在注册期明确跳过。

## 1. 实现（`MixinRegistry`）
- **`instantiate(mixinClass, mixinFqn, info, bytes)`**：抽象/接口混入类不再直接报错：
  - 先校验存在无参构造（生成子类 `super()` 的前提；缺失则按既有 `has no no-arg constructor`
    tolerant 跳过，本轮 34 条）；
  - 再跑 **`checkAbstractInstanceSafety`** 字节码分析；
  - 通过后 `defineHolder` 生成具体子类并用 `MethodHandles.privateLookupIn(mixinClass,
    MethodHandles.lookup()).defineClass(bytes)` 在**同包同 loader** 定义（不需要改 loader）；
  - 抽象方法（`@Shadow abstract`/接口方法/父类抽象方法）以抛 `UnsupportedOperationException`
    的桩实现，保证子类可实例化；若 handler 真的调用到未合并的抽象成员，运行期明确报错。
- **`checkAbstractInstanceSafety` / `checkThisUsage`**（注册期，tolerant skip 而非半应用）：
  - 解析混入类字节码；对每个 handler（`@Inject`/`@ModifyVariable` 的 handler 方法）及它
    调用的**本类 helper**（递归，带 visited 防环）做 ALOAD 0 / 字段访问分析：
    - `this` 只允许用于：读写**本类自有非 `@Shadow` 字段**、调用**本类/父类方法**；
    - 拒绝：把 `this` 强转成目标类型（`CHECKCAST` 非本类）、把 `this` 传给外部
      owner 的方法（`invoke:*`）、把 `this` 当值传递/返回/落栈、`DUP` 等；
    - 拒绝任何对 `@Shadow` 字段的访问（实例：`aload_0; getfield/putfield`；静态：
      `getstatic/putstatic` 本类 owner 且名字在 `info.shadows()` 字段集合中）——独立
      holder 实例上 `@Shadow` 字段是未初始化的副本，访问会得到错误/空状态；真实语义需要
      target-merged dispatch。
  - 不通过 → 抛 `MixinException("abstract/interface mixin ... needs target-merged dispatch")`
    （或 `... accesses @Shadow field ...`），由 `registerMixin` 记为 `mixin skipped`，**不分配
    handler id**，绝不半应用。
- **`finishHandlers` / 注册期校验**：`PendingHandlers` 记录混入类原始字节；延迟路径在
  注册期用 app-parent 类做一次校验（保持 tolerant 语义），`finishHandlers` 在 shadow-aware
  共享 loader 上再次生成/实例化真正的 holder（handler 的 `net.minecraft.*` 类型与目标一致）。

## 2. 实测
- **`MixinSelfTest`**：
  - 新增合成 shadow `Level.abstractProbe()` + **abstract mixin** `MixinLevelAbstract`
    （`abstract class`，实例 `@Inject(HEAD)` 只读实参/`ci.getTarget()`）：3 项新断言 PASS
    （holder 生成、handler 在 body 前运行、返回值 77 不变）；CIR 9 + 参数化 5 + TAIL 4 +
    INVOKE 3 全不回归。
  - 负例 `MixinLevelAbstractThis`（handler `Level self = (Level)(Object) this;`）：
    `registerOnly` 抛 `... casts this to net/minecraft/world/level/Level (needs target-merged
    dispatch)`、`registeredCount=0`（独立 `NegProbe` 验证；自测主流程在 Case 3 因 standalone
    无 shadow natives 的既有 harness error 未到达 Case 5）。
  - 默认 standalone 运行仍在 Case 3 报既有 `compile-real`/native harness error（与本轮无关）；
    `-Dmixtest.shadowDir=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named` 时 Case 3
    前两项（transformed/verified）通过，随后 `newInstance` 因 standalone 未链接
    `ShadowMemory.nAlloc` 报错（既有 standalone 限制）。
- **严格屏幕（`large` 19 roots，`--require-roots`）**：
  - `large 19 32 0 636`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`；
  - `mixin-targets` **336 → 347**；`[mod] mixin handlers` **220 → 268（+48）**；
  - 已应用 mixin **545 → 583（+38）**；`mixin skipped` **366 → 329**；
  - 原 145 个 abstract/interface 混入：**38 个应用**、**73 个被安全门控跳过**（this 强转/
    传递/target 字段/@Shadow 字段）、**34 个缺无参构造**；
  - 新应用 include：Fabric `MinecraftServerMixin`(biome modification) / `PlayerListMixin`×3 /
    `BlockBehaviourBlockStateBaseMixin` / `EntityTypeMixin` / `PackMixin`；architectury
    `MixinCatSpawner` / `MixinPhantomSpawner`；biomeswevegone
    `AttachedStemBlockMixin`/`CropBlockMixin`/`GrassBlockBoneMealMixin`/`PitcherCropBlockMixin`/
    `StemBlockMixin`/`VegetationBlockMixin`；cca `MixinServerWorld`/`MixinPlayerManager`/
    `MixinMinecraftServer`（chunk/entity/level/scoreboard/world）；terrablender
    `MixinMultiNoiseBiomeSource`；farmersdelight `CampfireBaleMixin`/
    `RopeFenceConnectionMixin`；graveyard `InventoryChangedCriterionMixin`；frostiful
    `SnowPackingMixin`/`WindBlowoutMixin`；streams `DynamicTreesGroundMixin`/
    `FlowWandReachMixin`/`WorldCarverMixin`；moderner-beta
    `PlayerListMixin`/`SnowAndFreezeFeatureMixin`；roadweaver `PlayerDimensionChangeMixin`；
    expandability `BubbleColumnBlockMixin` 等。
- **heavy_join 全 13 目标（r61）**：
  - PASS（11）：big-globe 228.3 s、graveyard 155.6 s、fish 220.9 s、artifacts 118.2 s、
    friends 121.5 s、farmers-delight 106.3 s、magic-vibe 103.3 s、decocraft 120.5 s、
    roadweaver 101.1 s、roguelike 101.0 s、prefab 104.0 s；
  - 仍为 round55 的 2 个真实缺口（无新增、未恶化）：cc-tweaked 104.3 s（`/computercraft
    dump` → `Server cannot be null`）、streams-reflowing 102.7 s（模组授权门控未注册方块）。
- **REL 回归（全绿）**：`CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；
  `container_round2` **66/66**；`command_probe` **466/466**（`host_exit=0`）；`functional` op
  **41/41** / nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；
  `dimension_probe` **14/14**。

## 3. 边界与未覆盖（如实）
- **holder 实例不是目标对象**：`this` 只支持本类自有字段/helper；任何把 `this` 当目标
  （强转/作为参数传给目标方法/访问 `@Shadow` 字段）的 handler 被跳过（本轮 73 个混入类），
  真实语义需要 target-merged handler dispatch（把 handler 合并进目标类后再派发）。
- **`@Shadow` 字段直读限制仍在**（静态/实例均为独立 holder 副本，安全门控对 abstract 混入类
  已显式拒绝；非 abstract 混入类的既有 handler 仍按旧行为运行，未加此门控）。
- **无无参构造的 abstract 混入类仍跳过**（34 个，多为继承 `Schema` 等带参构造的 datafix
  mixin；可后续用 `Unsafe.allocateInstance` + 无 `this` 门控解锁，实测其中仅 4 个 handler 完全
  不用 `this`，收益很小）。
- **abstract 方法桩**：holder 子类对未实现的抽象成员抛 `UnsupportedOperationException`；若
  某 handler 经 helper 间接调用到它们会在运行期报错（本轮 screen/heavy 未出现，但未逐一覆盖
  全部 38 个新 mixin 的深层路径）。
- **安全分析保守**：`this` 仅用于调用本类 helper 且 helper 内使用 `this` 合法时放行；对
  `invokedynamic`/lambda 捕获 `this`、把 `this` 存局部变量再使用等模式一律拒绝（偏保守，
  不会误放行）。
- **验证口径**：screen 19/19 + 13 目标 heavy + REL 证明无回归；38 个新应用混入类的深层玩法
  行为未逐一断言（如 cca 的 chunk/entity 数据、terrablender 生物群系源、biomeswevegone 作物）。
