# Mixin 健壮性：单注入点失败隔离（全量 BuiltInRegistriesAccessor 级联）· 2026-12-15

任务：task-189（write domain：`java/rt/src/com/mcchajian/rt/mixin/**`、`java/rt/src/com/mcchajian/rt/mod/**`、本文件）。
实现/测试：worldsim；未 commit/push（lead 统一提交）；未改 `tools/codegen/**`、`native/**`、`build/fabric-intermediary`。

## 1. 结论（先看）

| 项 | 结果 |
| --- | --- |
| `build-java-rt.ps1` | **0 error**（`[java-build] ok`） |
| 全量 strict（`screen_heavy.py`，rt 02:17 构建，run `build/heavy-pack/screen-acfxxm5b`，日志 `large/screen.log`） | `[mod] summary discovered=110 skipped=15 loaded=95 initialized=70 failed=25 jar-errors=0 mixin-targets=193`（基线 `screen-21o_1zem`：`initialized=68 failed=27 mixin-targets=189`） |
| **class_7923（BuiltInRegistries）** | **transform 成功**：`[mod] mixin transform net/minecraft/class_7923 <- ...BuiltInRegistriesAccessor(inject=0, modifyVariable=0, accessor=1), ...fabric-item-api-v1.BuiltInRegistriesMixin(inject=1, ...), ...repurposedstructures.BuiltInRegistriesMixin(inject=1, ...)`；no longer skipped |
| repurposed 注入点失败 | **逐注入点隔离**：`[mod] mixin inject skipped com.telepathicgrunt.repurposedstructures.mixins.resources.BuiltInRegistriesMixin -> net/minecraft/class_7923: @Inject injection point not found: @Inject(handler=repurposedstructures_initCustomRegistries(...), method=<clinit>, at=RETURN, require=1) matched 0 point(s)...`；同 target 其他 mixin（含 accessor=1）保留 |
| `BuiltInRegistriesAccessor.getWRITABLE_REGISTRY` UOE 级联 | **0 次**（基线 3 次：friends/moderner/corgilib 均抛 `UOE at BuiltInRegistriesAccessor.getWRITABLE_REGISTRY`） |
| 根 init（19 根 strict） | 本 run **7/19**：`roadweaver`、`decocraft`、`roguelikedungeons`、`the-graveyard-fabric`、`streams-reflowing`、`prefab`、`magic-vibe-decorations`（基线 6/19；第 7 个 `magic-vibe-decorations` 同时受 lead 02:18 重建树影响，非严格归因本改动） |
| 原 3 个级联失败根的新阻断（均**不在 mixin 层**） | `friendsandfoes`：`IllegalArgumentException: Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`（`registry.sync.ListenableRegistry.get:31` / `RegistryIdRemapCallback`）；`moderner_beta`：`NullPointerException` at `ConcurrentHashMap.computeIfAbsent` ← `registry.sync.RegistryAttributeImpl.getHolder:35`；`corgilib`：`UnsupportedOperationException: real-shadow: Registry.register on an unmanaged registry net.minecraft.class_2370 is not implemented`（`RealShadowRuntime.registryRegister:938`） |
| 逐条 skip 记录（r2） | `inject skipped`=2（repurposed 的 class_7923 `<clinit>` RETURN；terrablender `@Inject into constructor`）、`shadow skipped`=2（friends `AddCustomSpawnGroupMixin`/`AddCustomRaidMemberMixin` 的 `<init>` @Shadow）、`accessor skipped`=28（named 注解无 refmap，见 task-188 文档 §5）；**跨 binder 去重后 total=unique** |
| 回归 | `MixinSelfTest` case1+2 **25 项 PASS**（case 3 既有独立 JVM harness error `UnsatisfiedLinkError ShadowMemory.nAlloc`，与 functional-audit §2.4 一致）；自研注解（非 tolerant）mixins 仍严格抛错（`MixinSelfTest` caseUnsupported 语义未变）；未改 `@Accessor/@Invoker` 解析/改写规则 |

