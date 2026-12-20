# 第 78 轮（B4-22）：target-merged 直接派发推广到全部已支持注入器 + concrete 混入 `this` 修复

基线：`4c513c9`（B4-21，仅 `@Inject` target-merged）。本轮目标：把「把 handler 复制进目标类、
让 `this` 就是目标实例」的语义推广到全部已支持注入器（`@Inject/@ModifyVariable/@ModifyArg/
@Redirect/@ModifyConstant/@ModifyReturnValue`），并修复 concrete no-arg-ctor 混入中实例 handler
长期在独立 holder 上执行 `(Target)this` / 目标状态访问的隐患；仍坚持不能证明安全就明确跳过，
绝不半应用，不伪造兼容。

## 1. 审计发现（r77 全量屏幕）

对 r77 全量屏幕（`build/heavy-pack/screen-y5phwwoh/large/screen.log`，applied 718+9、skipped 191）
做全量字节码审计（`build/tmp/lead15/absprobe/{AppliedThisProbe,AllKindsProbe}.java`，输出
`build/tmp/lead15/{appliedthis,allkinds}.txt`）：

- **已应用混入中有 168 个实例 handler 使用目标 `this`/`@Shadow` 状态**，其中 **141 个**符合
  直接复制条件（按注入器：`@Inject` 127、`@ModifyReturnValue` 6、`@Redirect` 3、
  `@ModifyVariable` 1、`@ModifyArg` 2、`@ModifyConstant` 2）；27 个不可复制（lambda/`invokedynamic`
  8、自有字段约 15、内部类/类型强转等）。r78 全量屏幕（applied 720）复核为 **170 个 unsafe
  handler / 144 个可复制**（`@Inject` 129、`@ModifyReturnValue` 6、`@Redirect` 3、
  `@ModifyVariable` 1、`@ModifyArg` 3、`@ModifyConstant` 2）/ 26 个不可复制；被跳过集合中
  320 个已识别 handler、192 个 unsafe、61 个可复制（`allkinds-r78.txt`）。
- 其中 **49 个 concrete no-arg-ctor 混入**的 handler 在旧路径下通过普通 holder 实例执行，但
  `holder` 只是混入类实例、不是目标类：例如 Architectury `MixinPlayer#preTick` 执行
  `aload_0; checkcast net/minecraft/class_1657`，一旦 tick 路径触发就会 `ClassCastException`；
  `MixinServerLevel#save/addEntity`、roadweaver `ServerLevelStructureMixin`、farmers
  `NourishmentAlwaysEatMixin`、`GenericVegetationFeatureMixin` 等同类。r77 的 heavy join 未触发
  这些具体分支所以没有暴露，但真实玩法路径不可靠。
- 被跳过混入中还有 322 个已识别 handler，其中 194 个使用目标 `this`、**64 个可复制**；旧
  abstract/interface 安全门控只检查 `@Inject` 与 `@ModifyVariable`，没有覆盖其它 4 类注入器。

## 2. 实现

### 2.1 `DirectInjectSupport` 泛化

- 新增 `handlerDescriptions(info)` 汇总六类注入器的唯一 handler key（`handlerName+handlerDesc`）；
  `eligibleDirectHandlers(bytes, info)` 统一分析所有种类的实例 handler（同一复制/改写规则：
  `@Shadow` 字段/方法重定向目标类、Sponge CI/CIR 改自研回调、helper 递归复制、共享 helper 去重、
  保留静态性、外部 Sponge/mixin 类型调用拒绝等）。
- `prepare(...)` 不再只遍历 `injects`，按全部 handler key 复制 direct-only handler 与 helper；
  `Copy` 记录目标类内唯一方法名与改写后的 handler 描述符。

### 2.2 `MixinInfo` / `MixinRegistry`

- `MixinInfo` 直接派发集合更名并泛化：`directEligibleHandlers`、`directOnlyHandlers`。
- 安全门控覆盖全部注入器：
  - `checkAbstractInstanceSafety` 的 handler 集合从 Inject+ModifyVariable 扩为六类；
  - `checkNoCtorSafety` 本就覆盖六类，命中违规时对可复制 handler 标 direct-only，否则按旧边界
    整条跳过；
  - 新增 `markConcreteInstanceThisSafety`：concrete no-arg-ctor 混入（旧路径直接在 holder 上跑）
    的实例 handler 逐一 `checkThisUsage`；**可复制**的目标 `this` 使用标 direct-only（改走目标类
    直接调用），**不可复制**的保持旧 holder 行为不改变既有应用范围（记录为已知边界）；
  - 仍保留懒探测：只有 `hasAnyInstanceHandler` 为真才反射构造器/安全校验，无实例 handler 的
    混入（如 `friendsandfoes DataFixersMixin`）不提前触发验证；MRV 无参构造特殊跳过语义不变。
