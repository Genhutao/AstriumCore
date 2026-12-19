# 第 70–72 轮（B4-15/16）审计：MixinExtras `@ModifyReturnValue`（含 RETURN ordinal、无参构造实例 handler 隔离）

日期：2026-12-20
基线：`e43fdb4`（B4-13/14）。本轮首次实现 MixinExtras 注入器语义：`@ModifyReturnValue`
（重型包顶层 jar 105 处、含嵌套 Fabric 更多），并在真实屏幕里把此前「只登记空应用」的多个
混入变为真实改写返回值的 hook。

## 1. B4-15：MixinExtras `@ModifyReturnValue`
- **注解**：自研 `com.mcchajian.rt.mixin.annotation.ModifyReturnValue`（`method`/`desc`/`at`/
  `remap`/`require`/`expect`）；`MixinScanner` 同时识别自研描述符与 MixinExtras 真实描述符
  `Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;`（ASM 扫描无需 MixinExtras jar 在
  类路径）。
- **`ModifyReturnValueSpec`**：handler、method+desc（refmap 重映射）、`at`（`RETURN` 默认 /
  `TAIL`）、`ordinal`（仅 RETURN）、require/expect、handlerId；`MixinInfo.modifyReturnValues()`
  与构造重载；与 `@Overwrite`/`@Unique`/`@Mutable`/其它注入器冲突检查。
- **Scanner `buildModifyReturnValue`**：单方法名/描述符；`at` 缺省或 `RETURN`/`TAIL`（其它
  选择器拒绝）；`require/expect` 校验；handler 至少 1 参、非 void 返回；基本类型首参须与返回
  类型一致、引用类型首参/返回允许 Object 或同型；后续参数留给变换期按目标实参前缀校验。
- **Transformer `applyModifyReturnValue`**：
  - `findMethods` 支持精确/`*`/`prefix*`；抽象/native、构造器、void 目标明确拒绝；
  - 校验 handler 首参匹配目标返回类型（引用允许 Object）；后续 `handlerArgs[1..]` 必须按序
    匹配目标方法实参前缀（精确类型或 Object）；MixinExtras `@Local`/`@Share`/CallbackInfo
    多参 handler 因不匹配给出清晰 `@ModifyReturnValue handler signature`（tolerant skip）；
  - 收集全部 `xRETURN`；`at=RETURN` 全部命中、`at=TAIL` 仅最后一个、`at=RETURN ordinal=N`
    仅第 N 个（0 起、按字节码出现顺序、越界不命中）；
  - `buildModifyReturnValueHook`：在 xRETURN 前把栈顶返回值溢出到新局部槽 → 构造
    `Object[]{原返回值, 目标实参前缀…}`（基本类型装箱）→
    `MixinDispatch.invokeReturnValue(id, Object[])`（复用 `invokeModifyArg` 反射/Sponge
    CallbackInfo 适配）→ unbox/CHECKCAST 回目标返回类型 → 写回临时槽并重新压栈 → 原 xRETURN；
    净栈效果不变，`MixinVerifier` 通过；
  - `require/expect` 按实际命中 return 数校验；失败记录 `modifyReturnValue skipped`。
- **`MixinRegistry`**：`ResolvedHandler.modifyReturnValue`、`PendingSpec.kind=5`、延迟
  `finishHandlers` 第 6 类 handler、`findModifyReturnValue`；`handlerKind/assignHandlerId/handlerId`
  相应扩展。
- **自测**（`MixinSelfTest` 新增 7 项断言，总计 **87 PASS**）：
  - shadow `Level.mrvProbe(int)`（`a+10`）+ handler `(int value, int a) -> value+a`（`at=RETURN`）：
    断言 handler 收到原返回值 15 与目标实参 5、改写后结果 20；
  - shadow `Level.mrvTailProbe(String)`（`null` 提前返回 `"null"`，否则 `s+"!"`）+
    handler `(String) -> "["+value+"]"`（`at=TAIL`）：断言末次 return 看到 `x!` 并改写为
    `[x!]`；早退 null 路径不触发 TAIL（结果仍 `"null"`）；
  - shadow `Level.mrvOrdinalProbe(int)`（两处 return）+ handler（`at=RETURN, ordinal=1`）：
    断言首个 return 不触发（n=5 保持 5）、第二个 return 触发（7→107）。
  - 既有 80 项断言（ModifyVariable/ModifyConstant/ModifyArg/Redirect/refmap/CIR/abstract/
    TAIL/INVOKE/RETURN ordinal/wildcard）不回归；Case 3 仍为既有 standalone 限制。

## 2. B4-16：MRV 稳健性修复（r71 暴露、r72 修复）
- **`at=@At(value="RETURN", ordinal=N)`**：真实 MixinExtras 混入（frostiful
  `PowderSnowWalkableMixin`）使用 `ordinal=1`；旧版直接拒绝导致整条混入跳过。现支持 RETURN
  ordinal（TAIL 仍拒绝 ordinal），语义与 `@Inject(RETURN, ordinal)` 一致。
