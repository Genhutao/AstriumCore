# 第 85 轮（B4-29）：影子继承链目标方法/字段解析 + 接口默认方法沿继承链查找

基线：`a01097a`（B4-28：lambda 复制 + 目标/接口默认方法解析；applied 788 / raw skipped 122 /
abstract 38 / targets 436 / RSS 658）。本轮修正 B4-28 的一个错误假设并打通**影子树继承链**：
影子类并非全部 `extends ShadowBase`，而是保留真实原版继承（`class_1309 extends class_1297`、
`class_1588 extends class_1314 extends class_1308`、`class_2818 extends class_2791`、
`class_3857 extends class_1682 extends class_1676 extends class_1297` 等）；B4-28 因 `hasMethod`
只查目标类自身 `methods`、且用 `subclassOfShadowTarget` 把继承目标调用一律挡掉，导致 30 个
abstract 混入仍无法复制。本轮改为沿真实父类链解析目标方法/字段与接口 default。屏幕结果：
**applied 788 → 824（+36）**、**abstract 跳过 38 → 8（-30）**、**+33 个新增有效 `@Inject` 运行期
hook（23 个混入）**、7 个接口织入（7 接口 / 16 方法 / 5 字段），19/19 root init、95/95 初始化保持。

## 1. 审计发现（r84 基线 `screen-o7k1f5f8`）

- 影子树继承实测（`javap` 头）：`class_1309 extends class_1297`；`class_1588 extends class_1314
  extends class_1308 extends class_1307`；`class_1405 extends class_1352`；`class_3857 extends
  class_1682 extends class_1676 extends class_1297`；`class_2818 extends class_2791`。只有
  `class_1297`、`class_2586`、`class_1355`、`class_1675` 等根类直接 `extends ShadowBase`。
- 因此 `extends 目标类` 的混入：
  - 未加 `@Shadow` 直接访问目标父类字段（如 `HurtByTargetGoalMixin` 的 `field_6660` 来自
    目标 `class_1405`、`EndermiteMixin`/`SilverfishMixin` 的 `field_6201` 来自祖先 `class_1308`）
    是合法 Mixin 写法；旧逻辑按 “own static/unknown field” 拒绝；
  - 未在混入声明的方法调用（如 `method_73183`、`method_6264`、`method_5959`）是继承目标方法；
    `hasMethod(target)` 只查目标自身声明而误判不可解析，旧 `subclassOfShadowTarget` 保护又
    直接把整类挡回 abstract 跳过；
  - 接口 default 方法（Fabric event、Frostiful thermoo、fish 等）可能来自目标**父类**的
    `implements`（如 `class_1297` 的接口），旧 `findInterfaceDefaultMethod` 只查目标自身
    `target.interfaces`。
- 其余 8 个 abstract 混入为真正的静态字段 `<clinit>` 初始化（ThreadLocal/Supplier/数组/Logger/
  Predicate）或外部签名含 Sponge `CallbackInfo`，本轮不动。

## 2. 实现（`DirectInjectSupport`）

### 2.1 影子继承读取（不触发类加载）

- 新增 `readHierarchyNode(internalName, resolver)`：
  - `resolver instanceof ShadowClassLoader` 时调用 `readShadowBytes` 直接读影子源文件原始字节，
    不触发 `loadClass`/`<clinit>`/混入转换，避免 transform 内重入；
  - 其他 loader 回退 `getResourceAsStream`；
  - 以 `ClassReader.SKIP_CODE|SKIP_DEBUG|SKIP_FRAMES` 解析为 ClassNode；遇
    `java/lang/Object` / `gen_nms/shadow/ShadowBase` / 缺失即停。
- `hasMethodInHierarchy(target, name, desc, resolver)`：沿 `superName` 链查目标类/父类；命中后
  rewrite 仍以 `targetInternal` 为 owner（JVM 方法解析自动沿父类链找到声明类，接收者类型合法）。
- `findFieldInHierarchy(target, name, desc, resolver)`：同理查字段；用于未加 `@Shadow` 的继承
  目标字段（读/写均可），rewrite 将 owner 改为 `targetInternal`。
- `collectInterfaceRoots` + `findInterfaceDefaultMethod`：收集混入自身/混入父类/目标/目标父类
  全部 `interfaces`，再递归查 default 方法。

### 2.2 资格检查与改写

- `copyBlockReason`：
  - 删除 `subclassOfShadowTarget` 对未声明/abstract 目标方法的全局拒绝；允许在 prepare 阶段
    按继承链解析；
  - 字段分支区分：`@Shadow` 字段、自有实例字段、编译期常量静态字段、**声明的非编译期静态字段**
    （仍拒绝）、**未在混入声明且非 shadow/own/constant 的字段**（视为继承目标字段，放行）；
  - 外部调用/字段描述符仍禁止 Sponge/inner 类型；方法描述符允许精确本混入类型（改写为目标）。
