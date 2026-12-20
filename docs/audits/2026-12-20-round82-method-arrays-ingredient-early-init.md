# 第 82 轮（B4-26）：多目标 `method` 数组展开 + Ingredient 早期初始化（修复 Fabric 自定义原料循环初始化）

基线：`f9f0873`（B4-25，FIELD/shift/@Dynamic/构造器 RETURN 与 bootstrap 保护）。本轮解决 r81
全量屏幕剩余的 `@Inject.method` / `@ModifyVariable.method` 等目标方法数组跳过，并修复展开后
新暴露的 `Ingredient`（`class_1856`）与 Fabric 自定义原料子类（`CustomIngredientImpl`）的
循环初始化问题。

## 1. 审计发现（r81 基线 `screen-yvmz1tu2`，applied 748 / skipped 161 / targets 422 / RSS 647）

- **目标方法数组被整混入跳过**：`@Inject.method` 4 个、`@ModifyVariable.method` 2 个、
  `@ModifyArg.method` 2 个、`@Redirect.method` 4 个；其中：
  - `fabric IngredientMixin`（`onGetEntries` target 数组 3 个方法；另含 `<clinit>` TAIL、
    `equals` HEAD）；
  - `cca MixinBlockEntity`（`<init>`、`writeNbt`/`readNbt` 等 target 数组，全部为 RETURN）；
  - `fish MixinVillager`（`restock`/`catchUpDemand` 数组，INVOKE + `@Share`）；
  - `modernbeta SeasonHooksMixin`（用 `@Desc` 而非 `method`，报 `@Inject.method is required`）；
  - `fabric entity.event.LivingEntityMixin`（`@ModifyVariable` 两方法数组，随后仍卡
    `@At("INVOKE_ASSIGN")`）；`fabric registry.sync.MappedRegistryMixin`（`@ModifyVariable`
    两方法数组，随后仍卡 abstract/`@At("INVOKE")`）；
  - `V2832Mixin`、`FriendlyByteBufMixin`、`bigglobe Chorus{Flower,Plant}Block_*`（Redirect /
    ModifyArg 数组，运行期调用点匹配）。
- 现有扫描器 `methodAndDesc` 只接受单个方法名（`List` 大小 1），数组 >1 直接
  `UnsupportedMixinFeatureException("@Inject.method")` 等。

## 2. 实现

### 2.1 多目标 `method` 数组展开（`MixinScanner`）

- `method` 仍按 Mixin 语义接受单个字符串或数组；`desc` 接受单值（应用到全部方法）或与
  `method` 等长的平行数组；长度不匹配明确 `MixinException("...desc array length N does not
  match method array length M")`。
- 新增 `expandMethodArrays(values, what, location)`：在 `visitEnd` 构建 spec 前，把一条带
  >1 方法的注解展开为 N 份单方法值表；后续仍走既有单方法解析/校验/refmap/注入路径。
  单元素数组/单字符串走零拷贝原路径。适用 `@Inject`、`@ModifyVariable`、`@ModifyArg`、
  `@Redirect`、`@ModifyConstant`、`@ModifyReturnValue`。
- 同一 handler 对应多个 spec 时：每个 spec 独立分配 MixinDispatch id（非 direct）或共用同一
  direct handler 拷贝（direct-only）；`handlerDescriptions`/`directEligibleHandlers` 以
  `handlerName+desc` 去重，天然兼容。
- 自测：`MixinLevelSugar` 新增 `@Inject(method={"multiProbeA","multiProbeB"}, at=@At("HEAD"))`
  静态 handler，分别在两个 shadow 方法执行一次（属性计数=2，目标返回值 21/22 保持不变）；
  `registeredCount` 断言 3→5（该静态 handler 两个 spec 各注册一个 id）。旧的 "multi-target
  拒绝" 负向测试改为 `method` 3 项 / `desc` 2 项的数组长度不匹配拒绝。

### 2.2 Ingredient 早期初始化（修复 Fabric 自定义原料循环初始化）

首次全量屏幕（`screen-j1qwys9y`）在展开 `IngredientMixin` 后 **19 root init 跌至 16/19**：
`farmersdelight`、`computercraft`、`graveyard` 及传递依赖 `fabric-recipe-api-v1` /
`fabric-object-builder-api-v1` / `fabric-data-attachment-api-v1` / `fabric-data-generation-api-v1` /
`biomes-o-plenty` / `glitchcore` 失败。实测异常：

```
java.lang.NullPointerException: Cannot invoke "Codec.dispatch(...)" because
  "net.fabricmc.fabric.impl.recipe.ingredient.CustomIngredientImpl.CODEC" is null
  at IngredientMixin.injectCodec(IngredientMixin.java:83)
  at class_1856.<clinit>
  at CustomIngredientSerializer.register(CustomIngredientSerializer.java:43)
  at ItemAbilityIngredient.touch(...) -> FarmersDelight.onInitialize
```

