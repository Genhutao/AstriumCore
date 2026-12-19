# 第 76 轮（B4-20）审计：无无参构造混入的安全 Unsafe holder（7 个 `this`-free 混入解锁）

日期：2026-12-20
基线：`3f9a0e0`（B4-19）。r75 仍有 48 个混入因
`mixin class … has no no-arg constructor; v1 requires one to create handler instances` 整条跳过：
真实 Mixin 允许混入类只声明目标签名构造器（构造器会合并进目标），这些抽象混入类没有无参构造，
旧实现无法生成 holder 子类/实例化。逐字节码分析表明：48 个中只有 7 个混入的 handler **完全不使用
`this`**（无 `ALOAD 0`、无本类/`@Shadow` 实例字段访问，共 10 个 handler）；其余 41 个 handler
通过 `this` 访问目标状态，必须等 target-merged dispatch，本轮不放宽。

## 1. 实现
- **`checkNoCtorSafety(mixinFqn, bytes, info)`**：覆盖全部 6 类已识别 handler（`@Inject`、
  `@ModifyVariable`、`@ModifyArg`、`@Redirect`、`@ModifyConstant`、`@ModifyReturnValue`）：
  - 任一 handler 出现 `ALOAD 0`（`this`）→ 抛 `MixinException("no-arg-ctor mixin … handler … uses
    this (needs target-merged dispatch or a concrete no-arg constructor holder)")`，整条混入
    按既有 tolerant 语义跳过（不半应用）；
  - 读写本类实例字段 → 拒绝（等价于使用 `this`）；静态 `@Shadow` 字段仅当单目标时允许
    （B4-17 已在共享 loader 中把其 `GETSTATIC/PUTSTATIC` owner 重定向到目标类）；多目标拒绝；
  - 不检查静态 helper：handler 若不 `ALOAD 0` 就无法调用实例 helper，静态 helper 不依赖 `this`。
- **`instantiate` 无无参构造路径**：
  - **抽象混入类**（7 个目标样本均为 `ACC_ABSTRACT` 具体混入，如 `V1460Mixin extends Schema`、
    `AnvilMenuMixin extends AnvilMenu`、`BlazeLivingEntityMixin extends LivingEntity`、
    bigglobe `OceanRuin/ShipwreckGeneratorPiece` 等）：先 `checkNoCtorSafety`，再
    `defineHolderNoCtor` 生成具体 `…$$McchajianNoCtorHolder`（同包同 loader，`MethodHandles
    .privateLookupIn` 定义；构造器镜像混入任意一个已声明构造器的描述符，以默认实参调用
    `super(...)` 仅满足字节码校验；抽象方法以抛 `UnsupportedOperationException` 的桩实现），
    最后 `Unsafe.allocateInstance(holder)` 跳过构造器分配实例。`<clinit>` 正常执行；构造器副作用
    与实例字段初始化不执行——安全门控已保证 handler 不依赖它们。
  - **具体混入类**（如无无参构造）：同一安全门控 + `Unsafe.allocateInstance(mixinClass)`。
  - **接口混入**：接口没有构造器，仍按旧语义跳过（无无参构造路径不适用于接口）。
  - `Unsafe` 通过反射懒加载 `sun.misc.Unsafe.theUnsafe` / `allocateInstance(Class)`；不可用或
    分配失败 → `MixinException` 跳过，不退化到未校验实例。
- **自测**（91 PASS，新增 2 项断言）：
  - 正例 `MixinNoCtor`（`public abstract class`，显式 `(int seed)` 构造器，handler 不读 `this`，
    `@Inject(tick, HEAD)` 打印 `[mixin] NOCTOR HEAD tick handler called`）：经 Unsafe holder 正常
    注册并触发，`tickOut` 断言命中；
  - 负例 `MixinNoCtorThis`（抽象类、显式构造器、handler 读 `this.seed`）：`registerOnly` 抛
    `uses this`，整条跳过（Unsafe holder 不启用）。

## 2. 屏幕实测（r75 → r76b）
| 指标 | r75 | r76b | 变化 |
| --- | --- | --- | --- |
| `applied` 混入行（含 9 own-target） | 663（654+9） | **670（661+9）** | +7（仅 7 个 unskip） |
| `skipped` 行（唯一混入） | 253（252） | **246（245）** | -7 |
| `targets` | 388 | **391** | **+3** |
| `handlers` | 392 | **402** | **+10**（7 个混入共 10 个 handler） |
| `inject skipped` | 134 | 139 | +5 |
| `redirect skipped` | 29 | 32 | +3 |
| `mrv skipped` | 22 | 22 | 0 |
| no-ctor 相关跳过（唯一混入） | 48 | **41** | -7（7 个解锁，41 个改为 `uses this` 跳过） |
| `large` 汇总 | `19 32 0 657` | **`19 32 0 652`** | 峰值 RSS 652 MiB |

