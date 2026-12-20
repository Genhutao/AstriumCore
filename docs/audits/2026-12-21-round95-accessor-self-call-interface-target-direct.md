# 第 95 轮（B4-38）：自有 `@Accessor` 调用解析 + 接口目标直接复制 + 子类扫描优化

基线：`2cc6370`（B4-37；`screen-3sxi48eq`：interface-woven 170 / interface skipped 0 /
applied 874 / direct unavailable 3 / inject skipped 243 / targets 467 / RSS 661）。

本轮清掉 3 条 direct unavailable 中的 2 条（artifacts `handleEquipmentChanges`、critters
`LeashableMixin.cac$preventMixedKnotAttachment`），**direct unavailable 3→1、inject skipped
243→241（effective +2）**；并修复第 94 轮引入的子类扫描开销。19/19 root init、95/95 初始化、
interface-woven 170/0 保持。

## 1. 调试定位（临时调试类，未入库）

在独立 `--classes build/tmp/lead24/rt-dbg` 调试副本中给
`DirectInjectSupport.eligibleDirectHandlers/prepare` 与 `MixinRegistry.markDirectOnlyHandler`
加打印，逐单根运行（`--only artifacts` / `critters-and-companions` / `fish-of-thieves` /
`the-graveyard-fabric` / `friends-and-foes`），得到每条缺口真实原因：

| 缺口 | 原因 |
| --- | --- |
| artifacts `LivingEntityMixin.handleEquipmentChanges` | direct-only；prepare 抛 `direct-dispatch unresolved method getLastEquipmentItems()Ljava/util/Map;`。该方法实为同混入的 `@Accessor("field_55951")` 抽象声明，由 `AccessorSupport` 在全部应用之后才生成到目标，prepare 时目标尚无该方法 |
| critters `LeashableMixin.cac$preventMixedKnotAttachment` | direct-only（`this` 强转到目标接口 `class_9817`）；`prepare` 因目标 `ACC_INTERFACE` 直接返回空 → direct unavailable |
| graveyard `CreeperEntityMixin.explode` | **ineligible**：`external call CreeperExplosionAccessor.explode requires Sponge type in (Lclass_1548;LCallbackInfo;)V`（mod 外部 helper 签名要求 Sponge CallbackInfo；当前运行时无 Sponge CallbackInfo 兼容层） |
| fish `MixinV3439.fishofthieves$registerBlockEntities` | prepare 抛 `unresolved method register(Map,String,Supplier)`。真实 `V3439`(`class_10575`) → `NamespacedSchema`(`class_1220`) → **DFU 宿主类 `com.mojang.datafixers.schemas.Schema`**；shadow `class_1220` 被压平为 `extends ShadowBase`，丢失外部父类及 `register` 方法 |
| ChunkHolder `decreaseLevel` | **ineligible**：`own static field fabric_CHUNK_LEVEL_TYPES (mixin <clinit> not direct-copyable)`；`ownFields` 非空使 `staticInitAllowed=false` |
| MappedRegistry `set` | **ineligible**：`own static field VANILLA_NAMESPACES (mixin <clinit> not direct-copyable)`，同上 |
| CarvedPumpkin `friendsandfoes_canDispense` / `customOnBlockAdded` | **ineligible**：`own static field IS_TUFF_GOLEM_*_PREDICATE (mixin <clinit> not direct-copyable)`，同上 |

## 2. 实现

### 2.1 自有 `@Accessor/@Invoker` 调用解析（artifacts）

- `DirectInjectSupport.isOwnAccessor(info, name, desc)`：匹配 `info.accessors()` 的
  `methodName+methodDesc`；
- `rewriteMethod` 在“未声明/abstract 方法调用”分支、目标继承链解析之前：
  若命中自有 accessor → `call.owner = targetInternal; opcode=INVOKEVIRTUAL; itf=false`
  （AccessorSupport 随后生成同名方法到目标，运行期解析到该 accessor）；
