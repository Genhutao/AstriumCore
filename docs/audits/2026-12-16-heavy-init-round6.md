# 重型初始化第六轮（worldsim 分线：`tools/codegen/gen-nms/**` + `ShadowClassLoader` 下一层规则）· 2026-12-16

任务：task-195（write domain：`tools/codegen/gen-nms/**`、`java/rt/src/com/mcchajian/rt/mixin/ShadowClassLoader.java`、本文件）。
**分工**：`@Unique`/FireBlockMixin 与 `java/rt/src/com/mcchajian/rt/mixin/Mixin*.java` 由 lead 负责；`RealShadowRuntime.java` / `RealShadowSemantics.java` / `java/rt/src/com/mcchajian/rt/mod/**` 由 heavy-content 负责，我未改。
未 commit/push；未改 `native/**`、`build/fabric-intermediary` 生成器以外内容。

## 0. 结论（先看）

| 项 | round5 final7（r5 基线） | **round6（worldsim 分线）** |
| --- | --- | --- |
| `build-java-rt.ps1` | ok | **ok（0 error）** |
| 影子树重建（`run_fabric_shadow.sh` SKIP_COVERAGE=1 SKIP_VALIDATE=1） | ok | **ok（生成 0 error / javac 0 error）** |
| full strict（`screen_heavy.py`） | `initialized=73 failed=22 mixin-targets=193` | **`initialized=73 failed=22 mixin-targets=193`**（`screen-btd4hqrh`） |
| strict 根 init | 8/19 | **8/19**（roadweaver、decocraft、roguelikedungeons、magic-vibe-decorations、the-graveyard-fabric、repurposed-structures-fabric、streams-reflowing、prefab） |
| curated 实现 | 1055（cpp 233 + java_native 822） | **1097（cpp 233 + java_native 864）** |
| `MixinSelfTest` | 25 PASS（case3 既有 harness error） | **25 PASS**（无回退） |

**诚实结论**：本轮没有新增根 init（仍 8/19、73/22）；但把 task 列出的 **6 个目标根各推进过 1–3 层阻断**（xmap/keys/Consumable builder/ColorRGBA ctor/commonFields+Weapon+ItemAttributeModifiers builder/BlockPos.ZERO），它们现在卡在**新的、更深的下一层**（见 §2）。其中 fish 的 `SoundEvent.location` 阻断实际属 `RealShadowSemantics`/`RealShadowRuntime`（heavy-content 写域，见 §4）。全量数字未变的原因：这些根离 init 还差 1–3 层，且本轮未触及其他已 init 根/失败根。

## 1. 本轮改动（文件清单）

```
 M tools/codegen/gen-nms/ctor_plan.py                # 不再丢弃真实单参 (int)/(long) 构造器
 M tools/codegen/gen-nms/src/gen_nms/ShadowGenerator.java
 M tools/codegen/gen-nms/dispatch/curated-methods.txt
 M tools/codegen/gen-nms/static_seed_plan.py
?? tools/codegen/gen-nms/extra-src/net/minecraft/ShadowStringRepresentableKeys.java
?? tools/codegen/gen-nms/extra-src/net/minecraft/ShadowLerpFunction.java
 M java/rt/src/com/mcchajian/rt/mixin/ShadowClassLoader.java
```

### 1.1 生成器：单参 `(int)`/`(long)` 真实构造器通用修复（`ctor_plan.py` + `ShadowGenerator.java`）

- 根因：`ctor_plan.py` 原本跳过 `jtypes == ['int']`/`['long']` 的真实构造器（避免与生成器的影子分配构造器 `protected X(int shadowBytes)` / `protected X(long existingPtr)` 冲突）。结果真实 `(int)` ctor 不可用：
  - `ColorRGBA(int rgba)`（`class_8805`）→ biomeswevegone `BWGSandSet` 调 `new ColorRGBA(rgb)` 得到 `IllegalAccessError: ... <init>(int)`；
  - `Weapon(int itemDamagePerAttack)`（`class_10590`）→ artifacts `ModItems` 同类 `IllegalAccessError`。
