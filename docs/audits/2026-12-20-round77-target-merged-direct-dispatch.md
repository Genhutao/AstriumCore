# 第 77 轮（B4-21）：target-merged 直接派发 —— abstract/无参构造混入的真实 `this` 注入

基线：`0918d71`（B4-20，no-arg-ctor Unsafe holder）。本轮目标：把长期只能“整条跳过”的
abstract/interface 与无显式无参构造重型模组混入中**使用 `this`/目标状态**的 `@Inject` 实例
handler 真正跑在目标实例上（真实 Mixin 的 target-merged 语义），并修掉安全门控对静态 handler
的误伤；仍坚持“不能证明安全就明确跳过”，绝不半应用或退回不安全 holder。

## 1. 问题与候选量化

r76b 全量屏幕（`build/heavy-pack/screen-vlupi_wv/large/screen.log`）：
applied 661+9、skipped 245、targets 391；其中 `uses this` 相关跳过 125 个混入（`uses this` 41 +
`abstract/interface` 78）。根因：v1 的独立 mixin holder 不是目标对象，handler 里的 `this`
到不了目标实例；`@Shadow` 字段/方法、`(Target)this`、经 `this` 调目标方法都无法安全执行。

先写一次性候选探针（`build/tmp/lead15/absprobe/{ThisProbe,DirectPlanProbe}.java`，输出
`build/tmp/lead15/{thisprobe,directplan}.txt`）：

- 125 个 this 相关跳过混入中，含 205 个实例 `@Inject` handler；
- 按“只访问 `@Shadow` 字段/方法、外部/目标类型、可递归复制的本类 helper；拒绝自有字段、
  内部类、`invokedynamic`、构造 mixin、abstract/native helper”的字节码规则，98 个 handler /
  64 个混入可复制；
- 再要求混入的所有实例 handler 都是可复制 `@Inject`（其它注入器仍走旧门控）且目标方法在影子树
  存在、非 static/abstract/native、目标不是接口：**37 个混入 / 49 个 handler** 可实际落地
  （roadweaver、farmers-delight、artifacts、frostiful、thermoo、bigglobe、moderner-beta、
  CCA、fabric-api 的 lifecycle/entity-event/message/networking/content-registry/item 等）。

## 2. 实现

### 2.1 新增 `DirectInjectSupport`（`java/rt/src/com/mcchajian/rt/mixin/DirectInjectSupport.java`）

- `eligibleInjectHandlers(bytes, info)`：纯字节码判定；只接受实例 `@Inject` handler，且 handler
  与递归可达的本类 helper 满足：
  - 本类字段访问必须是 `@Shadow` 字段（复制后 owner 重定向到目标类，即访问目标状态）；本类方法
    调用必须是 `@Shadow` 方法（重定向到目标）或可递归复制的本类 helper；拒绝自有字段、内部类、
    `<init>`、abstract/native helper、`invokedynamic`、方法句柄/动态常量；
  - 外部/目标调用若描述符要求 Sponge 类型或本 mixin 类型则拒绝（否则复制后的 `this`/自研
    CallbackInfo 会触发 VerifyError）；
  - Sponge `CallbackInfo/CallbackInfoReturnable` 只允许白名单方法（`cancel/isCancelled/
    getTarget/getMethodName/getMethodDesc`，CIR 另有 `setReturnValue/getReturnValue/isReturned`），
    其它 Sponge API/类型拒绝；
  - 整个 handler/helper 的 Sponge CI/CIR 描述符、owner、类型指令、try-catch、类型常量在复制时
    统一改写为自研 `com.mcchajian.rt.mixin.CallbackInfo/CallbackInfoReturnable`（handler 与
    hook 传同一个回调对象，`cancel()`/CIR 返回值语义与旧路径一致）；自研
    `CallbackInfoReturnable` 补齐真实 Sponge 类型化 getter（`getReturnValueZ/B/C/S/I/J/F/D`），
    白名单允许 CIR handler 调用这些方法，从而支持 `getReturnValueZ()` + `instanceof`/事件回调
    形态的 handler。