## 2. 根因

`MixinTransformer.transform` 在一个 target 上串行应用所有 `MixinApplication`，任一 `@Inject`/`@ModifyVariable`/`@Shadow` 校验抛出 `MixinException` 就使**整个 target 变换失败**：

- `class_7923` 上同时挂着 `BuiltInRegistriesAccessor`（accessor=1）、`fabric-item-api-v1.BuiltInRegistriesMixin`（@Inject）、`repurposedstructures.BuiltInRegistriesMixin`（@Inject `<clinit>` RETURN）。
- repurposed 的 `<clinit>` 注入点在影子 `class_7923` 中不存在 → `require=1` 抛 `@Inject injection point not found` → `finishRegistration` 丢弃该 target 的**全部** tolerant applications → `BuiltInRegistriesAccessor` 未改写（仍为 `AssertionError("Untransformed @Accessor")` 桩）→ friends/moderner/corgilib 调 `getWRITABLE_REGISTRY()` 抛 `UnsupportedOperationException`（基线日志 `screen-21o_1zem/large/screen.log:1264-1266, 2131, 2136, 2139`）。

## 3. 实现

### 3.1 `MixinTransformer.java` — 逐 mixin / 逐注入点失败隔离（仅 tolerant 真实 Sponge mixin）

- 每个 application 拆为独立的 try/catch；`tolerant` 为真时捕获 `MixinException`（含 `UnsupportedMixinFeatureException`）并记录，然后**继续**同 target 的下一个 application/spec：
  - `validateShadows` 失败 → 跳过该 mixin（记录 `shadow skipped <mixin> -> <target>: <原因>`）；
  - 每个 `@Inject` / `@ModifyVariable` spec 单独 try/catch → 跳过该注入点（记录 `inject skipped <mixin> -> <target>: <异常消息>`）；同 mixin 其他成功注入点与同 target 其他 mixin 保留。
- **暂存后合并（all-or-nothing per spec）**：
  - `applyHead`：先按方法收集 `buildHeadHook`，`checkRequire` 通过后才并入 `headHooks`；
  - `applyReturn`：先收集按 `ReturnSite` 的 hook，`checkRequire` 通过后才并入 `returnHooks`；`returnLabels` 共享（失败 spec 留下的未插入 label 不会进入最终插入循环）；
  - `applyModifyVariable`：先校验/构建，`applied < require` 检查通过后并入 `headHooks`。
  - 失败的 spec 不留下半截 hook；`maxLocals` 可能略有增加但 `COMPUTE_FRAMES|COMPUTE_MAXS` 会重算。
- **非 tolerant（自研注解）mixin 语义完全不变**：失败照旧抛 `MixinException`（`MixinSelfTest` 的 missing injection point / bad shadow / require 等用例依赖此严格性）。

### 3.2 `AccessorSupport.java` — 共享 skip 记录通道

- `recordSkip(String)`（public，去重、线程安全）写入既有 notes 表；`MixinRegistry.notes()` 已合并该表 → `ModLoader` 统一打印为 `[mod] mixin <note>`（即 `[mod] mixin inject skipped ...` / `shadow skipped ...` / `accessor skipped ...`）。
- `applyToTarget` 保持 task-188 的逐条 accessor skip；因 `MixinTransformer` 现在对 tolerant mixin 逐 spec 隔离，accessor 解析失败也不会再连坐其他 mixin。

### 3.3 `ModLoader.java` — 跨 binder 去重

- `@Accessor/@Inject/@Shadow` 跳过记录存放于进程级共享表，而 `notes()` 按 binder 读取；named+intermediary 多 binder 时同一记录会打印两遍（r1 实测 total=2×unique）。
- `loadMixins` 打印处改为 `LinkedHashSet` 跨 binder 去重（仅打印层改动，每 binder 的 `notes` 本身不变）。

### 3.4 改动文件

