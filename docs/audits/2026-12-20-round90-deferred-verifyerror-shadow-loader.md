# 第 90 轮（B4-34）：全量注册后延迟 shadow-aware VerifyError 校验 —— 解锁 fabric networking / gamerule 混入

基线：`8a1b3f9`（B4-33；`screen-ad29xy6m`：applied 871 / raw skipped rows 10 / abstract 4 /
direct unavailable 3 / VerifyError 5 / targets 466 / RSS 661）。

本轮按第 89 轮失败复盘的约束实现**延迟类校验**：注册期遇到 raw loader `VerifyError` 的
Sponge 混入不再当场探测（避免在全部注册/ModClassLoader 绑定前提前装载目标），只登记应用与
PendingSpec（handler id 先分配），等**所有 mixin 注册完成、ModClassLoader 已绑定**后，在
`finishRegistration` 开头用临时 shadow-aware loader 校验混入类；成功保留，失败则丢弃应用与
pending 并记跳过。结果：**VerifyError 5 → 2**、**applied 871 → 874（+3）**、**+4 个新增有效
`@Inject`**、接口织入 +2（gamerule 1/2/1、`ServerGamePacketListenerImpl` 1/2/0）；19/19 root
init、95/95 初始化保持；单根 big-globe `failed=0`（attachment/gamerule 回归修复）。

## 1. 审计发现与约束（承接第 89 轮）

5 个 VerifyError：
- fabric networking `ServerCommonPacketListenerImplMixin` / `ServerGamePacketListenerImplMixin`：
  handler 自身异常表 catch `net/minecraft/class_2987`；宿主 classpath 原始影子 `class_2987`
  继承 `ShadowBase` 而非 `Throwable`，raw loader 校验报 `Catch type is not a subclass of
  Throwable`；`ShadowClassLoader` 的 throwables 重写只在 shadow-aware loader 生效。
- fabric gamerule `GameRulesServiceGameRuleUpdateMixin`：raw 影子类型层级/栈类型校验失败
  （`Bad type on operand stack`），shadow-aware loader 下同样通过。
- fish `MixinDataFixers`：3 条 `@Inject.at.args` 规格按规格跳过，但仍有 1 条受支持 `@Inject`
  + 2 `@Shadow`；VerifyError 导致整混入跳过，损失该 hook。
- cc `DataFixersMixin`：只有 `@ModifyArg` 目标为 `<init>` 调用点（变换期必按规格跳过），即便
  解锁也无有效 hook，不进入延迟校验。

第 89 轮失败原因（本次设计直接规避）：
1. `Class.forName(..., false)` 不触发验证；VerifyError 在反射 `getDeclaredConstructor`/
   `getDeclaredMethods` 时惰性抛出；
2. 若在注册期探测，反射解析 handler 签名会提前装载 `net.minecraft.*` 目标类，此时全部
   mixin 尚未注册且 `ModClassLoader` 未绑定 → `InterfaceMixinWeaver` 读不到模组接口字节
   （gamerule/networking 接口丢失），且目标变换被冻结在不完整混入集合（`class_2817` 缺
   attachment `ServerboundCustomPayloadPacketAccessor` → `AttachmentSync` 初始化失败）；
3. 因此类校验必须在**全部注册完成 + ModClassLoader 绑定之后**进行，且不得早于应用登记。

## 2. 实现

### 2.1 `MixinRegistry` 延迟注册路径

- 新增 `DeferredClassVerify(mixinFqn, urls, bytes, info)` 列表
  `deferredClassVerifications`；`RegistrationHandlers` 承载常规解析结果。
- 抽出 `resolveRegistrationHandlers(mixinFqn, bytes, info, Class<?> mixinClass)`：原
  abstract/无参构造安全门控 + 六类 handler 反射解析/实例化校验（保持常规路径行为不变）。
