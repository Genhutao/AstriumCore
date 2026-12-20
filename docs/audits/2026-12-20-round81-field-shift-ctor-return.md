# 第 81 轮（B4-25）：`@At("FIELD")` / `@At.shift` / `@Dynamic` / 构造器 `@At("RETURN")` 与早期 registry 播种保护

基线：`c354afc`（B4-24，`@Inject TAIL` 构造器注入）。本轮围绕 r80 全量屏幕的剩余跳过桶推进：
`@At("FIELD")`（11 混入）、`@At("INVOKE_ASSIGN")`/`@At.shift` 语义、`@Dynamic`（5 混入）、以及
构造器 `@At("RETURN")` 注入（20 个被单独跳过的 handler 规格）；同时修复由此暴露的宿主
早期内置注册表播种阶段（`seedVanillaRegistry`）构造器钩子早于 MixinDispatch 注册的问题。

## 1. 审计发现（r80 基线 `screen-zawng_a4`，applied 739+9 / skipped 170 / targets 418）

- **`@At("FIELD")` 11 混入**：`artifacts invincibilityticks.LivingEntityMixin`（2 个 handler，
  `PUTFIELD field_6008:I`、opcode=181、shift=AFTER）、`artifacts umbrella
  ServerGamePacketListenerImplMixin`、`be.florens expandability ...ServerGamePacketListenerImplMixin`、
  `fabric entity.event.elytra.LivingEntityMixin`、`fabric event.lifecycle.ServerLevelMixin`、
  `fabric networking.ConnectionMixin`、`fabric registry.sync.RegistryPatchGeneratorMixin`
  （`@Redirect` at FIELD）、`fabric resource.DedicatedServerPropertiesMixin`（`@Redirect` at
  FIELD in `<init>`）、`CCA MixinChunkHolder`、`fish MixinFishingHook`（shift=AFTER,
  ordinal=1）、`fish MixinFox$MixinFoxEatBerriesGoal`。
- **`@At("INVOKE", shift=Shift.AFTER)`**：全重型包共 76 处 INVOKE/AFTER（此前扫描器把
  `shift` 当未知 int 默认 0，静默按 BEFORE 注入，语义错误）；另有 `Shift.BY`（`by=1..3`）
  与 `FIELD/BY`（client 侧）。
- **`@Dynamic` 5 混入**：`fabric entity.event.LivingEntityMixin`、`registry.sync.
  RegistrySynchronizationMixin`、`resource.conditions.DataProviderMixin`、`content.registry.
  HoneycombItemMixin`、`WeatheringCopperMixin` 的 handler 目标为合成 lambda 方法，被通用
  “未知 Sponge 注解”拒绝。
- **构造器注入 20 个被单独跳过的 handler 规格**：其中 **17 个是 `@At("RETURN")`**
  （`fabric ItemMixin`/`EnchantmentBuilderMixin`/`BlockEntityTypeMixin`/`ShapelessRecipeMixin`/
  `PackRepositoryMixin`/`biome.modification.MinecraftServerMixin`/`TheEndBiomeSourceMixin`/
  `TagsProviderMixin`、`terrablender MinecraftServerMixin`、`bigglobe` 4 个、`architectury
  MixinItem`、`corgilib`/`oh-the-trees MixinLevelChunk`、`villagertradingplus DataPackContentsMixin`、
  `streams FlowingFluidMixin`）；其余 3 个为非 RETURN 构造器注入（`bigglobe
  ServerChunkLoadingManager_InitStructureManager`、`fabric command.CommandsMixin`、
  `fabric networking.CommandsMixin`——HEAD/INVOKE 语义仍未开放）。

## 2. 实现

### 2.1 `@At("FIELD")`（`@Inject`）

- `MixinScanner`：`@At` 允许 `FIELD`；`target` 必填；支持两种 Mixin 写法
  `Lowner;field:desc` 与 `owner.Class.field:desc`（desc 可省略为通配）；解析 `opcode`
  （GETSTATIC=178、PUTSTATIC=179、GETFIELD=180、PUTFIELD=181，默认 -1 任意）、`ordinal`
  （第 N 个匹配字段指令，默认 -1 全部）、`shift`（BEFORE/AFTER；BY 见 2.2）。
