# 第 86 轮（B4-30）：混入 `<clinit>` 静态字段合并 + WRITABLE_REGISTRY 真实构造修复

基线：`9c86ec0`（B4-29：影子继承链目标方法/字段解析；applied 824 / raw skipped 86 /
abstract 8 / targets 452 / RSS 648）。本轮继续消除剩余 abstract 中的 `<clinit>` 静态字段桶：
合并混入自有静态字段声明与 `<clinit>` 初始化（含 lambda/helper、StringConcat、class literal），
并修复排查过程中发现的 `WRITABLE_REGISTRY` 影子壳绕过真实三参构造的问题。屏幕结果：
**applied 824 → 827（+3）**、**abstract 跳过 8 → 5（-3）**、**+6 个新增有效 `@Inject` 运行期
hook（2 个混入）**；19/19 root init、95/95 初始化保持；`direct dispatch unavailable` 维持 4。

## 1. 审计发现

B4-29 剩余 8 个 abstract 中 6 个为 `<clinit>` 静态字段：

- `fabric-registry-sync-v0` `MappedRegistryMixin`：`VANILLA_NAMESPACES = Set.of(...)`、
  `FABRIC_LOGGER = LoggerFactory.getLogger(MappedRegistryMixin.class)`；另有 5 个自有实例字段
  （`fabric_addObjectEvent`/`fabric_postRemapEvent`/`fabric_prevIndexedEntries`/`fabric_prevEntries`/
  `aliases`）依赖构造器初始化；
- `fabric-lifecycle-events-v1` `ChunkHolderMixin`：`fabric_CHUNK_LEVEL_TYPES = class_3194.values()`；
  另有自有实例字段 `fabric_currentEventLevelType`；
- `fabric-resource-loader-v1` `SynchronizeRegistriesTaskMixin`：`LOGGER = LoggerFactory.getLogger("...")`；
- `org.ladysnake.cca` `MixinServerScoreboard`：`componentsContainerFactory = StaticScoreboardComponentPlugin...`；
  且继承自模组混入类 `org.ladysnake.cca.mixin.scoreboard.MixinScoreboard`（父混入声明 `components`
  自有字段与 `field_13428` 等 shadow 字段）；
- `dev.streamsreflowing` `StructureMixin`：`ThreadLocal.withInitial(() -> Boolean.FALSE)`；
- `friendsandfoes` `CarvedPumpkinBlockMixin`：两个静态 `Predicate` lambda + 两个自有实例
  pattern 字段；
- `artifacts` `NearestAttackableTargetGoalMixin`：静态 `Predicate` lambda（`@ModifyArg` 指向构造器
  调用，当前不支持）。

其余 2 个 abstract：graveyard `CreeperEntityMixin`（外部 helper 签名含 Sponge `CallbackInfo`）、
`MixinServerScoreboard` 同时受父混入字段未建模影响。

## 2. 实现

### 2.1 `<clinit>` 静态初始化合并（`DirectInjectSupport`）

- 新增 `ownStaticFields(mixin, shadowFields, constants)`：非 `@Shadow`、非编译期常量的静态字段。
- `copyBlockReason` 增加 `ownStaticFields` + `staticFieldsAllowed`：
  - 自有静态字段读写（`GETSTATIC`/`PUTSTATIC`）允许，需描述符匹配且不含 Sponge/inner 类型；
  - `Ldc` class literal 允许精确本混入类（如 `LoggerFactory.getLogger(MappedRegistryMixin.class)`），
    在 rewrite 阶段改写为目标类 literal；inner class/数组/Sponge 仍拒绝；
  - 混入 `<clinit>` 走同一 `copyBlockReason`：允许静态字段、lambda、StringConcat、外部调用；
    若 clinit 不合格则 `staticFieldsAllowed=false`，引用静态字段的 handler 不进入 direct；
  - lambda 递归与 helper 递归均透传静态字段许可。
