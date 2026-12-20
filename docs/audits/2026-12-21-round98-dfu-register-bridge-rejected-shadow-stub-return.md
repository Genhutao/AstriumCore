# 第 98 轮（B4-41）：DFU `Schema.register` 桥接尝试与 shadow stub 语义边界（无代码改动，负结果归档）

基线代码：`b6af8a9`（B4-40；`screen-xjr3g0_q`：interface-woven 170 / interface skipped 0 /
applied 876 / abstract-interface 2 / direct unavailable 1 / VerifyError 2 / targets 469 /
RSS 663）。

本轮目标：清掉最后 1 条 direct unavailable——fish
`MixinV3439.fishofthieves$registerBlockEntities`。尝试了 `Schema.register` 宿主桥接，
**机械上让 handler 复制成功，但真实注入点不存在（目标方法是 shadow can-not-dispatch
ATHROW stub），无法实现真实语义；补丁已完整回退**（`git checkout --
DirectInjectSupport.java`），代码树回到 `b6af8a9`，重建后 selftest **PASS 153 / FAIL 0**。
本轮不提交功能代码，只归档负结果与更深层阻塞，避免以伪造返回值冒充兼容。

## 1. 尝试内容

- 调试证据（B4-38 轮）：fish `MixinV3439` handler direct-only；prepare 抛
  `direct-dispatch unresolved method register(Ljava/util/Map;Ljava/lang/String;Ljava/util/function/Supplier;)V`。
  真实 `V3439`(`class_10575`) → `NamespacedSchema`(`class_1220`) → 宿主 DFU
  `com.mojang.datafixers.schemas.Schema`；shadow `class_1220` 被压平为 `extends ShadowBase`，
  外部父类与 `register` 方法均丢失。
- 桥接实现：`rewriteMethod` 对未解析的自有调用
  `register(Map,String,Supplier)V` 改写为 `target` 上的私有静态桥接方法（receiver 作为首参），
  方法体执行 `map.put(name, supplier)`（DFU `Schema.register` 语义），`invokevirtual` →
  `invokestatic`，从而让 `DirectInjectSupport.prepare` 完成 handler 复制。
- 结果（fish 单根 `screen-q6ddderj`）：
  - fish 根 49/49 初始化、1/1 root init、smoke 正常；
  - `MixinV3439` 不再报 direct unavailable；但紧接着报：
    `@ModifyReturnValue injection point not found: ... matched 0 return(s) in
    net/minecraft/class_10575, require=1`；
  - `direct unavailable` 1→0 只是被新的 `modifyReturnValue skipped` 取代，**没有产生任何真实
    handler 生效**，因此回退。

## 2. 根因：shadow 目标方法是 can-not-dispatch stub，无返回值可改

转储 `dump-r98-fish/net/minecraft/class_10575.class`：

```
public java.util.Map registerBlockEntities(com.mojang.datafixers.schemas.Schema);
  Code:
    0: ldc  (dispatch id)
    2: ldc  "net/minecraft/util/datafix/schemas/V3439#registerBlockEntities:(...)Ljava/util/Map;"
    4: ldc  "reference parameter type com.mojang.datafixers.schemas.Schema is not a concrete
             generated shadow class (only shadow objects with shadow storage can cross ...)"
    6: invokestatic gen_nms/shadow/ShadowDispatch.cannotDispatch
    9: athrow
```

- 目标方法形参类型 `com.mojang.datafixers.schemas.Schema` 是**外部非 shadow 类型**，shadow
  生成器无法把真实方法体/调用派发到 native 语义，只能生成 `cannotDispatch` + `ATHROW` 的
  canonical stub；
- `@ModifyReturnValue(at=RETURN)` 需要目标方法存在 `xRETURN` 才能捕获/改写返回值；stub 只有
  `athrow` → 0 个注入点，真实 Mixin 所依赖的“真实方法返回值”在本运行时根本不存在；
- 若强行在 HEAD 合成空 Map 调 handler 并提前返回，会丢失原版 `registerBlockEntities` 的
  全部注册（只留 fish 条目），属于伪造语义，已明确拒绝。

## 3. 连带核查的其它“未支持特性”机会（均无真实落点）

对 `screen-xjr3g0_q` 中按规格跳过的特性做了分类与目标字节码抽查：

