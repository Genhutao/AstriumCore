# 重型模组内容/命令桥 · 第 4 轮（task-183 追加，2026-12-16）

工作树：`J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier`（分支 `protocol-393-play-verifier`，基线 HEAD `9ce09db` 含 round3 桥 + worldsim round6）。
写域：`java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java`、`RealShadowSemantics.java`（+ `java/rt/src/com/mcchajian/rt/mod/**` 既有桥）；本文件。未改 `tools/codegen/**`、`ShadowClassLoader`、`native/**`、`command/**`；未 commit/push。

---

## 0. 结论摘要

| 项 | 结果 | 证据 |
| --- | --- | --- |
| `SoundEvent` plain 字段/影子槽读写不一致（fish 阻断 `FOTSoundEvents:60`） | ✅ **已修**（`soundEventCreate` plain+slot 双写；`soundEventLocation/FixedRange` plain→槽双读；fish 越过 `SoundEvent.location`） | `git show 9ce09db` 前工作树；`RealShadowRuntime.java` §9.3；fish 单根 run `screen-u3o7fga5`（已无 SoundEvent NPE） |
| `TagKey.create` 只写槽不写 plain 字段（`fabric-convention-tags: duplicate key TagKey[null/null]`） | ✅ 已修（lead 在 Runtime 补 `writePlainField(tag,"comp_326/327")`；本轮确认保留，且 `tagKeyCreate` 双写） | `RealShadowRuntime.java:2593-2608`；fish/frostiful run 中 `fabric-convention-tags-v1` 不再 duplicate key |
| `DispenserBlock.registerBehavior` 被 Semantics 覆盖 → `NoSuchMethodError: dispenserRegistryInit(Object,Object)` | ✅ 已修（lead 将 `rewriteDispenserBlock` 置空，恢复 curated `java_native` 写 `field_10919`；`ModContentBridge.preInitSeeds()` 在入口点前播种 `DISPENSER_REGISTRY` 真实 Map 并同步槽） | `RealShadowSemantics.java:1079`（return 0）；`ModContentBridge.java:96-136`；`ModLoader.java:488`；fish run `screen-u3o7fga5` 已越过 DispenserBlock/TagKey |
| fish-of-thieves 当前阻断 | ⚠️ 已推进 2 层：`SoundEvent.location` → `DispenserBlock`/`TagKey` → **`Not a hookable fire block: Block[class_2358@...]`**（`FlammableBlockRegistryImpl.getInstance`，FireBlockMixin `@Unique`/FireBlockHooks，worldsim/lead 写域） | `build/heavy-pack/screen-uu1dg305/fish-of-thieves/screen.log` L774 |
| frostiful / thermoo：`EnvironmentAttribute#builder(AttributeType)` 等 | ✅ **Runtime/Semantics 侧已补真实语义**（`EnvironmentAttribute.builder→Builder`、`defaultValue/valueRange/3 toggle/build` 真实链、`valueCodec/lowestValue/highestValue/sanitizeValue/toString` 等实例访问器）；thermoo **已 init 成功**（`init id=thermoo` ×2：`Thermoo` + `ThermooServer`）；frostiful 推进到 `FArmorMaterials.<clinit>` `ResourceKey.create` NPE（`ResourceKeys.ARMOR_MATERIAL` 等 **Registries seed** 缺失） | `build/heavy-pack/screen-_t7g5_4f/frostiful/screen.log` L816-819；`real-semantics` 含 `class_12197(9)`、`class_12197$class_12198(6)` |
| 构建 | ✅ `scripts/build-java-rt.ps1` → `[java-build] ok`（0 error） | `build/heavy-content/round3/build-final.log` 及本轮重跑 |
| 已 init 根 / 命令桥回归 | 未回退：round3 桥仍生效（fish run 中 `command-bridge status=fired`、`command-bridge seeded policies`；`/mod-content` 可用） | `screen-u3o7fga5/fish-of-thieves/screen.log` L815-816 |

---

## 1. 本轮修复明细（全部在 `RealShadowRuntime` / `RealShadowSemantics`）

### 1.1 SoundEvent：plain 字段 ↔ 影子槽一致（fish `FOTSoundEvents:60`）
- 根因：生成的真实构造器（老生成器）只写 plain 字段 `comp_3319/comp_3320`；`soundEventCreate` 只调 `setComp_3319`（写 `ShadowMemory` 槽）；`soundEventLocation` 只读 plain 字段 → `SoundEvent.create*` 产物 `location()` 为 null。
- 修法（`RealShadowRuntime.java`）：
  - `soundEventCreate(location, range)`：**plain 字段 + 槽 setter 双写**（`writePlainField(sound,"comp_3319",...)` + `writeSlot(sound,"setComp_3319","comp_3319",Identifier.class,...)`；`comp_3320` 同理，并记 `SOUND_FIXED_RANGE` 侧表兜底）；
  - `soundEventLocation(sound)`：plain 字段 → `getComp_3319()` 槽 → `SOUND_FIXED_RANGE` 双读；
  - `soundEventFixedRange(sound)`：plain → `getComp_3320()` 槽 → 侧表 → `Optional.empty()`。