- `rewriteMethod`：
  - 字段 `owner==mixin` 且非 shadow/own/constant：
    - 若混入自身声明该字段（静态非编译期）→ 抛 `reference to own static/unknown field`；
    - 否则要求 `findFieldInHierarchy` 命中，owner 改 `targetInternal`；未命中抛
      `unresolved inherited target field` → 该 handler 记 `direct dispatch unavailable`（不崩溃）；
  - 方法 `owner==mixin` 且 helper 非具体：先 `hasMethodInHierarchy` → owner `targetInternal`
    （`INVOKESPECIAL`→`INVOKEVIRTUAL`），再查接口 default；lambda impl handle 同理，并把
    helper 映射优先于继承链同名方法；
  - 继承调用描述符中的精确 mixin 类型仍经 `rewriteMixinDescriptor` 改写。
- 自有实例字段的构造器边界保持 B4-28：无参构造器完整允许；abstract 无无参只允许非 final；
  具体类无无参整类拒绝（`MixinNoCtorThis` 负例保持）。

### 2.3 自测（151 PASS / FAIL 0）

- 影子树新增 `LevelBase`（`baseField=11`、`baseMethod()=30`、`inheritedHelper()=30`），
  `Level extends LevelBase`；`Level.inheritedHelper` 移入父类。
- 既有 `MixinLevelOwnField`（abstract，`protected abstract int inheritedHelper()`）改为经继承链
  解析父类方法，断言仍为 `ownFieldSink=42`（12+30）。
- 新增 `MixinLevelInherited extends Level`：handler 直接读写**未声明**的 `baseField`、调用
  **未声明**的 `baseMethod()`（字节码 owner 为本混入），再写 `Level.inheritedSink`；断言
  `inheritedProbe()` 结果 5 不变、`inheritedSink=41`（11+30），证明继承字段/方法均复制并作用于
  目标实例。
- 为让注册期 `Class.forName(MixinLevelInherited)` 能加载其父类 `Level`，自测 `abstractthis.jar`
  额外打入合成影子 `Level`/`LevelBase` 类（仅用于混入类加载；实际转换仍针对 ShadowClassLoader
  的真实影子目标）；`registeredCount` 仍为 5（direct-only 仍不注册 holder）。

## 3. 验证

### 3.1 自测

- `build/tmp/lead17/mixinself-r85d.log`：**PASS 151 / FAIL 0**（r84 149；+2 为继承字段/方法断言）。
- standalone 末尾仍是既有 Case 3 需 `mixtest.shadowDir` 的 harness 错误（未提供真实 397 类影子树）。

### 3.2 全量重型屏幕