- 修复（**通用**，不再单类特判）：
  - `ctor_plan.py` 保留单参 `(int)`/`(long)` 真实构造器；
  - `ShadowGenerator` 对有真实 `(int)` ctor 的类把**影子分配 ctor** 改签名为 `(int shadowBytes, boolean shadowAlloc)`，对有真实 `(long)` ctor 的类改 `(long existingPtr, boolean shadowWrap)`；无冲突类保持原签名；
  - 无参分配 ctor 改为直接 `super(instanceBytes)`（不再 `this(N)`）；生成子类的分配 ctor / 真实 ctor 按父类是否改名传 `super(..., true)`；`shadowOf(long)` 同理；
  - 真实 ctor（`public Class(int arg0)` 等）照常按 ctor-plan 生成字段赋值（如 `class_8805(int)`→`super(8); this.comp_1971 = arg0`）。
- 验证：`class_8805`、`class_10590` 生成 `public (int)` 真实 ctor + `protected (int,boolean)` 分配 ctor；`biomeswevegone` 越过 `BWGSandSet` IllegalAccessError；`artifacts` 越过 `ModItems` IllegalAccessError。

### 1.2 `extra-src` 新增两个真实语义 helper

- `ShadowStringRepresentableKeys`（implements `com.mojang.serialization.Keyable`）：`StringRepresentable.keys(StringRepresentable[])` 的真实语义——`Arrays.stream(values).map(class_3542::method_15434).map(ops::createString)`（生成的静态方法因数组参数不能走 C++ dispatch ABI，之前直接抛 UOE）。
- `ShadowLerpFunction`（implements `net.minecraft.class_12210` = `LerpFunction`）：`constant/step(threshold)/ofFloat/ofDegrees/ofColor` 工厂 + 真实 `apply(delta,start,end)`（Step/Constant/Float/Degrees 按 1.21.11 反编译语义；Color 退化为线性 float，已记录）。

### 1.3 `curated-methods.txt` 新增规则（java_native 822→864；本轮新增 42 条）

| 组 | 规则 | 覆盖/语义 |
| --- | --- | --- |
| 1 | `LootItemConditionalFunction#commonFields` | 由 `expr:null` 改为真实 DFU 9.0.19 `arg0.group(Codec.STRING.listOf().optionalFieldOf("conditions", List.of()).forGetter(o -> ((class_120) o).getField_1047()))`（实测 DFU `Instance` 经 `Kind1.group` default 有 group；`.and(...)`/`.apply(...)` 可用） |
| 2 | `Consumable$Builder` ×7（consumeSeconds/animation/sound/hasConsumeParticles/onConsume/soundAfterConsume/build） | 链式 builder 真实字段写（`setField_53774/75/76/77/78` 槽）+ `build()` 读回构造 `class_10124`；真实 ctor 默认值未回放（文档边界） |
| 3 | `StringRepresentable#keys` | → `new ShadowStringRepresentableKeys(arg0)` |
| 4 | `LerpFunction#ofConstant/ofStep/ofFloat/ofDegrees/ofColor` | → `ShadowLerpFunction.*` |
| 5 | `AttributeType#ofNotInterpolated` ×2、`#ofInterpolated` ×2、7 个 record accessor、`hashCode`、`equals` | 构造 `class_12192` shell（valueCodec/modifierLibrary/modifierCodec=Codec.STRING/4 lerp）；accessor 直读槽 `getComp_*`（原 C++ dispatch 不能返回 LerpFunction/Codec/Map） |
| 6 | `SoundEvent#location/#fixedRange/#createFixedRangeEvent` | 编译期 record accessor 直读槽；`createFixedRangeEvent` 填 location+fixedRange（**注意**：真实 intermediary 树下会被 `RealShadowSemantics.rewriteSoundEvent` 覆盖为 `RealShadowRuntime.soundEvent*`，见 §4） |
| 7 | `CustomData#of` | `new class_9279(arg0)`（真实 `tag.copy()` 未做） |
| 8 | `ItemAttributeModifiers` 家族：`builder`、`Builder#build`、`Builder#add` ×2、`modifiers`、`hashCode`、`equals`、`Entry#attribute/modifier/slot/display` | Builder 用真实 `ImmutableList.Builder`（`field_49331` 槽）；`build()` 产出 `class_9285` shell 并写 `comp_2393`；Entry accessor 直读槽 |
| 9 | `RegistryFixedCodec#toString` | `"RegistryFixedCodec[" + this.getField_36484() + "]"`（cc-tweaked 后续 UOE） |

### 1.4 `static_seed_plan.py` + `ShadowClassLoader`（我的写域）

