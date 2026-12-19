# 第 65–67 轮（B4-10/11/12）审计：`@ModifyVariable` 类型选参、`@Pseudo`、实例 `@Mutable`、`@ModifyConstant`

日期：2026-12-20
基线：`7c5478f`（B4-9 `@Redirect`）。本轮处理剩余的 4 类 Sponge Mixin 注解缺口：

| 轮次 | 能力 | 屏幕变化（`large` 19 roots） |
| --- | --- | --- |
| r65 / B4-10 | `@ModifyVariable` 无 `index` 自动按 handler 参数类型选参 + `ordinal` + `argsOnly` | +3 混入应用、+4 handler、+1 目标类 |
| r66 / B4-11 | 接受 `@Pseudo`；`@Mutable` 实例 accessor setter | +13 混入应用（8 accessor + 5 pseudo）、+4 handler、+4 目标类 |
| r67 / B4-12 | `@ModifyConstant`（int/long/float/double/String/Class 常量替换 + 目标实参前缀） | +3 混入登记/应用（其 4 个常量点均落在 dispatch 桩 → 4 条 modifyConstant skipped）、+4 handler、+3 目标类 |

当前严格屏幕（r67）：`large 19 32 0 651`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`；
`mixin-targets 366 → 374`、`mixin handlers 310 → 322`、应用行 609 → 628（+19）、
`mixin skipped` 行 298 → 283（-15）。

## 1. B4-10：`@ModifyVariable` 自动/ordinal 选参
- **`MixinInfo.ModifyVariableSpec`**：新增 `ordinal`、`argsOnly`（`index=-1` 表示自动选择）。
- **`MixinScanner`**：不再要求显式 `index`；`print=true` 仍拒绝；`ordinal < -1` 报错；
  显式 `index` 与 `ordinal` 同用按歧义拒绝；`argsOnly` 在 HEAD 语义等价于「只在目标方法参数中选」
  （HEAD 时已初始化的局部变量只有参数），接受并记录。`validateModifyVariableHandler` 仍要求
  恰好 1 个值参数、非 void 返回（多参 handler 属 MixinExtras `@Local`，明确拒绝）。
- **`MixinTransformer.resolveModifyVariableTarget`**：
  - `index >= 0`：沿用显式槽位（非静态 `index=0` 即 `this` 仍拒绝）；
  - `index < 0`：按 handler 首参类型扫描目标方法参数槽（先精确描述符匹配；无精确匹配时对引用
    类型做双向 `isAssignableFrom`，排除 `Object` 以免匹配所有引用参数）；`ordinal >= 0` 取第 N
    个同类型候选（0 起），`ordinal=-1` 仅唯一候选接受；0 候选/多候选均给出明确 `MixinException`
    （tolerant 跳过，不半应用）；
  - `buildModifyVariableHook` 改为使用解析出的实际槽位。
- 实测：`MixinSelfTest` 新增 2 个场景、6 项断言 PASS：
  - 自动选参：shadow `autoVarProbe(int a, String tag, double scale)` + handler
    `(double scale) -> scale*2`，断言 handler 收到 2.5、方法体看到 scale=5.0、结果 15.0；
  - `ordinal=1`：shadow `ordinalVarProbe(int first, int second)` + handler `(int second) -> second+100`，
    断言只改第二个参数（first=4 second=105）、结果 109。
- 屏幕 r65（相对 r64）：应用 +3：graveyard `LevelStorageMixin`、architectury `MixinEntity`
  （`modifyLevelCallback_setLevelCallback(class_5569)`，ordinal=0/argsOnly）、Fabric
  `BundlePacketMixin`（目标构造器 `<init>(Iterable)`，HEAD 静态 handler）。Fabric datagen 4 个
  `*RecipeBuilderMixin`、farmersdelight `LivingEntityMixin`、streams `EntityFlowMixin` 仍是
  `@ModifyVariable handler signature` 拒绝——经字节码核对均为 MixinExtras 多参（`@Local`）handler。

## 2. B4-11：`@Pseudo` 与实例 `@Mutable` accessor
- **`@Pseudo`**：`MixinScanner` 在类级注解中接受并忽略 `@Pseudo`（目标可选语义由既有
  target-missing tolerant skip 承担）。r66 解锁 5 个混入：roadweaver
  `TreeFromStructureNBTFeatureMixin`/`RTFTemplateFeatureMixin`/`RTFBushFeatureMixin`、graveyard
  `MoonriseEntityChunkMixin`、modernerbeta `SurfaceRuleManagerMixin`。其余 2 个 `@Pseudo`
  混入暴露了别的缺口：`SeasonHooksMixin` → `cannot scan mixin class`（类引用缺失注解，
  见 §5），`LevelUtilsMixin` → `@Inject.at.ordinal`（非 INVOKE 的 ordinal 选择器，未实现）。
- **实例 `@Mutable` accessor setter**：
  - `MixinScanner` 放宽 `@Mutable` 校验为「accessor setter（1 参 void）」，静态/实例均可；
  - `AccessorSupport.resolve`：实例 setter 直接使用 shadow 类公开实例字段；若字段为 `final`
    则按真实 Mixin 语义清除 `ACC_FINAL`（`@Mutable` 语义）；静态 `@Mutable` setter 仍要求生成
    的 `setField_*` slot 镜像（未变）；`bodyFor` 仅静态 `@Mutable` 走镜像发布，实例只发 `putfield`。
  - 解锁 8 个 accessor 接口混入：terrablender `MultiNoiseBiomeSourceAccess`、Fabric
    `ItemAccessor`（ItemStack components）、`MappedRegistryTagSet2Accessor`、repurposedstructures
    `MerchantOfferAccessor`/`JigsawJunctionAccessor`/`PoolElementStructurePieceAccessor`/
    `StructurePoolAccessor`、friendsandfoes `StructurePoolAccessor`。
- 证据：r66 `root-init 19/19`、`failed=0`；8 个 accessor 混入 + 5 个 `@Pseudo` 混入均登记并应用，
  `mixin skipped` 行 295 → 286（-9），目标类 367 → 371（+4），handler 314 → 318（+4）。

## 3. B4-12：`@ModifyConstant`
- 新增自研注解 `@ModifyConstant`（`method`/`desc`/`constant`/`at`/`ordinal`/`require`/`expect`）
  与 `@Constant`（`intValue/longValue/floatValue/doubleValue/stringValue/classValue`）。
- **`MixinScanner.buildModifyConstant`**：方法名/描述符走 refmap；常量六选一（多选/空/`nullValue`
  拒绝）；`at` 缺省或 `HEAD`（其他选择器拒绝）；`ordinal >= -1`；handler 首参类型必须匹配常量
  类型（引用常量可为 `Object`），返回类型匹配常量类型或 `Object`；`require`/`expect` 校验。
- **`MixinInfo.ModifyConstantSpec`** + 列表/构造重载；**`MixinDispatch.invokeConstant`** 复用
  `invokeModifyArg` 的反射与 Sponge CallbackInfo 适配。
- **`MixinTransformer.applyModifyConstant`**：
  - 扫描方法内匹配常量指令：int（`ICONST_M1..ICONST_5`/`BIPUSH`/`SIPUSH`/`LDC Integer`）、
    long（`LCONST_0/1`/`LDC Long`）、float（`FCONST_0..2`/`LDC Float`）、double
    （`DCONST_0/1`/`LDC Double`）、String（`LDC String`）、Class（`LDC Type`）；
  - `ordinal` -1=全部替换、>=0=第 N 个；`require`/`expect` 语义与其它注入点一致；抽象/native
    目标拒绝；tolerant note `modifyConstant skipped`；
  - handler 形参 = `[常量值, 目标方法实参前缀..., 可选 CallbackInfo]`（前缀逐类型精确或
    `Object`；CallbackInfo 支持自研与 Sponge 类型）；
  - 原位替换常量指令为 `LDC id; Object[] {boxed constant, boxed prefix args..., [ci]};
    INVOKESTATIC MixinDispatch.invokeConstant; unbox/CHECKCAST`，净栈效果与原常量一致；
    支持 `<init>`/`<clinit>` 目标（不触碰未初始化 `this`）。
- **`MixinRegistry`**：`ResolvedHandler.modifyConstant`、`PendingSpec.kind=4`、延迟
  `finishHandlers` 第 5 类 handler；`findModifyConstant`。
- 自测：shadow `constantProbe(int a)`（`a * 3`）+ `constantDoubleProbe(double d)`（`d + 1.5`）；
  - `@ModifyConstant(intValue=3)` handler `(int value, int a) -> value + 10`：断言 handler 收到
    常量 3 与目标实参 a=4、方法体变为 `a*13`（v=52）、结果 52（6 项断言中的 3 项）；
  - `@ModifyConstant(doubleValue=1.5)` handler `(double value) -> value*2`：断言收到 1.5、
    方法体变为 `d+3.0`（v=5.0）、结果 5.0（另 3 项）。
  - 6 项新增断言 PASS；既有 ModifyVariable 自动/ordinal、ModifyArg、Redirect、refmap、CIR、
    TAIL、INVOKE 等断言不回归（Case 3 仍为既有 standalone 限制）。
- 屏幕 r67：`root-init 19/19`、`failed=0`；bigglobe 3 个 `@ModifyConstant` 混入（EndCity、
  EnderDragonFight、WoodlandMansion）由「扫到注解即整条跳过」变为「登记并应用（+3 目标类、
  +4 handler）」，但其 **4 个常量注入点全部 `modifyConstant skipped: injection point not found`**
  ——目标方法（`method_38676`/`method_12519`）在当前生成树中是 C++ dispatch 桩，方法体没有
  常量指令；`VillagerEntityMixin` 从注解跳过变为 `no no-arg constructor`（该 mixin 为
  abstract、构造器匹配目标类、handler 为实例方法且依赖目标状态，见 §5）。因此本包内
  `@ModifyConstant` 暂无「真正替换到运行期常量」的模组样例，机制由自测与诊断日志验证。

## 4. 回归
### 4.1 heavy_join 全 13 目标（r67）
- PASS（11）：big-globe 229.6 s、graveyard 156.5 s、fish 224.6 s、artifacts 121.2 s、
  friends-and-foes 122.9 s、farmers-delight 107.3 s、magic-vibe 104.1 s、decocraft 126.4 s、
  roadweaver 102.8 s、roguelikedungeons 102.2 s、prefab 106.6 s（本轮无 artifacts clean_exit
  抖动）；
- 仍仅 round55 的 2 个真实缺口（无新增、未恶化）：cc-tweaked 106.1 s（
  `content.command_expectations_met` / `mod_commands_usable`）、streams-reflowing 103.9 s
  （`content.mod_blocks_visible` / `mod_blocks_recognized`）。

### 4.2 REL 全量（r67）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2`
  **66/66**；`command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** /
  nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe`
  **14/14**。

