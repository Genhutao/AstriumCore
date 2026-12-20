# 第 99 轮（B4-42）：混入构造器自有字段初始化合并 + MappedRegistry 影子字段同步/validateWrite（开放 Fabric 注册表生命周期事件）

基线：`edb3484`（代码 = B4-40 `b6af8a9`；`screen-xjr3g0_q`：abstract/interface 2
（ChunkHolderMixin、MappedRegistryMixin）/ applied 876 / inject skipped 241 / mixin skipped 35 /
targets 469 / RSS 663）。

本轮清掉**最后两条 abstract/interface 跳过**（`ChunkHolderMixin`、`MappedRegistryMixin`）：
**abstract/interface 2→0、applied 876→878、mixin skipped 35→33**；MappedRegistry 的
`init`/`set` 与 8 个 `@ModifyVariable`、ChunkHolder 的 `decreaseLevel` 真实生效；19/19 root
init、95/95 初始化、RSS 654；Fabric 注册表事件 / ChunkHolder 生命周期链路进入运行时。

## 1. 根因

### 1.1 构造器初始化被门控拒绝
- `MappedRegistryMixin` 自有实例字段 `aliases` 在混入构造器初始化（`new HashMap`），
  `fabric_addObjectEvent`/`fabric_postRemapEvent` 在 `@Inject <init>(ResourceKey,Lifecycle,
  boolean) RETURN` 的 `init` handler 初始化；静态 `VANILLA_NAMESPACES`/`FABRIC_LOGGER` 由
  `<clinit>` 初始化。
- `ChunkHolderMixin` 私有构造器把 `fabric_currentEventLevelType` 初始化为
  `class_3194.field_19334`，静态 `fabric_CHUNK_LEVEL_TYPES` 由 `<clinit>` 初始化。
- `DirectInjectSupport.staticInitAllowed` 在 `ownFieldsCtorInit=true` 时拒绝复制 `<clinit>`
  → 两组 handler 均 direct-ineligible → `checkAbstractInstanceSafety` 整类跳过。

### 1.2 MappedRegistry shadow 目标字段未初始化
- 混入 handler 直接读取目标 `MappedRegistry`（`class_2370`）的 `@Shadow` 字段：
  `field_26683: Reference2IntMap<T>`（toId）、`field_26682: ObjectList<Reference>`、
  `field_11107`/`field_25067`（byLocation/byKey）。真实 MC 构造器会创建这些容器，但 shadow
  目标构造器只设置 `field_41126`/`field_26732`，其它字段为 null。
- 仅合并混入构造器后，首次 `set` handler 即 `field_26683.getInt(value)` NPE；fish
  `FabricTrackedDataRegistry` 注册 `tracked_data_handler` 失败后，friends&foes 再次注册时
  表现为 `Adding duplicate key 'fabric-object-builder-api-v1:tracked_data_handler'`。

### 1.3 其它真实语义缺口（调试中依次暴露）
1. `Fabric RemappableRegistry.addAlias`（由接口织入复制进 `class_2370`）调用
   `MappedRegistry.validateWrite()`（`method_45939()V`）/`validateWrite(ResourceKey)`
   （`method_40274`），shadow 目标为未 curated 的 `ShadowDispatch.v_0` →
   `UnsupportedOperationException`（thermoo 注册温度效果时触发）。
2. 接口织入复制了 `addAlias`/`remap` 等非 handler 方法并添加了静态字段 `FABRIC_LOGGER`
   （final），但静态 `<clinit>` 初始化只被映射到 `mcchajian$direct$s$...` 新字段 →
   `addAlias` 读取原 `FABRIC_LOGGER` 为 null。
3. 复用接口织入的 final 静态字段后，初始化由目标类内 synthetic helper 方法
   `mcchajian$direct$clinit` 写入；JVM 只允许 `<clinit>` 本身写 final static →
   `IllegalAccessError` 使 `class_2370` 类初始化失败，后续被诊断层显示为
   `缺 net.minecraft.class_2370`。

## 2. 实现

### 2.1 混入构造器自有字段初始化抽取与合并（`DirectInjectSupport`）

