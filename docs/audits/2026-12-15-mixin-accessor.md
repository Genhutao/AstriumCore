# Mixin `@Accessor` / `@Invoker` 基础支持 · 2026-12-15

任务：task-188（解锁 friends-and-foes 的 `FabricTrackedDataRegistryImpl.register` → `AssertionError: Untransformed @Accessor`）。
实现：worldsim（写域 `java/rt/src/com/mcchajian/rt/mixin/**`、`java/rt/src/com/mcchajian/rt/mod/**`、本文件）。
未 commit/push（lead 统一提交）。

## 1. 结论（先看）

| 项 | 结果 |
| --- | --- |
| `build-java-rt.ps1` | **0 error**（`[java-build] ok`；仅既有 `sun.misc.Unsafe` warning） |
| friends-and-foes `EntityDataSerializersAccessor` | **已改写**：`[mod] mixin transform net/minecraft/class_2943 <- ...EntityDataSerializersAccessor(inject=0, modifyVariable=0, accessor=1)`；`Untransformed @Accessor` 出现次数 **0**（测试前 1 次） |
| friends-and-foes 新状态 | 不再抛 `AssertionError: Untransformed @Accessor`；**推进到下一阻断**：`NullPointerException: Cannot invoke "net.minecraft.class_3513.iterator()" because "dataHandlers" is null`（`FabricTrackedDataRegistryImpl.storeExternalHandlers:73`）——即 accessor 已真实执行 `getstatic class_2943.field_13328`，但影子类静态字段未初始化（见 §5） |
| Fabric API 静态 accessor/invoker 批量生效 | friends 单测里 `transform ...accessor=1` 的 target 约 **45 个**（`class_2316` ArgumentTypeInfosAccessor、`class_2306` EntitySelectorOptionsAccessor、`class_3069` HelpCommandAccessor、`class_3065` GameRuleCommandAccessor、`class_8858` BuildContextsAccessor、`class_5135` DefaultAttributesAccessor、`class_2943` EntityDataSerializersAccessor、`class_55` LootPoolAccessor(5)、`class_52` LootTableAccessor(3) 等）；`mixin-targets` 53→**91** |
| the-graveyard-fabric（含 Fabric API + geckolib） | `DefaultAttributesAccessor → class_5135` 已改写；`Untransformed` 0 次；`getRegistry()` 返回 `field_23730`（null）→ 新阻断 `NullPointerException: ... "net.minecraft.class_5135.getRegistry()" is null`（FabricDefaultAttributeRegistry.register:81） |
| 现有 mixin 行为 | 未改 `@Inject`/`@ModifyVariable`/`@Shadow`/`@Redirect` 等判定；`MixinSelfTest` case 1/2 共 25 项 PASS（case 3 仍为既有 harness error：独立 JVM 未链接 native `ShadowMemory`，见 functional-audit §2.4）；未跑完整 heavy 全量（lead 负责） |

## 2. 根因与架构事实（调查结论）

- 扫描器 `MixinScanner` 把 `org.spongepowered.asm.mixin.gen.Accessor/Invoker` 当未知注解抛出 `UnsupportedMixinFeatureException`，`MixinRegistry` 将整个 mixin 记为 `mixin skipped ... unsupported mixin feature '@Accessor'`（旧日志 `screen.log:258`）。
- **Fabric API 的 accessor 是 mixin 接口上的 `static` 方法**（如 `interface EntityDataSerializersAccessor { @Accessor("field_13328") static class_3513 fabric_getDataHandlers() { throw new AssertionError("Untransformed @Accessor"); } }`），调用方 `FabricTrackedDataRegistryImpl` 直接 `invokestatic EntityDataSerializersAccessor.fabric_getDataHandlers()`（`InterfaceMethodref`），**并不调用 target 类上的合并方法**。因此只把 accessor 方法合并进 target（`class_2943`）不够：必须改写 **mixin 类自身的 AssertionError 桩方法体**（或重定向调用方）。
- Fabric API 0.141.7 已把注解值 remap 成 **intermediary** 名：`@Accessor("field_13328")`、`@Accessor("field_23730")`、`@Invoker("method_13397")`；target 为 `net/minecraft/class_2943` 等，影子树 `class_2943` 的字段即 `field_13328`（tiny 映射：`f Lbfa; N field_13328 SERIALIZERS`），可直接按名解析。
- friends-and-foes 自身 mixin 的注解值仍是 **named** 名（如 `@Accessor("speedOld")`、`@Invoker("setHasNectar")`、`@Accessor("BY_ID")`，refmap `friendsandfoes.refmap.json` 里映射到 `field_.../method_...`），当前 runtime 不读 refmap/tiny → 解析失败，按声明逐条 skip（见 §4），不生成错误字节码。
- `class_2943.field_13328`、`class_5135.field_23730` 在影子树里是 `public static` 字段（由 `ShadowFieldAccessRewriter` 注释/`ShadowClassLoader` 放宽），但**未被静态种子初始化**（`build/fabric-intermediary/static-seeds.tsv` 无这些类）→ accessor 返回 null，这是 accessor 改写之后暴露的下一层问题（不在本任务写域：generator/static-seed/真实语义层）。

