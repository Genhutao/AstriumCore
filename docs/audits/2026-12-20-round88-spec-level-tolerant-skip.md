# 第 88 轮（B4-32）：Sponge 混入按注入规格容错跳过 + CCA 记分板父/子混入联动

基线：`9c0628d`（B4-31：父目标优先加载 + 继承链读变换后字节；applied 827 / raw skipped 83 /
abstract 5 / targets 453 / direct unavailable 3 / VerifyError 4 / RSS 657）。本轮把“Sponge
混入里单条不支持规格 → 整条混入被跳过”改为**按规格跳过并记录**，让同一混入中其他受支持
handler/接口织入仍能应用；同时放宽父混入静态字段边界，使 CCA `MixinScoreboard` 与
`MixinServerScoreboard` 父子链生效。屏幕结果：**applied 827 → 867（+40）**、**raw skipped
83 → 45（-38）**、45 条按规格跳过、**+12 个新增有效 `@Inject`（7 个混入）**、3 个接口织入
（3 接口 / 2 方法 / 2 字段）、abstract 5 → 4；19/19 root init、95/95 初始化保持。

## 1. 审计发现

- B4-31 仍有 83 条 raw `mixin skipped`，其中约 45 条是**单条不支持的注入规格**导致整个混入被
  `MixinScanner` 在扫描期抛 `UnsupportedMixinFeatureException` 放弃：
  - `@Inject` 25 条：`@At("INVOKE_ASSIGN")` 8（含 CCA `block.common.MixinWorldChunk`、fabric
    transfer、friends、bigglobe 等）、`@Inject.locals` 7、`@At("STORE")` 5、`@At("LOAD")` 4、
    `@At("NEW")` 4、`@At("JUMP")` 2、`@At("INVOKE")` args 3 等；
  - `@ModifyVariable` 15 条：`@At("INVOKE")` 等（含 **CCA `MixinScoreboard#unpackComponents`**；
    它被整条跳过导致父混入字段/接口未织入 `class_269`，连带子混入 `MixinServerScoreboard`
    4 个 handler 全部无法解析）；
  - `@Redirect` 3 条、`@ModifyArg` 2 条（非 INVOKE/非 BEFORE 等）。
- 这些规格在影子桩上大多本来就找不到原始 INVOKE/STORE 点（目标体是 `ShadowDispatch`/桩），
  整条混入放弃反而损失同混入里可用的 HEAD/RETURN/FIELD 等 handler 与接口织入。

## 2. 实现

### 2.1 `MixinScanner` 按规格容错（第 88 轮）

- `Scan` 增加 `deferredSpecs` 列表；新增 `addOrDefer(list, kind, location, Supplier<T>)`：
  - 正常构建成功 → 加入规格列表；
  - 捕获 **`UnsupportedMixinFeatureException`**：若 `spongeMixin`（类上有 Sponge `@Mixin`）
    则记录 `kind + " " + location + ": " + message` 到 `deferredSpecs` 并**仅跳过该规格**；
    自研注解混入（非 Sponge）仍按原样抛出（保留 selftest 负例严格语义）。
- 覆盖 6 个注入器规格构建循环：`@Inject`、`@ModifyVariable`、`@ModifyArg`、`@Redirect`、
  `@ModifyConstant`、`@ModifyReturnValue`。`@At` 选择器/target/ordinal/shift/opcode、`@At.args`、
  `@ModifyVariable @At("INVOKE")`、sugar 捕获等在 `build*` 内抛出的不支持异常都按规格降级。
- 方法级/类级未知注解（如 `@WrapOperation`、`@Share` 签名糖、`@Overwrite` 冲突）仍在扫描期
  抛异常整混入跳过（未改变）；`MixinException` 语法错误仍严格失败。
- `MixinInfo` 增加不可变 `skippedSpecs` 字段/getter（构造器末参，旧委托构造器补空表）；
  `MixinRegistry.registerMixinScanned` 对每条记录 `notes.add("mixin spec skipped <fqn>: ...")`，
  屏幕日志逐条可审计（45 条）。

### 2.2 父混入静态字段边界放宽（`DirectInjectSupport`）

- B4-30 曾用 `mixinSuperclassModeled`（父类必须 Object/影子目标）拒绝“继承模组父混入”的静态
  字段，防止父混入未应用时子 handler 误解析；B4-31 父目标优先 + 变换后字节 + §2.1 让父
  `MixinScoreboard` 正常应用到 `class_269`（接口织入 1/1/1：`components` 字段、
  `getComponentContainer`、`ComponentProvider` 边）后，子 `MixinServerScoreboard` 目标
  `class_2995 extends class_269`：
  - 父混入字段 `components` → `findFieldInHierarchy` 读变换后 `class_269` 字节命中；
  - 父混入方法 `getComponentContainer()` → `hasMethodInHierarchy` 命中；
  - 子自有静态字段 `componentsContainerFactory`（子 `<clinit>` 初始化）→ 允许合并。