- `CtorInitOp` + `extractCtorOwnFieldInit(mixin, ownFields)`：扫描所有 `<init>`；
  - 若构造器写入了自有实例字段，则从 super `<init>` 调用之后取指令序列；
  - 仅允许安全白名单：`ALOAD 0`、`NEW`（非 mixin/inner）、`DUP`、外部 `<init>` 的
    `INVOKESPECIAL`、外部 `GETSTATIC`、`LDC` 常量、自有字段 `PUTFIELD`、`RETURN`；
  - 任何其它指令返回 null（不支持合并，保持旧门控）。
- `ctorInitSupported`：`!ownFieldsCtorInit || extract != null`；`staticInitAllowed` 改为
  `(ownStaticFields.isEmpty() || !ownFieldsCtorInit || ctorInitSupported) && ...`。
- `prepare` 中在静态初始化前：
  - 映射/声明自有字段（支持 interface weave `ownFieldAliases` 复用）；
  - `emitCtorOwnFieldInit` 生成 `private synthetic mcchajian$direct$ctor$init()V`，把抽取序列
    的 mixin 字段 owner 改到目标；插入到目标**每个**非 `this(...)` 构造器的 super `<init>`
    调用之后。
- 对 ChunkHolder：`fabric_currentEventLevelType = class_3194.field_19334` 现于每个目标
  `class_3193` 构造器 super 后执行；对 MappedRegistry：`aliases = new HashMap()` 同理。
- `staticInitAllowed` 同时允许 MappedRegistry/ChunkHolder 的 `<clinit>` 复制（静态谓词/
  `VANILLA_NAMESPACES`/`FABRIC_LOGGER`/`fabric_CHUNK_LEVEL_TYPES`）。

### 2.2 MappedRegistry 目标影子字段同步（`RealShadowRuntime`）

- `registerEntry` 在把 entry 写入 `RegistryData` 后调用
  `syncMappedRegistryShadowFields(registry, data, id, rawId, value)`：
  - `field_26683` 为 null → `new Reference2IntOpenHashMap()`，`put(value, rawId)`；
  - `field_26682` 为 null → `new ObjectArrayList()`，加入 `data.reference(id)`；
  - `field_11107`/`field_25067` 为 null → `new HashMap()`，以
    `identifierParse(id)` / `resourceKeyFor(data, id)` 为键放入 reference。
  - 字段不存在（非 `class_2370`）直接跳过；目标类 loader 内反射完成，避免跨 loader 类型。
- 使 MappedRegistryMixin `set` handler 的 `field_26683.getInt(value)` 与 `onChange` 获得正确
  id/容器；fish 注册成功，friends 不再出现二级 duplicate key。

### 2.3 `validateWrite` 真实语义与 `toHelper` void 支持（`RealShadowSemantics`）

- `rewriteMappedRegistry` 新增：
  - `method_45939()V` → `RealShadowRuntime.registryValidateWrite(Object)`（no-op）；
  - `method_40274(ResourceKey)V` → `registryValidateWrite(Object, Object)`（no-op）。
  - shadow 注册表不维护 frozen 状态，按未冻结处理；`addAlias` 等接口方法不再触发
    uncurated dispatch。
- `toHelper` 原不支持 void 返回类型：`retKind="V"` 落入对象分支生成 `ARETURN` →
  `VerifyError: Method does not expect a return value`。新增 void 分支：`helperRet="V"`、
  无 cast、`RETURN`。

### 2.4 接口织入静态字段复用与 final 处理

- DirectInjectSupport 复制自有静态字段时：若目标类已有同名同描述符字段（来自接口织入，
  如 `FABRIC_LOGGER`），复用原字段并**清除 `ACC_FINAL`**（JVM 仅允许 `<clinit>` 本身写
  final static；静态初始化由 `mcchajian$direct$clinit` helper 写入）；`<clinit>` 复制直接写
  该字段，`addAlias`/`remap` 等接口织入方法即可读到初始化值。
- 其它静态字段（无同名目标字段）仍映射为 `mcchajian$direct$s$...`。

## 3. 调试历程（真实失败 → 修复）

