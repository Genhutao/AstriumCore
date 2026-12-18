# 第 53 轮（B4-1）审计：Mixin 引擎支持 `@At("TAIL")`（普通方法，仅最后一个 xRETURN）

日期：2026-12-19
基线：`65a0e78`（B3-6 模组楼梯形状）。B4 缺口清单：Mixin 能力扩展（`@At("TAIL")` =
每个重型包约 19–27 条跳过）。本轮在既有 `@Inject(@At("HEAD"|"RETURN"))` 字节码引擎上
补齐 `@At("TAIL")`，并实测了 `<clinit>` TAIL 的真实语义边界。

## 1. 实现
- **`MixinScanner.parseAt`**：`@Inject` 允许 `HEAD`/`RETURN`/`TAIL`（`@ModifyVariable` 仍只
  允许 `HEAD`）。
- **`MixinTransformer`**：
  - 派发：`HEAD` → `applyHead`；`TAIL` → 新增 `applyTail`；其余 → `applyReturn`；
  - `applyTail`：仅对目标方法**最后一个** `xRETURN`（`IRETURN..RETURN`）插入与 RETURN 相同的
    hook（CallbackInfo + `MixinDispatch.invoke`）；早期 return 不触发（与 `RETURN` 每个 return
    都注入不同）。`cancellable=true` 时 cancel 跳到 return 前标签，直接返回已计算值；hook 仍
    经 `returnHooks/returnLabels` 合并，支持同方法多 TAIL/RETURN hook 共存。
  - `require/expect` 语义沿用：找不到注入点（无 return / 目标不存在）按 `require` 失败或
    tolerant 跳过。
- **`MixinSelfTest`（Case 2 合成 shadow/mixin）新增 4 项 TAIL 断言**：
  - shadow `Level.tailOnly(int)`：`value < 0` 提前 `return -1`，否则打印 body 并 `return value*2`；
  - `@Inject(method="tailOnly", desc="(I)I", at=@At("TAIL"))`：正常返回（3）时 handler 在 body
    之后运行且结果仍为 6；提前返回（-1）时 handler **不**运行（证明 TAIL ≠ RETURN）。

## 2. 关键发现：`<clinit>`/`<init>` 的 TAIL 不能在当前引擎直接启用（已如实拒绝）
原型阶段（未限制 `<clinit>`）曾让 `large` 包 `initialized=95→94 failed=1`：
- 3 个 Fabric/big-globe mixin 的 `@Inject(method="<clinit>", at=@At("TAIL"))` 从"扫描期跳过"
  变为"可应用"；其中 `net.fabricmc.fabric.mixin.content.registry.GiveGiftToHeroMixin<clinit>`
  的静态 handler `makeMutable(CallbackInfo)` 读取 `@Shadow static Map GIFTS`（`class_4243.field_18984`）。
- 根因：本引擎把 handler 留在**独立 mixin 类**经 `MixinDispatch` 派发（`MixinRegistry` 对
  mixin 类 `Class.forName` 后取 `Method` 注册），mixin 类自己的 `@Shadow` 静态字段副本为
  `null`（真实数据在目标 `class_4243` 的 `<clinit>`/ShadowMemory 中）；真实 Mixin 会把
  handler 合并进目标类后执行，因此读到目标字段。原型运行中该 handler 在
  `friendsandfoes.onInitialize()` 期间 NPE：`HashMap.putMapEntries ... "m" is null`。
- 另两个 `<clinit>` TAIL：`BlocksMixin.initShapeCache`、`RegistryLoader_AddBigGlobeEntries`——
  shadow 树里并非每个目标类都有 `<clinit>`（如 `class_7655` 无），注入点定位也会失败。
- **处理**：`MixinScanner` 在扫描期对 `method` 为 `<clinit>`/`<init>` 的 `TAIL` 明确抛
  `UnsupportedMixinFeatureException`（整条 mixin 跳过，保持原行为，不半应用）；`applyTail`
  对通配符匹配到的 `<clinit>/<init>` 也跳过。要真正支持需"把 handler 合并进目标类 + 按目标类
  解析 handler"（与 `@Overwrite` 的 `mergeUniqueMembers` 同路），列入后续。

## 3. 实测
- **`MixinSelfTest`**（Case 1/2，合成 shadow/mixin）：`TAIL hook invoked on normal return`、
  `TAIL ran after body`、`value unchanged (6)`、`TAIL skipped on early return` 全 PASS；Case 3
  （真实 shadow 源 `tools/codegen/gen-nms/build/tmp/compile-real`）在本 worktree 不存在，仍
  报既有 harness error（与 TAIL 无关；真实类路径由 `screen_heavy`/heavy_join 覆盖）。
- **严格屏幕（`large`，19 roots，`--require-roots`）**：
  `large 19 32 0 575`、**root-init 19/19**、`loaded=95 initialized=95 failed=0`、
  `mixin-targets=255`（基线 254 → **+1**：`net.fabricmc.fabric.mixin.itemgroup.CreativeModeTabsMixin`
  的普通方法 TAIL 首次真实应用）；峰值 575 MiB；19 个根全过（`--require-roots`）。
- 其余 TAIL mixin 仍按既有边界跳过（`CallbackInfoReturnable`/handler 带参/at.target/
  `<clinit>` TAIL 等），无新增失败；`FabricApiClassLoader.java` 未纳入本轮提交。

## 4. 边界与未覆盖（如实）
- **仅普通方法 TAIL**：`<clinit>`/`<init>` TAIL 扫描期明确拒绝（原因见 §2）；将来需
  target-merged handler 派发。
- **`@Shadow` 字段直读限制（既有引擎级）**：独立 mixin 类 handler 若直接读写目标 `@Shadow`
  字段，会命中 mixin 类自己的副本（实例字段经 mixin 实例？/静态字段 null）。本轮仅让普通
  方法 TAIL 生效；带 `@Shadow` 字段访问的 TAIL handler 仍可能在运行期出错（当前包里唯一新
  应用的 `CreativeModeTabsMixin` 未触发）。修复方向：handler 级 shadow 字段重定向或合并进
  目标类后派发。
- **其它注入点/签名**：`@At("INVOKE"/"FIELD"/"STORE"/"LOAD"/"JUMP")`、`@At.target`、
  `@Redirect`、`@ModifyArg`、`@ModifyConstant`、`@Inject.at.ordinal/shift`、多目标 method 数组、
  `locals` 捕获、`CallbackInfoReturnable`、带目标参数/非 void 的 handler 签名仍未实现（扫描期
  明确报错，不静默）；`@ModifyVariable` 仍仅 `HEAD` + 显式 `index`。
- **`TAIL` 与多个 return**：仅最后一个 `xRETURN`；若编译器把提前 return 布局在末尾（罕见），
  行为随字节码顺序；异常路径不触发。
- **`TAIL` 的性能**：仅方法返回前一次 `MixinDispatch.invoke`（与 RETURN 相同），无额外扫描
  （变换期一次线性找最后一个 return）。
