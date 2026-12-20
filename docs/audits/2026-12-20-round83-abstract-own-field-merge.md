# 第 83 轮（B4-27）：abstract/interface 混入自有实例字段合并进目标类 + direct handler 直拷

基线：`03d3567`（B4-26，method 数组展开 + Ingredient 早期初始化）。本轮针对 r82 全量屏幕
最大的跳过桶——**abstract/interface 混入 73 个**——实现真实 Mixin 的“自有字段随 handler
合并进目标类”语义，一次解锁 **21 个混入、25 个有效 `@Inject` 运行期 hook、14 个混入的接口方法/
字段织入**。

## 1. 审计发现（r82 基线 `screen-zbuomups`，applied 753 / targets 427 / RSS 651）

- 整混入跳过原因分布：`abstract/interface` **73**、unsupported 43、no-arg-ctor 7、VerifyError 4、
  cannot scan 1；abstract 桶远超其它类别。
- 安全门控 `checkAbstractInstanceSafety` 对使用 `this` 的 handler 有两道门：
  1. 若 `DirectInjectSupport.eligibleDirectHandlers` 判定可直拷，则改为 direct-only（target-merged）
     并允许通过；
  2. 否则 `checkThisUsage` 抛“uses this as a value / casts this to ...”整条跳过。
- 但 `DirectInjectSupport.copyBlockReason` 明确拒绝**一切本类自有字段**（`own field ...`），
  导致大量实际只用自有状态字段 + `(Target)this` 强转的 abstract 混入无法进入 direct 路径：
  - CCA `MixinBlockEntity`：`private ComponentContainer components` + `(BlockEntity)this`；
  - CCA `MixinEntity`：`components` + `(Entity)this`；
  - CCA `MixinChunk`/`MixinWorld`/`MixinLevelProperties`/`MixinTeam`：同类 `components` 模式；
  - Fabric `ConnectionMixin`/`RecipeManagerMixin`/`ReloadableServerResourcesMixin`+
    `transfer.AbstractFurnaceBlockEntityMixin`/`JukeboxBlockEntityMixin`、friendsandfoes
    `AbstractBoatMixin`、frostiful `DamageSourcesMixin` 等。
- 另：`InterfaceMixinWeaver` 已能把混入接口方法及其引用的自有字段织入目标类（`components`），
  但若 direct handler 另起一个合并字段，会出现“`getComponentContainer()` 读 A 字段、构造器
  `init` 写 B 字段”的割裂。

## 2. 实现

### 2.1 direct 直拷支持自有实例字段（`DirectInjectSupport`）

- 新增 `ownInstanceFields(mixin, shadowFields)`：混入类声明的非 `@Shadow`、非 `static` 实例字段。
- `copyBlockReason`：允许自有实例字段（描述符不得含 Sponge/mixin 类型）；**自有静态字段仍拒绝**
  （缺少 mixin `<clinit>` 初始化语义，避免把未初始化静态状态带进目标类）。
- `copyBlockReason` / `prepare` / `rewriteMethod` 联动：
  - 复制 handler/helper 时遇到 `owner == mixinInternal` 的自有字段：
    - 若 `InterfaceMixinWeaver` 已把该字段加入目标（见 2.2 的 alias），复用同一字段；
    - 否则在目标类新增 `private synthetic` 字段 `mcchajian$direct$f$<hash>`（按字段名+描述符哈希，
      冲突追加 `$N`），并把指令改写为 `target.<mapped>`；
  - 同一混入的多个 handler/helper 共享同一字段映射；
  - handler 中 `(Target)this` 强转、`this` 传入外部方法等现在在目标实例上合法，由 direct-only
    （target-merged）路径执行。
- **字段初始值边界**：不复制混入构造器/字段初始化表达式；合并字段默认零值。像 CCA `components`
  这类在目标构造器 RETURN handler 中赋值的字段行为完整；若某 handler 依赖字段声明初始化值，
  当前不会带入（本轮解锁的混入中 CCA 全家均为构造器写入，运行验证通过）。
- 静态自有字段依旧阻塞：如 CCA `MixinServerScoreboard.componentsContainerFactory` 仍保持跳过。