- 目录：`build/heavy-pack/screen-u4ce0vg9/large/`；`screen-r85a-full.log`
- 摘要：`large 19 32 0 648`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=452`；`strict root-init=19/19`；峰值 RSS **648 MiB**（r84 658）。
- 与 r84（`screen-o7k1f5f8`：applied 788、raw skip 122、abstract 38、targets 436）对比：
  - applied：788 → **824（+36）**；raw skipped rows：122 → **86（-36）**；
    abstract/interface：38 → **8（-30）**；targets：436 → **452（+16）**；
    **lost=0、new skipped=0**；`VerifyError` 仍 4、`handler skipped` 0；
  - `direct dispatch unavailable`：1 → **4**（新增 3 个真实不可解析 handler，见 §4）；
  - `mixin inject skipped` 201 → 229（+28）；`mixin modifyArg skipped` 26 → 29；
  - **+33 个有效 `@Inject` 运行期 hook（23 个混入）**，见下表；另有 1 个新增混入仅接口织入
    （artifacts `LivingEntityMixin` 1/2/1、0 inject）；其余 12 个新应用混入 0 有效（详见下）。

| 新应用混入 | @Inject | 跳过 inject | 有效 | 备注 |
| --- | --- | --- | --- | --- |
| fabric `entity.event.effect.LivingEntityMixin` | 7 | 5 | **2** | 药水/效果事件 hook 生效 |
| frostiful `ice_skating.LivingEntityMovementMixin` | 3 | 0 | **3** | 接口织入 1/6/0 |
| frostiful `powder_snow_effects.LivingEntityPowderSnowDisabler` | 3 | 0 | **3** | 含 ModifyArg 2 跳过；接口 1/0/0 |
| friendsandfoes `PlayerEntityMixin` | 2 | 0 | **2** | |
| be.florens.expandability `swimming.LivingEntityMixin` | 2 | 0 | **2** | |
| villagertradingplus `VillagerEntityMixin` | 4 | 2 | **2** | interface 1 / modifyConstant 1 跳过 |
| fish `MixinLivingEntity` | 3 | 1 | **2** | 接口织入 1/1/1 |
| fabric networking `ServerConfigurationPacketListenerImplMixin` | 2 | 0 | **2** | 接口织入 2/4/1 |
| artifacts `HurtByTargetGoalMixin` | 1 | 0 | **1** | 未声明继承字段 `field_6660` + `method_6264`（来自 `class_1352`） |
| bigglobe `CatEntity_PetTheKitty` | 1 | 0 | **1** | 旧 subclass 保护下曾失败；`method_5711` 等经继承链解析 |
| bigglobe `ServerPlayerEntity_FixNetherRoofGlitch` | 1 | 0 | **1** | |
| friendsandfoes `BeeEntityMixin` | 2 | 1 | **1** | |
| frostiful `mob.StrayCarriesFrostArrowMixin` | 1 | 0 | **1** | `method_5864` 继承自 Entity |
| fish `MixinFishingHook` | 7 | 6 | **1** | 接口织入 1/3/2 |
| fish `MixinLevelChunk` | 1 | 0 | **1** | |
| corgilib `MixinServerLevel` | 1 | 0 | **1** | |
| ohthetreesyoullgrow `MixinServerLevel` | 1 | 0 | **1** | |
| critters `AbstractIllagerMixin` | 1 | 0 | **1** | |
| critters `EndermiteMixin` | 1 | 0 | **1** | 继承字段 `field_6201`（class_1308）+ 继承方法 `method_5959` |
| critters `NearestAttackableTargetGoalMixin` | 1 | 0 | **1** | |
| critters `NeutralMobsMixin` | 1 | 0 | **1** | |
| critters `SilverfishMixin` | 1 | 0 | **1** | 同 Endermite |
| critters `ZombifiedPiglinMixin` | 1 | 0 | **1** | |
| **合计** | 49 | 16 | **33** | 23 个混入；接口织入 7 接口 / 16 方法 / 5 字段 |

- 接口织入明细（6 个混入）：artifacts `LivingEntityMixin` 1/2/1、frostiful
  `LivingEntityMovementMixin` 1/6/0、frostiful `LivingEntityPowderSnowDisabler` 1/0/0、fish
  `MixinFishingHook` 1/3/2、fish `MixinLivingEntity` 1/1/1、fabric networking
  `ServerConfigurationPacketListenerImplMixin` 2/4/1。
- **新应用但 0 有效**的 12 个（如实记录，不把 applied 当运行期 hook）：
  friends `ChickenEntityMixin`/`RabbitEntityMixin`、frostiful `WaterPotionSoakingMixin`/
  `OcelotPlayFightMixin`/`PolarBearPlayFightMixin`/`WolfPlayFightMixin`、fish
  `MixinFallingBlockEntity`、architectury `MixinFallingBlockEntity`、fabric elytra
  `LivingEntityMixin`、fabric resource `ServerConfigurationPacketListenerImplMixin`（仅
  ModifyArg）、fabric screenhandler `ServerPlayerMixin`、CCA `chunk.common.MixinWorldChunk`
  （direct unavailable + interface skipped）。它们从 abstract/无参构造跳过变为可扫描/部分织入，
  但对应目标注入点（多为 INVOKE/TAIL 于影子桩缺失点或 modifyArg 点）尚不存在。

### 3.3 真实进服（13 根，`join-r85-final.log`）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（失败集与 r84 完全一致：cc-tweaked
  `content.command_expectations_met`/`content.mod_commands_usable`、streams-reflowing
  `content.mod_blocks_visible`/`content.mod_blocks_recognized`）；时长：
  big-globe 230.9 s、graveyard 154.5 s、fish 224.6 s、artifacts 119.9 s、friends 120.9 s、
  farmers 105.8 s、magic-vibe 104.3 s、decocraft 122.0 s、roadweaver 101.3 s、roguelike 101.3 s、
  prefab 104.1 s、cc 106.4 s、streams 103.1 s（均在既有区间内，无退化）；
- 新解析能力在真实进服根中的分布（按各根 `host.log` 的 `mixin mixin` 行核对）：
  - **13/13 根**应用 fabric `entity.event.effect.LivingEntityMixin`（每根 2 个新增有效
    `@Inject`）与 fabric networking `ServerConfigurationPacketListenerImplMixin`（每根 2 个新增
    有效 `@Inject` + 接口织入 2/4/1）；
  - **artifacts 根**：`HurtByTargetGoalMixin` 1 个有效 `@Inject`（未声明继承字段 `field_6660`
    + 继承方法 `method_6264`），expandability `swimming.LivingEntityMixin` 2 个有效 `@Inject`，
    `artifacts.mixin.ability.LivingEntityMixin` 接口织入 1/2/1（其 `handleEquipmentChanges` 仍是
    唯一新增 `direct dispatch unavailable`）；
  - **big-globe 根**：`CatEntity_PetTheKitty` 1 个有效 `@Inject`（依赖继承方法解析）、
    `ServerPlayerEntity_FixNetherRoofGlitch` 1 个有效；
  - **friends-and-foes 根**：`BeeEntityMixin` 1 个、`PlayerEntityMixin` 2 个有效；
  - **fish-of-thieves 根**：`MixinFishingHook` 1 个（接口 1/3/2）、`MixinLivingEntity` 2 个
    （接口 1/1/1）、`MixinLevelChunk` 1 个有效；`datafix.MixinV3439` 仍记
    `direct dispatch unavailable`（1 个 ModifyReturnValue 跳过，无崩溃）；
  - frostiful（ice_skating/Stray/PowderSnow）、critters（Endermite/Silverfish 等）、graveyard
    Creeper、villagertradingplus、corgilib、ohthetrees 只存在于全量组合闭包（不在 13 个 heavy
    根依赖内）；其在全量屏幕中的 20 个有效 hook 与接口织入已计入 §3.2，不计入进服覆盖；
- 13 个 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|
  mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError`）：**0 命中**（仅命中已知 skip 行）；无继承字段/方法解析导致的
  `NoSuchFieldError`/`NoSuchMethodError`/校验失败；streams 根仍只有既有
  `bootstrap deferred [6]`。