1. 首次全量屏幕（B4-42 初版）：**9 个 root 初始化失败**；fish NPE
   `Reference2IntMap.getInt ... "this.field_26683" is null`，friends&foes 二级 duplicate key
   `fabric-object-builder-api-v1:tracked_data_handler` → §2.2 修复。
2. 第二次：仅 frostiful/thermoo 失败：`shadow: net/minecraft/core/MappedRegistry#validateWrite()V
   ... not implemented in C++`（`addAlias` 调 `method_45939`）→ §2.3 修复；随后暴露 toHelper
   void `VerifyError` → 同一节修复。
3. 第三次：thermoo NPE `FABRIC_LOGGER is null`（`class_2370.addAlias`）→ §2.4 复用静态字段；
   首次复用 final 字段导致类初始化失败（诊断层显示 `缺 net.minecraft.class_2370`）→ 清除
   `ACC_FINAL` 后通过。
4. fish / friends / cc / frostiful 单根均 100% 初始化；全量 19/19。

## 4. 验证

### 4.1 自测

- `build/tmp/lead17/mixinself-r99f.log`：**PASS 153 / FAIL 0**。

### 4.2 单根与转储（`dump-r99f-big`，big-globe 39/39）

- `class_2370`：
  - `private static org.slf4j.Logger FABRIC_LOGGER`（已去 final）与
    `private static Set mcchajian$direct$s$d2ae3427`；
  - `mcchajian$direct$ctor$init`：`new HashMap` → `putfield aliases`；
  - `mcchajian$direct$clinit` 写 `mcchajian$direct$s$... = Set.of("minecraft","brigadier")`、
    `FABRIC_LOGGER = LoggerFactory.getLogger(class_2370)`；
  - `method_10272` 保留 `RealShadowRuntime.mappedRegister` 调用并插入 `set` 直接 handler
    （`mcchajian$direct$8124da87`）；`<init>(ResourceKey,Lifecycle,boolean)` super 后调用
    ctorInit，RETURN 前调用 `init` 直接 handler（`mcchajian$direct$ec935cc9`）；
  - `addAlias` 由接口织入复制，读取非空 `aliases`/`FABRIC_LOGGER`。
- `class_3193`：多参构造器 super 后调用 `ctorInit`（初始化 `fabric_currentEventLevelType`），
  `decreaseLevel` HEAD hook 生效；3 个 `updateFutures*` 注入点因目标 stub 无对应 INVOKE
  如实跳过。
- 接口织入：`MappedRegistryMixin -> class_2370` 2 interfaces/4 methods/4 fields；
  `ChunkHolderMixin -> class_3193` 1/2/1。

### 4.3 全量屏幕（`screen-u3p2k_25/large/screen.log`）

- 摘要：`large 19 32 0 654`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **654 MiB**；
- 与 B4-40（`screen-xjr3g0_q`）对比：
  - **abstract/interface 2 → 0**；**applied 876 → 878**；**mixin skipped 35 → 33**；
    `MappedRegistryMixin transform class_2370 ... (inject=2, modifyVariable=8)`、
    `ChunkHolderMixin transform class_3193 ... (inject=4)` 均真实应用；
  - inject skipped 241 → 244（新增 3 条 ChunkHolder `updateFutures*` INVOKE 点未找到；
    target stub 无对应调用，如实跳过）；
  - interface-woven 170/0、VerifyError 2、direct unavailable 1（fish MixinV3439）、
    modifyArg skipped 34、modifyReturnValue skipped 24、spec 45、handler 0、shadow 2 不变；
  - 无新增初始化失败、无运行时异常，lost=0；
  - 生效增量：MappedRegistry `init`/`set` 2 个 `@Inject` + 8 个 `@ModifyVariable`；
    ChunkHolder `decreaseLevel` `@Inject`（3 个未命中点除外）。

### 4.4 真实进服（13 根，`join-r99-final.log`）