## 3. 实现（文件清单）

| 文件 | 改动 |
| --- | --- |
| `java/rt/src/com/mcchajian/rt/mixin/annotation/Accessor.java` | 新增（自研注解，`value()` 字段名，空则按 `get/is/set` 前缀推断） |
| `java/rt/src/com/mcchajian/rt/mixin/annotation/Invoker.java` | 新增（自研注解，`value()` 方法名，空则按 `call/invoke` 前缀推断） |
| `java/rt/src/com/mcchajian/rt/mixin/MixinScanner.java` | 识别 Sponge `gen/Accessor`、`gen/Invoker` 与自研注解；记录 `AccessorSpec`（方法名/描述符/static/注解值/推断成员名）；记录 mixin 是否 interface；两注解同方法 → 不支持；accessor 形状（无参非 void getter 或单参 void setter）在扫描期校验 |
| `java/rt/src/com/mcchajian/rt/mixin/MixinInfo.java` | 新增 `AccessorSpec`（含 volatile `resolved` 缓存）与 `accessors()`、`mixinInterface()`；保留旧构造器兼容 |
| `java/rt/src/com/mcchajian/rt/mixin/AccessorSupport.java` | 新增（核心）：目标字段/方法解析；目标类方法体生成（`getstatic/putstatic/getfield/putfield`、`invokestatic/invokevirtual`）；mixin 类自身 AssertionError 桩改写；调用方 `checkcast+invokeinterface`/`invokestatic` 重定向；逐条 skip 记录；未解析桩改为明确 `UnsupportedOperationException("...unresolved...")`（不再留 `Untransformed @Accessor`） |
| `java/rt/src/com/mcchajian/rt/mixin/MixinTransformer.java` | 规范化应用完 `@Inject/@ModifyVariable/@Shadow` 后调用 `AccessorSupport.applyToTarget(classNode, applications)`（与现有管线同一处、同一 pass） |
| `java/rt/src/com/mcchajian/rt/mixin/MixinRegistry.java` | 扫描后 `AccessorSupport.registerMixin(...)`；`describeApplications` 增 `accessor=N`；`notes()` 合并 accessor 解析/跳过记录（`[mod] mixin accessor skipped ...`）；`close()` 清理 `AccessorSupport` |
| `java/rt/src/com/mcchajian/rt/mod/ModClassLoader.java` | `findClass` 在 `ShadowFieldAccessRewriter.rewrite` 之前调用 `AccessorSupport.rewriteClassBytes(bytes, internalName)`：mixin 类自身桩改写 + 调用方重定向（mixin 类/调用方均由 ModClassLoader 定义，覆盖 `net.fabricmc.fabric.*` child-first 与模组类） |

### 3.1 解析与生成规则（严格，不伪造）

- `@Accessor("X")`：`X` 必须是 target 影子类里真实存在的字段；`value` 为空时按 `getX/isX → x`、`setX → x` 推断。
  - 无参非 void → getter；单参 void → setter；其他形状 → `UnsupportedMixinFeatureException`。
  - **static 必须与目标字段一致**（mixin 方法 static ⇔ 字段 static），否则不支持。
  - 访问器/字段描述符必须一致（如 `()Lnet/minecraft/class_3513;` ↔ `Lnet/minecraft/class_3513;`）。
  - 字节码：static → `getstatic/putstatic owner.field desc`；instance → `aload_0; getfield/putfield`。
