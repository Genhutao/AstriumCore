# 第 79 轮（B4-23）：MixinExtras `@Local` / 隐式目标实参捕获（`@ModifyArg` / `@ModifyVariable`）

基线：`ca4ef40`（B4-22，全部已支持注入器 target-merged 直接派发）。本轮目标：实现真实模组高频使用的
MixinExtras sugar 参数捕获，让长期卡在 `@ModifyArg handler signature` / `@ModifyVariable handler
signature` 的模组 handler 真正进入扫描、注册、变换与运行期派发；对可复制且使用目标 `this` 的
handler 同时走 B4-22 的 target-merged 直接调用；无法解析的捕获保持 per-spec tolerant skip，不猜值。

## 1. 审计发现（r78 全量屏幕基线）

`build/heavy-pack/screen-jhqdn0s4/large/screen.log`（applied 720+9、skipped 189）：

- 16 个混入仅因 handler 多参数签名被 **整个跳过**：
  - **10 个 `@ModifyArg handler signature`**：`farmersdelight V3818_3Mixin`、
    `computercraft DataFixersMixin`、`fabric MobMixin`、`ReloadableServerResourcesMixin`、
    `SimpleReloadInstanceMixin`、`AxeItemMixin`、`ItemStackMixin`、`TagsProviderMixin`、
    `bigglobe PlayerManager_InitializeSpawnPoint`、`crittersandcompanions LeashableMixin`；
  - **6 个 `@ModifyVariable handler signature`**：`farmersdelight LivingEntityMixin`、
    `streams-reflowing EntityFlowMixin`、`fabric AllCraftingRecipeJsonBuildersMixin`、
    `SpecialRecipeBuilderMixin`、`SmithingTransformRecipeBuilderMixin`、
    `SmithingTrimRecipeBuilderMixin`。
- 这些 handler 的额外参数是 MixinExtras sugar：`@ModifyArg` 用 `@Local(argsOnly=true)` 捕获目标方法
  实参（如 AxeItem 的 `class_2680`、MobMixin 的 `class_10179`、Leashable 的 `class_1297`+
  `class_1935`、Reloadable 的 `class_9304`、`class_7699`、`class_3300`、`class_9383$class_9842`、
  `Local{}` this）；`@ModifyVariable(argsOnly=true)` 用**无注解额外参数**隐式捕获目标实参
  （farmers `LivingEntityMixin` 的 `ServerLevel`/`DamageSource`、recipe builders 的
  `RecipeBuilder`/`RecipeKey`、EntityFlow 的 `class_10179`）。
- 另：`ItemStackMixin` 还需 `@Share/LocalRef`（本轮仍明确不支持）；`MobMixin`/`AxeItemMixin`
  等 concrete no-arg 混入 handler 使用 `(Target)this`，B4-22 已能将其标 direct-only。

## 2. 实现

### 2.1 `MixinInfo`：`SugarCapture` 模型

- 新增 `SugarCapture(handlerIndex, kind, argsOnly, index, ordinal)`：
  - `kind = LOCAL`（显式 `@Local`）、`IMPLICIT`（`@ModifyVariable` 额外无注解参数）；
  - `argsOnly`：只搜索目标方法实参；`false` 额外允许 `this`（如 `@Local` 实例捕获）；
  - `index`/`ordinal`：`@Local(index=...)` 目标局部槽 / `@Local(ordinal=N)` 同类型第 N 个。
- `ModifyArgSpec`、`ModifyVariableSpec` 增加 `List<SugarCapture> captures()`，`toString` 展示；旧构造
  调用全部更新。

### 2.2 `MixinScanner`：参数注解解析与新 handler 形状

- `MethodVisitor` 覆写 `visitParameterAnnotation`，保留每个 handler 形参的注解节点。
- 新增常量 `EXTRAS_LOCAL`、`EXTRAS_SHARE`、`EXTRAS_REF_PACKAGE`。
- `@ModifyArg` 形状：
  - 遍历 handler 参数：`CallbackInfo` 记回调；`@Local(...)` 记 `LOCAL` 捕获；`@Share` 或
    `com/llamalad7/mixinextras/sugar/ref/*` 类型明确抛 `@Share/LocalRef not implemented`；
    其余为 value 参数（必须恰好 1 个，多 value 报签名错误）；支持 value 在任意位置、捕获与
    CI 任意穿插；
  - `CallbackInfoReturnable` 仍拒绝。
