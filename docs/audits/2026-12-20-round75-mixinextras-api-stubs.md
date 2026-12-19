# 第 75 轮（B4-19）审计：MixinExtras 最小 API 桩（解锁 14 个因 NCDFE 整条跳过的真实混入）

日期：2026-12-20
基线：`47152e4`（B4-18）。剩余 265 条跳过里最大一类「MixinExtras」是 23 个混入在扫描期
`Class.forName` 抛 `NoClassDefFoundError: com/llamalad7/mixinextras/...` 被整条跳过——它们中的
大多数 handler 其实是标准 Sponge `@Inject`/`@Redirect`/`@ModifyArg`，只因常量池/方法描述符
引用了运行包没有的 MixinExtras 类型（`Operation`、`LocalRef`、`@Local`/`@Share` 等）而无法
通过类加载校验。

## 1. 实现：`MixinExtrasStubs`（只提供类加载/校验所需最小类型面）
- 新增 `java/rt/src/com/mcchajian/rt/mixin/MixinExtrasStubs.java`：
  - 用 ASM 现场生成 11 个最小类到临时 jar（`java.io.tmpdir/mcchajian-mixinextras-api-stubs-v1-<pid>.jar`，
    同 JVM 复用）：
    - 注解面：`injector/ModifyExpressionValue`、`injector/ModifyReceiver`、`injector/ModifyReturnValue`、
      `injector/wrapmethod/WrapMethod`、`injector/wrapoperation/WrapOperation`、`sugar/Local`、
      `sugar/Share`；
    - 接口面：`injector/wrapoperation/Operation`（`call([Ljava/lang/Object;)Ljava/lang/Object;`）、
      `sugar/Cancellable`（`cancel()V`）、`sugar/ref/LocalRef`（`get/set`）、
      `sugar/ref/LocalBooleanRef`（`getAsBoolean/set`）。
  - 这些桩只满足 JVM 校验/链接与反射签名解析；**不实现** MixinExtras 注入器语义
    （`@WrapOperation`/`@ModifyExpressionValue`/`@ModifyReceiver`/`@WrapMethod`/`@Local` 参数糖仍被
    扫描器忽略，相关 handler 不会执行；需要时会按未识别注解跳过，不半启用）。
- `MixinRegistry.registerJar`：把桩 jar URL 追加在「模组自身 jar + sibling jars」之后（若模组
  自带真实 MixinExtras 则模组优先），使：
  - 扫描期 `URLClassLoader`（`Class.forName(mixinFqn, !sponge, loader)` 与反射方法签名）能解析
    `Operation` 等类型；
  - `lastUrls` 传给 `finishHandlers` 的共享 `ShadowAwareMixinLoader`，运行期加载混入类也能解析；
  - `ShadowAwareMixinLoader.findClass` 增加 `MixinExtrasStubs.bytesFor` 兜底。
- 无 `WrapOperation`/`ModifyExpressionValue` 等真实语义；被识别并继续生效的是标准
  `@Inject`/`@Redirect`/`@ModifyArg`/`@ModifyVariable`/`@ModifyConstant`/`@ModifyReturnValue`
  规格（新增可用类型后 scanner 照常识别）。`MixinExtras` 扫描器对真实 `@ModifyReturnValue`
  描述符的识别继续生效。

## 2. 扫描/混合加载结果（r74 → r75，全量 `large` 19 roots）
| 指标 | r74 | r75 | 变化 |
| --- | --- | --- | --- |
| `applied` 混入行（含 9 个 own-target） | 649 | **663** | **+14** |
| `skipped` 行（去重混入） | 266（265） | **253（252）** | **-13/-13**（14 个混入不再跳过，1 条重复行消失） |
| `targets` | 382 | **388** | **+6**（+1 缺失命名目标不计） |
| `handlers` | 371 | **392** | **+21** |
| `inject skipped` | 120 | 134 | +14 |
| `redirect skipped` | 27 | 29 | +2 |
| `mrv skipped` | 21 | 22 | +1 |
| `large` 汇总 | `19 32 0 670` | `19 32 0 657` | 峰值 RSS 657 MiB（<1024） |