- `BlockPos.ZERO`（`class_2338.field_10980`）：新增 seed kind `pos`（`0,0,0` → 真实 `class_2338(int,int,int)` ctor）→ 修 `biomeswevegone` `BlockPos.ZERO` NPE。
- `SoundEvents` holder 种子值改为真实 `class_3414(Identifier("minecraft","sound"), Optional.empty())` 并同步 `setComp_3319/setComp_3320` 槽（`Holder<SoundEvent>.value().location()` 链）；**但真实树中 `RealShadowSemantics.rewriteSoundEvent` 把 `comp_3319` 重写为 `soundEventLocation`（读 plain 字段），而 `soundEventCreate` 写槽不写 plain 字段 → 对 `SoundEvent.create*` 生成的对象仍 null**（见 §4，属 heavy-content 写域）。
- 保留 task-191 的 `ensureThrowableClassesLoaded()` 反射桥接（`setThrowableClasses` 存在则调用、缺失 no-op）。

## 2. 全量 strict 结果与逐根下一层

- run：`build/heavy-pack/screen-btd4hqrh`（`large/screen.log` 03:44:14）；`large 19 32 0 307`，`G1-OK`。
- `[mod] summary discovered=110 skipped=15 loaded=95 initialized=73 failed=22 jar-errors=0 mixin-targets=193`（与 round5 final7 相同）。
- 根 init 8/19：roadweaver、decocraft、roguelikedungeons、magic-vibe-decorations、the-graveyard-fabric、repurposed-structures-fabric、streams-reflowing、prefab。
- 目标根的**新下一层**（全部越过本轮修复点）：

| 根 | 本轮已越过 | 新阻断（下一层） |
| --- | --- | --- |
| cc-tweaked | `NoSuchMethodError class_6899.xmap`（Codec 接口+xmap 可用）→ `RegistryFixedCodec#toString` UOE（已加规则） | `EnumProperty#create(String,Class,Enum[])` C++ dispatch cannot carry（String/Class/数组参数；需 java_native 工厂） |
| frostiful / thermoo | `StringRepresentable#keys` UOE → `AttributeType#hashCode` UOE → `AttributeType#hashCode/equals` 生效 | `EnvironmentAttribute#builder(AttributeType)` no curated handler（下一层：EnvironmentAttribute.Builder 链） |
| fish-of-thieves | `Consumable$Builder#consumeSeconds` UOE → 全部 7 个 builder 方法生效 → `CustomData#of` UOE（已加规则） | `SoundEvent#location()/comp_3319` null（`FOTSoundEvents.register:60`）→**属 RealShadowSemantics/RealShadowRuntime**（§4） |
| oh-the-biomes-weve-gone | `class_8805.<init>(int)` IllegalAccessError → `BlockPos.ZERO` NPE | `BlockPredicate#matchesTag` C++ dispatch cannot carry（返回生成的 `BlockPredicate` 接口/抽象类型；需 builder/实现） |
| artifacts | `commonFields` NPE → `class_10590.<init>(int)` IllegalAccessError → `ItemAttributeModifiers#builder` UOE（3 组规则） | `NoSuchElementException: No value present` at `artifacts.item.ArtifactProperties.addAttributeModifier:65`（`Optional.orElseThrow`，registry/属性 holder 查找为空，疑 `BuiltInRegistries` 属性/registry 查询层，下一层） |
| moderner-beta | （同 round5） | `RegistryAttributeImpl.getHolder` NPE（`ConcurrentHashMap.computeIfAbsent`；Fabric registry-sync，未动） |
| friends-and-foes | （同 round5） | `Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`（registry-sync 层） |
| big-globe | — | `ClassCastException: BigGlobeConfig`（`ClothConfigCompat.initCloth:34`，AutoCodec/Cloth 兼容层；未动） |
| farmers-delight | — | `Not a hookable fire block`（FireBlockMixin `@Unique`，lead 负责） |

- 未回归：其他 8 个已 init 根全部保持 init；`corgilib` 等在 r6 中已不再 FAILED（r5 的 corgilib 阻断在 r6 日志中未出现，属 heavy-content/lead 并联改动，**不归因本轮规则**）。
- 子集：roguelikedungeons 1/2/0、biomes-o-plenty 1/4/0、large 19/32/0（`G1-OK`）。

## 3. 验证与复现