根因（`-Xlog:class+init=debug` + 调用栈确认）：
- `class_1856`（`Ingredient`）在 `finishRegistration` 目标预载时只被 **加载**，未被 **初始化**；
- `CustomIngredientImpl extends class_1856`；Fabric API `CustomIngredientSerializer.register`
  首次触发 `CustomIngredientImpl.<clinit>` 时，JVM 按规则先初始化父类 `class_1856`；
- `IngredientMixin` 的 `<clinit>` TAIL 钩子 `injectCodec` 读取 `CustomIngredientImpl.CODEC`，
  但此时 `CustomIngredientImpl` 尚未完成初始化（正在等待父类完成），字段仍为默认 `null` →
  NPE → `ExceptionInInitializerError` → `class_1856` 错误 → 后续 `缺 net.minecraft.class_1856`。
- 真实 Fabric 下 `Ingredient` 在模组入口点之前已经初始化完成（`injectCodec` 读取
  `CustomIngredientImpl.CODEC` 时只是触发子类正常初始化，不会再反向等待已完成的父类）。

修复：`ShadowClassLoader.initializeEarlyBootstrapClasses()`：
- 仅当真实 intermediary 树、`net.minecraft.class_1856` 已加载且其上有 mixin application 时，
  在 handler 注册完成后（`ModMixinBinder.finishRegistration` 的 `finishHandlers()` 之后）
  执行 `Class.forName("net.minecraft.class_1856", true, this)`，按原版顺序提前初始化。
- 初始化失败记录为无 owner 的 `MixinFailure("早期原版类初始化失败: ...")`，不静默。
- 此时 MixinDispatch 已注册（bootstrap 保护只跳过尚未注册的 id）；`injectCodec` 正常执行，
  触发 `CustomIngredientImpl.<clinit>` 完成并返回非空 `CODEC`，随后完成 `Ingredient.<clinit>`
  与自定义原料 codec 组合。

## 3. 验证

### 3.1 自测

- `build/tmp/lead15/mixinself-r82c.log`：**PASS 144 / FAIL 0**（r81 为 141 PASS；+3 为数组 handler
  两方法执行断言；旧负向用例替换为 desc 长度不匹配拒绝；`registeredCount()==5`）。
  standalone 末尾仍为 Case 3 native `ShadowMemory` 既有 harness error。

### 3.2 全量重型屏幕（最终修复后）