### 2.2 接口织入字段别名（`InterfaceMixinWeaver` → `DirectInjectSupport`）

- `InterfaceMixinWeaver.Outcome` 增加 `ownFieldAliases`（mixin 字段名 → 目标字段名）；当前字段
  同名加入，记录 `components -> components`。
- `MixinTransformer` 在接口织入后把 `outcome.ownFieldAliases` 传给 `DirectInjectSupport.prepare`。
  - direct handler 合并自有字段时优先复用本混入接口织入的字段，保证 `init` 写入与
    `getComponentContainer()` 读取同一字段；
  - 别名只来自**当前 application**，其它混入即使同名字段也会分配 `mcchajian$direct$f$...`
    唯一字段，避免跨混入串写。
- 接口织入仍在 direct prepare 之前执行（既有顺序），无需重排。

### 2.3 自测

- 新增 abstract 混入 `MixinLevelOwnField`：
  ```java
  public abstract class MixinLevelOwnField {
      private int ownCounter; // 自有实例字段 → 合并进 Level
      @Inject(method="ownFieldProbe", at=@At("RETURN"))
      private void onOwnFieldReturn(CallbackInfo ci) {
          ownCounter = ownCounter + 41;
          Level self = (Level) (Object) this; // 使用 this 作为值 → 仅 direct 可合法
          self.ownFieldSink = ownCounter + 1;
      }
  }
  ```
- `Level` 影子新增 `ownFieldSink` 字段与 `ownFieldProbe()I`（返回 7）：
  - 断言 `ownFieldProbe()` 结果仍为 **7**（目标方法语义不变）；
  - 断言 `Level.ownFieldSink == 42`（自有实例字段合并进目标 + `(Level)this` 强转 + `@Shadow`
    外部字段写入 + RETURN direct hook 全部生效）。
- 既有 direct/abstract 测试保持；`registeredCount()` 仍为 5（direct-only 不注册 dispatch id）。

## 3. 验证

### 3.1 自测

- `build/tmp/lead16/mixinself-r83a.log`：**PASS 146 / FAIL 0**（r82 144；+2 为本轮 abstract 自有
  字段直拷断言）；standalone 末尾仍是既有 Case 3 native `ShadowMemory` harness error。

### 3.2 全量重型屏幕