- `MixinTransformer.applyField`：按字段 owner+name+desc（+opcode）匹配目标方法内
  `FieldInsnNode`；在匹配指令前（BEFORE）或后（AFTER）插入 HEAD 形观察 hook。字段指令前后
  操作数栈可能非空（receiver/写入值/读取结果），hook 为栈中性并保留原值。`ordinal` 选择
  第 N 个匹配；`target method` static + direct-only 仍拒绝；CIR/cancellable 在 FIELD 需要
  操作数栈展开 → 明确 tolerant skip（普通 CallbackInfo 观察 handler 可用）。
- `@Redirect at FIELD`（RegistryPatchGenerator/DedicatedServerProperties）仍明确拒绝
  （`@Redirect.at` 仅 INVOKE），不半实现。

### 2.2 `@At.shift`（INVOKE/FIELD）与 `BY`

- `MixinScanner` 正确解析 ASM enum（`String[]{desc,name}`）或字符串/数字：`BEFORE`（默认）、
  `AFTER`、`BY` + `by=N`；非 INVOKE/FIELD 的 AFTER/BY 明确拒绝；未知 shift 明确拒绝。
- `@Inject` INVOKE 现在真正支持 `shift=AFTER`：hook 插在匹配调用之后（栈顶可能保留调用返回值，
  hook 栈中性）；`BY=N` 在真实指令（opcode>=0）间前后移动 N 条插点。此前 76 处 INVOKE/AFTER
  被当作 BEFORE，本轮修正为真实语义；对 `cancellable/CIR` at INVOKE 的既有操作数栈边界保持拒绝。
- FIELD 同步支持 BEFORE/AFTER/BY 与 `opcode`/`ordinal`。

### 2.3 `@Dynamic`

- `MixinScanner` 忽略 Sponge `@Dynamic`（`org/spongepowered/asm/mixin/Dynamic;`）及自研
  `com.mcchajian...annotation.Dynamic` 元注解（字段/方法），handler 按普通 `@Inject` 扫描；
  不再因该元注解丢掉整个混入。

### 2.4 构造器 `@At("RETURN")`

- `applyReturn` 对 `<init>` 允许（与 TAIL 同级安全论证：所有 `xRETURN` 均在 super()/this()
  之后，this 已初始化、构造器返回栈为空；静态/直接实例 hook 均合法）。
- HEAD/INVOKE 构造器注入仍由 `checkInjectable` 默认拒绝（未初始化 this / 未证明 super() 位置）；
  `applyField` 等其它注入器构造器点仍拒绝。
- 支持 `method="<init>*"` 前缀匹配所有构造器（已有 findMethods 前缀逻辑）；自测覆盖。

### 2.5 早期内置注册表播种保护（bootstrap）

- 本轮实测发现：放开构造器 RETURN 后，`bindFireHooks` 阶段加载 Fabric FireBlockHooks 会经
  `ShadowFieldAccessRewriter` 触发 `ShadowClassLoader.findClass` → `syncBuiltinRegistryFields`
  → `seedVanillaRegistry` → 初始化 `class_3612`（Fluids）→ 执行 `FlowingFluid` 构造器 RETURN
  钩子（id 91），而此刻 `finishHandlers()` 尚未注册 MixinDispatch handler（slots=0）→
  `MixinException: mixin dispatch id 91 is not registered` → `ExceptionInInitializerError` →
  缺 `net.minecraft.class_3612`，组合包 10 个模组初始化失败（fish/bigglobe/critters/
  fabric-registry-sync 等）。
- 修复：`MixinDispatch.beginBootstrap()/endBootstrap()`（`ModLoader.loadAll` 在 `loadMixins`
  外 try/finally 包裹）。bootstrap 阶段仅对**尚未注册的 void @Inject 钩子**（`invoke`/
  `invokeArgs`）安全 no-op，并记录延后 id；`endBootstrap` 打印
  `[mixin] bootstrap deferred N constructor hook id(s) until handler registration completes: [...]`；
  结束后所有未注册 id 恢复严格报错，**不掩盖真实 handler 注册失败**；ModifyVariable/ModifyArg/
  Redirect 等非 void 钩子不在此豁免范围（它们在构造器点本来也被拒绝）。
- 验证日志：`[mixin] bootstrap deferred 1 constructor hook id(s) ... [91]`（streams
  FlowingFluid 构造器在早期 seeding 时延后；后续实际 Fluid 构造执行正常）。这是宿主引导顺序的
  真实边界，已归档而非假装执行。

### 2.6 自测