- `@ModifyVariable` 形状：
  - 第 0 参必须为 value；后续 `CallbackInfo` 可选一个；`@Local` 显式捕获；`@Share`/LocalRef
    明确拒绝；**无注解额外参数**（`argsOnly=true/false` 皆可）记为 `IMPLICIT` 捕获（HEAD 注入点
    下局部变量只可能是目标实参/this，解析在变换期按目标签名完成，失败 tolerant skip）；
  - 仍要求非 void 返回。
- `@ModifyArg` 额外无注解参数不再被静默当作 value，而是报错提示需要 `@Local`（避免猜错语义）。

### 2.3 `MixinTransformer`：捕获解析与派发

- 新增 `CapturedValue{slot,type,isThis}` 与 `resolveSugarCaptures(...)`：
  - 候选：目标方法实参（按描述符局部槽，实例方法从 1 起）+ 非 static 时的 `this`（槽 0，类型为
    目标类）；
  - 逐捕获按 handler 形参顺序解析：`argsOnly=true` 仅实参；`false` 追加 `this`；`index>=0`
    只接受目标槽等于 index；`ordinal` 取同类型第 N 个；先精确描述符匹配，再对非 Object 引用类型用
    既有 assignability 检查；Object 捕获仅在指定 `index` 时接受；已用槽不复用；
  - 无法解析抛 `UnsupportedMixinFeatureException("@ModifyArg/@ModifyVariable sugar capture")`，由
    apply 的 per-spec tolerant catch 记 `modifyArg skipped` / 注入跳过，不猜参数。
- `@ModifyArg`：
  - handler 角色改为 `value` + `captures` + 可选 `CallbackInfo`；移除“最多 2 参”限制；
  - direct 分支：`ALOAD0 + value + 捕获值(实参槽/this) + 回调 → INVOKEVIRTUAL copiedHandler`，
    返回值转换后写回溢出实参槽并回放原调用链；
  - 非 direct 分支：`Object[]` 按角色装入 value/捕获/回调（原始类型装箱）→ `invokeModifyArg`；
- `@ModifyVariable`：
  - direct 分支（含多参/捕获）：`ALOAD0 + value + 捕获值(实参槽/this) + 回调 → INVOKEVIRTUAL`，
    结果转换回写局部槽；
  - 非 direct：仅单值无捕获继续走轻量 `modify(id,value)`；带捕获/CI 时构建 `Object[]`（value/
    捕获/回调）→ `invokeModifyArg`，拆箱/转换回写；HEAD 处 `emitCallbackInfo` 先建对象再按位置压栈。
- 既有 `@ModifyArg` 要求值类型/返回类型精确或 Object、`@ModifyVariable` 参数值类型 assignability
  校验保持不变。

### 2.4 自测

新增 `MixinLevelSugar`（static 间接派发）与在 `MixinLevelDirectAll` 中增加 direct 捕获 handler，
覆盖四种路径：

| 路径 | 用例 | 结果 |
| --- | --- | --- |
| direct `@ModifyArg` + `@Local(argsOnly=true)` + `this` target | `directSugarArgProbe("abc",5)`，value `5+3=8`，helper `+1` | **9**；`argcap_this=true` |
| indirect `@ModifyArg` + `@Local(argsOnly=true)`（static holder 反射） | `directSugarArgProbe2("xyz",5)`，value `5+3=8`，helper `+1` | **9** |
| direct `@ModifyVariable` + 隐式实参捕获 + `this` target | `directSugarVarProbe2(5,"abc")`，value `5+3=8`，body `+5` | **13**；`varcap_this=true` |
| indirect `@ModifyVariable` + 隐式实参捕获（static holder 反射） | `directSugarVarProbe(5,"abcd")`，value `5+4=9`，body `+5` | **14** |