- `registerMixinScanned` 中把 `Class.forName` 与 `resolveRegistrationHandlers` 包在同一
  `try/catch VerifyError`：
  - 非 Sponge、无 `shadowLoader` 或 `!canDeferVerification(info)` → 原样抛出（既有严格失败/
    tolerant skip 语义不变）；
  - 否则 `classDeferred = true`：调用 `prepareDeferredHandlers`（**只读字节码，不反射混入类**）：
    - 用 `ClassReader(bytes).getAccess()` 判定 abstract/interface；abstract 按“有无参构造”只跑
      `checkAbstractInstanceSafety`，具体类保守按“无无参构造”跑 `checkNoCtorSafety`；
      `DirectInjectSupport` 的 direct-only 判定保持；
    - 按正常 handler 顺序（inject → modifyVariable → modifyArg → redirect → modifyConstant →
      modifyReturnValue，跳过 direct-only）分配 handler id，直接构造 `PendingSpec` 加入
      `PendingHandlers`；不解析 `Method`、不实例化；
    - 记录 `DeferredClassVerify`，注册期不触发任何目标类装载；继续正常登记 applications；
  - 应用登记后 `mixin <fqn> -> [...]` 说明照常输出（若后续校验失败会被移除）。
- `canDeferVerification(info)`：要求至少存在 inject/modifyVariable/redirect/modifyConstant/
  modifyReturnValue/overwrite/accessor/interface 之一。**仅含 `@ModifyArg`** 的 cc
  `DataFixersMixin`（全部 `<init>` 调用点）与扫描后无规格的混入不延迟，避免 0 有效幽灵应用。
- `verifyDeferredMixins()`（public synchronized，finishRegistration 开始时调用）：
  - 对每个候选：构造临时 `ShadowAwareMixinLoader`（候选 urls + `shadowLoader` 父级 +
    `modClassLoader`），`Class.forName(mixinFqn, false, probe)` 后调用
    `getDeclaredMethods()`/`getDeclaredConstructors()` 主动触发链接/校验；
  - 成功：`notes.add("mixin class verified via shadow loader <fqn>")`，保留应用与 pending；
    `finishHandlers` 随后在共享 shadow-aware loader 中解析 handler/实例化；
  - 失败：`dropMixinApplications`（移除所有目标上的应用、`mixins` 条目、注册期
    `mixin <fqn> ->` 说明）+ `dropPendingHandlers`，并记录
    `skipped <fqn> (<source>): <SimpleName>: <message>`；handler id 保持已分配但不再被
    transform 引用（无字节码引用即无害）。
- `ModMixinBinder.finishRegistration()` 在目标缺失检查/目标装载循环**之前**先调用
  `registry.verifyDeferredMixins()`（ModLoader 此时已完成全部 `registerJar` 且绑定
  intermediary `ModClassLoader`）。

### 2.2 为什么这次不会冻结不完整混入集合

- 校验发生在全部注册之后；校验反射触发 `net.minecraft.*` 目标装载时，目标的 applications
  列表已包含**全部**混入（例如 `class_2817` 同时含 networking
  `ServerboundCustomPayloadPacketMixin` 与 attachment `ServerboundCustomPayloadPacketAccessor`）；
- `ModClassLoader` 已绑定，`ShadowClassLoader.rawClassBytes` 能从模组嵌套 jar 读到
  `RuleCategoryExtensions`/`RuleTypeExtensions`/`SplittablePacket`/`NetworkHandlerExtensions`/
  `ChannelInfoHolder` 等接口字节；
- 校验/提前变换的字节码被 ShadowClassLoader 缓存，`finishRegistration` 目标循环随后命中缓存，
  应用集合与变换日志一致。
- 单根 big-globe 验证：`39/39 initialized`、`failed=0`、root-init 1/1（对比第 89 轮失败试验
  的 37/39、attachment/gamerule 初始化失败）。

## 3. 自测与屏幕

### 3.1 自测

- `build/tmp/lead17/mixinself-r90b.log`：**PASS 153 / FAIL 0**；无 VerifyError 的常规混入
  仍走原即时校验路径，严格负例不变。

### 3.2 全量屏幕