- `annotation/At` 增加 `Shift` 枚举（BEFORE/AFTER）与 `opcode`；新增 `annotation/Dynamic`。
- `MixinLevelField`（concrete no-arg，全部 direct-only）：
  - `fieldWriteProbe(int)` PUTFIELD（opcode=181）：BEFORE 直接 handler 读旧值 **0**；AFTER 直接
    handler 读新值 **7**；目标方法结果保持 **8**；
  - `staticReadProbe()` GETSTATIC（opcode=178、ordinal=0、shift=AFTER）：目标结果保持 **5**，
    AFTER 直接 handler 读取静态字段值 **5**（验证栈顶有返回值时栈中性）；
  - `invokeAfterProbe(int)` INVOKE helper + shift=AFTER：目标结果保持 **11**（helper(5)=10），
    AFTER 直接 handler 在目标实例执行；
  - `@Dynamic` 标记在 `beforeWrite` handler 上，确认扫描忽略且注入照常。
- `MixinDirectCtor` 新增 `@At("RETURN")` 直接 handler 与 `method="<init>*"` 通配直接 handler，
  断言属性为 true（均仅 direct-only，不新增 dispatch 注册，`registeredCount()==3`）。

## 3. 验证

### 3.1 自测

- `build/tmp/lead15/mixinself-r81h.log`：**PASS 141 / FAIL 0**（standalone；末尾仍是 Case 3 需要
  native `ShadowMemory` 池的既有 harness error）。新增 FIELD/shift/opcode/ordinal/构造器 RETURN/
  通配/Dynamic 断言全部 PASS；既有 132 断言全部保持。

### 3.2 全量重型屏幕（最终修复后）

- 目录：`build/heavy-pack/screen-yvmz1tu2/large/`；`screen-r81d-full.log`
- 摘要：`large 19 32 0 647`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=422`；`strict root-init=19/19`；峰值 RSS **647 MiB**（r80 642 MiB）。
- 与 r80（`screen-zawng_a4`，applied 739+9、skipped 170、targets 418）对比：
  - applied：739 → **748**（+own-target 9，共 757）；skipped：170 → **161**；**lost = 0**；
    **newly skipped = 0**；`mixin-targets` 418 → **422**；`mixin handler skipped` 0；
  - 9 个新应用混入 = 5 个 FIELD（`artifacts invincibilityticks.LivingEntityMixin`、`artifacts
    umbrella ...`、`be.florens expandability ...`、`fabric event.lifecycle.ServerLevelMixin`、
    `CCA MixinChunkHolder`）+ 4 个 Dynamic（`fabric content.registry.HoneycombItemMixin`、
    `WeatheringCopperMixin`、`registry.sync.RegistrySynchronizationMixin`、`resource.conditions.
    DataProviderMixin`）；`@Dynamic` 的 `fabric entity.event.LivingEntityMixin` 进而推进到下一个
    真实阻塞 `@ModifyVariable.method`（多目标数组），仍跳过；
  - **如实：以上 9 个新应用混入的 FIELD/Dynamic 注入点在当前宿主全部 `inject skipped`
    （target field access / call point 未出现在生成的 ShadowDispatch 影子方法体中，0 个有效运行期
    hook）**。本轮 FIELD/Dynamic/AFTER 的意义是真实 Mixin 语义支持与 selftest 验证；对当前生成的
    影子桩，只有 HEAD/TAIL/RETURN/ModifyVariable-HEAD 等桩边界点可直接生效。不能把 +9 applied
    当作运行期效果；
  - **真实生效增益：17 个此前被跳过的构造器 `@At("RETURN")` handler 规格现已执行**（r80 构造器
    跳过 20 条 → r81 仅余 3 条非 RETURN：`bigglobe ServerChunkLoadingManager_InitStructureManager`、
    `fabric command.CommandsMixin`、`fabric networking.CommandsMixin`）。覆盖：
    `architectury MixinItem`、`fabric ItemMixin`、`fabric EnchantmentBuilderMixin`、
    `fabric BlockEntityTypeMixin`、`fabric ShapelessRecipeMixin`、`fabric PackRepositoryMixin`、
    `fabric biome.modification.MinecraftServerMixin`、`fabric TheEndBiomeSourceMixin`、
    `fabric datagen.TagsProviderMixin`、`terrablender MinecraftServerMixin`、
    `villagertradingplus DataPackContentsMixin`、`corgilib`/`oh-the-trees MixinLevelChunk`、
    `bigglobe` 3 个（`DimensionOptions_CheckHeights`、`PlayerEntity_TrackWaypoints`、
    `ServerWorld_SpawnEnderDragonInBigGlobeWorlds`）、`streams FlowingFluidMixin`。这些构造器 RETURN 存在于影子桩且无 point-matching 依赖，真实在
    服务器启动/注册路径执行；
  - 其余构造器 RETURN 混入如 CCA `MixinEntity`/`MixinServerScoreboard`/`MixinTeam` 仍因
    abstract 安全门控（不可复制 this）跳过；`MixinBlockEntity` 仍因 `@Inject.method` 多目标
    数组跳过；`MixinScoreboard` 因 `@ModifyVariable @At("INVOKE")` 跳过——均非 RETURN 阻塞；
  - 新兴错误/边界：`@Inject into constructor` 20→3；`VerifyError` 仍 4 个既有；direct dispatch
    unavailable 仍 1 个 CCA Leashable；无 ClassCast/ClassFormat/重复方法；bootstrap 日志 1 条
    （id 91）。

### 3.3 真实进服（13 根，`join-r81-final.log`）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`，**11 个干净 PASS**：big-globe 228.6 s、fish-of-thieves 223.6 s、
  the-graveyard-fabric 154.6 s、friends-and-foes 122.1 s、decocraft 122.4 s、artifacts 119.5 s、
  farmers-delight 105.5 s、prefab 104.0 s、magic-vibe 102.5 s、roadweaver 101.8 s、
  roguelikedungeons 100.1 s，`failed_checks=[]`；