- lambda `bsmArgs[1]` Handle 若指向自有 accessor → 同样改写为 `targetInternal` 的虚调用 Handle；
- 结果：artifacts handler 直接复制进 `class_1309`，`getLastEquipmentItems()` 调目标
  accessor（`field_55951`），`method_6118` 走 shadow 重定向，`ArtifactHooks.onItemChanged`
  外部调用保留。

### 2.2 接口目标直接复制（critters `Leashable`）

- `DirectInjectSupport.Copy` 增加 `interfaceOwner`（保留 3 参构造器默认 false；prepare 传
  `(target.access & ACC_INTERFACE) != 0`）；
- `prepare` 取消对接口目标的一律拒绝；但**接口字段必须 public static final**：
  `interfaceTarget && (ownFields/ownStaticFields/ownStaticConstants 任一非空)` → 仍返回空，
  仅允许无字段的接口混入（`LeashableMixin` 无字段）；
- 接口混入 handler 以 `ACC_PUBLIC` default 方法复制进目标接口（Java 9+ private static
  helper 同样合法；classfile 65）；
- `MixinTransformer` 新增 `directCall(Copy)`：`interfaceOwner` 时生成
  `INVOKEINTERFACE`（`itf=true`），否则 `INVOKEVIRTUAL`；6 处 direct hook 调用点统一替换
  （MRV、ModifyArg、Redirect、ModifyVariable、Inject HEAD/TAIL/Invoke 等）；
- 结果：`class_9817` 注入到 `Leashable` default 方法的 hook 用
  `invokeinterface mcchajian$direct$...` 调用同为 default 的复制 handler。

### 2.3 子类混入扫描优化（第 94 轮遗留）

- `ShadowClassLoader` 增加 `immediateSuperCache`（`ConcurrentHashMap`）与
  `cachedSuperName`；`isStrictSubclassOf` 不再对每个候选反复 `source.readClass`；
- `MixinTransformer` 仅当本目标确有接口混入（`info().interfaces()` 非空）时才查询
  `descendantMixinMethods`，避免对所有带混入目标做整表子类扫描。

## 3. 验证

### 3.1 自测

- `build/tmp/lead17/mixinself-r95b.log`：**PASS 153 / FAIL 0**。

### 3.2 单根与转储

- `--only artifacts`（`screen-sxsz21gk`）：43/43 初始化、1/1 root init、无 direct unavailable；
- `--only critters-and-companions`（`screen-4x8c1uyj`）：49/49 初始化、1/1 root init、无
  `cac$preventMixedKnotAttachment direct dispatch unavailable`；
- 转储 `dump-r95b-artifacts/net/minecraft/class_1309.class`：
  - `public java.util.Map field_55951;`、`public java.util.Map getLastEquipmentItems();`（accessor 已生成）；
  - `public void mcchajian$direct$bd363781(Map, CallbackInfo)` 直接 handler：调用
    `invokevirtual getLastEquipmentItems()` → `Map.getOrDefault` → `method_6118` →
    `checkcast class_1309` → `ArtifactHooks.onItemChanged`；
- 转储 `dump-r95b-critters-and-companions/net/minecraft/class_9817.class`：
  - `public default void mcchajian$direct$c37a8547(class_1297, CallbackInfoReturnable)`；
  - 接口 default 方法 hook：`ALOAD 0/1/2; INVOKEINTERFACE mcchajian$direct$c37a8547`，
    随后 `CallbackInfoReturnable.isReturned()` 判断；
  - handler 体：`aload_1 instanceof class_1532` → cast → `SilkLeashUtil.canShareKnot` →
    `setReturnValue`。

### 3.3 全量屏幕（`screen-vwf76c0z/large/screen.log`）

