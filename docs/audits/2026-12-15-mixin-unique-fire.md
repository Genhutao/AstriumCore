# `@Unique` + FireBlockMixin（fish-of-thieves / farmers-delight）· 2026-12-15

任务：第 3 轮追加（worldsim）；目标：实现 `@Unique`、非注解 mixin 方法/接口合并、handler 以 target 为 `this`、构造器注入与 `CallbackInfoReturnable`，解锁 fish-of-thieves / farmers-delight 的 `Not a hookable fire block`。
**状态：本轮未落盘实现（13:31 时间盒到点前评估：完整实现需 ~4 项字节码改造 + 跨 loader 桥接，8 分钟内无法可靠交付可编译版本，按 lead 指示停手、不留半成品；`build-java-rt` 保持 green（13:12 构建 EXIT=0，未改任何源文件）。** 本文记录本轮实测的字节码事实与**可落地的精确实现方案**（下一轮按此实现）。

## 1. 阻断事实（本轮重新实测）

- fish/farmers 当前同一阻断：`FlammableBlockRegistryImpl.getInstance(Block)`（Fabric API `fabric-content-registries-v0`）：
  ```
  if (!(block instanceof FireBlockHooks)) throw new RuntimeException("Not a hookable fire block: " + block);
  ```
  触发点：`FlammableBlockRegistry.getDefaultInstance()`（`RiceBaleBlock.<init>` 等）/ `FireBlockMixin.afterConstruct`。
- `FireBlockMixin`（Fabric API，`@Mixin(class_2358)` = FireBlock）当前整类被 skip（`@Unique private FlammableBlockRegistryImpl registry;`）。它实际需要 **5 项**语义（不只是 `@Unique` 放行）：
  1. `@Unique private FlammableBlockRegistryImpl registry;` → 字段并入 target（实例字段，`afterConstruct` 写、`getFabricBurnChance/SpreadChance` 读）。
  2. `@Shadow private int method_10190(BlockState)` / `method_10191(BlockState)` → 目标方法查找；`fabric_getVanillaEntry` 非注解公共方法合并进 target，方法体内 `this.method_10191(arg1)`/`this.method_10190(arg1)` 解析到 target 方法。
  3. 非注解方法 `public Entry fabric_getVanillaEntry(BlockState)` 合并进 target（`class_2358`）。
  4. `FireBlockMixin implements FireBlockHooks`：`instanceof FireBlockHooks` 必须成立，且 `FlammableBlockRegistryImpl.getEntryMap()` 对 `key` 做 `checkcast FireBlockHooks; invokeinterface FireBlockHooks.fabric_getVanillaEntry(BlockState)`。
  5. `@Inject(method="<init>(Lnet/minecraft/class_4970$class_2251;)V", at=@At("RETURN")) afterConstruct(Block.Properties, CallbackInfo)`：构造器注入（`class_2358` 的 `(class_4970$class_2251)` ctor 末尾调用，`this`=target），`this.registry = FlammableBlockRegistryImpl.getInstance((Block) this)`。
  6. `@Inject(method="method_10191(Lnet/minecraft/class_2680;)I", at=@At("HEAD")) getFabricBurnChance(BlockState, CallbackInfoReturnable)` / `method_10190` → `getFabricSpreadChance`：HEAD + `CallbackInfoReturnable.setReturnValue(Integer)`，命中后**立即返回**（不执行原方法体）。

## 2. 关键新发现：跨 classloader 的 `FireBlockHooks` 接口（纯 mixin 改造不够！）

- `class_2358`（shadow target）由 `ShadowClassLoader` 定义，其父链是 `app classloader`；`FireBlockHooks` 位于 Fabric API 模块 jar，由 `ModClassLoader`（`net.fabricmc.fabric.*` child-first）定义。**两个类对象不同源**：
  - 若 `MixinTransformer` 直接把 `FireBlockHooks` 写进 `class_2358.interfaces`，`ShadowClassLoader.defineClass` 解析接口时沿父链（app）找不到 → `NoClassDefFoundError`；
  - `ModClassLoader` 的 `instanceof FireBlockHooks` 检查的是 `ModClassLoader` 定义的那个 Class，shadow target 无法实现它。
