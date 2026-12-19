# 第 73 轮（B4-17）审计：`TAIL <clinit>` 注入 + 静态 `@Shadow` 字段重定向

日期：2026-12-20
基线：`e73a703`（B4-15/16）。上一轮还有 20 个混入因 `@At("TAIL")` 落在 `<clinit>`/`<init>` 被
扫描期整条拒绝（其中 9 个为 `<clinit>`）；这些混入的共同形态是：

```java
@Shadow private static Map/List/Set<...> field_xxx;   // 目标类的静态注册表/缓存
@Inject(method = "<clinit>", at = @At("TAIL"))
private static void handler(CallbackInfo ci) {
    field_xxx = new HashMap<>(field_xxx);              // 读+写目标静态字段
}
```

`@At("TAIL")` 落在 `<clinit>` 本可通过 gated return hook 实现；被拒绝的真实原因是 handler
运行在独立 mixin 类上，`@Shadow` 静态字段只是 mixin 类里未初始化的空副本，直接派发会在运行期
NPE/写错对象（第 53 轮注释所指的 `GiveGiftToHeroMixin.makeMutable` 场景）。本轮同时实现：

1. **扫描/变换放行 `TAIL <clinit>`**（构造器 `<init>` 仍拒绝）；
2. **共享 mixin loader 加载期重定向静态 `@Shadow` 字段引用**：把 mixin 类字节码里所有
   `GETSTATIC/PUTSTATIC <mixin>.<staticShadowField>` 的 owner 改为目标类，使 handler 读写的
   是目标类的真实静态字段，而不是 mixin 类上的空副本。

## 1. 实现
- **`MixinScanner`**：`@At("TAIL")` 仅对显式 `<init>` 继续抛
  `UnsupportedMixinFeatureException("@At(\"TAIL\") on <init>")`；`<clinit>` 放行（此前是
  `<clinit>`/`<init>` 一并拒绝）。`TAIL` 的 target/ordinal 限制不变。
- **`MixinTransformer.applyTail`**：仅跳过 `<init>` 匹配；`<clinit>` 作为普通静态 void 方法
  取最后一个 `xRETURN`（`RETURN`）注入 hook，`InjectShape` 仍校验 handler 形参（`(CallbackInfo)`、
  目标实参前缀 + CI 等，CIR 对 void `<clinit>` 拒绝），`cancellable` 在 TAIL 处按原语义处理。
- **`MixinRegistry` / `ShadowAwareMixinLoader`**：
  - `finishHandlers` 构建 `staticShadowTargets`（mixin internal → 唯一 target internal）与
    `staticShadowFields`（mixin 声明的 `ACC_STATIC` `@Shadow` 字段名集合）；仅处理
    **单目标** 混入（多目标混入无法确定唯一定位，保持旧行为）。
  - `ShadowAwareMixinLoader.findClass` 在定义 mixin 类前，若该类在表中则用 `findResource`
    读取原始 class 字节，经 `rewriteStaticShadowFieldRefs` 用 ASM `ClassNode` 遍历所有方法，
    把 `GETSTATIC/PUTSTATIC` 且 `owner == mixinInternal`、`name ∈ staticShadowFields` 的
    `FieldInsnNode.owner` 改成目标类；保留原 `StackMapTable`（`ClassWriter(0)`，栈类型不变），
    未命中则原样返回；资源缺失时回落到原有 `super.findClass` + Fabric/Sponge stub 逻辑。
  - 目标静态字段在 shadow 树中被放宽为 public（如 `class_4243.field_18984`、
    `class_4243`/`class_1863`/`class_5135` 均为 `public static`），因此 handler 可直接读/写；
    目标类 `<clinit>` 执行时目标类处于初始化中（同线程可重入 PUTSTATIC 自身静态字段）。