```
 M java/rt/src/com/mcchajian/rt/mixin/MixinTransformer.java   # 逐 mixin/注入点隔离 + 暂存合并
 M java/rt/src/com/mcchajian/rt/mixin/AccessorSupport.java    # recordSkip 公共记录
 M java/rt/src/com/mcchajian/rt/mod/ModLoader.java            # notes 跨 binder 去重
（另含 task-188 未提交文件：MixinScanner/MixinInfo/MixinRegistry/ModClassLoader/AccessorSupport/annotation/{Accessor,Invoker}.java）
```

## 4. 实测

### 4.1 全量 strict（r2）

```powershell
PYTHONPATH=tools/server-bench python -B tools/server-bench/screen_heavy.py `
  build/fabric-intermediary/classes-real-intermediary `
  build/lite-host/heavy-r5/final/mcchajian_host.exe --pinned `
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
```
- run dir：`build/heavy-pack/screen-acfxxm5b`；`large/screen.log` 02:20:01；exit 0。
- `[mod] summary discovered=110 skipped=15 loaded=95 initialized=70 failed=25 jar-errors=0 mixin-targets=193`。
- 各子集：`big-globe 1 2 0 184`、`cc-tweaked 1 2 0 178`、`farmers-delight-refabricated 1 2 0 207`、`roguelikedungeons 1 2 0 183`、`biomes-o-plenty 1 4 0 199`、`large 19 32 0 303`。
- `class_7923`：
  - `[mod] mixin transform net/minecraft/class_7923 <- net.fabricmc.fabric.mixin.registry.sync.BuiltInRegistriesAccessor(inject=0, modifyVariable=0, accessor=1), net.fabricmc.fabric.mixin.item.BuiltInRegistriesMixin(inject=1, modifyVariable=0, accessor=0), com.telepathicgrunt.repurposedstructures.mixins.resources.BuiltInRegistriesMixin(inject=1, modifyVariable=0, accessor=0)`（日志 1737 行）
  - `[mod] mixin inject skipped ...repurposedstructures...BuiltInRegistriesMixin -> net/minecraft/class_7923: @Inject injection point not found: ... method=<clinit>, at=RETURN, require=1 ... matched 0 point(s)`（1277 行）
  - `mixin skipped ... BuiltInRegistriesAccessor/BuiltInRegistriesMixin` 已不再出现；`BuiltInRegistriesAccessor.getWRITABLE_REGISTRY`/`Untransformed @Accessor` 计数 0。
- 根 init 7/19（见 §1）；基线 21o_1zem 对应 6/19、initialized 68/failed 27、3 个 UOE 级联。
- 级联解除后 3 根新阻断（非 mixin，供后续任务）：
  - `friendsandfoes`：`IllegalArgumentException: Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`（`net.fabricmc.fabric.impl.registry.sync.ListenableRegistry.get:31` → `FabricTrackedDataRegistryImpl.register:135` 路径）
  - `moderner_beta`：`NullPointerException` at `ConcurrentHashMap.computeIfAbsent` ← `RegistryAttributeImpl.getHolder:35` ← `FabricRegistryBuilder.buildAndRegister`
  - `corgilib`：`UnsupportedOperationException: real-shadow: Registry.register on an unmanaged registry net.minecraft.class_2370 is not implemented (only BuiltInRegistries.* handles are managed)` at `RealShadowRuntime.registryRegister:938` ← `class_2378.method_10230`
  - `farmersdelight`：仍为 `RuntimeException: Not a hookable fire block`（FireBlockMixin @Unique，见 §5）

### 4.2 回归

- `build-java-rt.ps1`：`[java-build] ok`（0 error）。
- `MixinSelfTest`：`25 PASS`（case 1 六项 + case 2 十八项 + case 3 real shadow transformed/verified），case 3 实例化阶段仍为既有独立 JVM native harness error（`ShadowMemory.nAlloc` unbound，与 functional-audit §2.4 一致）。
- 自研注解 mixin（非 tolerant）对 `@Inject` missing/`@Shadow` missing/require 仍严格抛异常 → `caseUnsupported` 语义不变（未出现误 skip）。
- `inject skipped`=2、`shadow skipped`=2、`accessor skipped`=28，均 total=unique（去重生效）。

## 5. 未覆盖 / 调查结论

### 5.1 `@Unique` 字段与方法（FireBlockMixin → farmers-delight「Not a hookable fire block」）

**结论：仅支持 `@Unique` 注解不足以解锁 FireBlockMixin；本次未实现（风险高，且需与 task-188/189 无关的 handler 模型改造）。** 调查事实：

- `FireBlockMixin`（fabric-content-registries-v0，class 约 02:04 解包于 `build/tmp/accessor-review/FireBlockMixin.class`）当前在**扫描期**因 `@Unique private FlammableBlockRegistryImpl registry;` 被整类 skip（基线日志 `:845`：`unsupported mixin feature '@Unique' at field ...#registry`）。
- 即使接受 `@Unique`，该类还依赖 4 项未支持的 Sponge 语义（互相独立）：
  1. **非注解 mixin 方法合并进 target**：`public Entry fabric_getVanillaEntry(BlockState)` 无注解，需合并进 `class_4970`（Block）并令 target **实现** `FireBlockHooks` 接口（当前 target 未 implements，`FlammableBlockRegistryImpl.getInstance` 的 `block instanceof FireBlockHooks` 失败即抛 `Not a hookable fire block`）；且 `FireBlockMixin implements FireBlockHooks` 也需并入 target 接口表。
  2. **`this` 接收者模型**：`afterConstruct`（`@Inject <init> RETURN`）写 `this.registry = FlammableBlockRegistryImpl.getInstance(ci.getTarget())`；当前 `MixinDispatch` 在**独立的 mixin 实例**上调用 handler（`this` 是 handler 持有者而非 target），即使 target 合并了 `registry` 字段，handler 写的也是 holder 字段。需让合并方法/handler 以 target 实例为 `this`（handler 类改为可赋 target 字段，或生成桥接方法），并处理未初始化 `<init>` 期的 this。
  3. **`CallbackInfoReturnable`**：`getFabricBurnChance/getFabricSpreadChance` 使用 `(BlockState, CallbackInfoReturnable)` 并在 HEAD `setReturnValue(...)`；`MixinScanner` 现明确不支持（`@Inject CallbackInfoReturnable`，抛 UnsupportedMixinFeatureException）。
  4. **构造器注入**：`@Inject(method="<init>", at=@At("RETURN"))`；`MixinTransformer.checkInjectable` 对 `<init>` 抛 `@Inject into constructor`（未初始化 this 字节码）。
