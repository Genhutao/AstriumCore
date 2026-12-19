# 第 64 轮（B4-9）审计：`@Redirect` 注入点（INVOKE 调用重定向）

日期：2026-12-20
基线：`5dc33eb`（B4-8 `@ModifyArg`）。上一轮后仍有 **40 个 mixin 因 `@Redirect` 整条跳过**
（重型包 43 条 `@Redirect` 注解、全部 handler 形如「receiver（实例调用）+ 被调用实参 →
被调用返回类型」）。本轮复用 B4-8 的实参溢出/回放机制实现 `@Redirect`：移除匹配调用指令，
改为调用 handler 并把其返回值作为原调用的结果。

## 1. 实现
- **`MixinInfo.RedirectSpec`**（新）：handlerName/Desc、methodName/Desc、atTarget、ordinal、
  require/expect、handlerId；`MixinInfo` 增加 `redirects()` 与带 `redirects` 的构造重载。
- **`MixinScanner`**：
  - 识别自研与 Sponge `@Redirect`（不再作为 unsupported 拒绝）；
  - `buildRedirect`：解析 `method`/`desc`（含 refmap `remapMethod`）、
    `at = @At(value="INVOKE", target=...)`（含 refmap `remapAtTarget`、ordinal；
    非 INVOKE/缺 target 明确拒绝）、`require`/`expect`；
  - 与 `@Overwrite`/`@Unique`/`@Mutable` 的冲突检查同步覆盖 `@Redirect`。
- **`MixinTransformer.applyRedirect`**：
  - 复用 `parseAtTarget`/`findInvokePoints` 定位匹配调用（与 `@Inject(INVOKE)` 相同）；
    `ordinal` -1=全部、>=0 第 N 个；`require`/`expect` 语义一致；
  - `buildRedirectHook` 校验并生成替换代码：
    1. handler 形参数 = 被调用 receiver（仅非静态调用）+ 全部调用实参（每个参数允许精确类型或
       `Object`；静态调用无 receiver）；返回类型 = 被调用返回类型或 `Object`；void 调用要求
       void handler（或 `Object`）；不匹配抛 `UnsupportedMixinFeatureException`（tolerant
       `redirect skipped`，绝不半应用）；
    2. 分配局部变量槽并把栈顶 `[receiver?, arg0..argN-1]` 逆序溢出（receiver `ASTORE`，实参
       按大小/`loadOpcode`/`storeOpcode`）；
    3. 按 handler 形参顺序构造 `Object[]`（receiver 引用原样；实参基本类型装箱）；
    4. `MixinDispatch.invokeRedirect(id, Object[]) -> Object`；
    5. 结果按原调用返回类型 unbox / `CHECKCAST` 压栈（void 调用 `POP`）；
    6. **原 `MethodInsnNode` 被移除**（被重定向方法体不执行，实参求值副作用保留在溢出前）；
  - 同一调用点被同 mixin 两个 `@Redirect` 命中、`<init>` 目标方法、抽象/native 目标明确跳过。
- **`MixinDispatch.invokeRedirect`**：复用 `invokeModifyArg` 的 Sponge CallbackInfo 适配与反射
  调用，返回 handler 结果（void 为 null）。
- **`MixinRegistry`**：`ResolvedHandler` 增加 `redirect`；`PendingSpec.kind` 增加 3=@Redirect；
  注册/延迟 `finishHandlers` 支持第四种类型；`findRedirect` 辅助。
- **自研 `@Redirect` 注解**：新增 `desc()`/`require()`/`expect()` 成员。
- **`MixinSelfTest`**：新增 shadow `Level.redirectProbe`（调用 `originalStatic(x)`）、
  `redirectInstanceProbe`（调用 `instanceMethod(x, 2)`）、`originalStatic(int)`、
  `instanceMethod(int,int)` 与 `MixinRedirect`（2 条 @Redirect）：
  - 静态调用 handler `(int x) -> x * 10`：断言收到实参 4、`originalStatic` 方法体不执行、
    调用者结果 40；
  - 实例调用 handler `(Object self, int a, int b) -> a + b + 1`：断言 receiver 非空、
    收到 a=5/b=2、`instanceMethod` 方法体不执行、结果 8；
  - 6 项断言 PASS；既有 ModifyArg 6、refmap 5、abstract 3、CIR 9、参数化 5、TAIL 4、INVOKE 3
    全不回归。负例 `MixinBadRedirect`（`@At("RETURN")`）改为验证扫描期拒绝
    `only @At("INVOKE") is implemented for @Redirect`（Case 4，受 Case 3 既有 standalone
    harness error 阻断，未在主流程执行）。

## 2. 实测
- **`MixinSelfTest`**：6 项 Redirect 断言 + 既有全部 PASS；Case 3 仍为 standalone 既有
  harness 限制（缺 `compile-real` 源目录 / 无 shadow natives）。
