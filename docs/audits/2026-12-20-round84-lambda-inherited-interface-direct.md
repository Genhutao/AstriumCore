# 第 84 轮（B4-28）：LambdaMetafactory 复制 + abstract 继承/接口默认方法解析 + StringConcat/常量字段

基线：`450e630`（B4-27，abstract 自有实例字段合并，applied 774 / skipped rows 136 / abstract skips 52 /
targets 431 / RSS 656）。本轮继续压缩 abstract 跳过桶（52 → **38**）：复制 lambda metafactory
invokedynamic，解析 `@Shadow`/abstract/继承目标方法与混入接口 default 方法，并支持 StringConcat
与编译期常量静态字段。屏幕结果：applied **774 → 788（+14）**、**13 个新增有效 `@Inject` hook**、
4 个新接口织入（4 接口 / 14 方法 / 2 字段），19/19 root init、95/95 初始化保持。

## 1. 审计发现（r83 基线 `screen-dg9xojq6`，abstract skips 52）

用 ASM 特征探针逐类统计剩余 52 个 abstract 混入（`build/tmp/lead17/features3.txt`）：

- **LambdaMetafactory** 约 23 处（绝大多数 implMethod 位于混入类自身：`lambda$...` 静态/实例
  helper，或 `this::method` 类方法引用）；
- **未声明的目标/父类方法调用**：如 `method_73183()Lclass_1937;`（6）、`method_73189`（2）、
  `method_5864`（2）、`method_5711/5829/5679/6118/6032/60457/14247` 等，以及 `@Shadow`/abstract
  声明方法（`fabric_readAttachmentsFromNbt`、`fishofthieves$getRestockableDataSet`）——其中多数是
  混入 `extends 目标类` 后调用**目标父类**方法，或混入接口的 **default 方法**；
- **自有静态字段** 8 处（Logger、Supplier、Set、ThreadLocal 等，多数字段初始化依赖 `<clinit>`）；
- **StringConcatFactory** 3 处；
- abstract/native helper 与 inner-class 等其余少量。
- 影子树特性确认：`class_1309`（LivingEntity）**没有**继承 `class_1297`（Entity）的字节码方法
  （所有影子类 `extends gen_nms.shadow.ShadowBase`），`class_1297.method_73183` 等只存在于父类影子类；
  因此给目标子类复制 handler 时，调用目标父类方法无法在目标实例上解析（JVM 类型不兼容）。
  这类 handler 只能保持整混入跳过，不能产生 phantom direct hook。

## 2. 实现

### 2.1 目标/接口默认方法解析与安全边界（`DirectInjectSupport`）

- `copyBlockReason`：
  - **abstract 或未声明的本类方法调用**不再一律按“unresolved own helper”拒绝；对**非目标子类**
    混入（`mixin.superName` 不是 `net/minecraft/...`），视为 `@Shadow` 式目标方法/接口 default
    调用，允许进入 direct 候选，交给 prepare 针对目标解析；描述符含 Sponge/inner 类型仍拒绝；
  - 对 `extends 影子目标类` 的混入，未声明/abstract 方法调用仍明确拒绝
    （`inherited target superclass method call ... (shadow tree has no superclass methods)`），
    避免标记 direct-only 后在 prepare 失败产生 `direct dispatch unavailable` 幽灵 hook；
  - 自有 **编译期常量静态字段**（`ConstantValue`：int/long/float/double/short/byte/char/boolean/String，
    非 `@Shadow`）允许只读 `GETSTATIC`，写操作拒绝；其余自有静态字段继续拒绝；
  - `StringConcatFactory.makeConcat/makeConcatWithConstants`（类型安全、bsmArgs 仅 String/Number）
    允许复制。
- 自有实例字段构造器边界：有真实无参构造器 → 允许全部自有实例字段；abstract/interface 且无无参
  构造器 → 只允许**非 final** 自有实例字段（默认值语义，如 Fabric transfer
  `AbstractFurnaceBlockEntityMixin`）；final 字段（如 `MixinNoCtorThis.seed`）或无无参构造器的
  具体类 → 拒绝合并，保留原拒绝语义。