- **无无参构造混入的实例 MRV handler 隔离**：MixinExtras `@ModifyReturnValue` 常把 handler
  写成实例方法（如 artifacts `tooltierupgrade.PlayerMixin#increaseBaseToolTier`、frostiful
  `AnimalEntityMixin`）。r70 把 MRV handler 纳入 `needsInstance` 后，这两个无无参构造的混入
  从「已应用」退化为整条跳过（新增 2 条 `no no-arg constructor` skip）。修复为：
  - 仅当出现实例 MRV handler 时才惰性探测 `hasNoArgConstructor(mixinClass)`；
  - 无无参构造时只跳过该条 MRV 规格并记录
    `modifyReturnValue skipped …: instance handler but mixin has no no-arg constructor`，
    混入其余静态 handler/注入点照常应用；
  - **惰性**很重要：r71 曾无条件 `getDeclaredConstructor()` 触发混入类链接/校验，使
    friendsandfoes `DataFixersMixin`（仅含未识别的 MixinExtras `@WrapOperation` handler、
    0 个已识别 handler）在类校验时因 `CopperGolemFix` 不满足 `DataFix` 而报 `VerifyError`
    并整条跳过；r72 改为仅有实例 MRV handler 才探测后，该混入恢复应用（0 改动、目标
    `class_3551` 保留）。
- 实测 r70→r72：`applied 638→641`、`skipped 280→277`、`targets 376`、`handlers 356→358`；
  r72 恢复 3 个混入应用（`tooltierupgrade.PlayerMixin`、`frostiful AnimalEntityMixin`、
  `frostiful PowderSnowWalkableMixin`），`DataFixersMixin` 不再 VerifyError；`mrv skipped`
  行 17→21（新增 2 条实例 handler 跳过 + 2 条真实注入点不可达：`AnimalEntityMixin#postInteract`
  与 `PowderSnowWalkableMixin` 的目标 `class_5635.method_32355` 在生成树中只有一个 return，
  `ordinal=1` 未命中——真实类有多个 return，属 dispatch 桩方法体边界）。

## 3. 屏幕实测（`large` 19 roots，`--require-roots`）
- **r70**（B4-15）：`large 19 32 0 659`、root-init 19/19、`loaded=95 initialized=95 failed=0`；
  `targets 376`、`handlers 327→356`（**+29 个 MRV handler 注册**）、`applied 638`、
  `skipped 280`、`inject skipped 113`、`mrv skipped 17`。
- **r72**（含 B4-16）：`large 19 32 0 656`、root-init **19/19**、
  `loaded=95 initialized=95 failed=0 jar-errors=0`；`targets 376`、`handlers 358`、
  `applied 641`、`skipped 277`、`inject skipped 113`、`mrv skipped 21`。
- **真实生效的顶层 `@ModifyReturnValue` hook（11 条；r70 已生效、r72 保持）**：
  1. farmersdelight `RecipeBookSettingsMixin#fdrf$copyCookingBook`（`method_30178`）
  2. frostiful `LivingEntityMixin#hookCreateLivingAttributes`（`method_26827`）
  3. artifacts `damageimmunity.LivingEntityMixin#isInvulnerableTo`（`method_5679`，前缀实参
     `(Z, ServerLevel, DamageSource)`）
  4. artifacts `enchantment.EnchantmentHelperMixin#increaseFishingTimeReduction`（`method_60158`）
  5. artifacts `enchantment.EnchantmentHelperMixin#increaseFishingLuckBonus`（`method_8223`）
  6. artifacts `phantomrepellent.PhantomSweepAttackGoalMixin#hissAtPhantom`（`method_6266`）
  7. artifacts `piglinloved.PiglinAiMixin#isWearingGold`（`method_63665`）
  8. artifacts `walkonpowdersnow.PowderSnowBlockMixin#canEntityWalkOnPowderSnow`（`method_32355`）
  9. artifacts `attribute.LivingEntityMixin#createLivingAttributes`（`method_26827`）
  10. artifacts `attribute.PlayerMixin#createAttributes`（`method_26956`）
  11. artifacts `item.umbrella.EntityMixin#blockRain`（`method_5778`）
  另有嵌套 Fabric 的 MRV 规格进入注册/命中统计；合计 MRV handler 注册 29→31、r72 transform
  期跳过 21 行（含 2 条实例 handler 说明 + 17 条 r70 既有注入点不可达 + 2 条 r72 新增不可达）。