- **严格屏幕（`large` 19 roots，`--require-roots`）**：
  - `large 19 32 0 651`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`；
  - `mixin-targets` **351 → 366（+15 目标类）**；`[mod] mixin handlers` **278 → 310（+32）**；
    已应用 mixin **591 → 615（+24）**；`mixin skipped` **321 → 297（-24）**；
  - 24 个原 `@Redirect` 跳过混入应用：biomesoplenty `MixinEntity`；bigglobe
    `ChorusPlantFeature_AllowPlacementOnOtherTypesOfEndStones`、
    `IglooGeneratorPiece_DontMoveInBigGlobeWorlds`、`Items_PlaceableFlint`/`PlaceableSticks`；
    architectury `MixinBaseSpawner`/`MixinNaturalSpawner`；ohthetreesyoullgrow
    `MixinRegionFileStorage`；Fabric `BiomeSourceMixin`、`ChunkSectionBlockStateCounterMixin`、
    `LevelChunkSectionMixin`、`HashCacheMixin`、`WorldDimensionsMixin`、`LevelChunkMixin`、
    `BrewingStandBlockEntityMixin`、`EnchantCommandMixin`、`EnchantRandomlyFunctionMixin`、
    `EnchantmentHelperMixin`、`DebugConfigCommandMixin`、
    `VillagerTradesEmeraldsForVillagerTypeItemMixin`、`BootstrapMixin`、
    `SerializableChunkDataMixin`、`LanguageMixin`、`SimpleContainerMixin`；
  - `redirect skipped=27`：**26 条注入点未找到**（目标方法体为生成树 dispatch 桩或版本差异，
    调用指令不存在；含 bigglobe 2 个 `<clinit>` 的 `Items_*`）、**1 条 `<init>` 目标方法**
    被明确拒绝（`VillagerTradesEmeraldsForVillagerTypeItemMixin`）；**0 条 handler 签名不匹配**
    ——本包 43 条 `@Redirect` 的 receiver+args/return 形态全部符合 v1 支持面；
  - `inject skipped` 104 → 108（新应用混入中 4 条 @Inject 未找到注入点，tolerant）。
- **heavy_join 全 13 目标（r64）**：见 §3。
- **REL 回归（全绿）**：见 §4。

## 3. heavy_join 结果（r64，全 13 目标）
- PASS（10）：big-globe 228.0 s、graveyard 155.3 s、fish 222.8 s、friends-and-foes 122.8 s、
  farmers-delight 105.0 s、magic-vibe 103.5 s、decocraft 125.8 s、roadweaver 102.5 s、
  roguelikedungeons 102.2 s、prefab 103.9 s；
- `artifacts` 首轮 `host.clean_exit` 失败：`exit_code=1, killed_by_probe=True`，host.log 末尾
  为 `清理嵌套 jar 缓存失败: FileSystemException ... 另一个程序正在使用此文件`（Windows
  嵌套 jar 临时文件锁导致退出 >5 s 被探针终止；与 r51 同类已知基础设施抖动，运行期无异常、
  worldsave/停服流程已走到 mods shutdown）；单独重跑 `artifacts-r64b` **PASS**（119.5 s，
  0 失败）；
- 仍仅 round55 的 2 个真实缺口（无新增、未恶化）：cc-tweaked 105.4 s（`content.
  command_expectations_met` / `mod_commands_usable`：`/computercraft dump` 仍
  `Server cannot be null`）、streams-reflowing 102.9 s（`content.mod_blocks_visible` /
  `mod_blocks_recognized`：模组授权门控未注册方块）。

## 4. REL 回归结果（全绿）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2` **66/66**；
  `command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** / nonop **32/32**；
  `harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe` **14/14**。

## 5. 边界与未覆盖（如实）
- **仅 `@At("INVOKE")` 方法调用**：`@Redirect` 的 `FIELD`/常量/`NEW` 选择器未实现；
  `@At("FIELD")` 等在扫描期按既有 `@At` 白名单拒绝；`shift`/`args`/`slice` 仍拒绝。
- **handler 无 CallbackInfo/CIR**：v1 只支持「receiver + 实参 → 返回类型」精确形态（允许
  逐参数 `Object` 装箱/宽化与 `Object` 返回，注入端 cast/unbox）。本包未出现 CI/CIR 形态的
  `@Redirect`；带 CIR/CI 的 handler 会按参数个数/类型不匹配 tolerant skip。
- **receiver 类型精确匹配 owner 或 `Object`**：不做子类/接口协变（例如目标 owner 为子类而
  handler 声明父类会被跳过）；本包 24 个应用混入未出现该情况。
- **`<init>` 目标方法/`<init>` 调用点拒绝**：`<init>` 目标方法按 `checkInjectableRedirect`
  跳过（1 条）；`<clinit>` 目标方法允许（2 条 bigglobe 因找不到调用点跳过）。
- **`ordinal` 仅对 INVOKE 生效**；同一点多 `@Redirect` 冲突明确报错；多目标 method 数组仍
  不支持（`@Redirect.method` 报错，本包 4 条）。
- **生成树 dispatch 桩**：方法体为 `cannotDispatch + ATHROW` 时无调用指令，`@Redirect`/
  `@ModifyArg`/`@Inject(INVOKE)` 均找不到注入点（本轮 26 条 `@Redirect` 跳过的主因）。
- **验证口径**：screen 19/19 + 13 目标 heavy + REL 证明无回归；24 个新应用混入的重定向行为
  （Fabric 注册表/附魔/配方/语言/Bootstrap、architectury 刷怪、bigglobe 世界生成物品等）未
  逐一世界内断言，仅以加载/初始化/进服/世界命令回归为准。