## 5. 边界与未覆盖（如实）
- **@ModifyVariable**：自动选参仅在 `at = HEAD` 生效（与既有 head-only 一致）；`ordinal`
  在 HEAD 时对「参数类型候选」计数；`argsOnly=false` 在 HEAD 与 true 等价（此时无其它已初始化
  局部变量）；多参 handler（MixinExtras `@Local`，6 个混入）仍拒绝；若 handler 首参为 `Object`
  不参与自动匹配（要求显式 index/ordinal）；long/double 选参走 `getSize()` 槽位但自测只覆盖
  double。
- **@Pseudo**：仅接受注解；目标类缺失仍 tolerant skip（不产生额外检查）；`@Pseudo` 混入中
  `SeasonHooksMixin`（`cannot scan`，缺依赖注解类）与 `LevelUtilsMixin`（`@Inject.at.ordinal`）
  仍跳过；`@Pseudo` 的「目标可选、不报 require 失败」语义未单独实现（v1 tolerant 默认已不致命）。
- **@Mutable**：实例 setter 直接写 shadow 类字段；仅静态 `@Mutable` 字段需要生成 slot 镜像；
  实例字段为 final 时清除目标 ClassNode 的 `ACC_FINAL`（JVM 与真实 Mixin 一致）；实例 @Mutable
  字段与 C++ 侧 slot 镜像不同步的问题在静态路径已有，本包 8 个 accessor 目标字段均为公开非
  final 实例字段，屏幕 19/19 未见异常；未新增 accessor 自测（依赖界面/世界行为，仅屏幕与
  heavy 回归覆盖）。
- **@ModifyConstant**：仅支持常量指令匹配（不匹配字段/局部/`null`/`condy`/`invokedynamic`
  常量）；`at` 仅 HEAD/缺省；`shift`/`slice` 不支持；`ordinal` 在方法内匹配常量序列上计数；
  常量替换后若后续字节码依赖 `LDC` 折叠（例如 `tableswitch` 的 key 或常量表达式）可能改变
  帧/语义，本包未出现；bigglobe 3 混入的 4 个注入点因 dispatch 桩不可达，`VillagerEntityMixin`
  因无无参构造且依赖目标状态仍跳过。
- **无无参构造 abstract 混入（45 个）**：本轮仍未处理；这是剩余最大类别之一（另见 abstract
  `this`/@Shadow 门控 75）。`@ModifyConstant` 的 bigglobe 目标需等「生成树真实方法体 / target-
  merged dispatch」才能生效。
