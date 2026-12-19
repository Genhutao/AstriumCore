# 第 74 轮（B4-18）审计：`ATHROW` 校验误报修正 + 接口混入自引用过滤（Fabric Transfer 目标恢复）

日期：2026-12-20
基线：`7bdb200`（B4-17）。本轮从剩余 269 条跳过中核查两类「真实可修」的根因，并记录三条
被验证为不安全/不适合而回退的方案与据此得到的阻塞证据。

## 1. 修正 1：`MixinVerifier` 对 `ATHROW` 的栈误报（解锁 bigglobe `StairsBlock_MirrorProperly`）
- **现象**：`builderb0y.bigglobe.mixins.StairsBlock_MirrorProperly`（`@Overwrite` 目标
  `class_2510.method_9569(BlockState, StairsShape)BlockState`）r73 仍 `transform failed:
  MixinException: verifier: ... return/athrow leaves 2 value(s)`。
- **根因**：javac 对 `switch` 表达式中的 `throw` 分支会在异常引用下方保留待用操作数：原版
  `StairBlock` 的方法先把接收者/属性压栈再求值 switch，`default -> throw new
  IncompatibleClassChangeError()` 处栈为 `[arg1, field_11565, IncompatibleClassChangeError]`。
  JVM `athrow` 丢弃整帧操作数栈，只要求栈顶为 Throwable；`MixinVerifier` 却错误要求 `athrow`
  后剩余栈为空。
- **修复**（`MixinVerifier`）：`execute` 仍校验并弹出 Throwable 引用（空栈/非引用照常报错）；
  之后 `ATHROW` 直接结束该分支（`continue`），不再要求剩余栈为空；`IRETURN..RETURN` 仍严格
  要求空栈（`ireturn` 等只消费返回值）。
- **自测**（90 PASS，新增 2 项）：shadow `Level.athrowPendingProbe(int)` 使用
  `combineProbe(7, switch (x) { case 1 -> 3; default -> throw new IllegalArgumentException(...); })`；
  断言 `x=1` 返回 10（转换后字节码通过 verifier 且运行正确）、`x=2` 抛出
  `IllegalArgumentException`（pending 操作数不改变异常语义）。
- **屏幕**：`StairsBlock_MirrorProperly` r73 `mixin skipped ... transform failed: verifier...` →
  r74 `mixin transform net/minecraft/class_2510 <- ...`，目标 `class_2510` 从 376→新增应用。

## 2. 修正 2：接口混入「extends 目标自身」自引用过滤（解锁 Fabric Transfer 两混入）
- **现象**：r73 中 `net.fabricmc.fabric.mixin.transfer.ListBackedContainerMixin` 目标
  `class_11596` 与 `ChiseledBookShelfBlockEntityMixin` 目标 `class_7716` 均
  `transform failed: java.lang.ClassCircularityError: net/minecraft/class_11596`。
- **根因**：`ListBackedContainerMixin` 是接口混入，源码 `interface ListBackedContainerMixin
  extends class_11596, SpecialLogicAccess`（混入接口本身 extends 目标接口）。`MixinScanner`
  把混入类声明的接口全部收集进 `info.interfaces()`（含目标 `class_11596`），
  `InterfaceMixinWeaver` 原样把它们加进目标 `interfaces` → `class_11596` 的接口表出现
  `ListBackedContainerMixin`，而该接口又 `extends class_11596`，形成
  `class_11596 -> ListBackedContainerMixin -> class_11596` 循环；JVM 定义 `class_11596` 抛
  `ClassCircularityError`。`ChiseledBookShelfBlockEntityMixin` 目标 `class_7716 implements
  class_11596`，加载 `class_7716` 触发 `class_11596` 加载即级联失败。
- **修复**（`InterfaceMixinWeaver`）：
  - 过滤 `info.interfaces()`：跳过与目标同名的接口，以及**传递 extends 目标**的接口
    （`extendsInterface` 用 raw class bytes BFS 读取 superinterfaces，不加载类型）；
  - 其余接口边、字段与接口方法合并逻辑保持不变；
  - 若过滤后无任何接口可加（混入只 extends 目标），记录
    `interface skipped ...: mixin interface only extends the target itself (…)`，不静默；
  - 混入自身声明但非接口形态的字段/方法（如 `ChiseledBookShelfBlockEntityMixin` 的
    `SpecialLogicInventory` 边）照旧织入。