- 另：`FlammableBlockRegistryImpl.getInstance(Block)` 的 hook 检查基于 `instanceof FireBlockHooks`；`RiceBaleBlock.<init>` 调 `getDefaultInstance` 触发。要解锁 farmers-delight，上述 4 项 + `@Unique` 字段/方法合并都需实现。
- 精确接入点：
  - `MixinScanner`：field visitor 放行 `@Unique`（记录 `UniqueMember`）；method visitor 放行 `@Unique` 与无注解方法（记录为 `MergedMethod`）；class visitor 记录 mixin 的 `interfaces`；
  - `MixinInfo`：增加 `uniques`/`mergedMethods`/`interfaces`；
  - `MixinTransformer`：在 `applyToTarget` 前后把 `interfaces` 加入 `classNode.interfaces`、把无注解方法并入 target（方法内 `this` 字段/方法引用按 target 解析）、`@Unique` 字段加进 target（public，按需改名防冲突），并改写 mixin/handler 中的 `this.<unique>` 引用；
  - `MixinDispatch`/`MixinRegistry`：支持 handler 以 target 实例为 `this`（或为 @Unique 访问生成 target 侧访问器）；构造器注入需在 `<init>` RETURN 前插入（after `super()`/field init，注意未初始化 this 仅允许 `putfield` on this 与 final 之前操作）；
  - `CallbackInfoReturnable` 支持（HEAD 可提前返回）。
  - 建议单独立项（预计 > 本任务时间盒），先做 `@Unique` 字段/方法合并 + `this` 接收者模型，再做构造器注入/CallbackInfoReturnable。

