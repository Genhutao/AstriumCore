# 第 89 轮（B4-33）：方法级 `@Final` 容错 + MixinExtras 原始类型 `Local*Ref` 桩 + VerifyError 重试失败复盘

基线：`e5d0ae4`（B4-32：Sponge 按规格容错跳过 + CCA 记分板父子混入；
screen-8beyjwzn：applied 867 / raw skipped rows 14 / abstract 4 / direct unavailable 3 /
VerifyError 5 / targets 465 / RSS 656）。

本轮清掉剩余可扫描跳过中的两类：**方法上的 `@Final`**（3 条）与
**MixinExtras `LocalIntRef` 缺类**（fish `MixinVillager`）。结果：applied **867 → 871（+4）**、
raw skipped rows **14 → 10**、**+4 个真实 accessor**、**+2 个生效 `@ModifyReturnValue`**
（TemptGoalMixin，dump 验证）；19/19 root init、95/95 初始化保持；VerifyError 5 不变。
另外完整试验并回退了“注册期 shadow-aware VerifyError 重试”，留下失败机理与下一轮设计约束。

## 1. 审计发现（r88 后剩余 raw skipped 14 条）

| 类别 | 数量 | 混入 |
| --- | --- | --- |
| 方法级 `@Final` | 3 | fabric `CreativeModeTabAccessor`、friends `ServerWorldAccessor`、friends `TemptGoalMixin` |
| MixinExtras `Local*Ref` 缺类 | 1 | fish `trading.MixinVillager`（`LocalIntRef`） |
| `@Inject.method` 缺失 | 1 | moderner-beta compat `SeasonHooksMixin` |
| abstract/interface | 4 | CarvedPumpkin、graveyard Creeper、ChunkHolder、MappedRegistry |
| VerifyError | 5 | cc `DataFixersMixin`、fish `MixinDataFixers`、fabric `GameRulesServiceGameRuleUpdateMixin`、fabric networking `ServerCommonPacketListenerImplMixin`/`ServerGamePacketListenerImplMixin` |

- `MixinScanner` 在**字段**上早已忽略 `@Final`（第 236 行），但**方法**上未知 Sponge 注解会走
  `unsupportedAnnotation` 整混入跳过；`@Final` 在方法上只影响 `@Shadow`/`@Overwrite` 的
  final 修饰语义，影子访问器/复制逻辑不写 final 标志，无需因此放弃整个混入。
- `MixinExtrasStubs` 第 75 轮只桩了 `LocalRef`/`LocalBooleanRef`；fish `MixinVillager` 的
  `@Inject` handler 描述符引用 `LocalIntRef`，注册期 `Class.forName` 抛
  `NoClassDefFoundError: com/llamalad7/mixinextras/sugar/ref/LocalIntRef`，整混入被跳过，
  即使其 `@Share` 规格本应按规格跳过。

## 2. 实现（保留部分）

### 2.1 方法级 `@Final` 忽略（`MixinScanner`）

- 方法 `visitAnnotation` 在 `@Mutable` 之后新增：
  `(SPONGE_PKG + "Final;").equals(annotationDesc) || DESC_FINAL.equals(annotationDesc)` → `return null`。
- 与字段 `@Final` 忽略一致；不改变注解解析/校验，只避免整混入被丢弃。

### 2.2 MixinExtras 原始类型 `Local*Ref` 桩（`MixinExtrasStubs`）

- 补齐 `LocalByteRef`/`LocalCharRef`/`LocalShortRef`/`LocalIntRef`/`LocalLongRef`/
  `LocalFloatRef`/`LocalDoubleRef`，方法面为 `get()<prim>` / `set(<prim>)V`
  （`LocalRef`/`LocalBooleanRef` 已有）。桩 jar 仍只在模组未自带真实 MixinExtras 类时生效。

## 3. VerifyError 注册期 shadow-aware 重试：试验、失败与回退（如实记录）

### 3.1 试验假设

5 个 VerifyError 中，fabric networking 两个是混入自身异常表 catch `net/minecraft/class_2987`；
宿主 classpath 上的原始影子 `class_2987` 继承 `ShadowBase` 而不是 `Throwable`，注册期
`Class.forName`/反射触发校验时抛 `Catch type is not a subclass of Throwable`；但
`ShadowClassLoader` 已把 `throwables.txt` 中的类重写为 `RuntimeException` 子类（`RealShadowSemantics`），
因此 finishHandlers 的 shadow-aware 共享 loader 能通过校验。尝试在注册期对 VerifyError 混入
用临时 `ShadowAwareMixinLoader` 重新校验类并继续注册。