`large 19 32 0 657`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`、
**0 个新跳过**。14 个 `NoClassDefFoundError: com/llamalad7/...` 混入从整条跳过变为已应用：
1. `net.fabricmc.fabric.mixin.object.builder.EntityTypeBuilderMixin` → `class_1299$class_1300`
   （1 @Inject **应用** + 接口织入 `interfaces=2 methods=4 fields=4`）；
2. `builderb0y.bigglobe.mixins.TagGroupLoader_DontLoadMyF___ingTags` → `class_3503`
   （2 @Inject 中 `bigglobe_checkForErrors` 注入点不可达跳过，另 1 个 **应用**）；
3. `net.fabricmc.fabric.mixin.item.CraftingRecipeMixin` → `class_3955`（redirect 注入点不可达）；
4. `net.fabricmc.fabric.mixin.loot.ReloadableServerRegistriesMixin` → `class_9383`（2 inject 不可达）；
5. `net.fabricmc.fabric.mixin.recipe.sync.RecipeMapMixin` → `class_10289`（2 inject：1 个
   `@Inject handler signature`（MixinExtras `@Local` 多参）+ 1 个不可达；MRV handler 签名同因跳过）；
6. `net.fabricmc.fabric.mixin.registry.sync.RegistryDataLoaderMixin` → `class_7655`（inject 不可达）；
7. `net.fabricmc.fabric.mixin.resource.DataPackCommandMixin` → `class_3027`（inject/redirect 不可达）；
8. `net.fabricmc.fabric.mixin.resource.conditions.SimpleJsonResourceReloadListenerMixin` →
   `class_4309`（inject 不可达）；
9. `net.fabricmc.fabric.mixin.tag.TagLoaderMixin` → `class_3503`（2 inject 不可达）；
10. `com.github.thedeathlycow.frostiful.mixins.world.RaidMixin` → `class_3765`（handler 签名拒绝，
    MixinExtras 糖多参）；
11. `com.stevekung.fishofthieves.mixin.item.MixinFishingRodItem` → `class_1787`（inject 不可达）；
12. `com.stevekung.fishofthieves.mixin.entity.monster.MixinGuardian$MixinGuardian_GuardianAttackSelector`
    → `net/minecraft/world/entity/monster/Guardian$GuardianAttackSelector`（目标不在影子树，命名目标缺失跳过；
    混入登记但目标未变换）；
13. `mod.bluestaggo.modernerbeta.mixin.MinecraftServerMixin` → `MinecraftServer`（inject 不可达）；
14. `mod.bluestaggo.modernerbeta.mixin.SurfaceRuleDataMixin` → `class_6725`（inject 不可达）。
- 新变换目标 6 个：`class_10289`（RecipeManager）、`class_1299$class_1300`（EntityType$Builder）、
  `class_1787`（FishingRodItem）、`class_3027`（DataPackCommand）、`class_3955`、`class_6725`。
- **有效新 hook 计数要诚实**：14 个混入中实际注入成功的标准 hook 为
  `EntityTypeBuilderMixin` 1 个 @Inject + `TagGroupLoader_DontLoadMyF___ingTags` 1 个 @Inject，
  外加 `EntityTypeBuilderMixin` 接口/方法/字段织入；其余 12 个主要是目标方法在影子树不可派发桩
  （`cannotDispatch+ATHROW`/方法缺失）或 MixinExtras 参数糖签名导致的注入点/签名跳过。+21 handlers
  为这 14 个混入已注册的 handler 数（注入点可达后即可用），并非 21 个已生效 hook。
- 23 个 MixinExtras 引用混入中，剩余 9 个改为其它既有原因跳过（未新增退化）：
  `streamsreflowing.BiomeMixin`、`modernerbeta.BiomeMixin`、`streamsreflowing.FlowingFluidMixin`、
  `frostiful.LivingEntityMovementMixin`（no no-arg ctor/安全门控）、`fabric ServerPlayerMixin`、
  `fabric event.effect.LivingEntityMixin`（no no-arg ctor）、`fabric lifecycle.MinecraftServerMixin`、
  `fabric ServerConfigurationPacketListenerImplMixin`（no no-arg ctor ×2 条目）、
  `fabric SerializableChunkDataMixin`、`friendsandfoes AbstractBoatMixin`（均为 `this`/@Shadow
  安全门控或构造器缺口，详见边界）。

## 3. big-globe 单目标验证（r74-bg6 → r75-bg1）
- r74：`targets 196 handlers 125 failed=0 root-init 1/1`，NCDFE 混入 14 条。
- r75：**NCDFE 0 条**，`targets 202（+6） handlers 141（+16） failed=0 root-init 1/1`；
  applied 253→262（+9）、skipped 106→97（-9），无新跳过；新 hook 同全量（EntityTypeBuilder、
  TagGroupLoader）。

## 4. 回归
### 4.1 heavy_join 全 13 目标（r75）
- **10 PASS + artifacts `host.clean_exit` 既有 Windows 嵌套 jar 缓存锁抖动 + 2 既有缺口**：
  big-globe 228.1 s、the-graveyard-fabric 153.9 s、fish-of-thieves 220.6 s、
  friends-and-foes 121.6 s、farmers-delight 105.8 s、magic-vibe 103.2 s、decocraft 121.0 s、
  roadweaver 102.2 s、roguelikedungeons 101.2 s、prefab 104.7 s 均干净 PASS；`artifacts`
  首跑仅 `host.clean_exit` 失败（host.log 末尾仍是嵌套 jar 缓存清理 `FileSystemException:
  另一个程序正在使用此文件`，运行期无异常），单跑 `artifacts-r75b` **119.2 s PASS**。
  `cc-tweaked` 104.0 s（2 个命令类检查）与 `streams-reflowing` 102.1 s（2 个模组方块检查）
  仍为 round55 既有真实缺口；无新增失败、无新跳过。
- 新应用混入（EntityTypeBuilderMixin、TagGroupLoader、TagLoaderMixin、RecipeMapMixin、
  ReloadableServerRegistriesMixin、SimpleJsonResourceReloadListenerMixin、DataPackCommandMixin、
  RegistryDataLoaderMixin、MinecraftServerMixin、SurfaceRuleDataMixin、RaidMixin、
  CraftingRecipeMixin 等）随各重型世界进服/配方/标签/注册表/命令路径运行，未出现 handler
  异常或注册/启动失败；`streams-reflowing` 的已知 `BiomeMixin`/`FlowingFluidMixin` 仍按
  安全门控跳过，未重蹈未验证部分注入。

### 4.2 REL 全量（r75）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2`
  **66/66**；`command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** /
  nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe`
  **14/14**。