- `@Invoker("M")`：按 name + **与 mixin 方法相同的描述符** 在 target 方法表里查找；static 必须与目标方法一致；生成 `invokestatic` 或 `aload_0; invokestatic/invokevirtual`。
- **目标侧**：方法以 `public [static]` 加入 target 影子类（同名同描述符）；若 target 已有同签名真实方法则不覆盖；若已有 AssertionError 桩则替换。
- **mixin 侧**：仅替换 `new AssertionError(...)` 桩（真实手写方法体不动；接口 abstract 实例 accessor 不动，交给调用方重定向）。
- **调用方**：
  - static 调用 `invokestatic MixinInterface.m()` → `invokestatic Target.m()`；
  - 实例调用：`checkcast MixinInterface`（前 6 条指令内）→ `checkcast Target`，`invokeinterface MixinInterface.m` → `invokevirtual Target.m`；找不到对应 checkcast 时不改写（避免破坏校验）。
  - mixin 类自身被加载时也会改写桩体，因此即使调用方未命中（或直接调用 mixin 接口静态方法）也能工作。
- **失败语义**：对真实 Sponge mixin（tolerant）按**单条声明** skip 并记录 `[mod] mixin accessor skipped <mixin>#<method><desc> -> <target>: <原因>`，同一 target 上其他 mixin 继续变换；非 tolerant 的自研 mixin 仍抛异常（保持原有严格性）。未解析的静态桩改写为 `UnsupportedOperationException`（带字段名与原因），不再遗留 `AssertionError: Untransformed @Accessor`。

## 4. 实测证据

### 4.1 friends-and-foes（`SINGLE_SLUG=friends-and-foes`，heavy-r5 host + `classes-real-intermediary`，rt 01:52 构建）

命令：
```powershell
PYTHONPATH=tools/server-bench SINGLE_SLUG=friends-and-foes python -B build/heavy-init/single_screen.py `
  build/fabric-intermediary/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe `
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
```
日志：`build/heavy-pack/screen-7ii8in6z/friends-and-foes/screen.log`（尾行 `friends-and-foes 1 2 0 202 [...] True`，`G1-OK`）。

- `[mod] mixin mixin net.fabricmc.fabric.mixin.object.builder.EntityDataSerializersAccessor -> [net/minecraft/class_2943] (0 @Inject, 0 @ModifyVariable, 0 @Shadow, 1 @Accessor/@Invoker)`
- `[mod] mixin transform net/minecraft/class_2943 <- net.fabricmc.fabric.mixin.object.builder.EntityDataSerializersAccessor(inject=0, modifyVariable=0, accessor=1)`
- `grep -c 'Untransformed' screen.log` → **0**（旧版为 1，位于 `EntityDataSerializersAccessor.fabric_getDataHandlers`）。
- 旧阻断已消失；新阻断：
  `[mod] FAILED id=friendsandfoes ... java.lang.NullPointerException: Cannot invoke "net.minecraft.class_3513.iterator()" because "dataHandlers" is null | at FabricTrackedDataRegistryImpl.storeExternalHandlers(FabricTrackedDataRegistryImpl.java:73) | at FabricTrackedDataRegistryImpl.register(...:123)`
  → `fabric_getDataHandlers()` 已真实执行并返回 `class_2943.field_13328`（当前为 null）。
- 统计：`[mod] summary discovered=45 skipped=7 loaded=38 initialized=27 failed=11 jar-errors=0 mixin-targets=91`（# 基线 53；本文件统计的是变换目标数，含 accessor-only mixin）。
- 逐条 skip（friends 自身 named 注解，无 refmap 翻译）：`grep -c 'mixin accessor skipped'` = **12**（AnimalMakeLoveAccessor×2、BeeEntityAccessor×2、LimbAnimatorAccessor×1、MannequinAccessor×1、PatrolSpawnerAccessor×1、SpawnEggItemAccessor×1、PointOfInterestTypesAccessor×1 等；原因示例 `target field net/minecraft/class_8080#speedOld not found`、`target method net/minecraft/class_4466#setHasNectar(Z)V not found`）。这些 mixin 不再拖垮同 target 上的 Fabric API mixin。
- Fabric API 已改写 accessor 的 target（节选）：`class_4970 BlockBehaviourAccessor`、`class_2316 ArgumentTypeInfosAccessor`、`class_2306 EntitySelectorOptionsAccessor`、`class_3069 HelpCommandAccessor`、`class_8858 BuildContextsAccessor`、`class_3065 GameRuleCommandAccessor`、`class_2591 BlockEntityTypeAccessor`、`class_2543/2545 PacketDecoder/EncoderAccessor`、`class_3898` ChunkMapAccessor、`class_8609`/`class_3248` login/play accessor、`class_1863 RecipeManagerAccessor`、`class_7923/2370` registry accessors、`class_5135 DefaultAttributesAccessor`、`class_2943 EntityDataSerializersAccessor`、`class_2817`/`class_8703` attachment/varint、`class_6903/7654` resource-conditions、`class_4243 GiveGiftToHeroAccessor`、`class_1794/1821` Hoe/ShovelItemAccessor、`class_1887$class_9700 EnchantmentBuilderAccessor(4)`、`class_55 LootPoolAccessor(5)`、`class_52 LootTableAccessor(3)`、`class_3497 TagEntryAccessor(2)`、`class_7788/7789` datagen loot、`class_1755 BucketItemAccessor`、`class_9276/9288/1258` transfer accessors。