- **自测**（`MixinSelfTest` 新增 1 项，总计 **88 PASS**）：shadow `Level` 增加
  `static { System.out.println("[shadow] Level.<clinit> body"); }`；`MixinLevel` 增加
  `@Inject(method = "<clinit>", at = @At("TAIL"))` handler（设置系统属性并打印）；在
  `levelClass.getDeclaredConstructor().newInstance()` 触发初始化后断言属性已置位
  （`TAIL <clinit> handler fired during target class initialization`），确认 handler 在
  `<clinit>` 尾部、目标类初始化完成前执行。其余 87 项断言不回归。

## 2. 屏幕实测（`large` 19 roots，`--require-roots`）
| 指标 | r72 | r73 | 变化 |
| --- | --- | --- | --- |
| `applied` 行 | 641 | **649** | +8 |
| `skipped` 行 | 277 | **269** | -8 |
| `targets` | 376 | **379** | +3 |
| `handlers` | 358 | **371** | +13 |
| `inject skipped` | 113 | 120 | +7 |
| `mrv skipped` | 21 | 21 | 0 |

r73：`large 19 32 0 659`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`。
8 个此前整条跳过的混入全部进入应用（0 个新跳过）：
- **4 个真正生效的 `<clinit>` TAIL / 新 hook**：
  1. farmersdelight `RecipeManagerMixin` → `class_1863`（真实 Java 类含 `<clinit>`）：
     `@Inject(method="<clinit>", at=TAIL)` 应用；同时 `@Accessor/@Invoker` 应用；
  2. Fabric `GiveGiftToHeroMixin` → `class_4243`（真实 Java 类含 `<clinit>`）：TAIL handler
     经静态字段重定向把 `field_18984`（礼物表）改写为可变 Map；
  3. Fabric `DefaultAttributesMixin` → `class_5135`（真实 Java 类含 `<clinit>`）：r72 时混入
     已应用但注入点被跳过；r73 起 TAIL `<clinit>` 注入应用（`inject skipped` 中该行消失），
     对 `field_23730`（默认属性表）生效；
  4. fish `MixinWoodType` → `class_4719`（`ShadowBase` 生成类但**带** `<clinit>`）：TAIL
     注入应用（`@Shadow` 字段重定向）；
- **2 个部分生效**：Fabric `TheEndBiomeSourceMixin` → `class_2169`（真实 Java 类，继承
  `class_1966`）：5 个 `@Inject` 中 2 个应用、3 个跳过（1 个 `<init>` 构造器注入未实现 +
  2 个 `injection point not found`，含 1 个 TAIL `<clinit>`/lookup 点不可达）。
- **4 个空应用（注入点不可达）**：
  - fish `MixinItemStackComponentizationFix` → `class_9267`；
  - fish `MixinDecoratedPotPatterns` → `class_8173`（2 个 `@Inject` 都跳过）；
  - Fabric `BlocksMixin` → `class_2246`；
  - bigglobe `RegistryLoader_AddBigGlobeEntries` → `class_7655`；
  这四个目标都是 C++ 生成 shadow 类（`extends gen_nms.shadow.ShadowBase`）且**没有 Java
  `<clinit>` 方法**（静态字段由本地生成器/影子运行时初始化），因此 `@At("TAIL")` 在
  `<clinit>` 找不到注入点 → `inject skipped`（混入登记/应用但不改字节码）。`Space` 上方
  `MixinWoodType` 的 `class_4719` 同样是 `ShadowBase` 却有 `<clinit>`，故不能一概而论，
  取决于生成器是否为该类生成 Java 静态初始化块。
- 其余 11 个 `<init>` TAIL 混入仍按 §边界 拒绝（未在本轮放开构造器注入）。

## 3. 回归
### 3.1 heavy_join 全 13 目标（r73）
- **11 PASS + 2 既有缺口，无抖动**：big-globe 228.0 s、graveyard 155.0 s、fish 221.5 s、
  artifacts 119.7 s、friends-and-foes 120.9 s、farmers-delight 105.5 s、magic-vibe 103.5 s、
  decocraft 120.4 s、roadweaver 101.4 s、roguelikedungeons 101.0 s、prefab 103.0 s；
  cc-tweaked 103.9 s（`content.command_expectations_met` / `mod_commands_usable`）、
  streams-reflowing 102.2 s（`content.mod_blocks_visible` / `mod_blocks_recognized`）为
  round55 既有真实缺口，无新增、未恶化。
- 新 `<clinit>` hook 在以下路径实际执行且未抛异常：farmers-delight 的 RecipeManager 静态初始化
  （配方属性表）、Fabric 礼物表 `field_18984` 可变化、`DefaultAttributes` 属性表
  `field_23730`、fish WoodType `class_4719` 初始化，以及 `TheEndBiomeSource` 的已应用注入点；
  13 个世界进服/命令/存档/停服流程全部正常。

### 3.2 REL 全量（r73）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2`
  **66/66**；`command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** /
  nonop **32/32**；`harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe`
  **14/14**。

## 4. 边界与未覆盖（如实）
- **`<init>` TAIL 仍未实现**：其余 11 个 `<init>` TAIL 混入（fish `MixinBeeGrowCropGoal`/
  `MixinFoxEatBerriesGoal`、thermoo `LivingEntityAttributeMixin`、frostiful `DamageSourcesMixin`、
  Fabric `NoiseChunkMixin`/`RandomStateMixin`/`ReloadableServerResourcesMixin`/
  `ServerLevelMixin`/`LevelChunkMixin`/`MinecraftServerMixin`/`MultiPackResourceManagerMixin`）
  继续跳过。构造器尾部虽已初始化 `this`，但 handler 运行在独立 mixin 对象上，`@Shadow` 实例
  字段/`this` 目标状态无法对齐，且 v1 尚无 target-merged dispatch，故本轮明确不放开。
- **静态 `@Shadow` 字段重定向范围**：仅单目标混入；仅 `GETSTATIC/PUTSTATIC`；字段名取自
  `info.shadows()` 声明的静态字段（不含自身 `@Unique` 静态字段，它们保留在 mixin 类上）。
  多目标混入保持旧行为（读 mixin 空副本），本轮包内 9 个 `<clinit>` 样本均为单目标；静态
  `@Shadow` **方法**调用不重定向（本轮样本无此形态）；实例 `@Shadow` 字段仍不支持（抽象/接口
  混入由安全门控拒绝，具体混入依赖独立 mixin 对象的历史限制不变）。
- **`ShadowBase` 生成类无 `<clinit>`**：TAIL `<clinit>` 在这些目标上找不到注入点（4/8 新混入），
  与 dispatch 桩无原方法体同属生成策略边界；只有生成器保留 Java `<clinit>` 的类（如实库
  `RecipeManager`/`VillagerTrades`/`DefaultAttributes` 等真实 Java 类，或带 `<clinit>` 的
  `ShadowBase` 类）可注入。
- **handler 注册时序**：TAIL `<clinit>` 要求 handler 在目标类首次初始化前已由
  `finishHandlers` 注册。r73 screen 19/19 root-init + 失败 0 证明当前启动顺序满足（目标
  `<clinit>` 在 mod 初始化阶段之后才执行）；若未来某目标在 mixin 注册完成前被 `<clinit>`
  初始化，需要把 `finishHandlers` 前移或延迟 hook 派发，尚未做该加固。
- **未覆盖**：多目标混入静态字段、`<init>` TAIL、`<clinit>` 中 `@Shadow` 静态方法调用、
  `@At("FIELD")`/`@At("NEW")`、`@ModifyExpressionValue`/`@WrapOperation` 等 MixinExtras
  注入器仍不支持；本轮新应用的 4 个 `<clinit>` hook 的实际语义（配方属性表/礼物表/默认属性表/
  WoodType 重初始化）仅由 screen root-init + 13 目标 heavy + REL 回归覆盖，未逐条写世界内行为
  断言。