- 单根 big-globe（`screen-9b55exed`）：`discovered=46 skipped=7 loaded=39 initialized=39
  failed=0`，`root-init=1/1`；3 个延迟混入均 `verified via shadow loader`；`class_2817`
  attachment accessor 与 gamerule/network 接口织入正常。
- 全量（`screen-ggjreoqp`，`--only large`，19 roots）：`large 19 32 0 654`；
  `discovered=110 skipped=15 loaded=95 initialized=95 failed=0 jar-errors=0
  mixin-targets=467`；`strict root-init=19/19`；RSS **654 MiB**。
  - 延迟校验日志：4 个候选 `class verification deferred`（gamerule、ServerCommon、
    ServerGame、fish MixinDataFixers）；3 个 `verified via shadow loader`；
    fish MixinDataFixers 校验仍失败 → 丢弃应用 + `skipped ... VerifyError`；
  - applied（注册行）871 → 875，其中 fish 被丢弃、实际应用 **874（+3）**：gamerule
    `GameRulesServiceGameRuleUpdateMixin`、networking `ServerCommonPacketListenerImplMixin`、
    `ServerGamePacketListenerImplMixin`；`lost=0`、new skipped names=0；
  - VerifyError：5 → **2**（剩余 fish MixinDataFixers、cc DataFixersMixin）；
  - raw skipped rows：10 → **7**（abstract 4 + VerifyError 2 + SeasonHooks 1）；
  - `direct dispatch unavailable` 3 → **4**（ServerCommon
    `handleCustomPayloadReceivedAsync` 复制不合格，不回落不安全 holder）；
  - `mixin inject skipped` 243 → 244；`modifyReturnValue skipped` 23 → 24（gamerule
    `fabricTypeCodec` 目标点缺失）；`spec skipped` 45 不变；abstract 4 不变；`handler skipped` 0。
  - **新增有效 `@Inject`：+4**：
    - `ServerGamePacketListenerImplMixin` → `class_3244`：**2/2**（`initAddon` 构造器 RETURN +
      `handleCustomPayloadReceivedAsync` HEAD）；接口织入 1/2/0；
    - `ServerCommonPacketListenerImplMixin` → `class_8609`：**1/2**（`onPlayPong` 生效；
      `handleCustomPayloadReceivedAsync` direct unavailable）；接口 `getAddon()` 因父混入/
      helper 缺失跳过；
    - `GameRulesServiceGameRuleUpdateMixin` → `class_11844$class_12254`：**1/1**
      （`updateFabricType` 构造器 RETURN）；接口织入 1/2/1；MRV `fabricTypeCodec` 点缺失跳过；
  - 说明：`screen-ggjreoqp` 中 fish MixinDataFixers 的注册行因丢弃前未清理说明而出现
    “applied + skipped”并存；随后已在 `dropMixinApplications` 中移除该说明并重跑最终屏幕
    （见 §3.3），最终 applied 以 874 计。

### 3.3 最终全量屏幕（干净说明，`screen-saqbye1t/large/screen.log`）

- 补丁：`dropMixinApplications` 同步移除注册期 `mixin <fqn> -> [...]` 说明，被延迟校验丢弃的
  fish `MixinDataFixers` 不再与 `skipped ... VerifyError` 并存。