## 5. 边界与未覆盖（如实）
- 桩是**类加载面**而非 MixinExtras 注入器实现：`@WrapOperation`、`@ModifyExpressionValue`、
  `@ModifyReceiver`、`@WrapMethod`、`@Local`/`@Share`/`LocalRef`/`LocalBooleanRef` 真正语义均
  未实现；相关 handler 不会执行，注入点/签名的跳过按其自身原因记录（见上）。
- 14 个新应用混入中仅 2 个 @Inject 与 1 组接口织入实际生效；大量注入点因影子树目标方法为
  `ShadowDispatch.cannotDispatch + ATHROW` 桩/方法缺失不可达（`inject skipped +14`），或
  MixinExtras 多参糖 handler 签名被诚实拒绝（`@Inject handler signature`、`mrv skipped`）。
- 19 个混入（含 Fabric lifecycle/entity event/networking、streams Biome/FlowingFluid、
  friendsandfoes AbstractBoat）仍因 target-merged `this`/`@Shadow` 安全门控或无无参构造跳过；
  本轮未放宽这些门控。
- 模组若自带真实 MixinExtras jar，模组 URL 排在桩 jar 之前应优先；若其类通过 sibling/其他
  loader 而非 URL 提供，桩可能遮蔽真实库——本包未发现该形态（23 个混入此前全 NCDFE）。
