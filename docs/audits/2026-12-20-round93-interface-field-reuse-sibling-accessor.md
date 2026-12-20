# 第 93 轮（B4-36）：接口织入字段同描述符复用 + 兄弟 `@Accessor` 方法预登记

基线：`af227a3`（B4-35；`screen-uxvzkxta`：interface-woven 166 / interface skipped 4 /
applied 874 / targets 467 / RSS 666）。

本轮清掉剩余 4 条 `mixin interface skipped` 中的 3 条（corgilib 两条 + CCA `MixinTeam`），
接口织入 **166 → 169**、跳过 **4 → 1**；19/19 root init、95/95 初始化保持。

## 1. 审计发现

### 1.1 同名字段冲突：corgilib × ohthetreesyoullgrow `scheduledRandomTick`

- `corgitaco.corgilib.mixin.chunk.MixinChunkAccess` 与
  `dev.corgitaco.ohthetreesyoullgrow.mixin.chunk.MixinChunkAccess` **都**向
  `class_2791` 添加自有字段
  `private final java.util.List<net.minecraft.class_2338> scheduledRandomTick`，并各自实现
  `RandomTickScheduler` 的命名方法（`corgilib$scheduleRandomTick` /
  `ohthetreesyoullgrow$scheduleRandomTick`）。
- ohthetrees 先应用并添加字段；corgilib 后应用时 `InterfaceMixinWeaver` 按“字段名已存在”
  直接拒绝整条接口织入。两者字段 **name+desc 完全相同**，真实 Mixin 合并语义下可共用同一
  存储（方法体引用 owner 会 retarget 到目标类）。
- 修复：字段冲突检查改为：
  - 同名同 desc → 复用目标已有字段（不重复添加，写入 `ownFieldAliases`）；
  - 同名不同 desc → 仍拒绝并报告描述符冲突。
- 效果：`corgilib MixinChunkAccess -> class_2791: interfaces=1 methods=2 fields=0`
  （`corgilib$scheduleRandomTick`、`corgilib$getScheduledRandomTicks` 注入 + 接口边）；
  其父目标 `class_2791` 变换后拥有 `corgilib$scheduleRandomTick`，随后
  `corgilib MixinLevelChunk -> class_2818` 通过父目标继承链解析该接口方法，也成功织入
  （`interfaces=1 methods=0 fields=0`）。

### 1.2 兄弟 `@Accessor` 生成方法：CCA `MixinTeam` × `TeamAccessor`

- `org.ladysnake.cca.mixin.scoreboard.MixinTeam` 实现 `TeamAccessor`（`getScoreboard()Lclass_269`）
  与 `ComponentProvider`，但自身不声明 `getScoreboard`；真正实现由**独立的 accessor 混入**
  `org.ladysnake.cca.mixin.scoreboard.TeamAccessor`（`@Accessor("field_1420")`）提供。
- `AccessorSupport.applyToTarget` 在所有 mixin 应用完成之后才把 accessor 方法写入目标；
  接口织入时 `TeamAccessor` 的 `inlineSource` 为 **null**（纯 accessor 混入无接口/注入，
  MixinRegistry `needsBytes` 为 false），且其方法由 AccessorSupport 生成而非字节码声明。
- 修复：`MixinTransformer` 计算 `siblingMethods` 时，对同目标**每个**其它应用（在
  `inlineSource == null` 判断**之前**）把 `other.info().accessors()` 的
  `methodName()+methodDesc()` 加入兄弟方法集合；首次实现误放在 `inlineSource` 跳过之后，
  导致 accessor-only 的 `TeamAccessor` 被跳过、`MixinTeam` 仍报 `getScoreboard not implemented`；
  调整顺序后生效。
- 效果：`MixinTeam -> class_268: interfaces=2 methods=4 fields=1`
  （`TeamAccessor` + `ComponentProvider` 边、`components` 字段、`getComponentContainer`/
  `getRecipientsForComponentSync`/`toComponentPacket` 等方法）。

## 2. 验证

### 2.1 自测

- `build/tmp/lead17/mixinself-r93b.log`：**PASS 153 / FAIL 0**。