- 目录：`build/heavy-pack/screen-dg9xojq6/large/`；`screen-r83a-full.log`
- 摘要：`large 19 32 0 656`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=431`；`strict root-init=19/19`；峰值 RSS **656 MiB**（r82 651）。
- 与 r82（`screen-zbuomups`：applied 753、targets 427、abstract skips 73、skipped rows 157）对比：
  - applied：753 → **774（+21）**；targets：427 → **431（+4）**；skipped rows：157 → **136**；
    **abstract/interface 跳过：73 → 52（-21）**；**lost=0、new skipped=0**；
    `VerifyError` 仍 4、direct dispatch unavailable 仍 1、handler skipped 0；
  - 21 个新应用混入、**25 个有效 `@Inject` 运行期 hook**（`injSpec - injectSkips`）：

| 混入 | @Inject specs | 跳过 inject | 有效 | 其它跳过 | 接口织入（界面/方法/字段） |
| --- | --- | --- | --- | --- | --- |
| friendsandfoes `AbstractBoatMixin` | 1 | 0 | **1** | - | 1/1/1 |
| frostiful `DamageSourcesMixin` | 1 | 0 | **1** | - | 1/4/1 |
| graveyard `BellBlockEntityMixin` | 1 | 0 | **1** | - | - |
| villagertradingplus `MerchantEntityMixin` | 2 | 1 | **1** | - | - |
| fish `MixinFox$MixinFoxEatBerriesGoal` | 3 | 2 | **1** | - | - |
| architectury `MixinItemEntity` | 2 | 2 | 0 | - | - |
| streams `ItemEntityMixin` | 1 | 0 | **1** | - | 1/2/1 |
| glitchcore `MixinItemStack` | 3 | 0 | **3** | - | - |
| critters `MobMixin` | 2 | 2 | 0 | - | 1/2/1 |
| fabric `ConnectionMixin` | 5 | 2 | **3** | modifyArg=2 | 1/2/1 |
| fabric `ServerLoginPacketListenerImplMixin` | 2 | 0 | **2** | redirect=2 | 2/3/1 |
| fabric `RecipeManagerMixin` | 1 | 0 | **1** | - | 1/3/1 |
| fabric `ReloadableServerResourcesMixin` | 2 | 0 | **2** | - | - |
| fabric `AbstractFurnaceBlockEntityMixin` | 1 | 0 | **1** | - | 1/0/1 |
| fabric `JukeboxBlockEntityMixin` | 1 | 0 | **1** | - | 1/2/1 |
| CCA `MixinBlockEntity` | 4 | 3 | **1** | - | 1/4/1 |
| CCA `MixinChunk` | 1 | 0 | **1** | - | 1/1/1 |
| CCA `MixinEntity` | 3 | 2 | **1** | - | 1/4/1 |
| CCA `MixinLevelProperties` | 2 | 2 | 0 | - | 1/4/1 |
| CCA `MixinTeam` | 2 | 0 | **2** | interface=1 | 接口跳过 |
| CCA `MixinWorld` | 1 | 0 | **1** | - | 1/1/1 |
| **合计** | 41 | 16 | **25** | modifyArg 2 / redirect 2 / interface 1 | 14 混入：15 接口 / 33 方法 / 14 字段 |

  - 说明：
    - 14 个混入通过 `InterfaceMixinWeaver` 把接口边、接口实现方法与其引用的自有字段织入目标
      （15 个接口、33 个方法、14 个字段，主要为 CCA `ComponentProvider`、Fabric transfer
      `Container`/`ItemStorage`、Fabric networking attachments、streams ItemEntity、
      critters Mob、Fabric recipe/tag 等）；其中 CCA `components` 字段与 direct handler 合并
      字段为同一字段（2.2），构造器初始化与 `getComponentContainer()` 一致；
    - **CCA 真实边界**：`MixinBlockEntity` 的 `writeNbt/readNbt` 3 个 spec 与 `MixinEntity` 的
      `toTag/fromTag` 2 个 spec 仍被跳过——目标方法 `method_71400/71401/58690`、`method_5647`
      在当前影子树里是 `ShadowDispatch.cannotDispatch` 的无条件 `athrow` 桩（没有可达 RETURN
      路径），`method_5651` 无匹配 INVOKE 点；因此 **NBT/标签持久化 hook 仍未生效**，CCA
                     方块/实体/世界/区块组件容器的构造初始化与内存内组件容器访问生效，但存档持久化
                     仍不完整，不宣称 CCA 组件完全可玩；
    - CCA `MixinLevelProperties` 两个持久化 hook 均跳过（同名方法在影子树为无条件 throw/不存在）；
      `MixinTeam` 接口织入因 `getScoreboard()` 未实现而整条跳过（但 2 个 `@Inject` handler 仍
      直拷生效，字段用独立合并字段，`ComponentProvider` 接口边未加，组件容器对 Team 的暴露不完整）；
    - `ServerLoginPacketListenerImplMixin` 的 2 个 `@Redirect` 与 `ConnectionMixin` 的 2 个
      `@ModifyArg` 仍 point not found（影子桩无原版调用点），但它们的 `@Inject` 构造器/方法钩子
      与接口方法织入真实生效；
    - 其余 `inject skipped` 为 `MerchantEntityMixin` 1、`FoxEatBerriesGoal` 2、`MixinItemEntity` 2、
      `MobMixin` 2、`MixinBlockEntity` 3、`MixinEntity` 2、`MixinLevelProperties` 2，合计 16。
  - `mixin inject skipped` 170 → 186（+16，源于 21 个新混入里 16 个仍缺点的注入点）；
    `modifyArg skipped` 20 → 22（+2 Connection）、`redirect skipped` 41 → 43（+2 ServerLogin）。

### 3.3 真实进服（13 根，`join-r83-final.log`）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（与 r82 相同范围）：
  big-globe 230.8 s、the-graveyard 156.5 s、fish-of-thieves 223.9 s、artifacts 120.0 s、
  friends-and-foes 134.8 s、farmers-delight 106.6 s、decocraft 125.8 s、magic-vibe 104.7 s、
  prefab 104.9 s、cc-tweaked 107.4 s、streams-reflowing 104.6 s、roadweaver 104.9 s、
  roguelikedungeons 112.8 s；既有已知失败不变：cc（command_expectations_met/
  mod_commands_usable）、streams（mod_blocks_visible/mod_blocks_recognized）。
  - fish-of-thieves smoker 五检查全部通过（B4-26 的 stateId 重试保留，`failed_checks=[]`）；
  - friends +11.0 s、roguelike +10.3 s 为一次性机器波动区间，均干净 PASS；其余同 r82 波动；
- 新应用混入在真实进服根中的实际分布（按各根 host.log 逐项核对，不夸大覆盖）：
  - **13/13 根**均应用 Fabric `ConnectionMixin`、`ServerLoginPacketListenerImplMixin`、
    `RecipeManagerMixin`、`ReloadableServerResourcesMixin`、`AbstractFurnaceBlockEntityMixin`、
    `JukeboxBlockEntityMixin`、`MobMixin`（每根 6–8 个新混入），对应接口织入也逐根出现
    （`ConnectionMixin -> class_2535 interfaces=1 methods=2 fields=1`、
    `RecipeManagerMixin -> class_1863 1/3/1` 等）；
  - **artifacts** 额外应用 CCA `MixinEntity`（`interfaces=1 methods=4 fields=1`；实体组件容器构造
    hook + 接口方法生效），并应用 streams `ItemEntityMixin`；
  - **friends-and-foes** 额外应用 `AbstractBoatMixin`；**fish-of-thieves** 额外应用
    `MixinFox$MixinFoxEatBerriesGoal`；**graveyard** 额外应用 `BellBlockEntityMixin`、
    `MerchantEntityMixin`；**streams-reflowing/cc-tweaked** 额外应用 `ItemEntityMixin`；
    **big-globe/roguelikedungeons/roadweaver/prefab/decocraft/farmers/magic-vibe** 等按各自
    闭包应用对应子集；
  - `glitchcore.mixin.MixinItemStack`、frostiful `DamageSourcesMixin` 及 CCA Block/Chunk/World/
    LevelProperties/Team 仅出现在全量组合屏幕闭包（heavy 根闭包未包含对应模块/模组），因此
    真实进服只验证了它们未引入跨根回归，不把这些 hook 计入进服实测覆盖；
- 13 个目标 `host.log` 运行期错误模式扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  ClassFormatError|NoClassDefFoundError|mcchajian$direct|Duplicate method|direct dispatch
  unavailable|cannot resolve capture`，排除已知 skipped/config 行）：**0 命中**；
  streams 根仍有既有 `bootstrap deferred [6]`。