- `cc-tweaked` 105.4 s、`streams-reflowing` 102.5 s 仍为既有 round55 缺口（失败项与 r77-r80
  完全一致：cc `command_expectations_met/mod_commands_usable`；streams `mod_blocks_visible/
  mod_blocks_recognized`）；
- `streams-reflowing/host.log` 记录 `[mixin] bootstrap deferred 1 constructor hook id(s) until
  handler registration completes: [6]`，随后 root init / JOIN / 世界命令均通过；其余 12 根
  闭包无 streams，无 bootstrap deferral。17 个构造器 RETURN handler 在真实进服的服务端构造
  路径（Item/附魔/方块实体类型/配方/资源包/服务器配置/区块等）执行，未出现异常；
- 13 个目标 `host.log` 模式扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  ClassFormatError|NoClassDefFoundError|mcchajian$direct|Duplicate method|direct dispatch
  unavailable|cannot resolve capture`，排除已知 `skipped`/`mixin config` 行）：**0 命中**。
  耗时与 r80 同目标在 +0.1~+2.6 s 内（fish +2.6 s、decocraft +2.2 s、friends +1.5 s，其余接近）。

### 3.4 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（1799 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r80 一致；日志在 `build/tmp/lead15/rel-r81-*.log` 与 `build/rel-r81/`。

## 4. 残余边界（如实）

- 生成影子树的方法体是 ShadowDispatch 桩，不包含原版字段访问/调用点；因此 FIELD/INVOKE/
  INVOKE_ASSIGN/Redirect/ModifyArg 等基于指令匹配的注入点在真实模组上多为 `point not found`。
  本轮 FIELD/Dynamic 新增 9 个 applied 混入但 **0 个新有效运行期 hook**；要使其生效需要真实
  Minecraft 方法体影子树或宿主级字段/调用回调，不是继续放宽扫描器能解决的。
- 构造器：TAIL/RETURN 已支持（RETURN 17 个实际规格生效）；HEAD/INVOKE 仍拒绝（未初始化 this
  语义）；`@Inject.locals`（7）、`@At("INVOKE_ASSIGN")`（7）、`STORE`（5）、`NEW`（4）、
  `LOAD`（3）、`JUMP`（2）、多目标 `method=` 数组（Inject 4 / Redirect 4 / ModifyArg 2 /
  ModifyVariable 1）、`@Share/LocalRef`（ItemStackMixin）仍待实现。
- `@At.shift=BY` 仅用于 INVOKE/FIELD 且按真实 opcode 指令步进近似（Mixin 内部指令/标签计数
  细节可能不同）；当前应用范围内未出现 BY 点命中，仅用于避免跳过整混入。
- bootstrap 阶段早期 seeding 构造的 Fluid 等对象跳过尚未注册的 void 构造器 hook（id 91），
  之后正常执行；若某模组依赖 in-seed 构造器副作用需后续把 handler 注册提前到 seeding 之前。
- 既有 cc-tweaked `/computercraft dump`、streams-reflowing 反篡改/方块缺失不变。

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
