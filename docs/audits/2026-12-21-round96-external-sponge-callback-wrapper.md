# 第 96 轮（B4-39）：外部 mod helper 的 Sponge 回调包装（CreeperEntityMixin 解锁）

基线：`1c9a2e5`（B4-38；`screen-vwf76c0z`：interface-woven 170 / interface skipped 0 /
applied 874 / abstract/interface 4 / direct unavailable 1 / targets 467 / RSS 656）。

本轮清掉 graveyard `CreeperEntityMixin` 的 abstract/interface 跳过：**abstract/interface 4→3、
applied 874→875、mixin-targets 467→468、RSS 650 MiB**；interface-woven 170/0、direct
unavailable 1、VerifyError 2、inject skipped 241 保持；19/19 root init、95/95 初始化。

## 1. 根因

- `com.lion.graveyard.mixin.CreeperEntityMixin`（abstract mixin，目标 `class_1548` Creeper）唯一
  handler `explode(CallbackInfo)` 字节码：
  ```
  aload_0; checkcast class_1548; aload_1;
  invokestatic com/lion/graveyard/util/CreeperExplosionAccessor.explode:
      (Lnet/minecraft/class_1548;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V
  ```
  逻辑：若 `this instanceof SkeletonCreeper` 且服务端世界 → 调 `SkeletonCreeper.explode()` 并
  `ci.cancel()`。
- `checkThisUsage` 因 `this` 强转到目标类型 `class_1548` 判为需 target-merged → `direct-only`；
  但 `copyBlockReason` 外部调用检查 `containsSpongeType(call.desc)` 拒绝
  `CreeperExplosionAccessor.explode` → handler 非 direct-eligible → 整个 mixin 被跳过。
- 运行时已有 `SpongeApiClassLoader` 动态生成 `org.spongepowered...CallbackInfo` /
  `CallbackInfoReturnable`（`(自研 CallbackInfo)` 构造 + delegate 委托），但：
  1. 生成 CIR 的 `setReturnValue/getReturnValue` 只读写自己的字段，外部 helper 改写后不会回到
     自研 CIR；
  2. `ShadowClassLoader.loadClass` 把 `org.spongepowered.*` 视为平台类交宿主父加载器，目标类
     若引用 Sponge 回调类会解析失败；而 `ModClassLoader` 又会用回退字节自己定义一份，造成
     目标类与 mod helper 的 Sponge 类身份不一致。

## 2. 实现

### 2.1 外部调用可包装判定 + 调用点 Sponge 包装（`DirectInjectSupport`）

- 新增 `externalCallWrappableCallback(desc)`：仅当描述符中 Sponge 类型只含
  `CallbackInfo`/`CallbackInfoReturnable`、**最后一个参数**是其中之一、无回调数组/其它 Sponge
  类型时返回 true；
- `copyBlockReason` 外部调用分支对上述可包装描述符放行（其它 Sponge 仍拒绝）；
- `rewriteMethod` 外部调用分支新增 `wrapExternalSpongeCallback`：
  - 在当前 handler（已改写描述符）中定位最后一个参数为自研 `CallbackInfo`/`CIR` 的局部槽；
  - 要求外部调用前一条有效指令为该槽的 `ALOAD`（标准 helper 末参模式）；
  - 将其替换为：
    ```
    NEW org/spongepowered/.../CallbackInfo(Returnable)
    DUP
    ALOAD <callbackSlot>                // 自研 CI/CIR
    INVOKESPECIAL <wrapper>.<init>(Lcom/mcchajian/rt/mixin/CallbackInfo;)V
    ```
  - 外部 helper 调用本身及签名不变；wrapper 的 `cancel/isCancelled` 由 Sponge CI 基类委托回
    自研 CI（外部 helper 的 `ci.cancel()` 会置自研 CI 取消位，hook 随即可见并提前返回）。

### 2.2 Sponge CIR 纯委托生成（`SpongeApiClassLoader`）