```powershell
# rt 构建（0 error）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
# 影子树重建（~70s；生成 0 error / javac 0 error）
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh
# 全量 strict（~6min）
PYTHONPATH=tools/server-bench python -B tools/server-bench/screen_heavy.py `
  build/fabric-intermediary/classes-real-intermediary `
  build/lite-host/heavy-r5/final/mcchajian_host.exe --pinned `
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
# 单根（把 SINGLE_SLUG 换成目标根）
PYTHONPATH=tools/server-bench SINGLE_SLUG=fish-of-thieves python -B build/heavy-init/single_screen.py `
  build/fabric-intermediary/classes-real-intermediary `
  build/lite-host/heavy-r5/final/mcchajian_host.exe --pinned `
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
# MixinSelfTest（25 PASS；case3 既有 native harness error）
java -cp "java/rt/build/classes;$(cat tools/codegen/deps-cp.txt)" `
  -Dmixtest.work=build/tmp/mixtest-r6 `
  -Dmixtest.shadowDir=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named `
  com.mcchajian.rt.mixin.selftest.MixinSelfTest
```

证据文件：
- 全量 r6b：`build/tmp/mixin-robust/full-strict-r6b.log`、run `build/heavy-pack/screen-btd4hqrh/large/screen.log`；
- 全量 r6a（加 `toString` 前）：`full-strict-r6.log`、run `screen-8ug746sx`；
- 分轮单根：`build/tmp/mixin-robust/r6/singles.log`、`r6b/singles.log`、`r6c/singles.log`（各 run dir 见日志）；
- 重建日志：`build/tmp/mixin-robust/rebuild-r6*.log`；rt 构建：`build-rt6..9.log`。

## 4. 边界 / 未覆盖（诚实记录）

1. **`SoundEvent.location` 阻断属 RealShadowSemantics/RealShadowRuntime（非本任务写域）**：
   - `RealShadowSemantics.rewriteSoundEvent`（heavy-content 文件）把 `class_3414.comp_3319/comp_3320/method_47908/method_47909/...` 替换为 `RealShadowRuntime.soundEventLocation/soundEventFixedRange/soundEventCreate/...`；
   - `RealShadowRuntime.soundEventCreate` 写 `setComp_3319`（ShadowMemory 槽），而 `soundEventLocation` 用 `readField(sound,"comp_3319")` 读 **plain 字段**（该 ctor 不写 plain 字段）→ `location()` 返回 null → fish 仍 NPE；
   - 修法（需 heavy-content 或 lead 协调）：`soundEventLocation/FixedRange` 改读槽（`getComp_3319()/getComp_3320()` 或 `ShadowMemory.readRef`），或 `soundEventCreate` 同时写 plain 字段 + 槽（与 round5 Identifier/ResourceKey 槽同步做法一致）；
   - 我加的 `SoundEvent#location/#fixedRange/#createFixedRangeEvent` 规则在真实树被上述 rewrite 覆盖（保留对非 real 树/未来启用无害），未改 RealShadow*。
2. **默认值未回放**：`Consumable$Builder` 真实无参 ctor 默认值（consumeSeconds=1.6F、animation=EAT、sound=GenericEat、hasConsumeParticles=true、onConsumeEffects=new ArrayList）未在生成 ctor/字段里初始化；`onConsume/build` 已做 null 兜底（空 `ArrayList`），但未调用 `.consumeSeconds/sound/...` 时读到 0/null（文档化；不影响 init 到当前层）。
3. **近似实现（非逐位真实语义）**：`ShadowLerpFunction` 的 `ofColor` 退化为线性 float（ARGB 打包未复刻）；`AttributeType` 的 `modifierCodec` 固定 `Codec.STRING`（真实 `createModifierCodec(modifierLibrary)` 未复刻）；`CustomData.of` 未 `tag.copy()`；`ItemAttributeModifiers.Builder#build` 用真实 `ImmutableList.Builder.build()`，record 的 `comp_2393` 槽与 plain 字段同步写；`RegistryFixedCodec#toString` 仅诊断字符串。
4. **`RegistryFixedCodec`** 实现 DFU `Codec` 时 `encode` 为占位 `DataResult.error`（`decode` 沿用生成体 cannotDispatch）；xmap 等 Codec default 方法可用（cc-tweaked `UpgradeManager` 静态初始化依赖 xmap 返回非 null）。
5. **未触碰**：`@Unique`/FireBlockMixin（lead）、named @Accessor refmap（task-188 遗留）、`RealShadow*`/`mod/**`（heavy-content）、`EnumProperty#create`、`EnvironmentAttribute#builder`、`BlockPredicate#matchesTag`、artifacts `ArtifactProperties:65`、moderner-beta registry-sync NPE、big-globe Cloth/AutoCodec（均为更深的下一层，见 §2）。
6. **全量数字未提升**：strict 仍 8/19、73/22/193；本轮进展是各目标根越过 1–3 层并在新层暴露精确阻断（供下一轮接力）；`corgilib` 等状态变化来自并行改动，不归因本轮。
7. 未跑 init-safe 变体；未做 heavy_join 进服复测（属 lead/heavyjoin 流程）。