| 未支持特性 | specs | 代表混入 | 目标方法现实 |
| --- | --- | --- | --- |
| `@At("INVOKE_ASSIGN")` | 9 | Fabric trapdoor/pathfinding/hopper/loot、CCA ticker 等 | 目标多为 shadow dispatch stub，无真实 `invoke` 指令可匹配 |
| `@Inject.locals` | 7 | farmersdelight cutting board、architectury block/bucket/game-mode、artifacts tooltip、bigglobe spawner | 同上；且局部量捕获依赖真实方法体 |
| `@At("STORE")` / `@At("LOAD")` | 5 / 4 | friends&foes patrol/villager、bucket sound、crop growth、critters water flag | 目标方法为 dispatch stub，无对应局部变量存取序列 |
| `@At("NEW")` | 5 | fabric PlayerList、IdDispatchCodec、GameTestServer、datagen Main、fish dropInvalidSign | 目标方法为 stub 或未加载入口；无 NEW 点/不可达 |
| `@At("JUMP")` | 3 | fish BeeGrowCropGoal（目标类缺失）、artifacts LivingEntitiesMixin | Bee 目标类不在 shadow 树；artifact 目标方法无真实分支 |
| `@ModifyVariable @At("INVOKE")` | 4 | architectury commands、CCA scoreboard/chunk holder、bigglobe end portal | 目标方法 stub，无 INVOKE 点 |
| `@Redirect.at` | 2 | fabric RegistryPatchGenerator / DedicatedServerProperties | MC shadow 目标无对应真实指令 |
| `@ModifyArg @Share/LocalRef` | 2 | fabric ItemStackMixin 组件 tooltip | MixinExtras 局部捕获需真实方法体局部量 |

同时复核 fish `MixinVillager` 4 条 `@Inject` 注入点缺失（`method_19182`/`method_21723` 中调用
`method_8264` / `class_1914.method_19275`）：shadow 方法同样为 dispatch stub，不含这些
INVOKE 指令，非注入器匹配逻辑可单独修复。

## 4. VerifyError 2 的同类根因（fish `MixinDataFixers`、cc `DataFixersMixin`）

- fish `MixinDataFixers`：`addFixers` 中把 `new class_4744(...)` / `new class_8221(...)` 传给
  `DataFixerBuilder.addFixer(com.mojang.datafixers.DataFix)`；`class_8877`（NamedEntityWriteReadFix）
  与 `class_8221` 真实应继承宿主 DFU `DataFix`，shadow 压平为 `class_8877 extends ShadowBase`
  → verifier 报 `class_8221 is not assignable to com.mojang.datafixers.DataFix`。
- cc `DataFixersMixin`：同类 `Schema` 外部父类压平（`addTurtleOwnerFix` 等）；且其
  `@ModifyArg` 规格亦受注入器/目标 stub 限制。
- 这不是 handler 复制/回调适配层可修复的问题；需要生成器恢复外部父类/为含外部类型参数的
  shadow 方法建立真实派发，或接受该类混入保持跳过。

## 5. 当前真实状态与下一步

- 代码 HEAD 仍为 `b6af8a9`（B4-40）；本轮无代码/行为变化；重建 + selftest 153/0 通过。
- 现有最佳全量证据：`screen-xjr3g0_q`（19/19、95/95、interface 170/0、abstract 2、
  direct unavailable 1、VerifyError 2、targets 469、RSS 663）；heavy `join-r97-final.log`
  （13/13 JOIN_OK，decocraft 重跑后 11/13 干净）与 `rel-r97` 9 项全绿。
- 后续真正可推进的方向（按可行性）：
  1. **shadow 外部父类/外部参数方法建模**（`Schema`、`DataFix` 及 `com.mojang.datafixers.*`
     参数类型）：可同时解锁 fish `MixinV3439`、fish `MixinDataFixers`、cc `DataFixersMixin`，
     属生成器/派发层工程，需设计与回归面较大；
  2. **混入构造器初始化合并**：把混入构造器对自有实例字段的写入合并进目标构造器（或为
     `MappedRegistryMixin.aliases`、`ChunkHolderMixin.fabric_currentEventLevelType` 提供等价
     惰性/默认初始化），解锁剩余 abstract 2；
  3. 真实实体行为探针：为已生效的 Creeper/CarvedPumpkin 等直接 handler 增加可触发的世界行为
     测试（当前仅字节码转储/初始化证据）；
  4. 宿主启动抖动的测试侧稳健性：heavy decocraft、REL 首次启动瞬时失败已记录（单跑通过），
     可在探针侧加启动等待/重试以减少环境噪声，但需与真实运行时回归区分。