- `prepare(mixinBytes, info, target, mixinFqn, wantedKeys)`：把 direct-only handler 及可达 helper
  复制进目标 `ClassNode`：
  - 复制为 `public synthetic` 唯一名 `mcchajian$direct$<hash>` / `mcchajian$direct$h$<hash>`；
    目标已有同名时追加 `$2...`；同一混入多 handler 共享的 helper 只复制一次；同一目标上多个混入
    也全局避让；**保留 helper 原始 `ACC_STATIC`**（否则静态 helper 的 `INVOKESTATIC` 会
    VerifyError/NoSuchMethod）；
  - `@Shadow` 字段/方法 owner 改目标类；本类 helper 调用改目标类新方法名（实例调用统一
    `INVOKEVIRTUAL`，静态保持 `INVOKESTATIC`）；`@Shadow` 方法调用原 `INVOKESPECIAL` 改
    `INVOKEVIRTUAL`；
  - 方法注解/参数名/局部变量表/frame 清理，由目标类 `COMPUTE_FRAMES` 重算；目标为接口时不复制
    （对应注入点明确跳过）。
- `hasAnyInstanceHandler` / `hasInstanceHandler`：供注册器懒判断是否需要探测无参构造/安全门控；
  后者遵循第 70 轮语义——无无参构造时的实例 `@ModifyReturnValue` handler 只跳过该 MRV 规格，
  不计入实例门控（避免 artifacts tooltierupgrade.PlayerMixin / frostiful AnimalEntityMixin
  这类“仅 MRV 且无无参构造”的混入从“已应用”退化为整条跳过）。

### 2.2 注册器（`MixinRegistry` / `MixinInfo`）

- `MixinInfo` 新增 `directEligibleInjectHandlers`（扫描后字节码分析结果）与
  `directOnlyInjectHandlers`（安全门控确认必须 target-merged 的 key）。
- 扫描后、handler 解析/实例化前执行安全门控（仅当 `hasAnyInstanceHandler` 为真才反射构造器）：
  - `checkAbstractInstanceSafety` / `checkNoCtorSafety` 遇到本会抛错（`uses this`、`@Shadow`
    状态、传 `this`、强转目标、静态 shadow 字段多目标等）的 handler 时：若为可复制实例
    `@Inject`，标记 direct-only 并放行；否则维持原抛错/整条跳过。
  - 安全分析**跳过 static handler**：静态方法局部槽 0 是第一个实参（常见为 CallbackInfo/目标
    引用），旧门控把它当 `this` 会误报；同时无实例 handler 的混入不再进 `instantiate`/门控。
    这额外释放了 21 个此前被误跳的 abstract/interface 混入（见 §3）。
- 解析/注册循环：direct-only `@Inject` spec 不解析 handler、不分配 dispatch id、不进
  `pending`、不计入 `needsInstance`；若该混入只剩 direct-only 与静态 handler，则完全不建 holder、
  不加载 mixin 类；`pending.specs` 为空时不入 `pendingHandlers`。
- `recordMixinApplications`：仅对 `directOnlyInjectHandlers` 非空的混入保留 `inlineSource`
  字节（不再为所有 inject 混入留字节，内存不涨）；`needsBytes` 条件同步。
- `MixinApplication.inlineSource` 仍由 `finishHandlers`/transformer 原有路径使用。

### 2.3 变换器（`MixinTransformer`）

- 每个 application 在注入循环前，若 `directOnlyInjectHandlers` 非空，调用
  `DirectInjectSupport.prepare(...)` 得到 `handlerKey -> Copy(owner,name,desc)` 映射。
- `applyHead/applyInvoke/applyTail/applyReturn` 接收映射；direct-only spec 若在目标上拿不到
  Copy（目标接口/静态目标方法/复制分析不一致）则抛可识别异常，由原有 per-spec tolerant catch
  记 `inject skipped`，**绝不回退调用不安全 holder**。
- `emitDispatch` 直接分支（`@Inject` 四种注入点共用）：
  `ALOAD 0` + 按 `InjectShape` 逐个加载目标实参（原始类型不装箱）/回调对象 +
  `INVOKEVIRTUAL target.<copiedName><rewrittenDesc>`；不再 `Ldc id`/Object[]/`MixinDispatch`。
  随后原有 cancellable / `CallbackInfoReturnable` 逻辑仍读取同一个回调对象，行为一致。
- 现有反射派发、静态 handler、非 direct-only 混入与全部其它注入器逻辑不变。

### 2.4 影子加载器（`ShadowClassLoader`）