- 注册循环中六类 spec 都跳过 direct-only（不解析 handler、不分配 dispatch id、不进 pending、
  不计 needsInstance）；只剩 direct-only + 静态 handler 的混入不建 holder、不加载 mixin 类；
  `pending.specs` 为空不入 pending；仅 direct-only 非空的混入保留 `inlineSource`。

### 2.3 变换器：六类注入器的直接调用

- `transform` 循环在注入前准备 `directHandlers` 并传给全部 apply：
  `applyHead/applyInvoke/applyTail/applyReturn/applyModifyVariable/applyModifyArg/applyRedirect/
  applyModifyConstant/applyModifyReturnValue`。
- 通用约束：direct-only 注入点若拿不到 Copy（目标接口/复制失败）直接抛可识别异常 → per-spec
  tolerant `inject skipped`，**绝不回退不安全 holder**；`checkDirectTarget` 对目标 static /
  `<init>`/`<clinit>` 拒绝直接调用（tolerant skip）。
- 各注入器 direct 分支（handler 已复制到目标类，hook 内 `ALOAD 0` = 目标实例）：
  - `@ModifyReturnValue`：`ALOAD0 + 原返回值 + 目标实参前缀 → INVOKEVIRTUAL copiedHandler`，
    返回值转回目标返回类型（原始类型不装箱）；
  - `@ModifyConstant`：`ALOAD0 + 常量值 + 目标实参前缀 + 可选 CallbackInfo → 直接调用`，结果转回
    常量类型；
  - `@ModifyArg`：保留原有调用点 receiver+实参溢出/回放，`ALOAD0 + 被替换实参 + 可选 CI → 直接
    调用` 替换溢出局部变量，再按原顺序压回栈；
  - `@Redirect`：保留调用 receiver+实参溢出，`ALOAD0 + 原调用 receiver/实参 → 直接调用` 替代原
    调用返回值（void/基本/引用返回均转换）；
  - `@ModifyVariable`：`ALOAD0 + 目标局部值 → 直接调用`，结果转回/存回局部槽；
  - `@Inject`：沿用 B4-21 `ALOAD0 + 目标实参前缀/回调 → 直接调用`，本轮起 concrete 混入也可走。
- 新增 `emitDirectLoadParam`（原始类型原始加载、`Object` 形参遇原始源自动装箱）与
  `emitDirectReturn`（void 的 POP/POP2、基本类型/引用类型/`Object` 返回转换、CHECKCAST）。

### 2.4 自测

- 新增 `MixinLevelDirectAll`：abstract 混入，分别用 `(Level)this` 实例 handler 覆盖
  `@ModifyArg`（原调用实参替换）、`@ModifyVariable`（HEAD 参数替换）、`@ModifyConstant`（常量
  替换）、`@ModifyReturnValue`（返回值改写）、`@Redirect`（静态调用替换），断言结果与
  `this` 强转成功。
- 新增 `MixinLevelDirectConcrete`：public concrete no-arg-ctor 混入的 `@Inject` handler 用
  `(Level)this`，验证 `markConcreteInstanceThisSafety` 标 direct-only 后 handler 在真实目标实例
  运行、目标方法体结果不变。
- 既有 Case 5 abstract `@Inject` 直接派发 + 静态/实例 helper + `MixinLevelAbstractBad` 负例、
  `MixinNoCtorThis` 负例保留。

## 3. 验证

### 3.1 自测

- `build/tmp/lead15/mixinself-r78c.log`：**PASS 122 / FAIL 0**（standalone 末尾仍是 Case 3 需要
  native `ShadowMemory` 池的既有 harness error；所有非原生用例已实际执行）。
- 新增直接派发断言全部 PASS：`direct @ModifyArg hook result (15+1=16)`、`@ModifyVariable
  ((5+20)+5=30)`、`@ModifyConstant (5+(7+100)=112)`、`@ModifyReturnValue (3+7=10)`、`@Redirect
  (redirected)`、`concrete no-arg mixin direct @Inject result unchanged (5)` 及各自
  `this cast` 属性为 true、direct-only 不注册 dispatch handler。

### 3.2 全量重型屏幕

- 目录：`build/heavy-pack/screen-jhqdn0s4/large/`；`screen-r78-full.log`
- 摘要：`large 19 32 0 640`；`[mod] summary discovered=110 skipped=15 loaded=95 initialized=95
  failed=0 jar-errors=0 mixin-targets=405`；`strict root-init=19/19`；峰值 RSS **640 MiB**
  （r77 638 MiB / r76b 652 MiB，均低于 1 GiB 预算）。