- 目录：`build/heavy-pack/screen-zbuomups/large/`；`screen-r82b-full.log`
- 摘要：`large 19 32 0 651`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=427`；`strict root-init=19/19`；峰值 RSS **651 MiB**（r81 647）。
- 与 r81（`screen-yvmz1tu2`，applied 748、skipped 161、targets 422、RSS 647）对比：
  - applied：748 → **753**（+5）；skipped：161 → **156**；**lost=0**、**new skipped=0**；
    `mixin-targets` 422 → **427**（+5）；`mixin inject skipped` 170 → **167**（净 -3）；
  - 新应用 5 个混入：
    1. `fabric recipe.ingredient.IngredientMixin` → `class_1856`（5 specs）：
       - **2 个有效运行期 hook**：`<clinit>` TAIL `injectCodec`（把 `fabric:type` 自定义原料
         dispatch 组合进 `Ingredient.CODEC`，即 `class_1856.field_46095`）与 `equals` HEAD
         `onHeadEquals`（`CustomIngredientImpl` 走自定义相等性）；两者均无调用点匹配依赖；
       - 3 个 `onGetEntries`（`method_61673/61677/61680`）target 方法不存在于当前影子树 →
         `inject skipped`，因此**自定义原料的 `getMatchingItems()` 覆盖尚未生效**，不能宣称
         完整自定义原料匹配已可玩；codec/equals 是真实生效部分；
    2. `fabric dimension.V2832Mixin` → 2 个 `@Redirect` 均 point not found（0 有效）；
    3. `fabric networking.FriendlyByteBufMixin` → 2 个 `@ModifyArg` 均 point not found（0 有效）；
    4. `bigglobe ChorusFlowerBlock_AllowPlacementOnOtherTypesOfEndStones` → 2 个 `@Redirect`
       point not found（0 有效）；
    5. `bigglobe ChorusPlantBlock_AllowPlacementOnOtherTypesOfEndStones` → 3 个 `@Redirect`
       point not found（0 有效）；
  - 阻塞桶变化：`@Inject.method` 4 → **1**（仅余 `modernbeta SeasonHooksMixin` 的 `@Desc`
    语法，报 `@Inject.method is required`）；`@ModifyVariable.method` 2 → **0**
    （`MappedRegistryMixin` 推进到 abstract/`@At("INVOKE")`；`fabric entity.event.LivingEntityMixin`
    推进到 `@ModifyVariable @At("INVOKE_ASSIGN")`）；`@ModifyArg.method`、`@Redirect.method`
    相关数组已可展开，但目标调用点不在影子桩中 → 0 有效；
  - 未新增 `VerifyError`/`handler skipped`/direct dispatch 失败；原有 17 个构造器 RETURN 有效
    hook 与 `bootstrap deferred [91]` 保持。
- 首次失败屏幕 `screen-j1qwys9y`（`initialized=90 failed=5`，roots 16/19）已由 2.2 修复并留档
  为回归证据；手动复测（`manual-r82c.log`，无 roguelike 手工依赖）`initialized=94 failed=1`
  仅剩手动环境缺 `org.apache.commons.io.IOUtils`，与函数无关。

### 3.3 真实进服（13 根，`join-r82-final.log`）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**最终 11 个干净 PASS**（与 r81 相同范围）：
  big-globe 230.0 s、the-graveyard 155.7 s（复跑）、fish-of-thieves 221.8 s（复跑）、
  friends-and-foes 123.8 s、decocraft 123.5 s、artifacts 119.7 s、farmers-delight 105.8 s、
  prefab 104.8 s、magic-vibe 103.8 s、cc-tweaked 104.8 s、streams-reflowing 103.5 s、
  roadweaver 101.5 s、roguelikedungeons 102.5 s（后 2 项与 streams 为既有内容限制）；
- 既有已知失败不变：cc-tweaked（`command_expectations_met/mod_commands_usable`）、
  streams-reflowing（`mod_blocks_visible/mod_blocks_recognized`）。
- **首次 `--all` 中 fish-of-thieves `server_mod_recipes` 失败的定位（非模组回归）**：
  smoke 流程 4/5 通过（id 学习/开窗/投料/产出 cooked 1518），取回点击被服务端拒绝：
  `[net] container click rejected: window=1 slot=2 mode=1 ... state=28/29 revision=104/104`。
  host.log 显示冶炼完成 tick `cook 99/100->0/100 slots_changed=1` 同时推进 window stateId，
  探针在刷新 state 后、点击包到达前恰好跨过该 tick，发送了旧 stateId=28；服务端正确拒绝。
  这是探针的 stateId 竞态：真实客户端会先应用最新 Set Slot/stateId 再点击。已在
  `tools/server-bench/heavy_join_probe.py` 的 smoker 取回处改为刷新 stateId 重试（最多 3 次，
  不改变服务端行为）并复跑 fish：`join-r82-fish-rerun.log` 221.8 s，`failed_checks=[]`，
  `server_mod_recipes` 5/5（`smoker_taken_cooked=True`，成品槽 38=1518 + 背包 cooked=1）。
- **graveyard 首次 173.3 s**（mod_summary 21.23 s、login_attempts=3）为一次性机器/磁盘波动；
  单独复跑 `join-r82-graveyard-rerun.log` 155.7 s（mod_summary 5.8 s、login_attempts=2），
  与 r81 154.6 s 一致，`failed_checks=[]`。
- IngredientMixin 在 fish/farmers/graveyard 等根的真实进服日志中均为
  `mixin applied target=net.minecraft.class_1856`，仅 3 条 `onGetEntries` point-not-found；
  无 `class_1856` 初始化失败/NPE；13 个 `host.log` 运行期错误模式扫描 0 命中；streams 根
  仍有 `bootstrap deferred [6]`（既有边界）。
- 耗时对比 r81（除上述波动/复跑）：fish 221.8 vs 223.6、big-globe 230.0 vs 228.6、
  farmers 105.8 vs 105.5、friends 123.8 vs 122.1、decocraft 123.5 vs 122.4、graveyard
  155.7 vs 154.6，处于正常波动范围，无系统性回退。

### 3.4 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（5883 ms；机器瞬时负载，内容无变化） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r81 一致；日志在 `build/tmp/lead15/rel-r82-*.log` 与 `build/rel-r82/`。

## 4. 残余边界（如实）

- `@Inject.locals` 7（bigglobe TAIL 需捕获方法内 local，影子桩无对应局部变量；其余为 INVOKE
  调用点）；`@At("INVOKE_ASSIGN")` 7、`@At("STORE")` 5、`@At("NEW")` 4、`@At("LOAD")` 3、
  `@At("JUMP")` 2 仍缺；`@Share/LocalRef`（fish MixinVillager 仍 abstract 门控 + INVOKE/Share）、
  `@Final` 3、`@Desc`（modernbeta SereneSeasons 兼容目标为外部模组类）。
- `method` 数组已展开，但 CCA `MixinBlockEntity` 仍因 abstract handler 使用 this/不可直拷被跳过；
  fish `MixinVillager` 仍因 handler 不可直拷/`@Share` 跳过；这两者不是数组阻塞。
- `IngredientMixin` 3 个 `onGetEntries` 目标方法（`method_61673/61677/61680`）未生成影子方法，
  自定义原料匹配路径仍不完整；影子树需要补这些方法或提供真实方法体。
- 4 个新应用混入（V2832/FriendlyByteBuf/Chorus×2）的 Redirect/ModifyArg 点全部未命中，
  新增有效运行期 hook 仅 IngredientMixin 2 个；其余需求依赖真实方法体/调用点。
- 既有 cc-tweaked `/computercraft dump`、streams-reflowing 反篡改/方块缺失、bootstrap
  seed 构造器 hook 延后（id 91）保持如实边界。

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