`large 19 32 0 652`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`、
**0 个新跳过**。7 个解锁混入：
1. `com.faboslav.friendsandfoes.common.mixin.ZombieHorseAbstractHorseEntityMixin` →
   `class_1496`（ZombieHorse）：1 @Inject **实际应用**（`friendsandfoes_tickMovement`），
   新目标；
2. `com.faboslav.friendsandfoes.common.mixin.BlazeLivingEntityMixin` → `class_1309`（LivingEntity）：
   3 @Inject 中 `onDeath` **实际应用**，2 个 `writeCustomDataToNbt` 注入点不可达跳过；
3. `vectorwing.farmersdelight.common.mixin.datafix.V1460Mixin` → `class_1238`：1 @Inject 注入点
   不可达跳过（目标 method 在影子树中缺失/不可派发）；
4. `net.fabricmc.fabric.mixin.item.AnvilMenuMixin` → `class_1706`：Redirect
   `callAllowEnchantingEvent` 注入点不可达跳过；
5. `builderb0y.bigglobe.mixins.OceanRuinGeneratorPiece_UseGeneratorHeight` →
   `class_3409$class_3410`（新目标）：Redirect 注入点不可达跳过；
6. `builderb0y.bigglobe.mixins.ShipwreckGeneratorPiece_UseGeneratorHeight` →
   `class_3415$class_3416`（新目标）：Redirect 注入点不可达跳过；
7. `com.faboslav.friendsandfoes.common.mixin.ZombieHorseAnimalEntityMixin` → `class_1429`：
   2 @Inject 注入点不可达跳过。
- **有效新 hook 如实计数**：2 个 @Inject 实际生效（ZombieHorse `tickMovement`、Blaze `onDeath`）；
  其余 5 个混入完成应用/目标变换/handler 注册，但注入点不可达（+5 inject skipped、+3 redirect
  skipped），等注入点能力/目标方法补齐后即可生效；+10 handlers 是 7 个混入全部已注册 handler 数。
- `handlers` / `targets` 口径与 r75 一致（`mixin mixin … ->` + 9 own-target）。

## 3. 回归
### 3.1 heavy_join 全 13 目标（r76）
- **10 个干净 PASS**：big-globe 227.9 s、fish-of-thieves 221.7 s、artifacts 118.8 s、
  friends-and-foes 122.0 s、farmers-delight 105.5 s、magic-vibe 103.7 s、decocraft 119.6 s、
  roadweaver 100.8 s、roguelikedungeons 100.6 s、prefab 104.3 s；`cc-tweaked` 105.3 s、
  `streams-reflowing` 103.4 s 仍为 round55 既有缺口。
- `the-graveyard-fabric` 首跑 154.6 s 仅 `server.mob_entity_loot` 失败：ghoul 3 次 3 剑击杀
  全部完成、HP/AI 检查全过，但 `item_entity_dropped/item_meta_decoded/drops_from_table=false`。
  host.log 三次均为 `[loot] entity graveyard:ghoul -> empty (table evaluated to no drops)`；
  对比 r75 日志同样出现过 ghoul `empty (table evaluated to no drops)`（2 次）但仍掉落 1114，
  r72 曾同时掉 1114+1549——是该随机掉落表评估抖动，不是 Unsafe holder 回归：单跑
  `the-graveyard-fabric-r76b` **154.4 s PASS**，`drops=[1114]`、11 项子检查全 true。
- 新生效 hook `ZombieHorse tickMovement` 与 `Blaze onDeath`（friends-and-foes 运行时）及
  Unsafe holder 安全门控随 13 目标进服/世界命令/停服路径运行，无 handler 异常、无
  `ExceptionInInitializerError`；`artifacts` 本轮未出现 clean_exit 抖动（118.8 s 干净通过）。

### 3.2 REL 全量（r76）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2`
  **66/66**；`command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** /
  nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe`
  **14/14**。

## 4. 边界与未覆盖（如实）
- **仅 `this`-free 的 7 个无无参构造混入解锁**；剩余 **41 个**仍按 `no-arg-ctor mixin … handler …
  uses this` 跳过（handler 通过 `this` 读写目标字段/调用目标方法），属 target-merged dispatch 缺口；
  其中 38 个来自 r74 探针（66 handlers），另 3 个为 r75 NCDFE 解除后才可见的 Fabric
  `event.effect.LivingEntityMixin`/`ServerConfigurationPacketListenerImplMixin` 等。
- Unsafe holder **跳过构造器**：混入构造器里的实例字段初始化、注册副作用、`super` 参数处理都不
  执行；安全门控以「handler 不出现 `ALOAD 0`/本类实例字段」保证 handler 语义不依赖这些状态，
  但混入类 `<clinit>` 仍正常执行（若 `<clinit>` 依赖目标实例状态会失败并跳过，未放宽）。
- 静态 `@Shadow` 字段访问只在单目标混入允许（B4-17 已重定向到目标类）；多目标混入拒绝。
- 未处理 `this` 经 `invokedynamic` 捕获的情况？捕获 `this` 的 lambda 在 handler 里必须先 `ALOAD 0`
  作为 bootstrap 实参，已被拒绝。
- 5 个已解锁混入的注入点仍不可达：Fabric AnvilMenu Redirect、bigglobe 两处 GeneratorPiece
  Redirect、farmersdelight V1460 @Inject、ZombieHorseAnimal 两个 NBT @Inject——目标是影子树中
  `cannotDispatch` 桩/缺失方法或 Redirect 调用点不在生成方法体内；未做逐点行为断言。
- 本轮新增 `ZombieHorse tickMovement`（目标 `class_1496`）与 `Blaze onDeath` 两个 @Inject hook，
  其运行期行为由 13 目标 heavy_join 与 friends-and-foes 世界路径回归覆盖，未单独构造僵尸马/烈焰人
  行为断言。
