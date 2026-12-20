# 第 97 轮（B4-40）：非构造器初始化的自有实例字段允许合并 `<clinit>`（CarvedPumpkinBlockMixin 解锁）

基线：`1153092`（B4-39；`screen-rdnr6ia9`：interface-woven 170 / interface skipped 0 /
applied 875 / abstract/interface 3 / direct unavailable 1 / targets 468 / RSS 650）。

本轮清掉 `com.faboslav.friendsandfoes.common.mixin.CarvedPumpkinBlockMixin` 的
abstract/interface 跳过：**abstract/interface 3→2、applied 875→876、mixin-targets 468→469**；
19/19 root init、95/95 初始化、interface-woven 170/0、direct unavailable 1、VerifyError 2、
inject skipped 241 保持。

## 1. 根因

- `CarvedPumpkinBlockMixin`（abstract，目标 `class_2276` CarvedPumpkinBlock）自有：
  - 实例字段：`friendsandfoes_tuffGolemDispenserPattern`、`friendsandfoes_tuffGolemPattern`
    （惰性缓存，`getTuffGolemDispenserPattern()` 内 `if (field == null) field = builder(...)`）；
  - 静态字段：`IS_TUFF_GOLEM_HEAD_PREDICATE` / `IS_TUFF_GOLEM_WOOL_PREDICATE`，由 `<clinit>`
    通过 `invokedynamic` lambda 初始化；
  - 构造器 `(BlockBehaviour.Properties)` 仅 `super(arg)`，**不写任何自有实例字段**。
- `DirectInjectSupport` 的 `staticInitAllowed` 原条件
  `(ownStaticFields.isEmpty() || ownFields.isEmpty()) && ...`：只要混入有自有实例字段就整类禁止
  复制 `<clinit>`，即使这些字段并不依赖构造器初始化。调试实测 ineligible 原因：
  `own static field IS_TUFF_GOLEM_WOOL_PREDICATE (mixin <clinit> not direct-copyable)`。
- `checkThisUsage` 对 `getTuffGolemDispenserPattern` 将 `this` 传给
  `class_2697.method_11701()` 判 direct-only；若 direct 不 eligible 则整类跳过。

## 2. 实现

- `DirectInjectSupport` 新增 `ownFieldsInitializedInCtor(mixin, ownFields)`：扫描混入所有
  `<init>` 指令，若存在 `PUTFIELD` owner=混入类且字段在 `ownFields` 中则返回 true；
- `eligibleDirectHandlers` 与 `prepare` 的 `staticInitAllowed` 改为：
  ```
  (ownStaticFields.isEmpty() || !ownFieldsCtorInit)
      && (ownStaticFields.isEmpty() || mixinClinit == null
          || copyBlockReason(clinit...) == null)
  ```
  即：自有实例字段若**不在构造器初始化**（仅惰性/默认值语义），允许连同 `<clinit>` 静态字段、
  自有实例字段与 handlers 一起直接合并；构造器写入过的字段仍保守禁止。
- 该规则精确放行 CarvedPumpkin，而 `MappedRegistryMixin`（构造器写 `aliases`）、
  `ChunkHolderMixin`（私有构造器写 `fabric_currentEventLevelType`）仍保持跳过，不改变其
  依赖构造器初始化的语义。

## 3. 验证

### 3.1 自测

- `build/tmp/lead17/mixinself-r97a.log`：**PASS 153 / FAIL 0**。

### 3.2 单根 friends-and-foes 与转储

- `screen-opmhydvl`：`friends-and-foes 1 2 0 305`；`loaded=38 initialized=38 failed=0
  mixin-targets=226`；`strict root-init=1/1`；`CarvedPumpkinBlockMixin -> [class_2276]
  (2 @Inject)`，`transform class_2276 <- CarvedPumpkinBlockMixin(inject=2)`；`direct dispatch
  unavailable` 0 条；`abstract/interface` 跳过仅剩 ChunkHolder/MappedRegistry；
- 转储 `dump-r97-friends/net/minecraft/class_2276.class`：
  - 静态字段映射：`private static Predicate mcchajian$direct$s$8b8af315` /
    `mcchajian$direct$s$fcf02de0`；
  - 自有实例字段映射：`private class_2700 mcchajian$direct$f$b0b19869` /
    `mcchajian$direct$f$490b717e`；
  - 目标 `static {}` 保留原类静态初始化并调用 `mcchajian$direct$clinit$af1314f9()` 完成
    混入 `<clinit>`（lambda 静态 helper `mcchajian$direct$h$b39509fa` / `$b441b599`）；
  - 直接 handler：`mcchajian$direct$ac3d63a(CallbackInfoReturnable)`（canDispense：
    `getTuffGolemDispenserPattern` 映射 helper `$d6397720` → `method_11708` 命中后
    `CIR.setReturnValue(true)`）、`mcchajian$direct$h$1a8471ab`（customOnBlockAdded：
    `FriendsAndFoes.getConfig().enableTuffGolem` → `$8bb2c565` 惰性 pattern 等）、
    `mcchajian$direct$e9b509ec` 等；惰性 pattern 首次读取为 null 时走 helper 初始化，与真实
    Mixin 合并语义一致。