- 重新整理 `callbackInfo(internal, returnable)`：
  - `CallbackInfo` 基类保持：`delegate` 字段 + `(自研 CI)` 构造 + `cancel/isCancelled/
    getTarget/getMethodName/getMethodDesc` 委托；
  - `CallbackInfoReturnable`：`delegateCIR`（自研 CIR）字段，构造先调基类
    `(自研 CI)` 再 `checkcast 自研 CIR` 存入；`setReturnValue` 9 个重载、`getReturnValue`、
    类型化 `getReturnValueZ/B/C/S/I/J/F/D`、`isReturned` 全部直接 `invokevirtual 自研 CIR`；
  - 保留 `returnValue`/`hasReturnValue` 字段供 `MixinDispatch` 反射读取（委托模式字段保持
    默认值，`MixinDispatch` 不会覆盖已写入自研 CIR 的值）；
  - 全程无分支/跳转（适配 `COMPUTE_MAXS` 不生成 stackmap frame）。
- 过程中修复两处实现错误：
  1. 首次误把 `delegateCIR` 分支写进 **CI 基类** 的 `else` 分支 → `VerifyError: Expecting a
     stackmap frame at branch target 24`（`CallbackInfo.<init>`）；改为纯委托、无分支；
  2. CIR getter 误用读继承私有字段 `delegate` 的通用 `delegate*` 辅助 → `IllegalAccessError:
     CallbackInfoReturnable tried to access private CallbackInfo.delegate`（graveyard 根
     `EntityTypeBuilderMixin.applyChildBuilders` 触发）；新增 `cirDelegate*` 统一读
     `delegateCIR`。

### 2.3 Sponge 回调类身份统一（`ShadowClassLoader.loadClass`）

- 在平台类委派前，对
  `org.spongepowered.asm.mixin.injection.callback.CallbackInfo` /
  `CallbackInfoReturnable` 优先 `Class.forName(name, false, modLoader)`：由已绑定的
  `ModClassLoader` 用 `SpongeApiSupport` 生成/定义唯一一份 Sponge 回调类；Shadow 目标类里的
  `NEW Sponge...` 包装与 mod helper 解析到同一 Class 身份。

## 3. 验证

### 3.1 自测

- `build/tmp/lead17/mixinself-r96f.log`：**PASS 153 / FAIL 0**。

### 3.2 graveyard 单根（`--only the-graveyard-fabric`）

- `screen-wojndzcc`：`the-graveyard-fabric 1 4 0 289`；`loaded=40 initialized=40 failed=0
  jar-errors=0 mixin-targets=210`；`strict root-init=1/1`；
- `CreeperEntityMixin -> [class_1548] (1 @Inject ...)`，`transform class_1548 <-
  CreeperEntityMixin(inject=1)`；`direct dispatch unavailable` 0 条；
- `class_1548` 转储（`dump-r96d-graveyard`）：
  - 目标类新增 `public void mcchajian$direct$a26da3ba(CallbackInfo)`；
  - handler 字节码：`aload_0; checkcast class_1548`（astore）→ `new org/spongepowered/
    asm/mixin/injection/callback/CallbackInfo; dup; aload_1; invokespecial <init>(自研 CI)`;
    `invokestatic CreeperExplosionAccessor.explode(class_1548, Sponge CI)` → return；
  - 注入点 HEAD 调 `mcchajian$direct$a26da3ba` 后按自研 `CallbackInfo.isCancelled()` 决定
    是否提前返回。

### 3.3 全量屏幕（`screen-rdnr6ia9/large/screen.log`）