### 3.4 REL 全量回归

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2101 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r82 一致；日志在 `build/tmp/lead15/rel-r83-*.log` 与 `build/rel-r83/`。

## 4. 残余边界（如实）

- 自有**静态**字段仍阻塞 abstract 混入（例如 CCA `MixinServerScoreboard` 的静态 factory）；
  需要静态字段初始化/`<clinit>` 合并语义。
- 混入自有字段的**声明初始化值/构造器初始化**未复制；依赖这些初始值的 handler 行为可能不完整。
- abstract 剩余 52 个主要卡：自有静态字段、lambda/`invokedynamic`、内部类、mixin 类型引用、
  继承自父 mixin 的字段/方法（CCA `MixinServerScoreboard` 继承 `MixinScoreboard`）以及
  多目标/`@Inject.locals` 等。
- 影子桩无条件 `cannotDispatch` 的方法仍无 RETURN/INVOKE 点（CCA NBT 持久化、Mojang
  codec 路径等）；接口织入会把接口方法与字段带进目标，但若初始化 hook 被跳过，接口方法可能
  读到默认值（如 `MixinLevelProperties`），因此“接口已织入”不等于完整可用。
- 既有 cc-tweaked `/computercraft dump`、streams-reflowing 反篡改/方块缺失、`bootstrap deferred
  构造器 hook` 等未变。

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