- `prepare` 增加 `ClassLoader typeResolver` 参数；`rewriteMethod` 增加 `mixin` ClassNode、
  `ownMethods` 与常量字段映射：
  - 目标方法（`target.methods` 直接声明）→ owner 改 `targetInternal`，`INVOKESPECIAL` 转
    `INVOKEVIRTUAL`；
  - 否则在混入接口 + 目标接口中递归查找 default 方法（经
    `InterfaceMixinWeaver.readInterfaceBytes` 读取字节码，无反射加载）→ owner 改为该接口、
    opcode 改 `INVOKEINTERFACE`；
  - 编译期常量静态字段 → 目标类新增 `private static final synthetic mcchajian$direct$c$<hash>`
    并带 ConstantValue，引用改写到该字段；
  - 方法描述符中的本混入类型统一改写为目标类型（`rewriteMixinDescriptor`，同时处理 Sponge CI/CIR），
    支持“静态 lambda helper 接收 captured this 为 Mixin 类型参数”等场景；
  - `TypeInsn` 中 `checkcast/instanceof` 本混入类型改写为目标类型；inner/mixin$ 仍拒绝。

### 2.2 LambdaMetafactory 复制

- **资格**（`lambdaBlockReason` + `isLambdaMetafactory`）：仅 `LambdaMetafactory.metafactory`
  （拒绝 `altMetafactory`）；SAM/instantiated method type 不得含 Sponge/inner 类型（允许精确
  本混入类型，稍后改写为目标类型）；`indy.desc`/impl 描述符同规则；
  - implMethod handle 属本混入类：`<init>` 构造器引用拒绝；`@Shadow` 目标方法、具体 helper、
    abstract/目标方法或接口 default 均可；具体 helper 递归走 `copyBlockReason`，其内部特征
    （字段/lambda/调用）同样受检；
  - implMethod 属 inner class (`mixin$`) 拒绝；属外部类：描述符不得含 Sponge/mixin 类型，保留原
    handle 不变（如 `LevelCounts.clamp`、`class_3499$class_10326::comp_3278`）。
- **helper 收集**：`collectHelpers` 除 `MethodInsnNode` 外，也沿 `LambdaMetafactory` impl handle
  收集本混入 helper（`lambda$...` 或方法引用），递归复制。
- **字节码改写**（`rewriteMethod` 处理 `InvokeDynamicInsnNode`）：
  - `StringConcat`：改写 `indy.desc` 中精确 mixin 类型为目标类型，其余不动；
  - Lambda：改写 `indy.desc`、`bsmArgs[0]/[2]` 的 MethodType 中 mixin 类型为目标类型；
    `bsmArgs[1]` Handle：
    - owner 为本混入：desc 改写为目标类型；owner 改 `targetInternal`；若名称为 helper 则改为
      helper 在目标类中的唯一名；tag 保留 `H_INVOKESTATIC`，其余（virtual/special/interface）
      统一 `H_INVOKEVIRTUAL`；若为 shadow/target/接口 default，名称不变；
    - owner 为外部类：保持原样（资格阶段已拒绝 mixin/Sponge 类型）；
  - 复制的 helper 方法描述符同步改写为目标类型，保证 `LambdaMetafactory` 的 captured args、
    SAM/instantiated 类型与 impl handle 一致。

### 2.3 自测

- `MixinLevelOwnField`（abstract）：自有 `ownCounter` + abstract `inheritedHelper()`（目标
  `Level.inheritedHelper()`）+ `(Level)this` + StringConcat；断言目标结果 7、`ownFieldSink=42`、
  `ownfield.tag="own12"`；验证 **abstract 目标方法解析 + 自有字段 + StringConcat**。
- 新增 `MixinLevelLambda`（abstract）：`IntSupplier supplier = () -> lambdaCounter + 7;` 捕获
  `this`/自有字段，断言 `lambdaProbe()` 结果 5、`lambdaSink=7`；验证 **LambdaMetafactory 复制 +
  描述符 mixin→target 改写**。
- 负例 `MixinLevelAbstractBad` 由“lambda + shadow”（现已成为可直拷能力）改为“**非编译期常量
  自有静态字段** + shadow”，仍按 `target state is not merged` 拒绝；`MixinNoCtorThis` 继续按
  “uses this”拒绝。
- 结果：**PASS 149 / FAIL 0**（r83 146；+3 为本轮目标方法/接口/lambda 断言集合；旧负例替换）。

## 3. 验证

### 3.1 自测

- `build/tmp/lead17/mixinself-r84f.log`：**PASS 149 / FAIL 0**；standalone 末尾仍是既有 Case 3
  native `ShadowMemory` harness error（`shadow source does not exist`，仅 native 路径）。

### 3.2 全量重型屏幕