### 2.2 全量屏幕（`screen-hhk7bpn4/large/screen.log`）

- 摘要：`large 19 32 0 657`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=467`；`strict root-init=19/19`；RSS **657 MiB**。
- 与 r91（`screen-uxvzkxta`）对比：
  - interface-woven：**166 → 169**；interface skipped：**4 → 1**；
  - 新增：`corgilib MixinChunkAccess -> class_2791`（1/2/0）、`corgilib MixinLevelChunk ->
    class_2818`（1/0/0）、`cca MixinTeam -> class_268`（**2/4/1**）；
  - 剩余唯一 interface skipped：`fabric networking.ServerCommonPacketListenerImplMixin ->
    class_8609: interface method getAddon()Lnet/fabricmc/fabric/impl/networking/AbstractNetworkAddon;
    is not implemented by the mixin`；
  - applied（注册行）874、abstract 4、VerifyError 2、direct unavailable 4、
    inject skipped 244、modifyArg skipped 34、modifyReturnValue skipped 24、spec skipped 45、
    handler skipped 0、shadow skipped 2 全部不变；lost=0、new skipped=0；
  - CCA `MixinWorldChunk`/`MixinWorldProperties` 保持织入（1/3/0、1/0/0）。

### 2.3 真实进服（13 根，`join-r93-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（失败集与 r91 完全一致：cc-tweaked
  `content.command_expectations_met`/`content.mod_commands_usable`、streams-reflowing
  `content.mod_blocks_visible`/`content.mod_blocks_recognized`）；时长正常：
  big-globe 231.8 s、graveyard 163.7 s、fish 225.1 s、artifacts 120.3 s、friends 123.2 s、
  farmers 108.6 s、magic-vibe 117.4 s、decocraft 126.8 s、roadweaver 103.6 s、
  roguelike 102.5 s、prefab 105.0 s、cc 105.1 s、streams 103.8 s；
- corgilib/ohthetrees 随机刻调度字段复用、CCA `MixinTeam` 组件接口/方法通过 `TeamAccessor`
  兄弟 accessor 解锁，13 根真实进服无新增初始化/进服异常；
- 13 个 `host.log` 运行期错误扫描（`VerifyError|ClassCastException|NoSuchMethodError|
  NoSuchFieldError|ClassFormatError|NoClassDefFoundError|LambdaConversion|BootstrapMethodError|
  mcchajian$direct|Duplicate method|cannot resolve capture|AbstractMethodError|
  IncompatibleClassChangeError`）：0 运行期命中（仅既有 `modifyArg skipped` 说明行）；
  streams 根仍只有既有 `bootstrap deferred [6]`。

REL host：`build/native/msvc-x64-rel/mcchajian_host.exe`；fixture region：
`J:/MC-chajian/fixtures/world-20261209/region`；`command_probe` 带
`--plugins build/cmd-probe/plugins`。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2312 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r91 一致；日志在 `build/tmp/lead17/rel-r93-*.log` 与 `build/rel-r93/`。

## 3. 残余边界（如实）

- **唯一 interface skipped：ServerCommon `getAddon()`**。`class_8609` 真实是 abstract 类，但
  shadow 树未保留 class `ACC_ABSTRACT` 标志，且同目标无兄弟混入提供 `getAddon`（实现位于
  子类目标 `class_3244` 的 `ServerGamePacketListenerImplMixin`）；需要真实 abstract 元数据、
  跨子类方法解析，或针对 networking 目标的显式授权。当前 `handleCustomPayloadReceivedAsync`
  仍 direct unavailable；`onPlayPong` 钩子已复制但调用 `getAddon` 时依赖子类实现。
- CCA `MixinTeam` 织入使 `class_268` 获得 `components` 字段与组件提供者方法；组件持久化/
  同步协议本身（packet 发送点）未变。
- 其余边界不变：VerifyError 2（fish `MixinDataFixers`、cc `DataFixersMixin`）、abstract 4、
  direct unavailable 4、fish MixinVillager 4 点缺失、45 条按规格跳过；重模组世界层/配方/
  交易驱动、ARM64/长稳。

## 4. 复现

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