### 4.2 the-graveyard-fabric（同类验证：`DefaultAttributesAccessor`）

命令同上，`SINGLE_SLUG=the-graveyard-fabric`；日志 `build/heavy-pack/screen-qk19j7ta/the-graveyard-fabric/screen.log`。
- `[mod] mixin transform net/minecraft/class_5135 <- net.fabricmc.fabric.mixin.object.builder.DefaultAttributesAccessor(inject=0, modifyVariable=0, accessor=1)`；同样 `class_2943`、`class_2316` 等已改写。
- `Untransformed` 0 次；新阻断：`NullPointerException: Cannot invoke "java.util.Map.put(Object, Object)" because the return value of "net.minecraft.class_5135.getRegistry()" is null | at FabricDefaultAttributeRegistry.register(...:81)` → accessor 调用链已打通（返回 `field_23730`）。
- `grep -c 'mixin accessor skipped'` = **1**（graveyard 自身 `MobEntityAccessor#graveyard$getGoalSelector`，named 字段未映射）。
- `[mod] summary discovered=47 skipped=7 loaded=40 initialized=29 failed=11 jar-errors=0 mixin-targets=80`，尾行 `G1-OK True`。

### 4.3 回归

- `build-java-rt.ps1`：`[java-build] ok`（0 error）。
- `MixinSelfTest`（独立 JVM，`-Dmixtest.work=build/tmp/mixtest-accessor -Dmixtest.shadowDir=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named`）：case 1（6 项）+ case 2（18 项）共 **25 项 PASS**；case 3 真实影子类实例化仍报既有 harness error（`UnsatisfiedLinkError: ... ShadowMemory.nAlloc`，独立 JVM 无 native 绑定，与 functional-audit §2.4 记录一致，非本次回退；`real shadow class transformed` / `bytecode verified` 两项仍 PASS 后才在实例化阶段失败）。
- friends/graveyard 单测 `G1-OK`、`jar-errors=0`；`[mod] summary` 中 `loaded/initialized` 数未下降（friends 27、graveyard 29，与基线同级）。
- 未改 `@Inject/@ModifyVariable/@Shadow` 代码路径与判定；未改 `tools/codegen/**`、`native/**`、`build/fabric-intermediary`；未跑完整 heavy 全量（lead 将重跑并纳入提交）。

## 5. 残留 / 未覆盖（诚实边界）