- 将 `staticInitAllowed` 首个条件由 `ownStaticFields.isEmpty() || (ownFields.isEmpty() &&
  mixinSuperclassModeled)` 简化为 `ownStaticFields.isEmpty() || ownFields.isEmpty()`；
  **自有实例字段 guard 保留**（MappedRegistry/CarvedPumpkin/ChunkHolder 仍排除）。
- 若父混入仍无法应用/字段未织入，子 handler 在 prepare 阶段仍按
  `direct dispatch unavailable` 逐条跳过，不崩溃。

## 3. 自测与严格负例

- 自测 `build/tmp/lead17/mixinself-r88b.log`：**PASS 153 / FAIL 0**（未增计数）。
- 自研注解混入的负例（`MixinBadAt`、`MixinBadRedirect`、`MixinBadModifyAt`、
  `MixinBadHandlerSig` 等）仍期望扫描期抛出不支持异常并全部通过，证明按规格容错只作用于
  Sponge 注入规格，不放松自研混入严格判定。

## 4. 验证

### 4.1 全量重型屏幕

- 目录：`build/heavy-pack/screen-8beyjwzn/large/`；`screen-r88b-full.log`
- 摘要：`large 19 32 0 656`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=465`；`strict root-init=19/19`；峰值 RSS **656 MiB**（r87 657）。
- 与 r87（`screen-g_79cvor`：applied 827、raw skip 83、abstract 5、targets 453、direct unavailable
  3、VerifyError 4）对比：
  - applied：827 → **867（+40）**；raw skipped rows：83 → **45（-38）**；
    `mixin spec skipped` 45 条（`@Inject` 25 / `@ModifyVariable` 15 / `@Redirect` 3 /
    `@ModifyArg` 2）；abstract/interface：5 → **4**；targets：453 → **465（+12）**；
    **lost=0、new skipped=0**；`direct dispatch unavailable` 3 → **3**（无新增）；
    `VerifyError` 4 → **5**（fish `datafix.MixinDataFixers` 以前在扫描期因 `@Inject.at.args`
    整混入跳过；本轮 3 条规格全部按规格跳过后再加载类触发既有 VerifyError，仍整混入跳过，
    混入名称集合不变，仅原因行变化）；`handler skipped` 0；
  - **+12 有效 `@Inject`（7 个混入）**：
    - bigglobe `MobSpawnerLogic_SpawnLightning`：2/2；
    - friends `PatrolSpawnerMixin`：1/1；
    - fish `animal.MixinBee$MixinBeeGrowCropGoal`：1/1；
    - fish `level.MixinServerLevel`：1/2（另 1 跳点）+ 接口织入 1/1/1；
    - fabric `entity.event.LivingEntityMixin`：2/6（4 个 `@Redirect` 跳点）；
    - CCA `MixinScoreboard`：1/1 + 接口织入 1/1/1；
    - CCA `MixinServerScoreboard`：**4/4**（`initComponents`/`setDirty`/
      `readComponents`/`syncTeamComponents` 等全部生效；`writeComponents` ModifyArg 点缺失跳过）；
  - 接口织入 3 个混入（3 接口 / 2 方法 / 2 字段）：`fish MixinServerLevel` 1/1/1、
    `CCA MixinScoreboard` 1/1/1、`fabric item.ItemStackMixin` 1/0/0（0 有效 hook）；
  - **新应用 40 个中 32 个 0 有效**（如实记录）：多数是原规格被按规格跳过、剩余 handler 在影子
    桩上无点（如 fabric `PathfindingContextMixin`/`IdDispatchCodecMixin`/`RegistryPatchGeneratorMixin`/
    `SimpleReloadInstanceMixin`/`PackMixin`/`BucketItemMixin`/`HopperBlockEntityMixin`、architectury
    `MixinBlockItem`/`MixinBucketItem`/`MixinCommands`/`MixinPatrolSpawner`/`MixinServerPlayerGameMode`、
    artifacts `LivingEntitiesMixin`/`ItemStackMixin`、friends `PointOfInterestTypesMixin`/
    `VillagerTaskListProviderMixin`、bigglobe `EndPortalBlock_*`/`OceanMonumentGeneratorBase_*`、
    repurposed `LocateCommandMixin`、critters `LivingEntityMixin`、farmersdelight
    `CuttingBoardDispenserMixin`/`CropBlockMixin`、CCA `block.common.MixinWorldChunk`/`MixinChunkHolder`
    等）；applied 计数不等于有效 hook；
  - 剩余 abstract 4：friends `CarvedPumpkinBlockMixin`（静态 Predicate + 自有 pattern 字段）、
    graveyard `CreeperEntityMixin`（外部 Sponge CallbackInfo 签名）、fabric `ChunkHolderMixin`
    （静态数组 + 自有 event 字段）、fabric `MappedRegistryMixin`（自有事件/缓存字段 +
    real-semantics 注册表数据 vs shadow 映射表）。
- 规格跳过例（CCA `MixinScoreboard`）：
  `spec skipped ... @ModifyVariable ...#unpackComponents(...): unsupported '@ModifyVariable
  @At("INVOKE")'`；其余 handler/接口照常应用。