- **17 条 r70 `mrv skipped`** 全部为 `injection point not found`（`matched 0 return(s)`）：
  目标方法或签名不可达（`class_12255.method_76071` 生成树无此方法；`class_9852.method_61359`、
  `class_2261.method_9558`、`class_7924` 等为 `ShadowDispatch.cannotDispatch + ATHROW` 桩，无
  xRETURN；`class_52.method_319`、`class_9271.method_63573`、fish `registerBlockEntities` 等
  同属不可派发/无返回点）。没有 handler 签名不匹配导致的 MRV 跳过（`@Local` 多参 handler 在
  活跃包中未进入已注册目标，或已被目标缺失/transform 失败先行跳过）。

## 4. 回归
### 4.1 heavy_join 全 13 目标（r70 中间验证 + r72 最终）
- **r70**（B4-15 初版）：11 个目标干净 PASS（big-globe 235.3 s、graveyard 156.4 s、fish 233.1 s、
  friends-and-foes 126.5 s、farmers-delight 113.2 s、magic-vibe 107.6 s、decocraft 139.5 s、
  roadweaver 105.6 s、roguelikedungeons 104.9 s、prefab 109.0 s，以及 artifacts 复跑）；
  `artifacts` 首轮仅 `host.clean_exit` 失败（同 r64 的 Windows 嵌套 jar 缓存清理文件锁：
  host.log 末尾 `清理嵌套 jar 缓存失败: FileSystemException ... 另一个程序正在使用此文件`，
  运行期无异常、worldsave 与 mods shutdown 已完成），单跑 `artifacts-r70b` **121.9 s PASS**；
  仅余 cc-tweaked 106.8 s（2 个命令类检查）与 streams-reflowing 105.0 s（2 个模组方块检查）
  两个既有真实缺口。
- **r72**（合并 B4-16 修复）：**11 PASS + 2 既有缺口，无抖动**：big-globe 228.1 s、
  graveyard 154.4 s、fish 220.7 s、artifacts 118.9 s、friends-and-foes 120.6 s、
  farmers-delight 105.0 s、magic-vibe 103.1 s、decocraft 120.2 s、roadweaver 100.4 s、
  roguelikedungeons 101.2 s、prefab 103.3 s；cc-tweaked 104.4 s、streams-reflowing 101.8 s
  为 round55 既有缺口（无新增、未恶化；artifacts 的 11 个 MRV hook 随进服/属性/伤害/配方书
  路径实际执行，未出现 handler 异常）。

### 4.2 REL 全量（r70 + r72，均全绿）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2`
  **66/66**；`command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** /
  nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe`
  **14/14**（r70 与 r72 两轮各自全量通过）。

## 5. 边界与未覆盖（如实）
- **`@ModifyReturnValue` 语义范围**：仅支持 `(T[, 目标方法实参前缀…]) -> T`（基本类型精确；
  引用类型允许 Object）；MixinExtras `@Local`/`@Share`/`@LocalRef` 等多参 handler 不支持
  （按签名不匹配 tolerant skip，不半应用）；`at` 仅 `RETURN`/`TAIL`（与真实 MixinExtras 常用
  形态一致），`RETURN` 可带 `ordinal`，`TAIL` 不支持 ordinal；不含 `CallbackInfo`；只改写
  `xRETURN`，对 `ATHROW` 或 `cannotDispatch + ATHROW` 桩无效；`@ModifyReturnValue` 与 `@Inject
  RETURN` hook 的先后顺序按规格注册顺序依次串联，未实现 MixinExtras/优先级排序语义。
- **无无参构造的实例 MRV handler**：只跳过该 MRV 规格，不实例化、不执行（handler 可能依赖
  目标状态或混入构造器初始化字段，v1 无目标合并状态）。
- **目标方法体边界**：`ShadowDispatch.cannotDispatch + ATHROW`（参数/返回类型不是具体生成
  shadow 类，如 String/Map/Operation/自定义接口）没有 `xRETURN`，任何 RETURN 类注入都不可达；
  这是本轮 17 条 MRV 跳过的主因。
- **不支持的其他 MixinExtras 注入器**：`@ModifyExpressionValue`（顶层 120 处）、
  `@WrapOperation`（267 处，且 `Operation` 接口在类校验/加载期缺失导致部分混入无法加载）、
  `@ModifyReceiver`（8 处）、`@WrapWithCondition`（19 处）、`@WrapMethod`（46 处）、
  `@Local`/`@Share` 参数糖及其 `LocalRef`/`LocalBooleanRef` 等类型仍不支持；`@Pseudo` 混入
  `SeasonHooksMixin` 等旧缺口不变。
- **heavy 验证含义**：11 个 MRV hook 在 artifacts/farmersdelight/frostiful 实际世界任务
  （进入世界、属性/伤害/附魔/刷怪/雨伞/配方书读写等路径）中随 heavy 探针运行，但未为每条
  hook 单独写行为断言；行为等价性以 19/19 root-init + 13 目标 heavy + REL 全绿为准。