- **13/13 `JOIN_OK`**，全部 `root_init=True join=True`，均到达世界命令阶段；**11/13 干净**
  （`failed_checks=[]`）：
  - `artifacts` 121.0 s、`farmers-delight-refabricated` 106.8 s、`magic-vibe-decorations`
    104.8 s、`the-graveyard-fabric` 156.7 s、`prefab` 106.5 s、`friends-and-foes` 122.7 s、
    `decocraft` 123.8 s（**首次即干净**；r97 曾因 host2 启动时序需要重跑）、
    `roadweaver` 103.7 s（wire_only 但 failed=[]）、`roguelikedungeons` 102.5 s（command_only
    但 failed=[]）、`big-globe` 228.6 s、`fish-of-thieves` 223.8 s；
  - 2 个既有内容失败不变：`cc-tweaked` 107.9 s（`content.command_expectations_met`、
    `content.mod_commands_usable`）；`streams-reflowing` 103.6 s
    （`content.mod_blocks_visible`、`content.mod_blocks_recognized`）。均为已知 World 层内容桥
    缺口，非本轮注册表/构造器改动引入。
- 本轮 16 个最新 `host*.log` 运行期错误扫描：仅 7 条既有命中（fish host/host2 `MixinDataFixers`
  VerifyError、cc `DataFixersMixin` VerifyError、big-globe host/host2 `BigGlobeConfig_ImplementConfigData`
  NoClassDefError + `PlayerManager_InitializeSpawnPoint` sugar 跳过），**无 `mcchajian$direct`/
  `IllegalAccessError`/`NoSuchFieldError`/`ClassCastException` 等新增运行期错误**；fish 根初始化
  正常（49/49）并完成真实进服世界命令。

### 4.5 REL 9 项顺序回归（`build/rel-r99/`，`rel-r99-*.log`，04:43:41–04:52:03）

本轮 REL 一次顺序跑**全部通过、无瞬时失败**：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（1745 ms） |
| `crafting_probe.py` | **15/15**，`pass=true` |
| `container_round2_probe.py` | **66/66 PASS**（含 host2.exit_zero） |
| `command_probe.py` | **466/466 PASS**，`host_exit=0`（`--plugins build/cmd-probe/plugins`） |
| `functional_probe.py --mode op --seconds 24` | 核心 **41/41**，`pass=true`；带 `build/functional-probe-op/plugins` 时 **45/45**（含 4 项命令插件检查） |
| `functional_probe.py --mode nonop --seconds 24` | 核心 **32/32**，`pass=true`；带 `build/functional-probe-nonop/plugins` 时 **36/36** |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

- 说明：r97 的 functional 为无插件 41/41、32/32；本轮补跑无插件核心对齐为 41/41、32/32，
  同时带插件版本 45/45、36/36 也全通过（新增 `cmd_plugin_demo/demo_reload/gradle/listener`
  4 项，均为 PASS）。
- 日志：`build/tmp/lead17/rel-r99-cmdself.log`、`rel-r99-crafting.log`、`rel-r99-container.log`、
  `rel-r99-command.log`、`rel-r99-funcop.log`、`rel-r99-funcnonop.log`、
  `rel-r99-funcop-core.log`、`rel-r99-funcnonop-core.log`、`rel-r99-harvest.log`、
  `rel-r99-mob.log`、`rel-r99-dimension.log`；结果目录 `build/rel-r99/`。

## 5. 残余边界（如实）

- ChunkHolder `updateFutures*` 3 个注入点仍缺（目标 `method_14007` 是 dispatch stub，无
  `method_39967` INVOKE 序列）；chunk 事件仅 `decreaseLevel` 路径生效。
- MappedRegistry shadow 字段同步发生在 `registerEntry`；若 mod/native 直接改这些字段
  （如 `remap`/`unmap` 路径后续触发）尚需验证；当前全量初始化/进服无异常。
- fish `MixinV3439`（外部 DFU Schema 父类压平 + 目标 stub 无返回值）、fish `MixinDataFixers`/
  cc `DataFixersMixin` VerifyError（外部 DataFix 父类压平）、fish MixinVillager 4 点缺失
  保持；B4-41 已归档负结果。
- 重模组世界层/配方/交易驱动、真实实体行为探针、ARM64/长稳保持。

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