- **屏幕**：
  - `ListBackedContainerMixin` → `interface net.fabricmc.fabric.mixin.transfer.ListBackedContainerMixin
    -> net/minecraft/class_11596: interfaces=1 methods=0 fields=0`（只加 `SpecialLogicAccess`，
    去掉自引用边）；
  - `ChiseledBookShelfBlockEntityMixin` → `interface ... -> net/minecraft/class_7716:
    interfaces=1 methods=3 fields=2`；
  - `mixin applied target=net.minecraft.class_7716` / `mixin applied target=net.minecraft.class_11596`，
    两个目标类均完成变换、`failed=0`、19/19 root-init。

## 3. 被验证后回退的方案与阻塞证据（本轮不落地）
- **扫描期 `VerifyError` 延迟回退（VerifierError fallback）**：
  - 现象：`GameRulesServiceGameRuleUpdateMixin`（Fabric game-rule-api-v1）扫描期报
    `VerifyError: Bad type on operand stack`（`class_11848` 不是 Throwable）；`Fabric
    networking` 两个混入报 `Catch type is not a subclass of Throwable`。
  - 根因：宿主把影子树目录放进 JVM classpath（`[host] classpath += shadow tree ...`）；
    `MixinRegistry` 扫描期用普通 `URLClassLoader`（父链宿主）加载混入类并做反射校验，MC 类型
    解析到**未改写**原始影子字节；`class_11848` 实际是
    `net.minecraft.server.jsonrpc.methods.InvalidParameterJsonRpcException`，正常
    `ShadowClassLoader` 路径会经 `RealShadowSemantics` 转为 `RuntimeException`，但扫描期
    父加载器直接拿到 `ShadowBase` 版本。
  - 尝试过在扫描期捕获 `VerifyError` 后延迟到 `finishHandlers`（shadow-aware loader）再校验；
    结果：这些混入进入 `applied` 后，`finishHandlers` 里仍因 handler 语义（`uses this as a
    value`、`Operation` 缺失）被 `handler skipped`，并触发 `mixin handler 解析失败` ERROR；
    目标字节码已注入但 handler 未注册，存在运行期 dispatch 风险。已完整回退（未提交），保持
    r73 的整条跳过语义；正确方向是扫描期使用**不应用 mixin 变换的 shadow-aware 验证 loader**
    或补齐 target-merged dispatch（TODO）。
- **具体混入 `this` 作为目标值（`FluidMixin`）**：Fabric transfer `FluidMixin` 构造器
  `new FluidVariantImpl((class_3611)this, class_9326.field_49588)` 把 `this` 强转为目标
  `class_3611` 并存入 final 字段，实例化（独立 mixin holder）抛 `InvocationTargetException`；
  其 handler `hookGetBucketFillSound` 同样把 `this` 转成目标。属 target-merged state 缺口，
  本轮不硬启。
- **通用「构造器初始化自有实例字段」接口织入拒绝门控**：曾尝试对「类目标 + 混入构造器
  `PUTFIELD` 自有实例字段被接口方法迁移」时拒绝接口织入，结果命中 Fabric API 的
  `ItemMixin`（`cachedItemVariant`）、`GameRuleMixin`、`LevelMixin`、`ServerLevelMixin`、
  `ConnectionMixin` 等大量**已应用且此前 root-init 通过**的混入，big-globe `root-init` 直接
  `failed=1/0 of 1`。已回退；保留边界说明：v1 不合并混入构造器/自有实例字段初始化，
  `ChiseledBookShelfBlockEntityMixin` 的 `fabric_lastInteractedParticipant` /
  `fabric_suppressSpecialLogic` 在目标实例上未按真实 Mixin 构造器合并初始化，接口方法被迁入
  但后者初始化缺失（属已知 target-merged 状态差距，后续需构造器/字段初始化合并）。
- **`friendsandfoes.common.mixin.RecipeManagerMixin`**：扫描期 `ExceptionInInitializerError:
  null`（`<clinit>` 调 `FriendsAndFoes.makeID("acacia_beehive")`，在 `instantiate` 时触发），
  本轮未定位到无副作用修法；保持整条跳过。