- `prepare`：
  1. 预声明目标静态字段 `mcchajian$direct$s$<hash>`（`private static synthetic`，非 final，允许
     合成初始化方法与 handler 写入）并登记映射；
  2. `collectHelpers` 沿 `<clinit>` 收集 helper/lambda（含 `lambda$static$0` 等）并复制；
  3. 将混入 `<clinit>` 以 `rewriteMethod` 改写为合成方法 `mcchajian$direct$clinit$<hash>`（字段
     映射、helper/lambda、TypeInsn、StringConcat、class literal 全部沿用现有改写），加入目标类；
  4. `injectStaticInitCall`：在目标 `<clinit>` 的每个 `RETURN` 前插入 `INVOKESTATIC` 调用合成
     初始化方法（目标无 `<clinit>` 则新建 `INVOKESTATIC; RETURN`；有 `<clinit>` 但无 RETURN 则插在
     开头）；使混入初始化在目标类初始化完成时执行；
  5. 若静态初始化复制抛异常，放弃本混入全部 direct handler（不留下半初始化状态）。
- 自测 `MixinLevelStaticInit`：`STATIC_SUPPLIER = () -> 9`、`staticCounter = supplier.getAsInt()+3`、
  `@Shadow score`；handler 在 `staticInitProbe` RETURN 写
  `staticCounter += this.score; Level.staticInitSink = staticCounter`；断言 `staticInitSink=19`
  （12+7）、目标返回值 5 不变。

### 2.2 安全边界（两次中间屏幕回归的实际教训）

第一次全量屏幕（`screen-mt91oj27`）启用全部 7 个静态混入后：initialized 95→86、failed=9、
root-init 12/19，fish/cc/thermoo/moderner-beta/corgilib/repurposed/friends 入口点失败。定位与处理：

1. **自有实例字段构造器初始化未复制**：`MappedRegistryMixin.set` 直接复制后在
   `FabricRegistryBuilder.buildAndRegister` → `class_2370.method_10272` 抛
   `Cannot invoke Event.invoker() because this.mcchajian$direct$f$ca03aa99 is null`
   （`ca03aa99` = `fabric_addObjectEvent`，本应在 3 参构造 RETURN 的 `init` handler 中赋值）。
   即使让 `WRITABLE_REGISTRY` 走三参构造后，`field_26683`（Reference2IntMap shadow 字段）仍为
   null：真实语义层 `RealShadowSemantics` 使用自己的 `REGISTRY_DATA`，不填充 shadow 字段；
   Fabric mixin 直接读 shadow map 不成立。
   → 边界：**仅当 `ownFields.isEmpty()` 时才合并 `<clinit>` 静态字段**；带自有实例字段的混入
   （MappedRegistryMixin、CarvedPumpkin、ChunkHolder）保持 abstract 跳过。
2. **模组混入类继承未建模**：`MixinServerScoreboard extends MixinScoreboard`；父混入声明的
   `components` 自有字段/`field_13428` shadow 字段不在当前 `MixinInfo` 中，静态字段放行后被误判
   为继承目标字段，4 个 handler + 1 个 ModifyArg 全部 `direct dispatch unavailable`（无崩溃但
   0 有效且计入 applied）。
   → 边界：**仅当 `mixin.superName` 为 `java/lang/Object` 或 `net/minecraft/*` 影子类时**才允许
   静态初始化合并；继承模组混入类的混入保持原 abstract 跳过。
3. 负例 `MixinLevelAbstractBad` 原用“非编译期静态字段 + shadow”，在静态字段合并后变为可直拷；
   改为**匿名内部类 + shadow**（`new Runnable() {...}`，`mixin$` inner class 仍不可直拷），
   继续验证 `target state is not merged` 拒绝。

### 2.3 WRITABLE_REGISTRY 影子壳构造修复（`ShadowClassLoader`）

- 根因：`seedStaticFields` 对 `class_2385`（WritableRegistry）壳调用
  `class_2370.getDeclaredConstructor().newInstance()`（无参影子构造），绕过三参构造；