- 与 r77（`screen-y5phwwoh`，applied 718+9、skipped 191、targets 405）对比：
  - applied：718 → **720**（含 9 条 `own-target` 共 729 条；`mixin-targets` 405 不变）；
  - skipped：191 → **189**；
  - **lost = 1**：`com.github.thedeathlycow.frostiful.mixins.entity.FallingBlockEntityMixin`
    （abstract；其 `@ModifyArg` handler 使用 `this` 且含 `invokedynamic`，不可直接复制；旧门控
    只检查 Inject/MV，因此旧版在 holder 上带病应用；本轮全种类门控如实跳过，避免运行期
    `ClassCastException`/错误 `this`）；
  - **gained = 3**：`artifacts.fabric.mixin.attribute.entityexperience.LivingEntityMixin`、
    `com.faboslav.friendsandfoes.common.mixin.RecipeManagerMixin`、
    `net.fabricmc.fabric.mixin.transfer.FluidMixin`（旧版分别因 abstract/interface 全种类
    this 门控或无法实例化被跳过；相关 handler 可复制后直接派发落地）；
  - `mixin handler skipped`：1 → **0**（`net.fabricmc.fabric.mixin.entity.event.ServerPlayerMixin`
    的 handler 旧版反射解析 `IllegalAccessError`；本轮其目标 this handler 直接复制后不再走反射
    holder 解析）；
  - `mixin inject skipped`：161 → 162；`VerifyError` 仍为既有 3 个（GameRules、ServerCommon、
    ServerGamePacket）；无 `direct dispatch unavailable`、无 `ClassCastException`、
    `ClassFormatError`、`Duplicate method`。
- concrete/abstract `this` 修复覆盖（审计口径，r78 applied 集）：**144 个**可复制目标 `this`
  handler（`@Inject` 129 + 非 `@Inject` 15）落在 direct-only 登记/安全扫描范围；在
  abstract/interface/no-ctor 与 concrete no-arg 混入中按目标 `this` 直接调用（目标 static/
  构造器/接口时 tolerant skip）。其余 26 个不可复制（自有字段 15、lambda/`invokedynamic` 8、
  内部类/类型强转等）按 §4 边界处理；另 no-ctor 且仅 MRV 的实例 handler 仍按第 70 轮规则单独跳过。
- 运行时：13 根重型进服与 8 项 REL 均无 `ClassCastException`/`VerifyError`（除既有 3 个
  scan VerifyError）等 direct 相关错误（§3.3）。

### 3.3 真实进服（13 根，`join-r78-final.log`）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`，**11 个干净 PASS**：big-globe 227.7 s、fish-of-thieves 220.9 s、
  the-graveyard-fabric 153.8 s、friends-and-foes 120.9 s、decocraft 120.3 s、artifacts 119.2 s、
  farmers-delight 105.4 s、prefab 104.1 s、magic-vibe 103.8 s、roadweaver 101.8 s、
  roguelikedungeons 100.5 s，`failed_checks=[]`。
- `cc-tweaked` 104.0 s、`streams-reflowing` 102.4 s 仍为 round55 既有缺口，失败集合与 r77 完全
  一致（cc：`content.command_expectations_met/mod_commands_usable`；streams：
  `content.mod_blocks_visible/mod_blocks_recognized`）。
- 13 个目标 `host.log` 全量模式扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  ClassFormatError|NoClassDefFoundError|mcchajian$direct|Duplicate method|direct dispatch
  unavailable`，排除 `mixin skipped` 行）：**0 命中**。farmers/artifacts/architectury/bigglobe/
  graveyard 等含 concrete `this` handler 或非 `@Inject` direct-only handler 的根模组在真实进服、
  实体/命令/停服路径运行无异常；耗时与 r77 同目标在 ±2 s 内。

### 3.4 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（1658 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py`（`--plugins build/cmd-probe/plugins`） | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r77 完全一致；日志在 `build/tmp/lead15/rel-r78-*.log` 与 `build/rel-r78/`。

## 4. 残余边界（如实）

- concrete no-arg 混入中 **不可复制**的目标 `this` handler（约 27 个，主因自有实例字段、lambda/
  `invokedynamic`、内部类）仍走旧 holder 路径；它们在真实触发时可能得到 holder 而非目标
  `this`。本轮不扩大跳过范围以免回退已应用集合；后续需字段合并/闭包捕获或逐 handler 选择性
  skip。
- abstract/interface 的全种类安全门控对不可复制 `this` handler 会整条跳过（本轮
  `FallingBlockEntityMixin`）；尚无「只跳过该 handler、保留同混入其它安全 handler」的细粒度隔离。
- 直接调用要求目标方法非 static/非构造器/目标为类；`@ModifyConstant` 在 `<clinit>`/构造器、
  `@Inject` 在构造器、接口目标上的 direct-only 注入点明确 `inject skipped`。
- 直接复制仍只支持现有 handler 形状：`@ModifyVariable` 仅单参数 value、`@ModifyArg` 仅
  `(arg[,CallbackInfo])`、`@ModifyReturnValue` 仅返回值+目标实参前缀、`@Redirect` 仅
  receiver+调用实参、`@ModifyConstant` 仅常量+目标实参前缀+CI；MixinExtras `@Local/@Share`
  与 `@ModifyArg/@ModifyVariable` 目标实参捕获留待后续。
- 既有缺口不变：cc-tweaked `/computercraft dump`、streams-reflowing 反篡改导致方块缺失；不绕过
  反篡改。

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