## 4. 屏幕实测（`large` 19 roots，`--require-roots`）
| 指标 | r73 | r74 | 变化 |
| --- | --- | --- | --- |
| `large` 行 | 19 32 0 659 | **19 32 0 670** | +11 |
| `root-init` | 19/19 | **19/19** | 持平 |
| `loaded / initialized / failed / jar-errors` | 95/95/0/0 | **95/95/0/0** | 持平 |
| `targets` | 379 | **382** | +3 |
| `handlers` | 371 | 371 | 0（3 个恢复混入的 handler 在 r73 已注册） |
| `applied` 行 | 649 | 649 | 0 |
| `skipped` 行 | 268 | **265** | -3 |
| `inject skipped` | 120 | 120 | 0 |
| `allow-list 变化` | — | — | 仅 3 个 unskip：`StairsBlock_MirrorProperly`、`ChiseledBookShelfBlockEntityMixin`、`ListBackedContainerMixin`；无新增跳过/退化 |

`large` 19/19 roots ok、`failed=0`、`jar-errors=0`；新目标的 `applied target` 日志：
`class_2510`、`class_7716`、`class_11596`。

## 5. 回归
### 5.1 heavy_join 全 13 目标（r74）
- **10 PASS + artifacts `host.clean_exit` 既有 Windows 嵌套 jar 缓存锁抖动 + 2 既有缺口**：
  big-globe 228.9 s、the-graveyard-fabric 154.6 s、fish-of-thieves 221.3 s、
  friends-and-foes 121.4 s、farmers-delight 105.4 s、magic-vibe-decorations 103.5 s、
  decocraft 121.5 s、roadweaver 101.5 s、roguelikedungeons 101.0 s、prefab 103.7 s 均干净
  PASS（`failed_checks=[]`）；`artifacts` 首跑仅 `host.clean_exit` 失败（host.log 末尾同样是
  嵌套 jar 缓存清理 `FileSystemException: 另一个程序正在使用此文件`，运行期无异常），
  单跑 `artifacts-r74b` **119.2 s PASS**。`cc-tweaked` 105.4 s（2 个命令类检查）与
  `streams-reflowing` 102.5 s（2 个模组方块检查）仍为 round55 既有真实缺口，无新增、未恶化。
- big-globe（含 `StairsBlock_MirrorProperly` 覆盖与 `class_7716`/`class_11596` Fabric
  transfer 目标转换）进服/世界命令/存档/停服全流程 PASS；其它 12 目标未出现因接口边过滤/
  verifier 放松导致的回归。

### 5.2 REL 全量（r74）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2`
  **66/66**；`command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** /
  nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe`
  **14/14**。

## 6. 边界与未覆盖（如实）
- `MixinVerifier` 的 `ATHROW` 放松仅覆盖异常引用下方 pending 操作数（JVM 丢弃整栈）；空栈
  `athrow`、非引用栈顶仍报错；`IRETURN..RETURN` 仍严格空栈。未改变 JVM 自身校验。
- 接口混入自引用过滤只剔除「目标自身 / 传递 extends 目标」的接口边，不复制混入构造器与
  自有实例字段初始化；具体类混入（如 `ChiseledBookShelfBlockEntityMixin`）的接口方法迁入目标
  但构造器初始化未合并这一**既有** target-merged 状态边界仍在（本轮未新增也不破坏既有
  Fabric API 接口混入），需后续 target-merged state/ctor 支持。
- 扫描期原始影子类解析问题（`class_11848` 非 Throwable、`catch` 类型校验失败 3 个混入）未修；
  暂以既有整条跳过保持安全。`FluidMixin` 等 `this` 转目标仍不可用。
- 本轮新增应用：`StairsBlock_MirrorProperly` 的 `@Overwrite` 语义由字节码移植 + verifier +
  heavy 回归覆盖，未对楼梯镜像形状逐形状写行为断言；`class_7716`/`class_11596` 的 Fabric
  Transfer 接口边/方法/字段织入由类加载与进服回归覆盖，未做 chiseled bookshelf 与漏斗/传输
  的交互断言（且该具体混入存在上述构造器状态未合并边界）。