- 新增工具 `writePlainField(target,name,value)`、`writeSlot(target,setter,field,type,value)`（后续 TagKey/Dispenser 共用）。

### 1.2 TagKey / DispenserBlock 协同（lead 修改，本轮确认保留 + 回归）
- `tagKeyCreate`（Runtime L2593）：`setComp_326/327` 槽 + `writePlainField(tag,"comp_326",registryKey)` / `writePlainField(tag,"comp_327",location)` → 生成类 `equals/hashCode/toString`（读 plain 字段）不再全为 null；`fabric-convention-tags-v1` 的 `duplicate key: TagKey[null / null]` 已消失。
- `rewriteDispenserBlock`（Semantics L1079）：`return 0;`（不再覆盖 curated `java_native` 的 `registerBehavior`；`registerProjectileBehavior` 为 no-op 规则）。
- `ModContentBridge.preInitSeeds()` + `ModLoader.initializeAll()` 阶段 A 之前调用：在模组入口点前把 `DispenserBlock.DISPENSER_REGISTRY`（`class_2315.field_10919`）播种为真实 `LinkedHashMap` 并同步槽（fish 的 `initCommon` 在入口点内立即 `Map.get(Items.X)` + `registerBehavior`；若等 `onModsInitialized` 太晚）。
- `dispenserRegistryInit(registry,itemLike,behavior)` 3 参重载保留（`preInitSeeds` 调 `(table,null,null)` 仅绑定）。

### 1.3 `EnvironmentAttribute` / Builder 真实语义（thermoo/frostiful）
生成类 `class_12197`（`EnvironmentAttribute`）与 `class_12197$class_12198`（`Builder`）此前 `builder(AttributeType)` 走 `ref_1` dispatch（无 handler → UOE），`defaultValue/valueRange/build` 为 cannotDispatch。

- `RealShadowSemantics` 新增目标 `class_12197` + `class_12197$class_12198`：
  - `method_75648`（`EnvironmentAttribute.builder(AttributeType)`）→ `RealShadowRuntime.environmentAttributeBuilder(type)`；
  - Builder：`method_75657` defaultValue、`method_75656` valueRange、`method_75658/75659/75655` 三个 toggle、`method_75660` build；
  - 实例：`method_75650` defaultValue、`method_75647` type、`method_75653/75654/75652` flags、`method_75649` sanitizeValue、`method_75651` valueCodec、`toString`。
- `RealShadowRuntime`：`environmentAttributeBuilder` 创建真实 `class_12198` 并写 `field_63718`（plain+槽）；`Builder` 链写 `field_63719/63720/63722/63723/63721` 返回 `this`；`environmentAttributeBuild` 调真实 6 参构造器 `(type,defaultValue,valueRange,syncable,gameplay,persistent)` 并镜像 plain 字段；访问器 plain→`getField_*` 槽→字段三读。
- **实测**：thermoo 两个入口点均 `init` 成功（此前 thermoo 卡 `EnvironmentAttribute#builder`）；frostiful 越过 EnvironmentAttribute，推进到 `FArmorMaterials.<clinit>` 的 `ResourceKey.create` NPE（见 §2）。
- 边界：`Builder` 的 `valueCodec` 返回真实 `Codec.STRING`（占位）；`toString` 为调试格式；未做 `EnvironmentAttributeSystem`（世界环境属性求值）。

---

## 2. 实测与证据（单根 strict；tree round7b 13:11 重建，host `heavy-r5`）

```bash
# rt（0 error）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
# 单根
SINGLE_SLUG=fish-of-thieves PYTHONPATH=tools/server-bench python -B build/heavy-init/single_screen.py \
  build/fabric-intermediary/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
```

| 根 | run | 结果 | 下一层阻断 / 说明 |
| --- | --- | --- | --- |
| fish-of-thieves | `build/heavy-pack/screen-u3o7fga5`（SoundEvent/Dispenser/TagKey 修复后，worldsim 树 13:11） | loaded 49 / initialized 38 / failed 11；`real-semantics` 含 `class_3414(6)`、`class_2315(2)`、`class_6862(3)` | **`Not a hookable fire block: Block[class_2358@...]`**（`FlammableBlockRegistryImpl.getInstance`，`FireBlockMixin @Unique` → `FireBlockHooks`；worldsim/lead 写域，已交 worldsim）。fish 的 `SoundEvent`/Dispenser/TagKey/`CustomData`/`Consumable` 均已越过；`command-bridge status=fired`、`/mod-content` 可用。 |
| frostiful | `build/heavy-pack/screen-_t7g5_4f`（EnvironmentAttribute 修复后） | loaded 50 / initialized 35 / failed 15；`real-semantics rewritten-methods=435 classes=25`，含 `class_12197(9)`、`class_12197$class_12198(6)`、`class_12096(2)` 等；**`init id=thermoo` ×2（onInitialize + onInitializeServer）** | frostiful：`FArmorMaterials.<clinit>` → `ResourceKey.create requires non-null registryKey and location`（`FArmorMaterials.java:16`；`Registries.ARMOR_MATERIAL` 等 seed 为 null）→ **下一层在 `Registries.*` 种子**（generator `static_seed_plan`/`ShadowClassLoader`，worldsim 写域）；另有 `fabric-networking-api-v1` 的 `io.netty.buffer.ByteBuf` 缺类（classpath/依赖，非本层）。 |