- 改为优先调用真实 `MappedRegistry(ResourceKey, Lifecycle, boolean)`：
  `RealShadowRuntime.newResourceKey("minecraft:root","minecraft:root")` + `Lifecycle.stable()` +
  `false`，失败回退无参；再 `bindWritableRoot(value)`。使新注册表/WRITABLE_REGISTRY 的 key、
  lifecycle 与构造器 RETURN 钩子语义与真实 MC 一致（本轮的 MappedRegistryMixin 最终仍因 §2.2
  边界保持跳过，但该修复消除了注册表初始化路径的 null 字段风险；全量屏幕 19/19 验证通过）。

## 3. 验证

### 3.1 自测

- `build/tmp/lead17/mixinself-r86e.log`：**PASS 153 / FAIL 0**（r85 151；+2 为静态初始化字段/
  handler 断言；负例改为匿名内部类）。standalone 末尾仍是既有 Case 3 需 `mixtest.shadowDir` 的
  harness 错误。

### 3.2 全量重型屏幕

- 目录：`build/heavy-pack/screen-tjzao6ot/large/`；`screen-r86c-full.log`
- 摘要：`large 19 32 0 655`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=453`；`strict root-init=19/19`；峰值 RSS **655 MiB**（r85 648，同区间）。
- 与 r85（`screen-u4ce0vg9`：applied 824、raw skip 86、abstract 8、targets 452）对比：
  - applied：824 → **827（+3）**；raw skipped rows：86 → **83（-3）**；
    abstract/interface：8 → **5（-3）**；targets：452 → **453（+1）**；
    **lost=0、new skipped=0**；`VerifyError` 仍 4、`handler skipped` 0；
  - `direct dispatch unavailable`：4 → **4**（无新增；CCA MixinServerScoreboard 的 4 个 ghost
    direct 失败已通过 §2.2 边界消除）；`mixin inject skipped` 229 → 229；
    `mixin modifyArg skipped` 29 → 30（artifacts NearestAttackable 构造器 ModifyArg）；
  - 新应用（3）：
    - `dev.streamsreflowing.fabric.mixin.StructureMixin`：3 @Inject，**3 有效**（结构生成
      footprint/generation point 相关 HEAD/RETURN hook）；
    - `net.fabricmc.fabric.mixin.resource.SynchronizeRegistriesTaskMixin`：3 @Inject，**3 有效**
      （资源同步任务/registry sync 相关 handler）；
    - `artifacts.fabric.mixin.ability.creeperrepellent.NearestAttackableTargetGoalMixin`：
      0 @Inject；`@ModifyArg` 指向构造器调用 → `@ModifyArg into constructor` 跳过；
      **0 有效，如实记录**。
  - 每混入新增有效 `@Inject` 合计 **+6**（2 个混入）。
  - 剩余 abstract 5：friends `CarvedPumpkinBlockMixin`（静态 Predicate + 自有 pattern 字段）、
    graveyard `CreeperEntityMixin`（外部 Sponge CallbackInfo 签名）、fabric `ChunkHolderMixin`
    （静态数组 + 自有 event level 字段）、fabric `MappedRegistryMixin`（自有事件/缓存字段 +
    real-semantics 注册表模型）、CCA `MixinServerScoreboard`（父混入字段未建模）。

### 3.3 真实进服（13 根，`join-r86-final.log`）与单根复跑

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；首轮 11 个干净 PASS + cc-tweaked 4 项失败 + streams-reflowing 既有 2 项；
  - cc-tweaked 首轮额外出现 `client.command_tree_received`、`content.command_tree_has_mod_commands`
    且耗时 158.5 s（通常约 106 s）；随即执行单根复跑
    `heavy_join_probe.py --slug cc-tweaked`：**106.0 s，仅既有 2 项失败**
    （`content.command_expectations_met`、`content.mod_commands_usable`），command tree 两项恢复
    通过 → 判定为首轮一次性 probe/时序波动，非 B4-30 回归（`Declare Commands(0x10) nodes=225
    roots=90` 正常发出）。
  - streams-reflowing：`content.mod_blocks_visible`/`content.mod_blocks_recognized` 既有失败保持；
    新增 `StructureMixin` 3 个 hook 生效但未改变该已知内容失败。
- 各根时长（r86 首轮）：big-globe 230.9 s、graveyard 157.9 s、fish 226.1 s、artifacts 123.8 s、
  friends 122.5 s、farmers 108.6 s、magic-vibe 104.5 s、decocraft 124.9 s、roadweaver 102.9 s、
  roguelike 101.3 s、prefab 106.0 s、streams 104.3 s、cc 106.0 s（复跑）；
- 新混入在真实进服根中的分布（按 `host.log` 核对）：
  - **13/13 根**应用 `net.fabricmc.fabric.mixin.resource.SynchronizeRegistriesTaskMixin`
    （每根 3 个新增有效 `@Inject`；资源同步任务路径，无崩溃/无 VerifyError）；
  - **streams-reflowing 根**应用 `dev.streamsreflowing.fabric.mixin.StructureMixin`（3 个新增有效
    `@Inject`；结构生成 footprint/generation point hook）；
  - **artifacts 根**应用 `artifacts...NearestAttackableTargetGoalMixin`（0 有效，ModifyArg into
    constructor 跳过）；
  - `WRITABLE_REGISTRY` 真实三参构造修复在 13 根全部生效，注册表根初始化（root key/lifecycle/
    bindWritableRoot）正常；
- 13 个 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|
  mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError`）：**0 命中**（首轮 cc 的 command_tree 为 probe 层失败，无 JVM
  异常）；streams 根仍只有既有 `bootstrap deferred [6]`。