### 4.2 真实进服（13 根，`join-r88-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（失败集与 r87 完全一致：cc-tweaked
  `content.command_expectations_met`/`content.mod_commands_usable`、streams-reflowing
  `content.mod_blocks_visible`/`content.mod_blocks_recognized`）；时长全部在常规区间：
  big-globe 230.9 s、graveyard 158.8 s、fish 224.5 s、artifacts 122.3 s、friends 123.5 s、
  farmers 107.3 s、magic-vibe 104.5 s、decocraft 123.1 s、roadweaver 103.1 s、
  roguelike 101.8 s、prefab 108.7 s、cc 110.4 s、streams 106.0 s；
- 本轮新增有效/接口混入在真实进服根中的分布：
  - **13/13 根**：fabric `entity.event.LivingEntityMixin`（每根 2 个新增有效 `@Inject`；
    4 个 @Redirect 仍跳点）、fabric `item.ItemStackMixin`（接口织入 1/0/0，0 hook）；
  - **big-globe**：`MobSpawnerLogic_SpawnLightning`（2 个新增有效 hook）；
  - **friends-and-foes**：`PatrolSpawnerMixin`（1 个有效 hook）；
  - **fish-of-thieves**：`animal.MixinBee$MixinBeeGrowCropGoal`（1 个有效）、
    `level.MixinServerLevel`（1 个有效 + 接口织入 1/1/1）；
  - CCA `MixinScoreboard` / `MixinServerScoreboard`（5 个有效 hook + 接口 1/1/1）只在全量组合
    闭包中包含 `cardinal-components-scoreboard` 模块，13 个 heavy 根不含该模块，不计入进服覆盖；
  - 其余 30+ 个 0 有效部分应用混入在各根分布，均无运行期报错；
- 13 个 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|
  mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError`）：**0 命中**（仅已知 skip 行）；streams 根仍只有既有
  `bootstrap deferred [6]`。

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2266 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r87 一致；日志在 `build/tmp/lead17/rel-r88-*.log` 与 `build/rel-r88/`。

## 5. 残余边界（如实）

- **按规格容错仅覆盖扫描期 `build*` 内的 `UnsupportedMixinFeatureException`**：
  - 方法/类级未知注解（MixinExtras `@WrapOperation`、`@Share` 参数糖、`@Overwrite` 冲突、
    handler 签名非法等）仍整混入跳过；`@Inject.locals` 若在参数注解阶段抛错也仍可能整混入
    跳过（部分 MixinExtras `@Local/@Share` 签名糖未按规格化）。
  - 被跳过的规格 handler 不再分配/注册 dispatch id；同混入其余受支持 handler 正常。
- **32 个新应用 0 有效**：影子桩缺少原版 INVOKE/STORE/LOAD/NEW/JUMP 或 ModifyArg 调用点；
  按规格跳过只让混入“部分应用”，不创造注入点。
- **剩余 abstract 4 + direct unavailable 3**（artifacts `getLastEquipmentItems` 无实现来源、
  critters `LeashableMixin`、fish `MixinV3439`）保持；`VerifyError` 5（其中 fish
  `MixinDataFixers` 为既有类加载验证失败，本轮仅改变跳过阶段）。
- **模组混入类继承仍仅通过“父混入独立应用到父目标”间接生效**：同一目标上的 `extends MixinBase`
  （如 fabric attachment 子混入）不合并父混入字段/handler；CCA 记分板可行是因为父
  `MixinScoreboard` 目标 `class_269` 正好是子目标 `class_2995` 的父类。
- 其余重型内容/世界层、ARM64/长稳边界保持。

## 6. 复现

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
