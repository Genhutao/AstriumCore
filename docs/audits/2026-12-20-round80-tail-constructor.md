# 第 80 轮（B4-24）：`@Inject @At("TAIL")` 构造器注入

基线：`3254350`（B4-23，MixinExtras `@Local`/隐式实参捕获）。本轮目标：解除 `@At("TAIL")` on
`<init>` 的整类跳过，让模组在目标构造器完成后（super()/this() 已执行、实例字段已初始化）执行
初始化回调；静态 handler 与使用目标 `this` 的实例 handler 均按真实 Mixin TAIL 语义落地，目标
static/更早构造器注入点仍明确拒绝。

## 1. 审计发现（r79 全量屏幕基线）

`build/heavy-pack/screen-u2vjm51_/large/screen.log`（applied 732+9、skipped 177）中，有 **11 个
混入**仅因 `@At("TAIL") on <init>` 被整体跳过：

- `net.fabricmc.fabric.mixin.event.lifecycle.ReloadableServerResourcesMixin`（服务端资源重载事件
  初始化，2 `@Inject`）；
- `net.fabricmc.fabric.mixin.resource.MinecraftServerMixin`（服务端资源配置/重载，1 `@Inject`）；
- `net.fabricmc.fabric.mixin.resource.MultiPackResourceManagerMixin`（资源包管理，1 `@Inject`）；
- `net.fabricmc.fabric.mixin.attachment.LevelChunkMixin`、`attachment.ServerLevelMixin`
  （data-attachment 区块/世界附加数据初始化）；
- `net.fabricmc.fabric.mixin.biome.NoiseChunkMixin`、`biome.RandomStateMixin`（生物群系噪声/随机
  状态初始化）；
- `com.github.thedeathlycow.thermoo.mixin.common.LivingEntityAttributeMixin`（体温系统生物属性）；
- `com.github.thedeathlycow.frostiful.mixins.entity.DamageSourcesMixin`（霜冻伤害源）；
- `com.stevekung.fishofthieves.mixin.animal.MixinBee$MixinBeeGrowCropGoal`、
  `...entity.MixinFox$MixinFoxEatBerriesGoal`（鱼/狐狸 AI 内部 Goal 构造器）。

这些构造器在 `super()`/`this()` 完成后才执行目标字段初始化，TAIL 注入此时 `this` 已完全可用；
此前一律按「未初始化 this」拒绝，导致服务器资源/生命周期/世界附件等初始化路径缺失。

## 2. 实现

### 2.1 `MixinScanner`

- 放开 `@At("TAIL")` on `<init>`（不再抛 `UnsupportedMixinFeatureException`）；`<clinit>` TAIL
  自第 73 轮已支持。
- 构造器注入的其它 `@At`（HEAD/INVOKE/RETURN/…）仍维持原有拒绝语义，不误开未验证的
  super() 前字节码。

### 2.2 `MixinTransformer`

- `applyTail` 不再跳过 `<init>`；对构造器执行与普通方法相同的 TAIL 逻辑：选取方法最后一个
  `RETURN`（构造器在 super()/this() 之后的返回点）前插入 hook；`<init>` 的返回类型为 void。
- `checkInjectable` 增加 `allowCtor` 重载，仅 `TAIL` 传入 `true`；HEAD/INVOKE/RETURN 等仍由
  默认 `false` 拒绝构造器。
- 静态 handler：走原 holder/`emitCallbackInfo` 路径；构造器为非 static，`CallbackInfo` 的 target
  在 TAIL 处已是真实目标实例。
- 使用目标 `this` 的 direct-only 实例 handler（concrete no-arg 或 abstract/interface 安全门控
  标定）：由 B4-22 target-merged 直接复制进目标类，TAIL hook 生成 `ALOAD 0 + 目标实参/回调 →
  INVOKEVIRTUAL copiedHandler`；TAIL 在 super()/this() 之后，`ALOAD 0` 已初始化且通过 verifier。
  目标方法为 static 时仍拒绝 direct；更早构造器注入点对 direct 仍 tolerant skip。
- TAIL 目标实参前缀与 `CallbackInfo` 语义不变（构造器参数在 TAIL 仍位于原局部槽），支持
  `@Inject(method="<init>", desc=..., at=@At("TAIL"))` 的静态/实例 handler 及 helpers。

### 2.3 自测