- `findClass` 在影子树找不到类时，按需用 `SpongeApiSupport.bytesFor` 生成 Sponge API 类型身份
  （与 `ModClassLoader` 已有兜底对齐）。原因：target-merged handler 被复制进影子目标类后，目标
  类链接可能首次经 `ShadowClassLoader` 拉取模组私有类，而这些模组类又引用 Sponge
  `CallbackInfo`；旧路径通常由 `ModClassLoader` 兜底，影子 loader 这里缺一层，graveyard 的
  `TGEntities.<clinit>` 因此 `ClassNotFoundException: org.spongepowered...CallbackInfo`。
- 保持 `isPlatformClass`/父加载器优先逻辑不变；该兜底只定义 Sponge API 桩，不改变普通类解析。

### 2.5 自测（`MixinSelfTest`）

- Case 5 由“abstract 用 `this` 必须拒绝”升级为真实 target-merged 正例：handler 强转
  `(Level)this`、断言 `this == ci.getTarget()`、调用一个静态 helper 与一个实例 helper（验证复制
  helper 的 `ACC_STATIC`/实例调用），并检查目标方法体/返回值 88 不变、direct-only 不注册
  dispatch handler。
- 新增负例 `MixinLevelAbstractBad`：handler 同时访问 `@Shadow` 字段与 lambda（`invokedynamic`），
  不可复制 → 仍以 `target state is not merged` 拒绝。
- `MixinNoCtorThis` 负例保留（handler 读自有字段 + 无参构造缺失 → 仍拒绝）。
- 修正陈旧负例：`@Overwrite` 已实现，旧断言“scan 时拒绝 @Overwrite”实际已失效；改为
  `@Overwrite + @Inject` 冲突（`a method cannot be both @Overwrite and an injector`），继续
  验证扫描期明确报错。
- 把不依赖原生 shadow 池的 Case 4/5 排到真实 shadow 实例化（需宿主 native 库）之前，保证
  standalone 自测真正执行这些用例。

## 3. 验证

### 3.1 自测

```bash
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
```

- `build/tmp/lead15/mixinself-r77f.log`：**PASS 110, FAIL 0**；Case 5 输出
  `[mixin] DIRECT abstract THIS handler ran on target`，静态/实例 helper 断言均 PASS，
  `MixinLevelAbstractBad` 负例与 `MixinNoCtorThis` 负例均 PASS。
- 末尾仍为既有的 `RESULT: FAIL (harness error)`：Case 3 真实 shadow 实例化需要 native
  `ShadowMemory` 池（standalone 无 `-Dmcchajian.shadow.library`），属 r76 前既有边界；本轮已把
  Case 4/5 前移，所有非原生用例实际执行完毕（exit 2，PASS 计数有效）。

### 3.2 全量重型屏幕（1 GiB / 4 核 Job）

```bash
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12z/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only large --require-roots
```

- 目录：`build/heavy-pack/screen-y5phwwoh/large/`；`screen-r77-final2.log`
- 摘要：`large 19 32 0 638`；`[mod] summary discovered=110 skipped=15 loaded=95 initialized=95
  failed=0 jar-errors=0 mixin-targets=405`；`strict root-init=19/19`；峰值 RSS **638 MiB**
  （r76b 652 MiB，低于 1 GiB 预算）。
- 与 r76b（`screen-vlupi_wv`）逐混入对比：
  - applied：661 → **718**（含 9 条 `own-target` 共 727 条应用记录；`mixin-targets` 391→405）；
  - skipped：245 → **191**（192 行，1 个类跨配置重复）；
  - **applied→不再 applied：0**（无回归）；
  - 新增 applied **57** = **36 个 target-merged 混入 / 48 个 handler / 48 个有效注入点**（37 个
    候选中 36 个落地）+ **21 个**此前被静态 handler 槽 0 误判 `this` 的 abstract/interface 混入
    （修复静态跳过/懒门控后放行）。