- 目录：`build/heavy-pack/screen-o7k1f5f8/large/`；`screen-r84c-full.log`
- 摘要：`large 19 32 0 658`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=436`；`strict root-init=19/19`；峰值 RSS **658 MiB**（r83 656）。
- 与 r83（`screen-dg9xojq6`：applied 774、raw skip lines 136、abstract 52、targets 431）对比：
  - applied：774 → **788（+14）**；raw skipped rows：136 → **122（-14）**；
    abstract/interface 跳过：52 → **38（-14）**；targets：431 → **436（+5）**；
    **lost=0、new skipped=0**；`VerifyError` 仍 4、`direct dispatch unavailable` 仍 **1**（无幽灵
    direct-only 失败）、handler skipped 0；
  - `mixin inject skipped` 186 → 201（+15，来自新应用混入内部仍缺失的注入点）；
  - **新增 13 个有效 `@Inject` 运行期 hook**（8 个混入）与 4 个接口织入：

| 新应用混入 | @Inject | 跳过 inject | 有效 | 其它跳过 | 接口织入 |
| --- | --- | --- | --- | --- | --- |
| fabric `StructureAccessor_UseStructureManagerInBigGlobeWorlds` | 2 | 0 | **2** | modifyArg=2 | - |
| fabric lifecycle `MinecraftServerMixin` | 11 | 6 | **5** | - | - |
| graveyard `EntityChunkUpgradeMixin` | 1 | 0 | **1** | - | - |
| graveyard `SinglePoolElementMixin` | 2 | 1 | **1** | - | - |
| glitchcore `MixinServerConfigurationPacketListenerImpl` | 1 | 0 | **1** | - | - |
| fabric crash `SystemReportMixin` | 1 | 0 | **1** | - | - |
| fabric itemgroup `CreativeModeTabMixin` | 1 | 0 | **1** | - | 1/2/1 |
| fabric object.builder `DetectorRailBlockMixin` | 1 | 0 | **1** | - | - |
| fabric attachment `EntityMixin` | 2 | 2 | 0 | - | 1/5/0 |
| fabric attachment `BlockEntityMixin` | 2 | 2 | 0 | - | 1/6/0 |
| fabric attachment `ServerLevelMixin` | 1 | 1 | 0 | interface=1 | - |
| fish `MixinAbstractVillager` | 3 | 3 | 0 | - | 1/1/1 |
| bigglobe `PlayerManager_InitializeSpawnPoint` | 0 | 0 | 0 | modifyArg=1 | - |
| frostiful `FallingBlockEntityMixin` | 0 | 0 | 0 | modifyArg=1 | - |
| **合计** | 28 | 15 | **13** | modifyArg 4 / interface 1 | 4 接口 / 14 方法 / 2 字段 |

  - 有效 hook 说明：
    - `MinecraftServerMixin` 11 个 spec 中 5 个生效（6 个 INVOKE 点 `beforeSetupServer/afterSetupServer/
      onStartTick/onEndTick/onUnloadWorldAtShutdown/endResourceReload` 因影子桩无调用点跳过）；
      `CreativeModeTabMixin`/`DetectorRailBlockMixin`/`SystemReportMixin`/`glitchcore` 的 lambda
      handler 均真实复制执行（含 lambda 捕获 `this` 的方法引用 `method_52406`）；
    - `StructureAccessor_UseStructureManagerInBigGlobeWorlds` 2 个 `@Inject` 为 lambda 驱动的结构
      查询路径；`EntityChunkUpgradeMixin`/`SinglePoolElementMixin` 为 graveyard 区块/结构逻辑；
    - 接口织入：fabric attachment Entity/BlockEntity 新增 `AttachmentTargetImpl` 的真实接口方法
      （5/6 个，含 sync/attachments accessor）；fish AbstractVillager 新增 RestockableVillager 接口
      方法/字段；CreativeModeTab 新增 `FabricCreativeModeTab` 接口方法/字段。**注意**：attachment
      的 read/write NBT 注入点仍因 `method_58690/71400` 等为 `cannotDispatch` 桩（无 RETURN/INVOKE 点）
      跳过，因此 attached data 的 NBT 持久化仍不完整；接口可调用 ≠ 完整持久化；
    - 0 有效应用：`PlayerManager_InitializeSpawnPoint`、`FallingBlockEntityMixin`（仅 ModifyArg 且
      sugar/点缺失）、`ServerLevelMixin`（Inject 点缺失 + 接口 helper 缺失）、`EntityMixin`/
      `BlockEntityMixin`（仅接口织入）、`MixinAbstractVillager`（仅接口织入）；均如实记录，不把
      applied 当作运行期 hook。

### 3.3 真实进服（13 根，`join-r84-final.log`）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（与 r83 相同范围）：
  big-globe 228.9 s、the-graveyard 155.6 s、fish-of-thieves 222.5 s、artifacts 119.8 s、
  friends-and-foes 121.5 s、farmers-delight 105.5 s、decocraft 122.7 s、magic-vibe 102.9 s、
  prefab 104.5 s、cc-tweaked 104.9 s、streams-reflowing 102.7 s、roadweaver 102.3 s、
  roguelikedungeons 100.8 s；既有已知失败不变：cc（command_expectations_met/mod_commands_usable）、
  streams（mod_blocks_visible/mod_blocks_recognized）；r83 中 friends/roguelike 的 +10 s 已恢复
  （121.5 / 100.8 s），确认当时为一次性波动；
- 新增混入在真实进服根中的分布（按各根 host.log 核对）：
  - **13/13 根**应用 fabric `attachment.EntityMixin`/`BlockEntityMixin`/`ServerLevelMixin`、
    `crash.SystemReportMixin`、`event.lifecycle.MinecraftServerMixin`、`itemgroup.CreativeModeTabMixin`、
    `object.builder.DetectorRailBlockMixin`；
  - **big-globe** 应用 `PlayerManager_InitializeSpawnPoint`、`StructureAccessor_UseStructureManagerInBigGlobeWorlds`
    （后者 2 个 lambda/结构查询 `@Inject` hook 在真实进服路径生效）；
  - **the-graveyard-fabric** 应用 `EntityChunkUpgradeMixin`（1 个有效 hook）、`SinglePoolElementMixin`
    （1 个有效 hook）；
  - **fish-of-thieves** 应用 `MixinAbstractVillager`（0 有效 inject，接口织入 1/1/1）；
  - glitchcore `MixinServerConfigurationPacketListenerImpl` 与 frostiful `FallingBlockEntityMixin`
    只存在于全量组合闭包（heavy 根未包含对应模组），不把其 hook 计入进服覆盖；
- 13 个目标 `host.log` 运行期错误模式扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|mcchajian$direct|
  Duplicate method|direct dispatch unavailable|cannot resolve capture`，排除 known skipped/config 行）：
  **0 命中**；无 lambda 引导/校验错误；streams 根仍有既有 `bootstrap deferred [6]`。