## 5. 下一轮接力清单（按 ROI）

1. **fish**：修 `RealShadowRuntime.soundEventLocation/soundEventFixedRange` 读槽（1 处改动）→ fish 大概率再进 1 层；之后再补后续。
2. **cc-tweaked**：`EnumProperty#create(String, Class, Enum[])` java_native 工厂（遍历 `enumClass.getEnumConstants()` 新建 `class_...` 或返回已有枚举桥 shell；需查真实 `EnumProperty` 生成的构造/字段）→ 后续。
3. **thermoo/frostiful**：`EnvironmentAttribute#builder(AttributeType)` + `EnvironmentAttribute.Builder` 链（参考 `Consumable$Builder` 模式）→ 后续。
4. **artifacts**：`ArtifactProperties.addAttributeModifier:65` 的 `Optional.orElseThrow` 根因（打印具体缺失的 registry/attribute key），可能需 `BuiltInRegistries.ATTRIBUTE`/Holder 查找支持。
5. **biomeswevegone**：`BlockPredicate#matchesTag` 返回实现（`BlockPredicate` 为接口/lambda 型；可 extra-src 实现 + 规则）。
6. **farmers-delight**：`@Unique`/FireBlockMixin（lead）。


## 7. 追加（lead，round7 种子/修复后最终全量 = final8）

round6 之后 lead 又补：`Registries.*` 140 个 ResourceKey 种子（`registries_fields.tsv`，static-seed-plan
fields 5739→5754）、`EquipmentAssets` 接口内联 ResourceKey/Map 常量（ROOT_ID/LEATHER…，解锁
frostiful `FArmorMaterials`）、`DispenserBlock.DISPENSER_REGISTRY` Map 播种 + `registerBehavior`
java_native、`TagKey.create` plain+slot 同步、`tagKeyCreate` plain 双写（解 fabric-convention-tags
`duplicate key: TagKey[null/null]`）、`staticSeedsLoaded` 改实例级（named tree loader 不再抢占导致
intermediary 种子全失效）、`rewriteDispenserBlock` 置空（避免覆盖 java_native 且 2 参 helper 与
Runtime 3 参签名不匹配）、heavy-content 的 `EnvironmentAttribute` 真实语义（thermoo 双入口 init 成功）。

**最终全量（final8；`build/heavy-pack/screen-xozmhyln`，`build/heavy-init/final8-strict.log`）**：
- strict：`discovered=110 skipped=15 loaded=95 initialized=75 failed=20 jar-errors=0 mixin-targets=193`
  （round6b：73/22 → **75/20**）；根 init **8/19**（roadweaver、decocraft、roguelikedungeons、
  magic-vibe-decorations、the-graveyard-fabric、repurposed-structures-fabric、streams-reflowing、prefab）。
- init-safe：95 loaded / **56 init** / 39 failed（round6b 55/40）；根 2/19（roguelikedungeons、
  magic-vibe-decorations）。
- 逐根变化：thermoo 双入口 init 成功、frostiful 越过 EnvironmentAttribute/EquipmentAssets →
  新阻断 `ArmorType#getDurability(I)`（C++ dispatch 未实现）；fish 越过 SoundEvent/Consumable/
  CustomData/Dispenser/TagKey → 新阻断 `Not a hookable fire block`（FireBlockHooks/@Unique，
  设计见 `2026-12-15-mixin-unique-fire.md`，本轮未实现）；fabric-convention-tags-v1 解锁。
  其余：farmers（同 fire）、biomes-o-plenty（GlitchCore PacketHandler）、oh-the-biomes
  （`BlockPredicate#matchesTag`）、artifacts（`NoSuchElementException` Optional.orElseThrow）、
  friends（tracked_data_handler）、critters（class_1132）、cc-tweaked（`EnumProperty#create`）、
  moderner（registry-sync NPE）、big-globe（BigGlobeConfig ClassCast）。