### 3.2 实际现象（两次全量屏幕 + 单根复现）

- 1) raw `Class.forName(..., false)` 成功，VerifyError 是**惰性**的（首次
  `getDeclaredConstructor`/`getDeclaredMethods` 反射时才抛出）；重试需包住整个 handler
  安全分析/解析阶段（已抽出 `resolveRegistrationHandlers`）。
- 2) 改用 shadow-aware 探测后 3 个混入成功通过校验并应用（applied +3），但探测类的
  反射验证提前装载了 `class_12279`（GameRule）、`class_2817`（ServerboundCustomPayloadPacket）、
  `class_8609` 等目标，**在全部 mixin 注册完成之前、且 `bindModLoader` 之前**触发目标变换：
  - `InterfaceMixinWeaver` 读不到模组接口字节（`RuleCategoryExtensions`、`RuleTypeExtensions`、
    `SplittablePacket`、`NetworkHandlerExtensions`、`ChannelInfoHolder` 全返回 null）→
    `GameRuleMixin` 接口织入被 `shadow skipped`，`class_12279` 缺 `RuleTypeExtensions`/
    `RuleCategoryExtensions`，frostiful/bigglobe `onInitialize` 抛 `ClassCastException`；
  - 提前变换还冻结了 `class_2817` 的混入集合：当时 attachment 的
    `ServerboundCustomPayloadPacketAccessor` 尚未注册，后续 accessor 不再应用 →
    `AttachmentChange.<clinit>` 调 accessor 接口默认方法抛
    `UnsupportedOperationException: Implemented via mixin`，`fabric-data-attachment-api-v1`
    entrypoint 失败；
  - 结果为 full screen `initialized=92 failed=3`、`root-init=17/19`（big-globe、frostiful 失败），
    单根 big-globe 也复现。
- 3) 进一步把 `bindModLoader` 提前到 registerJar 之前：接口字节恢复可读（`GameRuleMixin`
  接口织入 2/7/3、big-globe 单根 root init 通过），但**提前目标变换冻结混入集合**的问题仍在
  （`class_2817` 缺 attachment accessor，attachment init 仍失败）。
- 结论：注册期校验不能触达 `net.minecraft.*` 目标类；正确做法是**延迟到全部注册完成且
  modLoader 已绑定之后**（或在完全不加载目标类的前提下校验混入自身），并且 handler 解析
  也要能延迟。该方案本轮未完成，已**完整回退**（`MixinRegistry`/`ShadowClassLoader`/`ModLoader`
  恢复 `e5d0ae4` 状态），VerifyError 5 保持；避免带回归的“解锁”。

## 4. 自测与屏幕

### 4.1 自测

- `build/tmp/lead17/mixinself-r89f.log`：**PASS 153 / FAIL 0**；`@Final` 只对方法忽略，
  原有严格负例（含 `@Mutable`/未知注解/非法 at）全部保持。

### 4.2 全量屏幕（`screen-ad29xy6m/large/screen.log`）