### 3.4 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2764 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r84 一致；日志在 `build/tmp/lead17/rel-r85-*.log` 与 `build/rel-r85/`。

## 4. 残余边界（如实）

- **剩余 abstract 8 个**：
  - `<clinit>` 静态字段 6：streams `StructureMixin`（`ThreadLocal` + lambda）、artifacts
    `NearestAttackableTargetGoalMixin`（`Predicate` 常量）、CCA `MixinServerScoreboard`
    （`componentsContainerFactory`）、fabric `ChunkHolderMixin`（`CHUNK_LEVEL_TYPES[]`）、fabric
    `MappedRegistryMixin`（`VANILLA_NAMESPACES`）、fabric `SynchronizeRegistriesTaskMixin`
    （`LOGGER`）、friends `CarvedPumpkinBlockMixin`（`IS_TUFF_GOLEM_*_PREDICATE`）；
  - 外部 Sponge 签名 1：graveyard `CreeperEntityMixin` 调
    `CreeperExplosionAccessor.explode(Creeper, org.spongepowered...CallbackInfo)`，外部方法描述符
    含 Sponge 类型，直拷会与自研 CallbackInfo 不兼容。
- **`direct dispatch unavailable` 4 个**：
  1. critters `LeashableMixin`（既有，`cac$preventMixedKnotAttachment` 未解析）；
  2. artifacts `LivingEntityMixin`（`handleEquipmentChanges` 调 abstract helper
     `getLastEquipmentItems()`，目标继承链与接口均无此方法；另 2 个 handler 仍生效）；
  3. fish `datafix.MixinV3439`（`fishofthieves$registerBlockEntities` 未解析）；
  4. CCA `chunk.common.MixinWorldChunk`（`getComponentContainer()`：接口织入被跳过、目标及其
     父类链无公开/默认实现；1 个 handler 未复制）。
- **仍存在的注入点缺失**：`@At("INVOKE")` 目标原版调用在影子桩中不存在（`ShadowDispatch` 替代），
  导致大量新应用混入仍 0 有效；`@At("INVOKE_ASSIGN")` 8、`@Inject.locals` 7、`STORE` 5、`LOAD` 4、
  `NEW` 4、`@At("INVOKE")` args 3、`JUMP` 2、`MV@INVOKE` 4、`Redirect.method` 2、`@Share` 1、
  `@Final` 3（TemptGoal 还需 `@WrapOperation`）等仍未实现/无点；`VerifyError` 4 由影子类继承/
  catch 类型与真实 Throwable 差异引起（`ServerCommonPacketListenerImpl`/`ServerGamePacketListenerImpl`/
  `GameRulesServiceGameRuleUpdate`/cc `DataFixersMixin`）。
- **静态 `<clinit>` 合并**是下一批 abstract 的主要入口（ThreadLocal/Logger/数组/Predicate/Supplier
  等）；需复制混入字段与 `<clinit>`/lambda helper 初始化，并处理目标已有 `<clinit>` 与顺序，
  风险高于本轮的只读解析。
- 其余既有：cc `/computercraft dump`、streams 反篡改/方块、bootstrap deferred、`@Share`/`@Desc`、
  协议/世界内容缺口等保持。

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