### 3.3 全量屏幕（`screen-xjr3g0_q/large/screen.log`）

- 摘要：`large 19 32 0 663`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **663 MiB**；
- 与 r96（`screen-rdnr6ia9`）对比：
  - **abstract/interface 3 → 2**（仅移除 CarvedPumpkinBlockMixin skip）；
  - **applied 875 → 876**；mixin-targets 468 → 469；`mixin applied target=class_2276` 出现；
  - 无新增 skipped 行（`+ summary ... mixin-targets=469` 为唯一差异）、lost=0；
  - interface-woven 170/0、VerifyError 2、direct unavailable 1（fish `MixinV3439`）、
    inject skipped 241、modifyArg skipped 34、modifyReturnValue skipped 24、spec 45、
    handler 0、shadow 2 全部不变；
  - 剩余 abstract/interface 2：ChunkHolder `decreaseLevel`、MappedRegistry `set`
    （`ownFieldsCtorInit=true` 仍阻止）。

### 3.4 真实进服（13 根，`join-r97-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；首次全量中 10 根干净，**decocraft 出现 6 项持久化检查失败**
  （`server.fillbiome_persist/data_persist/recipe_persist/place_persist/entity_persist/
  modblock_persistence`；耗时 202.1 s）：`restart_persist` 证据 `joined=false, exit_code=1`，
  host2 日志显示启动期多次 handshake/close、世界随后正常加载并持续 tick（`worldplay`、
  `r19probe:on_tick`），属 host2 重启后登录窗口与 probe 重连时序的瞬时失败；
  - **单独重跑 `heavy_join_probe.py --slug decocraft`**（`join-r97-decocraft-retry.log`）：
    `failed=[]`、耗时 **124.3 s**、`restart_joined=true`，6 项持久化检查全部恢复通过；
    故最终仍为 **11/13 干净**（cc-tweaked 2 项、streams-reflowing 2 项为既有内容层失败）；
- 时长：big-globe 235.0 s、graveyard 165.3 s、fish 228.8 s、artifacts 123.7 s、
  friends 126.0 s、farmers 106.8 s、magic-vibe 105.9 s、decocraft 202.1→124.3 s（重跑）、
  roadweaver 106.6 s、roguelike 103.2 s、prefab 123.6 s、cc 111.6 s、streams 126.1 s；
- friends-and-foes 根真实进服中 CarvedPumpkinBlockMixin 直接 handler/clinit 合并链路生效
  （38/38 初始化），无新增异常；
- 13 个 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|
  mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError|IllegalAccessError`）：**0 运行期命中**；streams 根仍只有
  既有 `bootstrap deferred [6]`。

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2718 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

本轮 REL 一次顺序跑全部通过；日志在 `build/tmp/lead17/rel-r97-*.log` 与 `build/rel-r97/`。

## 4. 残余边界（如实）

- ChunkHolder / MappedRegistry：构造器确实写入自有实例字段（前者 `fabric_currentEventLevelType`
  初始化为 `field_19334`，后者 `aliases = new HashMap()`），直接放行会以 null 运行；需要先把
  混入构造器初始化合并进目标构造器，或为字段提供惰性/默认等价初始化。本轮不做。
- fish `MixinV3439` direct unavailable：`register(Map,String,Supplier)` 属外部 DFU
  `com.mojang.datafixers.schemas.Schema`（`NamespacedSchema` 真实父类）；shadow 将
  `class_1220` 压平为 `extends ShadowBase` 丢失外部父链。
- VerifyError 2（fish `MixinDataFixers`、cc `DataFixersMixin`）同属 shadow 外部父类压平
  （`class_8221`/`class_8877` 真实应继承 DFU `DataFix`，shadow 为 `extends ShadowBase`/
  MC 链；错误为 `class_8221` 不能赋给 `com.mojang.datafixers.DataFix`）。
- fish MixinVillager 4 点、45 条按规格跳过；重模组世界层/配方/交易驱动、ARM64/长稳。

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