- 摘要：`large 19 32 0 661`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=466`；`strict root-init=19/19`；峰值 RSS **661 MiB**（r88 656）。
- 与 r88（`screen-8beyjwzn`）对比：
  - applied：867 → **871（+4）**；lost=0；new skipped=0；
  - raw skipped rows：14 → **10**（消除 3 条 `@Final` + 1 条 `NoClassDefFoundError`；
    剩余 = abstract 4 + VerifyError 5 + SeasonHooks 无法扫描 1）；
  - abstract/interface 4 不变；`direct dispatch unavailable` 3 不变；`VerifyError` 5 不变；
    `handler skipped` 0；`spec skipped` 45 不变；`mixin inject skipped` 239 → 243
    （fish MixinVillager 4 个点未命中）；
  - 新增 4 个应用：
    - `net.fabricmc.fabric.mixin.itemgroup.CreativeModeTabAccessor` → `class_1761`：
      **2 个 accessor**（fabric item group API 的 row/column setter；`@Final` 方法）；
    - `com.faboslav.friendsandfoes.common.mixin.ServerWorldAccessor` → `class_3218`：
      **2 个 accessor**（friends 服务端世界 spawners 访问器）；
    - `com.faboslav.friendsandfoes.common.mixin.TemptGoalMixin` → `class_1391`（TemptGoal）：
      **2 个 `@ModifyReturnValue` 生效**（`method_6264`/`method_6266`）；`@WrapOperation` 方法
      未识别注解被忽略，不产生 hook；
    - `com.stevekung.fishofthieves.mixin.trading.MixinVillager` → `class_1646`（Villager）：
      接口边 1/0/0（0 方法/字段），4 个 `@Inject` 因目标点缺失全部跳过（0 有效）；
  - **TemptGoal MRV dump 验证**：单根 friends 屏幕 `screen-rtdr6tr7`（`38/38 initialized`、
    `root-init=1/1`、RSS 485）导出 `class_1391`：
    - `method_6264()` 字节码：`aload_0; sipush 128; ShadowMemory.readZ; istore_1; aload_0; iload_1;
      invokevirtual mcchajian$direct$b31ffe0:(Z)Z; istore_1; iload_1; ireturn`；
    - `method_6266()`：同形，调用 `mcchajian$direct$cdadd3a3:(Z)Z`；
    - 另有 helper `mcchajian$direct$h$5c907cc6`；证明 MRV handler 已真实复制进目标并改写返回值。
- 5 个 VerifyError 与 4 个 abstract 边界不变（见 §5）。

### 4.3 真实进服（13 根，`join-r89-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（失败集与 r88 完全一致：cc-tweaked
  `content.command_expectations_met`/`content.mod_commands_usable`、streams-reflowing
  `content.mod_blocks_visible`/`content.mod_blocks_recognized`）；时长全部正常：
  big-globe 229.2 s、graveyard 155.0 s、fish 223.3 s、artifacts 119.0 s、friends 122.2 s、
  farmers 106.2 s、magic-vibe 104.7 s、decocraft 122.4 s、roadweaver 101.7 s、
  roguelike 101.6 s、prefab 103.1 s、cc 104.6 s、streams 102.6 s；
- 新混入在真实进服根的分布：
  - `fabric itemgroup.CreativeModeTabAccessor`（2 accessor）：**13/13 根**应用；
  - `friends TemptGoalMixin`（2 个 MRV）与 `ServerWorldAccessor`（2 accessor）：
    friends-and-foes 根应用；
  - `fish trading.MixinVillager`（0 有效 + 接口 1/0/0）：fish-of-thieves 根应用；
- 13 个 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|
  mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError`）：0 运行期命中（唯一命中为 big-globe 既有
  `modifyArg skipped ... sugar capture` 说明行）；streams 根仍只有既有
  `bootstrap deferred [6]`。

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（1722 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r88 一致；日志在 `build/tmp/lead17/rel-r89-*.log` 与 `build/rel-r89/`。

## 5. 残余边界（如实）

- **VerifyError 5 未解决**：cc `DataFixersMixin`（ModifyArg at `<init>` 调用 + 验证）、
  fish `MixinDataFixers`（3 条 @Inject.at.args 全按规格跳过后类加载 VerifyError，仍整混入跳过）、
  fabric `GameRulesServiceGameRuleUpdateMixin`（1 @Inject + 1 MRV）、fabric networking
  `ServerCommonPacketListenerImplMixin`（2 @Inject）/`ServerGamePacketListenerImplMixin`（2 @Inject）。
  其中 networking/gamerule 一旦解决可带来真实网络包事件与 gamerule 类型 hook；需按 §3.2
  约束实现“全量注册后延迟校验”，不能提前加载目标类。
- **fish `MixinVillager`** 仅消除 NCDF 跳过；4 个 `@Inject` 目标点（`method_19182`/
  `method_21723` 等）在影子桩落点缺失，仍 0 有效。
- **SeasonHooksMixin** 仍扫描期失败（`@Inject.method is required`；moderner-beta compat 混入
  注解形态特殊）。
- 4 个 abstract（CarvedPumpkin、graveyard Creeper、ChunkHolder、MappedRegistry）与
  3 个 direct unavailable（artifacts LivingEntityMixin、critters LeashableMixin、fish MixinV3439）
  保持；按规格跳过 45 条不变。
- heavy 世界层/内容、ARM64/长稳边界保持。

## 6. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12z/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only large --require-roots
_JAVA_OPTIONS="-Dmixtest.dumpDir=J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/tmp/lead17/dump-r89" \
  python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12z/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only friends-and-foes --require-roots
python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary
```