### 3.4 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2050 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r83 一致；日志在 `build/tmp/lead17/rel-r84-*.log` 与 `build/rel-r84/`。

## 4. 残余边界（如实）

- **影子树不保留原版继承链**：`extends 目标类` 的混入调用目标父类方法（`method_73183`、
  `method_5729`、`method_5864` 等）无法在目标子类实例上解析；本轮明确阻止这类 handler 进入
  direct-only（避免 phantom hook），因此 `artifacts LivingEntityMixin`、Fabric entity event
  effect/elytra、frostiful Stray、architectury FallingBlock、bigglobe Cat 等仍整混入跳过。
  根本解决需要影子树保留真实父类/super 方法转发或宿主级继承调度，而非注入器继续扩展。
- **Lambda 边界**：仅支持 `LambdaMetafactory.metafactory`；`altMetafactory`（可序列化 lambda）、
  构造器引用（`Foo::new`）、inner class impl、impl 描述符含 Sponge 类型仍拒绝；推断泛型方法
  引用（如 `class::genericMethod`）不在此轮范围。
- **自有静态字段**：仅编译期常量（ConstantValue）支持；Logger/Supplier/Set/ThreadLocal 等
  `<clinit>` 初始化字段仍阻塞（剩余 abstract 中约 8 处）。
- **接口 default 方法**：依赖 `InterfaceMixinWeaver` 已成功把接口边加到目标；若接口织入被跳过
  （如 CCA `MixinTeam.getScoreboard()` 未实现、attachment `AttachmentTargetsMixin` 缺 helper），
  相关 default 调用仍无法解析。
- **NBT/持久化目标方法为 `cannotDispatch` 桩**（`method_71400/71401/58690/5647` 等）无 RETURN/
  INVOKE 点，相关 hook 继续跳过；`@Inject.locals` 7、`@At("INVOKE_ASSIGN")` 7、`STORE/NEW/LOAD/
  JUMP`、`@Share`/`@Final`/`@Desc`、无 `@Shadow` 注解的多目标数组等仍未实现。
- 既有 cc-tweaked `/computercraft dump`、streams-reflowing 反篡改/方块缺失、bootstrap deferred
  构造器 hook 等保持。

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