- 因此 **仅改 MixinScanner/Info/Transformer/Dispatch/Registry/AccessorSupport 无法让 `instanceof FireBlockHooks` 成立**（需要 ShadowClassLoader parent 桥 或 mod/** 改动，均不在本轮允许写域）。本轮 13:19 已向 lead 报告该约束。
- **可行替代方案（全部落在允许写域，推荐下一轮采用）**——"FireBlock 桥"：
  - 利用既有接缝：`ModClassLoader.findClass` 在定义任何 mod/Fabric API 类前已调用 `AccessorSupport.rewriteClassBytes(bytes, internalName)`（task-188 起存在）。在 `AccessorSupport` 新增针对 `net/fabricmc/fabric/impl/content/registry/FlammableBlockRegistryImpl` 的定向改写：
    - `instanceof FireBlockHooks` → `instanceof net/minecraft/class_2358`；
    - `checkcast FireBlockHooks` → `checkcast net/minecraft/class_2358`；
    - `invokeinterface FireBlockHooks.fabric_getVanillaEntry(Lnet/minecraft/class_2680;)Lnet/fabricmc/fabric/api/registry/FlammableBlockRegistry$Entry;` → `invokevirtual net/minecraft/class_2358.fabric_getVanillaEntry(...)`（方法由 mixin 合并进 target 的 public 方法）。
  - `FlammableBlockRegistryImpl` 是真实 Fabric API 类（`net.fabricmc.fabric.*` child-first → ModClassLoader 定义）→ 改写必然生效；`FireBlockHooks` 本身不再需要被 shadow 侧解析。
  - 这样 target **不需要** implements `FireBlockHooks`；步骤 2–6（@Unique 字段、方法合并、handler target-this、ctor 注入、CallbackInfoReturnable）照常做即可让 `getInstance`/`getFabric`/`getEntryMap` 走真实合并方法。
  - 边界：`instanceof class_2358` 接受 FireBlock 及其子类（真实 Mixin 语义下只有挂了 FireBlockMixin 的类才实现 FireBlockHooks；本包仅 FireBlock 目标，等价）；其他模组若自行 `extends FireBlock` 也视为 hookable（与真实 Fabric 一致：FireBlockMixin 作用于 FireBlock 即对其子类生效）。

## 3. 下一轮实现清单（按文件，按依赖顺序）

1. **`MixinScanner`**
   - `SPONGE_UNIQUE = "Lorg/spongepowered/asm/mixin/Unique;"`；field visitor 放行 `@Unique` → `UniqueMember`（field, name, desc, access）；method visitor 放行 `@Unique`（同 `UniqueMember` method）。
   - class visitor 记录 `interfaces`（`visit(...)` 的 `String[] interfaces`）。
   - 对 sponge mixin 记录**非注解实例方法**（有 Code、非 `<init>`/`<clinit>`、非 `@Inject`/`@ModifyVariable`/`@Shadow`/`@Accessor`/`@Invoker` handler）为 `MergedMethod(name, desc, access, exceptions)`；`fabric_getVanillaEntry` 属于此类。
   - `@Inject` handler 校验扩展：允许「target 参数列表 + `CallbackInfoReturnable`」签名（如 `(Lnet/minecraft/class_2680;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V`）；允许 `method="<init>(...)V"` 的构造器注入（`at=RETURN`）。
   - `buildInject`：`at="RETURN"` 且 method 为 `<init>` 时标记 `constructor=true`。
2. **`MixinInfo`**：新增 `uniqueFields`、`uniqueMethods`、`mergedMethods`、`interfaces` 列表 + getter（保留旧构造器重载，selftest/旧调用不破）。
3. **`MixinTransformer`**
   - 合并：`classNode.fields` 追加 unique fields（`ACC_PUBLIC`，保留 desc；非 static 用 `this`）；`classNode.methods` 追加 merged methods（body 拷贝，`this` 类方法/字段引用 owner 从 mixin 内部名改写为 `classNode.name`；指令里对 `@Shadow` 方法 `method_10190/10191` 的调用已指向 target，owner 改写后即为 target 方法）。
   - `@Shadow` 校验的 target 方法查找扩展到目标类**超类链**（`method_10190/10191` 可能声明在 `class_4770 BaseFireBlock`，需确认生成树中声明位置）。
   - Handler target-this：`applyHead`/`applyReturn`/ctor 注入生成 `MixinDispatch.invoke(id, ci)` 时 `ci.target` 已是 target `this`；`MixinDispatch.invoke` 改为：先尝试 `target.getClass().getMethod(handlerName, handlerDesc)`（即合并进 target 的 handler / 或 mixin handler 的等价方法），命中则 `invoke(target, args)`；否则回退原 mixin 实例。**更简单且通用**：在 target 上生成「handler 跳板」——合并 mixin handler 方法（含 `@Inject` handler）到 target（改名防冲突，如 `__mixin$<handler>`），`MixinDispatch` 记录 `targetMethodName` 并对 target 实例反射调用；handler 内 `this.registry` 及 `this.method_10191(...)` 全部自然解析到 target。这样无需改 handler 字节码 owner（`getfield FireBlockMixin.registry` 需改写为 target 字段，或直接把 handler 拷贝进 target 后把 owner=mixin 的字段/方法引用改写为 target）。
   - 构造器注入（`method="<init>(...)V"`, `at=RETURN`）：在 `<init>` 所有 `RETURN` 前插入 `emitCallbackInfo`（`this`）+ `invoke(id, ci)`；`checkInjectable` 允许 `<init>`（仅 RETURN，且 handler 不含未初始化 this 的 putfield 到 mixin 自身——handler 合并进 target 后 `putfield target.registry` 合法）。
   - `CallbackInfoReturnable`（HEAD）：生成 `SpongeApiClassLoader` 的 `CallbackInfoReturnable`（已支持 `setReturnValue` 重载 + `hasReturnValue/getReturnValue`）→ 调用 `MixinDispatch.invokeReturnable(id, target, args)`（新建 runtime 方法，把 target 方法参数 + CIR 传给 handler；handler 为 target 上合并副本），若 `hasReturnValue` 则按返回类型（int/boolean/…）取回并直接 `*RETURN`；否则继续原方法体。`ci.target`=target。
4. **`MixinDispatch` / `MixinRegistry`**：handler 注册携带「target 方法名 + 是否合并到 target」；`invoke` 支持 target-this 反射；新增 `invokeReturnable`（`Object` 返回或 `CallbackInfoReturnable` 携带值）；`MixinRegistry.instantiate` 在 handler 全部合并到 target 时可不实例化 mixin（或保留实例回退）。
5. **`AccessorSupport`**：新增 FireBlock 桥（§2）——仅当 `internalName` 为 `net/fabricmc/fabric/impl/content/registry/FlammableBlockRegistryImpl` 时改写 3 类指令。

## 4. 验证计划（实现后）

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1        # 0 error
java -cp "java/rt/build/classes;$(cat tools/codegen/deps-cp.txt)" `
  -Dmixtest.work=build/tmp/mixtest-unique -Dmixtest.shadowDir=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named `
  com.mcchajian.rt.mixin.selftest.MixinSelfTest                                           # 25 PASS
PYTHONPATH=tools/server-bench SINGLE_SLUG=farmers-delight-refabricated python -B build/heavy-init/single_screen.py `
  build/fabric-intermediary/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe --pinned `
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
PYTHONPATH=tools/server-bench SINGLE_SLUG=fish-of-thieves python -B build/heavy-init/single_screen.py ...（同上）
# 回归抽样：magic-vibe-decorations / graveyard / repurposed-structures-fabric / prefab
```
验收：`Blocks.FIRE instanceof FireBlockHooks` 阻断消失（`FlammableBlockRegistry.getDefaultInstance()` 不再抛 `Not a hookable fire block`），farmers/fish 推进到下一层或 init；`MixinSelfTest` 25 PASS；既有 8 个 init 根不回退。

## 5. 本轮状态与边界

- **未改任何源文件**（`java/rt/src/**`、`tools/codegen/**` 均无本轮改动；`git status` 中混音/生成器改动仍为前几轮已提交/在盘内容）；`build-java-rt.ps1` 13:12 构建 **0 error**；未重建树、未跑全量 strict（沿用 round6b `screen-btd4hqrh`：`initialized=73 failed=22 mixin-targets=193`，根 8/19）。
- 本轮重新确认的事实：`FireBlockMixin` 字节码（6 项语义，§1）、`FlammableBlockRegistryImpl` 的 `instanceof FireBlockHooks`/`checkcast`/`invokeinterface` 三处（§2）、跨 loader 约束与 `AccessorSupport` 桥可行性。
- 时间盒说明：13:19 接 lead 指令、13:22 报告入口/约束、13:23 评估完整实现需 ~4 项字节码改造 + 桥接 + 重建/测试，按 lead「10 分钟内无法交付可编译版本即停手、不留半成品」要求停止编码，改为落盘本文供下一轮直接实现。