`MixinLevelSugar` 的隐式/局部捕获注解类由 `com/llamalad7/mixinextras/sugar/Local.java` 测试夹具
提供（不打包进混入 jar）。`MixinDispatch.registeredCount()==2`（仅两个 static 间接 handler；
direct-only 不注册 dispatch）。

## 3. 验证

### 3.1 自测

- `build/tmp/lead15/mixinself-r79f.log`：**PASS 128 / FAIL 0**（standalone；末尾仍是 Case 3 需要
  native `ShadowMemory` 池的既有 harness error）。既有 122 断言全部保持，新增 6 条捕获断言全 PASS。

### 3.2 全量重型屏幕

- 目录：`build/heavy-pack/screen-u2vjm51_/large/`；`screen-r79-full.log`
- 摘要：`large 19 32 0 651`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=415`；`strict root-init=19/19`；峰值 RSS **651 MiB**（r78 640 MiB，
  仍低于 1 GiB）。big-globe 单根预跑：`applied 286→294、skipped 89→81、targets 210→220`，
  `39/39 initialized`，RSS 324 MiB。
- 与 r78（`screen-jhqdn0s4`，applied 720+9、skipped 189、targets 405）对比：
  - applied：720 → **732**（+own-target 9，共 741 条）；skipped：191 → **177**；**lost = 0**；
    **newly skipped = 0**；`mixin-targets` 405 → **415**；`mixin handler skipped` 0；
  - 12 个新应用混入（全部来自 r78 的 handler 签名跳过桶）：
    `LeashableMixin`、`EntityFlowMixin`、`AxeItemMixin`、`TagsProviderMixin`、
    `AllCraftingRecipeJsonBuildersMixin`、`SmithingTransformRecipeBuilderMixin`、
    `SmithingTrimRecipeBuilderMixin`、`SpecialRecipeBuilderMixin`、`MobMixin`、
    `ReloadableServerResourcesMixin`、`farmersdelight V3818_3Mixin`、
    `farmersdelight LivingEntityMixin`。
  - 签名跳过桶对账：r78 的 16 个 handler-signature 跳过 → **12 个应用**；其余 4 个进入更深阻塞：
    `computercraft DataFixersMixin`（现到类加载 `VerifyError: Bad type on operand stack`，仍跳过）、
    `SimpleReloadInstanceMixin`（现到 `@At("LOAD")`，仍跳过）、
    `ItemStackMixin`（现到 `@Share/LocalRef` 未实现，仍跳过）、
    `PlayerManager_InitializeSpawnPoint`（现到 abstract/interface 全种类 `this` 门控，仍跳过）。
  - 新应用混入的实际生效注入点（其余 5 个仅注册/变换、点未找到，绝不冒充生效）：
    - **直接生效（13 个 handler / 7 个混入）**：
      - `LeashableMixin`：class_9817 上 2 个 `@Inject` 生效（另 1 个 `cac$preventMixedKnotAttachment`
        因 direct dispatch unavailable 跳过；2 个 `@ModifyArg` 点未找到）；
      - `EntityFlowMixin`：class_1297 上 1 个 `@ModifyVariable` 生效（1 个 Inject + 1 个 MRV 因
        expect mismatch 跳过）；
      - `farmersdelight LivingEntityMixin`：class_1309 上 **2 个 `@ModifyVariable` 生效**（concrete
        no-arg + 目标 this → direct-only，隐式捕获 ServerLevel/DamageSource）；
      - datagen 4 个 builder 混入：`AllCrafting` 5 个目标类、`SmithingTransform`、`SmithingTrim`、
        `SpecialRecipeBuilder` 各 1 个 `@ModifyVariable` 生效（共 8 个目标；仅在 datagen 路径使用）；
    - **已应用但 0 生效点（5 个，点未找到/构造器跳过）**：`AxeItemMixin`（1 ModifyArg 未找到）、
      `MobMixin`（1 ModifyArg 未找到）、`ReloadableServerResourcesMixin`（1 ModifyArg 未找到）、
      `TagsProviderMixin`（1 Inject 构造器 + 2 ModifyArg 未找到）、`V3818_3Mixin`（1 ModifyArg 未找到）。
      这些混入的 `onInitialize`/注册路径现在真实加载；注入点待 shadow 目标方法体覆盖后再生效。
  - 无 `cannot resolve capture`；无 `ClassCastException`/`ClassFormatError`/重复方法；`VerifyError` 3→4
    仅因 `computercraft DataFixersMixin` 从“签名跳过”推进到“类加载 VerifyError”；无其他新错误。
  - `@ModifyArg`/`@ModifyVariable` handler-signature 跳过桶由 16 清零；剩余 MappedRegistry/
    FriendlyByteBuf 仍是多目标方法（`method=` 数组）既有边界。

### 3.3 真实进服（13 根，`join-r79-final.log`）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`，**11 个干净 PASS**：big-globe 227.8 s、fish-of-thieves 220.8 s、
  the-graveyard-fabric 154.3 s、friends-and-foes 121.8 s、decocraft 120.2 s、artifacts 118.4 s、
  farmers-delight 105.2 s、prefab 104.1 s、magic-vibe 103.1 s、roadweaver 101.5 s、
  roguelikedungeons 100.2 s，`failed_checks=[]`；