### 3.4 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（3596 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r85 一致；日志在 `build/tmp/lead17/rel-r86-*.log` 与 `build/rel-r86/`。

## 4. 残余边界（如实）

- **混入继承（模组父混入类）**：`extends MixinBase` 的混入无法读取父混入字段/方法/注解；
  CCA `MixinServerScoreboard`（父 `MixinScoreboard` 的 `components`/`field_13428`）、CCA
  `MixinWorldChunk`（`getComponentContainer` 由父/兄弟混入加入）等仍受影响。解决需在
  `MixinScanner`/`DirectInjectSupport` 中合并模组混入类父链的字段/方法/shadow 注解（通过模组
  classloader 读取字节码），并支持父 mixin 的 `<clinit>`/构造器。
- **自有实例字段初始化**：字段合并仍不带构造器初始化/字段初始值（B4-27 已声明边界）；因此
  MappedRegistryMixin、CarvedPumpkin、ChunkHolder 的静态字段虽可复制，但 handler 依赖的
  `fabric_addObjectEvent`/pattern/`fabric_currentEventLevelType` 等实例状态无法保证；
  需要复制混入构造器字段初始化或初始化器方法，同时与目标构造器顺序协调。
- **MappedRegistry 真实语义**：Fabric registry mixin 依赖 shadow `field_26683` 等映射表，而
  `RealShadowSemantics` 使用独立 `REGISTRY_DATA`；即便自有字段初始化解决，仍需将两者桥接
  （或改写 Fabric mixin 字段访问到真实注册表数据）才能安全启用 registry sync/事件。
- **`@ModifyArg` into constructor** 仍不支持（artifacts NearestAttackable 因此 0 有效）；
  `@ModifyArg at ctor call` 需处理未初始化 this 与构造器调用点。
- 其余 47 条跳过（`INVOKE_ASSIGN` 8、`@Inject.locals` 7、`STORE` 5、`LOAD` 4、`NEW` 4、
  `MV.method` 4、`@At("INVOKE")` args 3、`@Final` 3/`@WrapOperation`、`JUMP` 2、`Redirect.method` 2、
  `@Share` 1、`VerifyError` 4、`cannot scan`/NoClassDef 2 等）与既有 cc/streams 内容失败保持。
- 重型内容/世界层既有边界（模组世界生成/配方/交易驱动、`cannotDispatch` 桩、cc dump、streams
  反篡改/方块、ARM64/长稳等）保持。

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