**补充说明**：
- fish/frostiful 的 `fabric-convention-tags-v1` 均 `init` 成功（round6 的 `duplicate key: TagKey[null / null]` 不再出现）。
- fish 的 `sound_event=38` 等 Java 注册表内容进入 `/mod-content`；`SoundEvent.location()` 对 `create*`/`SoundEvents.*` 产物均返回真实 Identifier。
- 构建产物哈希：`java/rt/build/classes` 与 tree 由并行任务持续重建；本文件记录的是本轮修复后 `[java-build] ok` + 上述 run 的实际日志。

---

## 3. 诚实边界与下一轮

**已修（真实语义，strict 生效）**：SoundEvent plain+slot、TagKey plain 写入、DispenserBlock 行为表播种/`registerBehavior` java_native、EnvironmentAttribute/Builder 真实对象链。

**未修/下一层（不在本轮写域或需协同）**：
1. **fish 剩余阻断**：`FireBlockMixin @Unique`/`FireBlockHooks`（`class_2358` 需为 `FireBlockHooks` 实现）→ worldsim/lead。fire 修复后 fish 还可能有后续层（`FOTBlocks.initialize` 之后的注册/构造）；届时再单根复跑。
2. **frostiful 剩余阻断**：`Registries.ARMOR_MATERIAL`（`class_7924.field_...`）等 `ResourceKey` seed 为 null → 生成器/`static_seed_plan` 侧（worldsim）。建议把 `Registries.*` 全部 field 从 tiny 映射生成真实 `ResourceKey(Identifier("minecraft","root"), Identifier("minecraft",<registry path>))`（Runtime `registriesKey` 已有按字段映射表，seed 也可复用）；`FArmorMaterials` 需要 `Registries.ARMOR_MATERIAL` 非 null。
3. **`fabric-networking-api-v1` 的 `io.netty.buffer.ByteBuf` 缺类**：`ModClassLoader` classpath 未含 netty-buffer（host 依赖 jar 列表）；非本层（加载器/classpath 配置）。
4. **`EnvironmentAttributeSystem`**：环境属性求值/世界绑定未做（本轮仅对象/Builder 语义）。
5. 上轮已知世界层边界不变：模组方块/物品/实体不进入 C++ 世界表/0x07/0x0D；命令/注册表 Java 层已可用（round3）。

**本轮未做**：未改 `tools/codegen/**`（worldsim 正在重建树）、`ShadowClassLoader`、`native/**`、`command/**`；未 commit/push。`fish` 25 分钟内未 init（当前卡 `FireBlockHooks`），已落盘本层修复与文档。

---

## 4. 证据索引

| 内容 | 路径 |
| --- | --- |
| 本文件 | `docs/audits/2026-12-15-heavy-content-round4.md` |
| round3 桥文档 | `docs/audits/2026-12-15-heavy-content-round3.md` |
| fish 修复后单根 | `build/heavy-pack/screen-u3o7fga5/fish-of-thieves/screen.log`（L774 FireBlock；L814 real-semantics；L815-816 桥） |
| frostiful/thermoo EnvironmentAttribute 修复后单根 | `build/heavy-pack/screen-_t7g5_4f/frostiful/screen.log`（L816-819 thermoo init + FArmorMaterials；L864 real-semantics） |
| 修复代码 | `RealShadowRuntime.java`：`soundEventCreate/Location/FixedRange`（L2647-2960）、`tagKeyCreate`（L2593）、`dispenserRegistryInit`（L3725）、`EnvironmentAttribute*`（L3750-3930）；`RealShadowSemantics.java`：`rewriteSoundEvent`、`rewriteDispenserBlock`（L1079 return 0）、`rewriteEnvironmentAttribute*`（L1085-1140） |
| 桥/预播种 | `ModContentBridge.java` `preInitSeeds`（L96）；`ModLoader.java` L488 |
| 前序相关 | `docs/audits/2026-12-16-heavy-init-round6.md`（fish SoundEvent 归属说明）、`docs/audits/2026-12-16-heavy-join.md` §9（round2 进服） |