- 摘要：`large 19 32 0 650`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=468`；`strict root-init=19/19`；RSS **650 MiB**；
- 与 r95（`screen-vwf76c0z`）对比：
  - **abstract/interface 4 → 3**（移除 graveyard CreeperEntityMixin）；
  - **applied（注册行）874 → 875**；mixin-targets 467 → 468；无新增 skipped 行、lost=0；
  - interface-woven 170/0、VerifyError 2、direct unavailable 1（fish `MixinV3439`）、
    inject skipped 241、modifyArg skipped 34、modifyReturnValue skipped 24、spec 45、
    handler 0、shadow 2 全部不变；
  - 剩余 abstract/interface 3：ChunkHolder `decreaseLevel`、MappedRegistry `set`、
    CarvedPumpkin `getTuffGolemDispenserPattern/customOnBlockAdded`（均为自有静态字段 +
    自有实例字段导致 `<clinit>` 不复制的既有门控）；
  - 其它 mixin 未因 Sponge 包装改动出现新的跳过/VerifyError。

### 3.4 真实进服（13 根，`join-r96-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（失败集与 r93/r95 一致：cc-tweaked
  `content.command_expectations_met`/`content.mod_commands_usable`、streams-reflowing
  `content.mod_blocks_visible`/`content.mod_blocks_recognized`）；本次无 cc spectate 抖动；
- 时长全部正常：big-globe 241.9 s、graveyard 167.2 s、fish 225.7 s、artifacts 122.1 s、
  friends 122.1 s、farmers 109.1 s、magic-vibe 107.6 s、decocraft 125.1 s、roadweaver 102.4 s、
  roguelike 101.1 s、prefab 105.4 s、cc 108.1 s、streams 105.7 s；
- graveyard 根真实进服中 `CreeperEntityMixin` 直接 handler/Sponge 包装链路生效，无新增异常；
- 13 个 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|
  mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError|IllegalAccessError`）：**0 运行期命中**（仅既有 `modifyArg skipped`
  说明行）；streams 根仍只有既有 `bootstrap deferred [6]`。

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

- 首次顺序跑（02:44–02:51）遭遇**环境/启动瞬时失败**：`CommandExecutionSelfTest` 504/504、
  `crafting` 15/15 通过；随后 `container` 在 GUI 阶段 `join failed: None`、`command` 宿主
  `host_exit=1`（登录被拒 `服务器正在启动，请稍后重试`）、`funcop/funcnonop/mob` 未到 PLAY、
  `harvest` 42/44、`dimension` 13/14（`portal_ignited_from_obsidian_frame`）；
- 立即单独重跑（`build/rel-r96b/`，`build/tmp/lead17/rel-r96b-*.log`）全部恢复：
  `command_probe` **466/466**、`container_round2_probe` **66/66 PASS**、
  `functional_probe op` **41/41**、`nonop` **32/32**、`harvest_probe` **44/44 PASS**、
  `mob_probe` **14/14**、`dimension_probe` **14/14 PASS**；与首次通过的 cmdself/crafting 合并
  为 **9 项全绿**。首次失败归因于宿主启动/世界 attach 阶段瞬时资源竞争（同一二进制/类路径
  立即重跑即通过，无代码变化），非本轮改动引入的功能回归；日志保留以示如实。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（4339 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS**（重跑） |
| `command_probe.py` | **466/466 PASS**，`host_exit=0`（重跑） |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true`（重跑） |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true`（重跑） |
| `harvest_probe.py` | **44/44 PASS**（重跑） |
| `mob_probe.py` | **14/14**（重跑） |
| `dimension_probe.py` | **14/14 PASS**（重跑） |

## 4. 残余边界（如实）

- Creeper 挂钩已真实进入 `class_1548` 并具备 `SkeletonCreeper.explode` 行为路径；探针未主动
  构造/引爆 `SkeletonCreeper`，运行期行为以字节码转储为证，需后续实体行为探针实际触发。
- 剩余 abstract/interface 3 仍受 `staticInitAllowed`（自有实例字段 + 自有静态字段存在时不复制
  `<clinit>`）约束；ChunkHolder/MappedRegistry 的实例字段依赖混入构造器/`init` 初始化，不能
  只放宽门控。
- fish `MixinV3439` direct unavailable：`register(Map,String,Supplier)` 属外部 DFU
  `com.mojang.datafixers.schemas.Schema`（`NamespacedSchema` 真实父类），shadow 压平丢失外部
  父链。
- VerifyError 2（fish `MixinDataFixers`、cc `DataFixersMixin`）、fish MixinVillager 4 点、
  45 条按规格跳过；重模组世界层/配方/交易驱动、ARM64/长稳。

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