- shadow `Level` 增加显式无参构造器与 `(String ctorTag, int ctorValue)` 构造器（字段
  `ctorTag`/`ctorValue = ctorValue + 1`），用于验证「构造器体执行 → TAIL hook 执行」顺序。
- 新增 `MixinDirectCtor`（concrete no-arg 混入）：
  - 静态 TAIL handler `(String tag, int value, CallbackInfo ci)`：断言目标实参
    `"ctor"`/`7` 传入；
  - 实例 TAIL handler `(CallbackInfo ci)`：`(Level)this` 强转并写属性；concrete 安全扫描标
    direct-only → target-merged 直接调用，断言属性为 true、构造器体结果 `ctorValue=8` 已写入。

## 3. 验证

### 3.1 自测

- `build/tmp/lead15/mixinself-r80a.log`：**PASS 132 / FAIL 0**（standalone；末尾仍是 Case 3 需要
  native `ShadowMemory` 池的既有 harness error）。
- 新增断言全 PASS：`ctor TAIL static handler ran with target args`、`ctor TAIL direct this
  handler ran on target`、`ctor TAIL hooks run after constructor body (value=8)`、
  `ctor body ran before TAIL hook (tag=ctor)`；`MixinDispatch.registeredCount()==3`（两个 static
  sugar + 一个 static ctor handler；direct-only 不注册 dispatch）。

### 3.2 全量重型屏幕

- big-globe 单根预跑 `build/heavy-pack/screen-gs691tsc/`：`applied 294→300、skipped 81→75、
  targets 220→223`，`39/39 initialized`，RSS **317 MiB**（r79 324 MiB）；6 个 TAIL 混入新增应用，
  0 lost、0 newly skipped。
- 全量 `build/heavy-pack/screen-zawng_a4/large/`（`screen-r80-full.log`）：
  - `large 19 32 0 642`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
    jar-errors=0 mixin-targets=418`；`strict root-init=19/19`；峰值 RSS **642 MiB**
    （r79 651 MiB）；
  - vs r79（applied 732+9、skipped 177、targets 415）：
    applied 732 → **739**（+own-target 9，共 748）；skipped 177 → **170**；**lost = 0**；
    **newly skipped = 0**；`mixin-targets` 415 → **418**；`mixin handler skipped` 0；
  - 新应用 7 个混入（全部来自 `TAIL <init>` 桶）：
    `thermoo LivingEntityAttributeMixin`、`fabric attachment.LevelChunkMixin`、
    `fabric biome.NoiseChunkMixin`、`fabric biome.RandomStateMixin`、
    `fabric event.lifecycle.ReloadableServerResourcesMixin`、
    `fabric resource.MinecraftServerMixin`、`fabric resource.MultiPackResourceManagerMixin`；
  - 实际生效的 TAIL 注入点（**7 个 handler / 6 个混入**）：
    - `LivingEntityAttributeMixin` → class_1309：1 `@Inject`（无 skip）；
    - `LevelChunkMixin` → class_2818：1 `@Inject`（无 skip）；
    - `RandomStateMixin` → class_7138：1 `@Inject`（无 skip）；
    - `event.lifecycle.ReloadableServerResourcesMixin` → class_5350：2 `@Inject`（无 skip）；
    - `resource.MinecraftServerMixin` → MinecraftServer：1 `@Inject`（另 1 `@Redirect` 点未找到）；
    - `MultiPackResourceManagerMixin` → class_6861：1 `@Inject`（无 skip）；
    - `NoiseChunkMixin` 已应用但 0 生效：2 个 `@Inject` 目标点未找到（`class_6568` 构造器与
      `createMultiNoiseSampler` 不在 shadow 目标方法集），如实记录不冒充；
  - 其余 4 个 TAIL 混入进入更深真实阻塞：
    - `fish MixinBee$MixinBeeGrowCropGoal` → 现到 `@At("JUMP")`（既有 At 种类未实现）；
    - `fish MixinFox$MixinFoxEatBerriesGoal` → 现到 `@At("FIELD")`；
    - `frostiful DamageSourcesMixin`：abstract handler `init(..., CI)` 写自有字段
      `frostiful$icicle` 并调用目标抽象方法（`method_48795/48796`），direct copy 不适用 →
      abstract 全种类安全门控整条跳过（阻塞：自有字段合并/抽象调用）；
    - `fabric attachment.ServerLevelMixin`：abstract handler `createAttachmentsPersistentState`
      构造捕获目标 `ServerLevel` 的 lambda（`invokedynamic`），direct copy 不适用 → 整条跳过
      （阻塞：闭包/lambda 捕获）；
  - 错误面：`VerifyError` 仍为既有 4 个（GameRules、ServerCommon、ServerGamePacket、
    computercraft DataFixers）；`direct dispatch unavailable` 仍为 CCA Leashable 1 个；无
    `ClassCastException`/`ClassFormatError`/重复方法/新 VerifyError；
    `@Inject into constructor` 仍记录 20 条 skip，全部是 HEAD/INVOKE/RETURN 等非 TAIL 构造器注入点
    （语义未开放，未误应用）。

### 3.3 真实进服（13 根，`join-r80-final.log`）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`，**11 个干净 PASS**：big-globe 228.3 s、fish-of-thieves 221.0 s、
  the-graveyard-fabric 154.1 s、friends-and-foes 120.6 s、decocraft 119.5 s、artifacts 119.2 s、
  farmers-delight 104.9 s、prefab 103.5 s、magic-vibe 103.3 s、roadweaver 101.8 s、
  roguelikedungeons 101.0 s，`failed_checks=[]`；
  `cc-tweaked` 104.2 s、`streams-reflowing` 102.0 s 仍为既有 round55 缺口（失败项与 r77-r79
  完全一致）；