1. **named 注解值无 refmap/tiny 翻译**：friends-and-foes/graveyard 自身 mixin 的 `@Accessor("speedOld")`、`@Invoker("setHasNectar")`、`@Accessor("BY_ID")` 等仍是 named 名（jar 带 `*.refmap.json`），本实现**按声明逐条 skip**（日志 `[mod] mixin accessor skipped ...`），不生成错误字节码、不拖垮同 target 其他 mixin；要真正支持需读 refmap（`mappings: mixinClass -> {named: intermediaryDescriptor}`）或 tiny（`build/fabric-intermediary/mappings/fabric-1.21.11-official-intermediary-named.tiny`）做 named→intermediary 解析，并把结果接入 `@Accessor` 值/`@Invoker` 方法名与 target 方法描述符。**这是当前 friends/graveyard 自身 accessor 的主要残留**（不影响 Fabric API 的 intermediary 注解 accessor）。
2. **静态字段未初始化（下一阻断）**：`class_2943.field_13328`（SERIALIZERS，`CrudeIncrementalIntIdentityHashBiMap`）与 `class_5135.field_23730`（默认属性 Map）在影子树里为 `public static` 但未被静态种子/`<clinit>` 初始化，accessor 返回 null → friends `dataHandlers is null`、graveyard `getRegistry() is null`。属影子类静态初始化/真实语义层（generator/static-seed 或 RealShadowRuntime），**不在本任务写域**；建议后续由 heavy/init 负责人补 `static-seeds.tsv` 或 lazy init。
3. **实例 accessor/invoker 的调用方重写是模式化的**：只处理 `checkcast MixinInterface` + `invokeinterface`（前 6 条指令内）与 `invokestatic`；若调用方把 mixin 接口当变量类型（无 checkcast）或通过方法句柄/lambda 调用，则不改写（会因 target 未实现接口而失败）——当前 heavy 集合未遇到。
4. **多 target mixin**：accessor 解析用 `info.targets().get(0)`；`@Mixin(targets={...})` 多目标未逐个解析（真实 Sponge 多目标 accessor 罕见）。
5. **`@Mixin` 自身 superclass 合并、`@Unique`/`@Final`/`@Mutable`、`@Overwrite`、`@Redirect`、`@ModifyArg/@ModifyConstant`、`@At("TAIL")`、`@At(target=...)`、`@Shadow` 构造器**：仍未支持，按原策略 skip 并记录（friends-and-foes 的 `EntityDataSerializersMixin` 因 `@At("TAIL")` 仍 skip；不影响本次 accessor 改写）。
6. **未验证**：thermoo 的 `ArgumentTypeInfosAccessor` 未单独跑单测（Fabric API 同一 accessor 已在 friends/graveyard 日志中 `accessor=1` 变换成功，属同一路径）；完整 heavy 全量/`compare` 门禁由 lead 重跑。
7. 自研注解 `@Accessor/@Invoker` 已支持但未添加专门 selftest 用例（时间盒优先）；验证证据为 Fabric API 真实静态 accessor + friends/graveyard 单测日志。

## 6. 复现命令

```powershell
# 0) 构建（0 error）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1

# 1) friends-and-foes（Accessor 改写 + 下一阻断）
PYTHONPATH=tools/server-bench SINGLE_SLUG=friends-and-foes python -B build/heavy-init/single_screen.py `
  build/fabric-intermediary/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe `
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
# 预期：mixin-targets≈91、Untransformed 0 次、transform class_2943 ... accessor=1；
#       FAILED friendsandfoes 变为 NPE dataHandlers is null

# 2) graveyard（DefaultAttributesAccessor）
PYTHONPATH=tools/server-bench SINGLE_SLUG=the-graveyard-fabric python -B build/heavy-init/single_screen.py `
  build/fabric-intermediary/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe `
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
# 预期：transform class_5135 ...DefaultAttributesAccessor... accessor=1；NPE getRegistry() is null

# 3) mixin selftest（case 1/2 25 项 PASS；case 3 既有 harness error）
java -cp "java/rt/build/classes;$(cat tools/codegen/deps-cp.txt)" `
  -Dmixtest.work=build/tmp/mixtest-accessor `
  -Dmixtest.shadowDir=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named `
  com.mcchajian.rt.mixin.selftest.MixinSelfTest
```

## 7. 交付文件（git status）

```
 M java/rt/src/com/mcchajian/rt/mixin/MixinInfo.java
 M java/rt/src/com/mcchajian/rt/mixin/MixinRegistry.java
 M java/rt/src/com/mcchajian/rt/mixin/MixinScanner.java
 M java/rt/src/com/mcchajian/rt/mixin/MixinTransformer.java
 M java/rt/src/com/mcchajian/rt/mod/ModClassLoader.java
?? java/rt/src/com/mcchajian/rt/mixin/AccessorSupport.java
?? java/rt/src/com/mcchajian/rt/mixin/annotation/Accessor.java
?? java/rt/src/com/mcchajian/rt/mixin/annotation/Invoker.java
?? docs/audits/2026-12-15-mixin-accessor.md
```
（`java/rt/build/classes` 产物已由 `build-java-rt.ps1` 更新，未入库；未改 `tools/codegen/**`、`native/**`、`build/fabric-intermediary`。）