- `cc-tweaked` 104.0 s、`streams-reflowing` 102.6 s 仍为既有 round55 缺口（失败项与 r77/r78
  一致：cc `command_expectations_met/mod_commands_usable`；streams `mod_blocks_visible/
  mod_blocks_recognized`）；
- 新 sugar 混入在真实进服 host 日志中确认加载/变换：
  - `farmers-delight-refabricated/host.log`：`vectorwing...LivingEntityMixin -> class_1309
    (0 @Inject, 2 @ModifyVariable)`，`transform class_1309 <- ...(modifyVariable=2)`（concrete
    no-arg + 目标 this direct-only + 隐式捕获 ServerLevel/DamageSource）；farmers 进服/世界观/
    命令/停服零失败；
  - `streams-reflowing/host.log`：`EntityFlowMixin -> class_1297 (1 @Inject, 1 @ModifyVariable)`，
    `1 @ModifyVariable` 生效（1 Inject + 1 MRV expect mismatch 跳过）；
  - `crittersandcompanions LeashableMixin`（class_9817）不在 13 个 heavy join 根闭包内，本轮
    仅由全量屏幕验证（2 Inject 生效、1 direct unavailable、2 ModifyArg 未找到）；
- 13 个目标 `host.log` 模式扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  ClassFormatError|NoClassDefFoundError|mcchajian$direct|Duplicate method|direct dispatch
  unavailable|cannot resolve capture`，排除已知 `skipped`/`mixin config` 行）：**0 命中**。
  耗时与 r78 同目标在 ±2 s 内（graveyard +0.5 s、decocraft 持平、big-globe +0.1 s）。

### 3.4 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（1586 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r78 一致；日志在 `build/tmp/lead15/rel-r79-*.log` 与 `build/rel-r79/`。

## 4. 残余边界（如实）

- `@Share`/`LocalRef` 未实现（`ItemStackMixin` 的 `preAppendComponentTooltip` 等仍跳过）。
- `@Local` 仅支持目标方法实参和 `this`；INVOKE 点处非实参局部变量（locals）与 `name=` 未支持；
  `@ModifyVariable` 仍仅 HEAD。
- 捕获解析为静态按签名/类型匹配；同一类型多实参且未给 `index`/`ordinal` 时取首个未用槽，与 MixinExtras
  的 LVT 序可能不同（当前真实样例均唯一匹配；无 `cannot resolve`）。
- 5 个新应用混入的注入点仍因 shadow 目标方法体/调用点缺失而未生效（Axe/Mob/Reloadable/Tags/V3818），
  以及既有 12 项多目标方法 `method=` 数组、11 项 `TAIL <init>`、10 项 `@At("FIELD")`、7 项
  `@Inject.locals`、7 项 `@At("INVOKE_ASSIGN")` 等；后续继续按跳过桶推进。
- 既有 cc-tweaked `/computercraft dump`、streams-reflowing 反篡改/方块缺失不变，不绕过。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12z/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only large --require-roots
python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary
```