- 摘要：`large 19 32 0 653`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=467`；`strict root-init=19/19`；RSS **653 MiB**。
- 计数：注册期 `mixin <fqn> ->` **874**（871 → +3：gamerule + 2 networking）；`raw skipped rows`
  **7**；`VerifyError` **2**（fish `MixinDataFixers`、cc `DataFixersMixin`）；`abstract/interface`
  4；`direct dispatch unavailable` 4；`mixin inject skipped` 244；`modifyReturnValue skipped` 24；
  `modifyArg skipped` 34；`redirect skipped` 52；`spec skipped` 45；`handler skipped` 0；
  lost=0、new skipped names=0。
- 延迟校验 4 候选：`GameRulesServiceGameRuleUpdateMixin`、`ServerCommonPacketListenerImplMixin`、
  `ServerGamePacketListenerImplMixin` 三者在 `verified via shadow loader` 后保留；fish
  `MixinDataFixers` shadow 校验仍抛 VerifyError → 丢弃应用/pending + 记录 skipped；cc
  `DataFixersMixin` 因仅含 `@ModifyArg`（at `<init>`）未进入延迟校验，仍原 VerifyError 跳过。
- 新增有效 `@Inject`（+4）与接口：
  - `ServerGamePacketListenerImplMixin`：**2/2**（`initAddon` ctor RETURN +
    `handleCustomPayloadReceivedAsync` HEAD）；接口 1/2/0；
  - `ServerCommonPacketListenerImplMixin`：**1/2**（`onPlayPong` 生效；
    `handleCustomPayloadReceivedAsync` direct unavailable）；接口 `getAddon()` 跳过；
  - `GameRulesServiceGameRuleUpdateMixin`：**1/1**（`updateFabricType` ctor RETURN）；接口 1/2/1；
    MRV `fabricTypeCodec` 点缺失跳过；
  - transform 行：`class_11844$class_12254 <- GameRulesService...(inject=1)`、
    `class_8609 <- ServerCommon...(inject=2)`、`class_3244 <- ...ServerGame...(inject=2)`。

### 3.4 真实进服（13 根，`join-r90-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（失败集与 r89 一致：cc-tweaked
  `content.command_expectations_met`/`content.mod_commands_usable`、streams-reflowing
  `content.mod_blocks_visible`/`content.mod_blocks_recognized`）；时长：
  big-globe 229.0 s、graveyard 156.0 s、fish 245.7 s、artifacts 120.7 s、friends 124.0 s、
  farmers 106.0 s、magic-vibe 103.2 s、decocraft 123.3 s、roadweaver 102.3 s、
  roguelike 102.1 s、prefab 102.9 s、cc 105.4 s、streams 103.4 s（fish 245.7 s 在既有
  222–280 s 波动区间内，无失败）；
- 本轮解锁的 3 个混入在 **13/13 根**均注册并应用（`GameRulesServiceGameRuleUpdateMixin`、
  `ServerCommonPacketListenerImplMixin`、`ServerGamePacketListenerImplMixin`）；
  fish `MixinDataFixers` 因延迟校验仍失败被丢弃（0 根注册行）；
- 13 个 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|
  mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError`）：0 运行期命中（仅既有 `modifyArg skipped` 说明行）；
  streams 根仍只有既有 `bootstrap deferred [6]`；无新增 handler 异常或初始化失败。

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2556 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r89 一致；日志在 `build/tmp/lead17/rel-r90-*.log` 与 `build/rel-r90/`。

## 4. 残余边界（如实）

- **VerifyError 2**：fish `MixinDataFixers`（shadow-aware 校验仍 `Bad type on operand stack`
  at `registerDropInvalidSignData`；其 3 条 `@Inject.at.args` 已按规格跳过，剩余 1 条受支持
  inject 仍不可用）；cc `DataFixersMixin`（仅 `@ModifyArg` at `<init>` 调用，未进延迟校验，
  即便解锁也 0 有效）。
- **ServerCommon `handleCustomPayloadReceivedAsync` direct unavailable**：handler 复制不合格
  （可能引用父类 helper/接口默认方法），保留安全跳过；`ServerCommon` 接口 `getAddon()` 因
  父混入 `AttachmentTargetsMixin` 类继承未建模仍缺失（本例 `getAddon` 为自身接口方法？日志
  报未实现，诚实保留）。
- **gamerule MRV `fabricTypeCodec`** 目标点未命中跳过；`updateFabricType` ctor hook 生效。
- abstract 4、direct unavailable 4、SeasonHooks 扫描失败、fish MixinVillager 4 点缺失、
  45 条按规格跳过保持。
- heavy 世界层/内容、ARM64/长稳边界保持。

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