- 真实进服 host 日志确认 TAIL 混入加载/变换（big-globe / farmers / fish 等 root 均存在）：
  `event.lifecycle.ReloadableServerResourcesMixin -> class_5350 (2 @Inject)`、
  `resource.MinecraftServerMixin -> MinecraftServer (1 @Inject)`、
  `attachment.LevelChunkMixin -> class_2818 (1 @Inject)`、
  `biome.RandomStateMixin -> class_7138 (1 @Inject)`、
  `resource.MultiPackResourceManagerMixin -> class_6861 (1 @Inject)`、
  `biome.NoiseChunkMixin -> class_6568 (2 @Inject)`；`transform` 行同样确认进入目标类变换。
  这些构造器 TAIL hook 在真实服务端启动/世界加载/资源重载路径上执行，未出现任何 VerifyError /
  异常退出 / 停服失败；
- `thermoo`（`LivingEntityAttributeMixin`）不在 13 个 heavy join 根闭包内，本轮仅由全量屏幕
  验证；`fish` 两个内嵌 Goal 混入仍跳过（见 §3.2 的 JUMP/FIELD 阻塞）；
- 13 个目标 `host.log` 模式扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  ClassFormatError|NoClassDefFoundError|mcchajian$direct|Duplicate method|direct dispatch
  unavailable|cannot resolve capture`，排除已知 `skipped`/`mixin config` 行）：**0 命中**；
  各目标耗时与 r79 持平或更快（big-globe +0.5 s、fish +0.2 s、decocraft −0.7 s、friends −1.2 s、
  prefab −0.6 s、streams −0.6 s）。

### 3.4 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（1599 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r79 一致；日志在 `build/tmp/lead15/rel-r80-*.log` 与 `build/rel-r80/`。

## 4. 残余边界（如实）

- 仅 `@At("TAIL")` 构造器注入；HEAD/INVOKE/RETURN 进构造器仍未实现（未初始化 this /
  未验证 super() 前栈）。
- TAIL 取构造器最后一个 RETURN（真实 Mixin TAIL 语义）；多返回点构造器仅最后返回触发。
- abstract/interface 混入中 direct 不可复制（自有字段、`invokedynamic`/lambda、内部类等）的
  构造器 `this` handler 会整条跳过（本轮 frostiful DamageSources、fabric attachment
  ServerLevel）；concrete 混入中的不可复制 `this` handler 仍走旧 holder 边界。
- 其余 At 种类仍缺：`@At("FIELD")`、`@At("INVOKE_ASSIGN")`、`@At("NEW")`、`@At("STORE")`、
  `@At("LOAD")`、`@At("JUMP")`、`@Inject.locals`、`@Dynamic`、多目标 `method=` 数组等。
- 既有 cc-tweaked `/computercraft dump`、streams-reflowing 反篡改/方块缺失不变。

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