- 关键样例（均出现在 `screen-y5phwwoh/large/screen.log`）：
  - `net.fabricmc.fabric.mixin.event.lifecycle.LivingEntityMixin`、`...entity.event.PlayerMixin`
    （旧门控跳过）、`...message.PlayerListMixin`、`...networking.ServerEntityMixin`、
    `...content.registry.PotionBrewingBuilderMixin`、`...item.ItemMixin`、`...command.CommandsMixin`；
  - `org.ladysnake.cca.mixin.scoreboard.MixinPersistentState`（`getReturnValueZ`）、
    `net.fabricmc.fabric.mixin.entity.event.PlayerMixin`（`getReturnValueZ` + `ALLOW_RESETTING_TIME`）；
  - `builderb0y.bigglobe.mixins.PlayerEntity_FlyInHyperspace`、`PlayerEntity_TickHyperspaceCollapse`、
    `ServerWorld_SpawnEnderDragonInBigGlobeWorlds`、`ItemStack_DynamicMaxDamage`；
  - `artifacts.mixin.ability.fluidcollision.EntityMixin`、`hurtsound.LivingEntityMixin`、
    `posteatingeffects.FoodPropertiesMixin`、`attribute.flatulence.EntityMixin`；
  - `net.shiroha233.roadweaver.mixin.fabric.MinecraftServerMixin`、`PlayerListPermissionMixin`；
  - `vectorwing.farmersdelight...PlayerMixin`、`com.lion.villagertradingplus...MerchantScreenHandlerMixin`、
    `dan200.computercraft.mixin.ItemEntityMixin`、`dev.architectury.mixin.fabric.MixinServerExplosion`、
    `com.github.thedeathlycow.frostiful...EntitySoundMixin/EntityPowderSnowRedirect/IcicleGrowthMixin/
    WindSpawningMixin`、`thermoo...LivingEntityEnvironmentTickMixin`、`org.ladysnake.cca...` 等。
  - 21 个静态门控增益包括 `graveyard` 的 `CraftingScreenHandlerMixin/BlockEntityTypeMixin/MobEntitySpawnMixin/
    PotionEntityMixin`、fabric `attachment.SerializableChunkDataMixin`、`event.interaction.ServerPlayNetworkHandlerInteractEntityHandlerMixin`、
    `event.lifecycle.ChunkMapMixin`、`resource.PackRepositoryMixin`、`tag.SimpleRegistry3Mixin`、
    `dev.architectury.mixin.fabric.MixinFarmBlock`、streams-reflowing 8 个等。
- 37 个候选中仅 **1 个**仍按安全门控跳过（不复制、不回退）：
  - `artifacts.mixin.ability.LivingEntityMixin`：handler 调 abstract 自有方法
    `getLastEquipmentItems()/method_6118(...)`（非 `@Shadow`、可复制分析拒绝）。
  - `getReturnValueZ()` 形态的 CCA `MixinPersistentState` 与 Fabric `entity.event.PlayerMixin`
    在补齐 CIR 类型化 getter 后均已落地（上轮 34→36）。
- 新增 apply 的 `net.fabricmc.fabric.mixin.entity.event.ServerPlayerMixin` 仍有一条 handler 在
  handler 解析期 `mixin handler skipped ... IllegalAccessError: ... cannot access its abstract
  superclass`（该混入旧版是整条跳过；现在其余 handler 正常，root-init 19/19 通过）。记为后续
  残余（非本轮 direct 复制引入：mixin 类反射解析抽象父类 access 问题）。
- 回归排查中修掉的两个真实问题：
  1. graveyard `TGEntities.<clinit>` 经影子 loader 加载模组类时缺 Sponge API 兜底 → §2.4；
  2. graveyard `class_1548.mcchajian$direct$a26da3ba` VerifyError：handler 把自研 CallbackInfo 传
     给外部期望 Sponge CallbackInfo 的方法 → §2.1 外部调用描述符守卫（该混入改为旧门控跳过）。
- 另修：同一混入多 handler 共享 helper 被重复复制导致 `ClassFormatError: Duplicate method name`；
  改为 `prepare` 内共享 helper 表逐目标去重（artifacts 单根复测 `initialized=43 failed=0`）。

### 3.3 单根旁证

- `friends-and-foes`（`build/tmp/lead15/screen-r77-friends-and-foes-2.log`）：
  `initialized=38 failed=0`、`strict root-init=1/1`；`DataFixersMixin` 恢复 applied（懒得无实例
  handler 混入提前反射构造器触发的 MixinExtras VerifyError，与 r76b 一致）。
- `artifacts`（`build/tmp/lead15/screen-r77-artifacts-2.log`）：
  `initialized=43 failed=0`、`strict root-init=1/1`；`tooltierupgrade.PlayerMixin` 恢复 applied；
  4 个 direct 解锁混入 applied，重复 helper ClassFormatError 消失。