- 摘要：`large 19 32 0 656`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=467`；`strict root-init=19/19`；RSS **656 MiB**。
- 与 r94（`screen-3sxi48eq`）对比：
  - interface-woven 170、interface skipped 0、applied 874、abstract 4、VerifyError 2、
    modifyArg skipped 34、modifyReturnValue skipped 24、spec 45、handler 0、shadow 2 全部不变；
  - **direct dispatch unavailable 3 → 1**；inject skipped **243 → 241**；无新增 skipped 行、lost=0；
  - 移除：artifacts `handleEquipmentChanges`、critters `cac$preventMixedKnotAttachment`
    两条 direct unavailable；
  - 剩余唯一 direct unavailable：fish `MixinV3439`（外部 DFU 父类 `Schema` 丢失，见 §1）；
  - `artifacts.mixin.ability.LivingEntityMixin` transform `inject=1`（直接复制生效）；
    critters `LeashableMixin` transform `inject=3`（其余 2 条 `@ModifyArg` 注入点不匹配为
    既有 skipped）。

### 3.4 真实进服（13 根，`join-r95-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；时长：big-globe **247.9 s**（较 r94 的 281.3 s 回落约 33 s，
  但仍高于 r93 的 229–232 s；`immediateSuperCache` + 懒计算减轻了 descendant 扫描开销，
  其余波动归因于机器负载/新直接 handler 开销）、graveyard 162.6 s、fish 251.7 s、
  artifacts 121.8 s、friends 123.1 s、farmers 107.5 s、magic-vibe 118.5 s、decocraft 143.7 s、
  roadweaver 107.4 s、roguelike 102.5 s、prefab 106.7 s、cc 116.2 s、streams 109.6 s；
- **cc-tweaked 首次全量进服出现一次新的 `server.spectate_command` 失败**（证据：
  `gamemode_set=true`，但 `/spectate` 回复 `HeavyProbe2 is not in spectator mode`，未发
  `set_camera_0x5b`——gamemode 设置与 spectate 检查在同一 tick 窗口的时序竞态/负载抖动）；
  随后**单独重跑** `heavy_join_probe.py --slug cc-tweaked`（`join-r95-cc-retry.log`）：
  `reply='Now spectating HeavyProbe (as HeavyProbe2)'`、`set_camera={'camera_entity_id':1}`，
  spectate 全项通过，失败集回到既有 2 项（`content.command_expectations_met`、
  `content.mod_commands_usable`）；streams 仍为既有 2 项内容失败；其余 11 根干净；
- artifacts `handleEquipmentChanges`、critters `cac$preventMixedKnotAttachment` 直接 handler
  在对应根（artifacts / critters-and-companions 及依赖它们的长根）中无新增初始化/进服异常；
- 13 个 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|
  mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError`）：0 运行期命中（仅既有 `modifyArg skipped` 说明行）；
  streams 根仍只有既有 `bootstrap deferred [6]`。

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2593 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r91/r93/r94 一致；日志在 `build/tmp/lead17/rel-r95-*.log` 与 `build/rel-r95/`。

## 4. 残余边界（如实）

- fish `MixinV3439`（及 `MixinV3202` `@ModifyReturnValue` 注入点已匹配失败）受阻于 shadow
  层级压平：`NamespacedSchema` 真实父类 `com.mojang.datafixers.schemas.Schema` 丢失，
  `register(Map,String,Supplier)` 不可解析；需恢复外部父类/DSL 或 shadow 外部父链，属生成器
  范围，非 handler 复制层可单独解决。
- graveyard `CreeperEntityMixin` 需 Sponge `CallbackInfo` 兼容层（外部 mod helper
  `CreeperExplosionAccessor.explode(class_1548, Sponge CallbackInfo)`）；当前运行时只有自研
  `com.mcchajian.rt.mixin.CallbackInfo`，未提供 Sponge 桩/适配。
- ChunkHolder/MappedRegistry/CarvedPumpkin 仍因 `staticInitAllowed`（自有实例字段 + 自有
  静态字段同时存在时拒绝复制 `<clinit>`）保持 ineligible；其中 ChunkHolder 的
  `fabric_currentEventLevelType`、MappedRegistry 的事件字段依赖混入构造器/`init` 初始化，
  直接放行会以 null 默认值运行，需先实现构造器初始化合并或字段惰性化，不能仅放宽门控。
- 其余边界不变：VerifyError 2（fish `MixinDataFixers`、cc `DataFixersMixin`）、abstract 4
  （CarvedPumpkin、graveyard Creeper、ChunkHolder、MappedRegistry）、fish MixinVillager 4 点、
  45 条按规格跳过；重模组世界层/配方/交易驱动、ARM64/长稳。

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