### 5.2 named `@Accessor/@Invoker` refmap/tiny 翻译（task-188 遗留，未做）

- 全量 r2 中 `accessor skipped`=28：主要是 `dev.streamsreflowing.fabric.mixin.*`（DisplayDataAccess 等 15+）、`fishofthieves.PointedDripstoneBlockAccessor`、`graveyard.MobEntityAccessor`、`friendsandfoes.*Accessor` 等，共同原因 `unsupported mixin feature '@Accessor' at method ...`（named 字段/方法名，无 refmap 翻译）。
- 接入点：读取各 jar 内 `*.refmap.json`（如 `friendsandfoes.refmap.json` 的 `mappings: <mixinInternal> -> {named: "field_...:Ldesc;" / "method_...(desc)ret"}`，格式为 `name: "field_xxx:Ldesc;"` 或 `"method_xxx(args)ret"`），在 `MixinScanner.buildAccessor` 后/`AccessorSupport.resolve` 前把 `rawValue`/`memberName` 翻译为 intermediary 名；或查 `build/fabric-intermediary/mappings/fabric-1.21.11-official-intermediary-named.tiny`（named↔intermediary）。未实现；此为 named accessor 类模组（streams-reflowing、fish-of-thieves、graveyard、friends）自身 accessor 生效的前提。

### 5.3 其他

- 隔离只针对 tolerant（真实 Sponge）mixins；自研注解 mixin 保持严格失败语义（既有门禁）。
- 隔离单位是"注入点 spec"：同一 mixin 内成功注入点保留、失败注入点单独 skip；`@Shadow` 校验失败按"跳过整个 mixin"处理（其 spec 可能依赖 shadow）；accessor 声明逐条解析 skip。
- 未跑 init-safe 变体（仅 strict）；未重跑单模组隔离（全量已覆盖）；未测 `@ModifyVariable` 失败隔离的真实模组样本（单测路径由既有 MixinSelfTest `@ModifyVariable` 通过覆盖，隔离分支与 @Inject 共用 try/catch）。
- r2 的 `initialized=70/root 7` 相对基线 `68/6` 含 lead 在 02:18 重建影子树的影响，不能全部归因于本改动；可严格归因的是：class_7923 transform 成功（3 次 UOE 级联归零、`inject skipped` 逐条记录、mixin-targets 189→193）。

## 6. 复现

```powershell
# 构建
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
# 自测
java -cp "java/rt/build/classes;$(cat tools/codegen/deps-cp.txt)" `
  -Dmixtest.work=build/tmp/mixtest-robust `
  -Dmixtest.shadowDir=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named `
  com.mcchajian.rt.mixin.selftest.MixinSelfTest
# 全量 strict（~6min）
PYTHONPATH=tools/server-bench python -B tools/server-bench/screen_heavy.py `
  build/fabric-intermediary/classes-real-intermediary `
  build/lite-host/heavy-r5/final/mcchajian_host.exe --pinned `
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
# 关键 grep（替换 run dir）
#   grep "mixin transform net/minecraft/class_7923" <run>/large/screen.log
#   grep "mixin inject skipped" <run>/large/screen.log
#   grep "\[mod\] summary" <run>/large/screen.log
#   grep -c "BuiltInRegistriesAccessor.getWRITABLE_REGISTRY" <run>/large/screen.log   # 0
```

## 7. 交付文件

```
 M java/rt/src/com/mcchajian/rt/mixin/MixinTransformer.java
 M java/rt/src/com/mcchajian/rt/mixin/AccessorSupport.java
 M java/rt/src/com/mcchajian/rt/mod/ModLoader.java
?? docs/audits/2026-12-15-mixin-robustness.md
（工作树另含 task-188 未提交文件；java/rt/build/classes 已由 build-java-rt.ps1 更新，未入库）
```