- `the-graveyard-fabric`（`build/tmp/lead15/screen-r77-grave2.log` / `screen-etx82idp`）：
  `initialized=40 failed=0`、`strict root-init=1/1`。

### 3.4 真实进服（13 根，`join-r77-final2.log`）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`，全部真实 `onInitialize` + 进服 + 世界命令/停服流程；**11 个干净 PASS**：
  - big-globe 228.9 s、fish-of-thieves 221.8 s、the-graveyard-fabric 155.0 s（本轮一次通过，
    无 r76 的 ghoul 随机掉落抖动）、friends-and-foes 122.1 s、decocraft 122.0 s、
    artifacts 119.5 s、farmers-delight 105.2 s、prefab 104.1 s、magic-vibe 103.6 s、
    roadweaver 101.8 s、roguelikedungeons 101.3 s，`failed_checks=[]`。
  - `cc-tweaked` 105.4 s、`streams-reflowing` 103.3 s 仍为 round55 既有缺口，失败项与 r76 逐项
    一致：cc `['content.command_expectations_met','content.mod_commands_usable']`（`/computercraft
    dump` → `Server cannot be null` / `ArrayBackedEvent.listenerCount()`）、streams
    `['content.mod_blocks_visible','content.mod_blocks_recognized']`（反篡改导致
    `streamsreflowing:stream` 方块缺失；不绕过反篡改）。
- 13 个目标的 `host.log` 全量扫描 `VerifyError/NoSuchMethodError/ClassFormatError/
  NoClassDefFoundError/Duplicate method/mcchajian$direct`（排除 `mixin skipped` 行）：**0 命中**；
  big-globe/graveyard/artifacts/farmers/friends 等目标里新解锁的 Fabric lifecycle/entity-event、
  bigglobe hyperspace、artifacts ability、graveyard 静态 handler 均随真实进服/实体/命令/停服路径
  运行，无 handler 异常。
- 与 r76 对比：r76 为 10 干净 + graveyard 首跑 loot 抖动；本轮 graveyard 首跑即干净，其余 10 个
  干净目标计时全部在 r76 ±2 s 内；`cc-tweaked`/`streams-reflowing` 失败集合完全一致，无新缺口。

### 3.5 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`（`/cmdstate` 状态查询插件；不带该参数时 `/cmdstate` 会按
未知命令失败，属探针启动参数而非回归）。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（1589 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py`（`--plugins build/cmd-probe/plugins`） | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

8 项全绿，与 r76 完全一致；日志在 `build/tmp/lead15/rel-r77-*.log` 与 `build/rel-r77/`。

## 4. 残余边界（不伪造、明确记录）

- **仅 `@Inject` 实例 handler**支持 target-merged 直接复制；`@ModifyVariable/@ModifyArg/@Redirect/
  @ModifyConstant/@ModifyReturnValue` 的实例 `this` handler 仍走旧 holder/门控（最终屏幕
  `uses this` 42 个、`abstract/interface` 60 个跳过仍含这些类型；非 `@Inject` 注入器的
  target-merged 是后续方向）。
- 可复制规则仍保守拒绝：自有实例/静态字段（无字段合并）、本类内部类/lambda/`invokedynamic`、
  非 `@Shadow` 的 abstract/native 自有 helper、外部方法签名要求 Sponge 类型或 mixin 类型、
  Sponge CI/CIR 白名单之外的方法、目标为接口、目标方法 static（direct-only 明确 skip）。
- 1 个候选未落地（artifacts LivingEntityMixin，abstract 自有 helper/未合并目标方法）；另有
  非 `@Inject` 注入器与外部 Sponge CallbackInfo 转发形态仍不在直接复制范围。
- `MixinLevelAbstractThis` 复制后 handler 是目标类中的 `public synthetic` 方法，不保留
  `@Inject` 注解/泛型签名；只用于 hook 直接调用，不能被其它 mixin 当普通方法依赖。
- `ServerPlayerMixin` 单 handler 反射 `IllegalAccessError` 残留（混入其余部分已应用）。
- 既有边界不变：cc-tweaked `/computercraft dump`（`Server cannot be null`/`ArrayBackedEvent.listenerCount()`）、
  streams-reflowing 反篡改导致 `streamsreflowing:stream` 方块缺失；不绕过反篡改。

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
