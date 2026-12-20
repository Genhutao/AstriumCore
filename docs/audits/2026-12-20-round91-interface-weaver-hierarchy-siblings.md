# 第 91 轮（B4-35）：接口织入继承链/默认方法/兄弟混入/抽象接口目标 + 早期父目标优先装载

基线：`bf13c18`（B4-34；`screen-saqbye1t`：interface-woven 154 / interface skipped 17 /
applied 874 / targets 467 / RSS 653）。

本轮针对 17 条 `mixin interface skipped` 做根因修复，全部来自接口织入器
（`InterfaceMixinWeaver`）的过严判定，而非真实语义不兼容：
1. helper 已在**目标父类链**（如 `class_1937.method_30349`、`class_1297.method_5864`/
   `method_73183`）或父目标已变换字节（`class_2818` 继承 `class_2791` 的
   `getComponentContainer`），但织入器只看混入自身声明；
2. 接口 **default 方法**（`AttachmentTargetImpl.fabric_shouldTryToSync`）被当成必须由混入
   实现的 helper；
3. **同目标兄弟混入** 提供抽象接口方法/helper（Fabric attachment：`AttachmentTargetsMixin`
   依赖同目标的 `EntityMixin`/`LevelMixin`/`BlockEntityMixin`/`ChunkAccessMixin` 提供
   `fabric_getDynamicRegistryManager` 等），织入器只看当前混入字节码；
4. 目标是 **interface**（如 `class_5217`）或 abstract 类时可留下抽象接口方法由子类实现。

结果：interface-woven **154 → 166**、interface skipped **17 → 4**；Fabric attachment
`AttachmentTargetsMixin` 在 Entity/Level/BlockEntity/ChunkAccess 四个目标各织入
**12 方法/3 字段**，配合 5/2/6/4 个兄弟混入方法，真实 attachment 存储实现进入目标类；
CCA chunk 组件、friends/thermoo/villagertradingplus/modernerbeta 接口边恢复。
19/19 root init、95/95 初始化保持；11/13 heavy 干净、REL 9 项全绿。

## 1. 实现

### 1.1 `InterfaceMixinWeaver`：继承链 / default 方法 / abstract 目标 / 兄弟混入

- 新增 `implementsMethodInHierarchy(target, sig, resolver)`：
  - 先查 `target.methods`；再沿 `superName` 链读取父类字节（`ShadowClassLoader.transformedBytes`
    优先，其次 `rawClassBytes`/模组资源），命中同名同描述符方法即视为已实现；不加载类、不触发
    校验。父目标优先变换（B4-31）使 `class_2818` 能看到 `class_2791` 上由 `MixinChunk` 织入的
    `getComponentContainer`。
- `targetAbstract = (target.access & (ACC_ABSTRACT | ACC_INTERFACE)) != 0`（shadow 树保留
  interface 标志；abstract class 标志生成器未保留，但 interface 目标可判定）：
  - 抽象接口方法在目标/兄弟混入均未实现时：abstract/interface 目标只加接口边、不移植；
    concrete 目标仍拒绝（避免虚假实现）。
  - 混入以 abstract 声明接口方法时：abstract 目标跳过；concrete 目标明确拒绝，不再把
    abstract 方法复制进 concrete 目标。
- `siblingMethods`（`apply(..., Set<String> siblingMethods)` 重载，旧 4 参重载保持空集）：
  `MixinTransformer` 在接口织入前遍历**同目标**其它 `MixinApplication.inlineSource`，收集
  非 abstract/static 方法签名；判定接口方法/helper 是否由兄弟混入提供时，`siblingMethods`
  与继承链、default 接口方法、abstract 目标同等生效，`retarget()` 统一把调用 owner 指向目标。
- helper 缺失时的放行顺序：
  1. `implementsMethodInHierarchy(target, callee)`（目标/父类链已有）；
  2. 接口表 `ifaceMethods.get(callee)` 为 default（`false`）→ 加入接口边后 `invokevirtual`
     解析 default 实现（如 `fabric_shouldTryToSync`）；
  3. 接口表为 abstract 且 `targetAbstract` → 留给子类；
  4. `siblingMethods.contains(callee)` → 兄弟混入稍后/已合并（同目标应用顺序）。
- 提交方法时若 `implementsMethodInHierarchy(target, sig)` 已为真（同目标先前应用已合并）则
  跳过，避免重复 `name+desc` 造成 `ClassFormatError` 或覆盖顺序歧义。
- **`Outcome.changed()` 修复**：此前只判断 `!addedInterfaces.isEmpty()`；当接口边已由兄弟混入
  先加、本混入只补方法/字段时（调试实测 `EntityMixin`：`addedInterfaces=[]`、
  `addedMethods=[fabric_getSyncTargetInfo, fabric_syncChange, lambda, fabric_shouldTryToSync,
  fabric_getDynamicRegistryManager]`），`changed()` 误报 false，导致织入日志缺失且
  `ownFieldAliases` 不传给 direct handler 复制。现为
  `addedInterfaces || addedMethods || addedFields` 任一非空即 true。

### 1.2 `ShadowClassLoader`：早期父目标优先装载

- 现象：B4-35 中间试验中 `modernerbeta ServerLevelMixin` 接口织入偶发成功/失败——其
  `modernerBeta$isModded()` 由父目标 `class_1937` 上的 `LevelMixin`（织入 9 方法/4 字段）提供；
  若 `class_3218` 在 `class_1937` 之前被提前装载（注册期/延迟校验/其它类引用），
  `transformedBytes(class_1937)` 尚不存在，继承链解析退化。
- 修复：`ShadowClassLoader.findClass` 变换前调用
  `ensureSuperclassTargetsLoaded(bytes, internalName)`：沿原始 super 链找到第一个有混入应用的
  父目标；若其尚未变换且不在 `inProgress`，先 `loadClass` 之（其自身递归保障更上层）。
  仅覆盖父类链目标，不改变无混入父类行为；异常时回退原路径。
- 单根 big-globe 与 full screen 复测 `modernerbeta ServerLevelMixin -> class_3218:
  interfaces=1 methods=0 fields=0` 稳定出现；`GFMixin`/CCA 等继承解析不再受提前装载顺序影响。

## 2. 调试证据（失败/中间状态）

- 临时调试副本（独立 `--classes` 目录，未入库）在单根 big-globe 中打印 `EntityMixin` 接口判定：
  - `fabric_getSyncTargetInfo`/`fabric_syncChange`/`fabric_shouldTryToSync`/
    `fabric_getDynamicRegistryManager`：`hier=false sib=false impl=true`；
  - `fabric_getAttachments`/`write/read`/`hasPersistent`/`computeInitialSyncChanges` etc：
    `hier=true sib=true impl=false`（由 `AttachmentTargetsMixin` 兄弟提供）；
  - 织入结果：`addedInterfaces=[]`、`addedMethods=[5 项]` → 暴露 `Outcome.changed()` 仅看
    接口边的 bug。
- 修复 `changed()` 后 `EntityMixin/LevelMixin/BlockEntityMixin/ChunkAccessMixin` 均以
  `interfaces=0 methods=5/2/6/4` 记录（接口边由 `AttachmentTargetsMixin` 先加）。
- 早期父目标优先装载加入前，`modernerbeta ServerLevelMixin` 在两次 full screen 中分别
  成功/跳过；加入后两次运行均稳定织入。

## 3. 自测与全量屏幕

### 3.1 自测

- `build/tmp/lead17/mixinself-r91e.log`：**PASS 153 / FAIL 0**（接口/继承/抽象负例保持）。

### 3.2 全量屏幕（`screen-uxvzkxta/large/screen.log`）

- 摘要：`large 19 32 0 666`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=467`；`strict root-init=19/19`；RSS **666 MiB**。
- 与 r90（`screen-saqbye1t`）对比：
  - interface-woven：**154 → 166（+12 行）**；interface skipped：**17 → 4（-13）**；
  - applied（注册行）874 不变；abstract 4、VerifyError 2、direct unavailable 4、
    inject skipped 244、modifyArg skipped 34、modifyReturnValue skipped 24、spec skipped 45、
    handler skipped 0、shadow skipped 2 全部不变；raw skipped rows 仍 7；
  - **新增/变化接口织入**：
    - `fabric attachment.AttachmentTargetsMixin` → `class_1297`/`class_1937`/`class_2586`/
      `class_2791`：各 **1 接口 / 12 方法 / 3 字段**（`dataAttachments`、`syncedAttachments`、
      事件表 + getAttached/setAttached/hasAttached/onAttachedSet/fabric_* 实现）；
    - `attachment.EntityMixin` → `class_1297`：`interfaces=0 methods=5`（接口边已被兄弟加）；
      `LevelMixin` → `class_1937`：0/2；`BlockEntityMixin` → `class_2586`：0/6；
      `ChunkAccessMixin` → `class_2791`：0/4；
    - `attachment.ServerLevelMixin` → `class_3218`：1/3/0；`LevelChunkMixin` → `class_2818`：
      1/2/0（原 5 法中 3 法由兄弟提供）；
    - `cca.chunk.common.MixinWorldChunk` → `class_2818`：**1/3/0**（`getComponentContainer`
      等；此前因未查父目标继承失败）；`cca.level.common.MixinWorldProperties` → `class_5217`
      （接口目标）：1/0/0；
    - `friendsandfoes.BlazeEntityMixin` → `class_1545`：1/4/0（helper `method_73183` 来自
      `class_1297` 继承链）；`thermoo.EnvironmentAwareEntityMixin` → `class_1309`：2/0/0
      （helper `method_5864` 来自 `class_1297`）；
    - `villagertradingplus.VillagerEntityMixin` → `class_1646`：1/6/1；
      `WanderingTraderMixin` → `class_3989`：1/4/0（helper `method_73183` 来自继承链）；
    - `ohthetreesyoullgrow.MixinLevelChunk` → `class_2818`：1/0/0；
    - `modernerbeta.ServerLevelMixin` → `class_3218`：1/0/0（父目标 `LevelMixin` 提供抽象方法）；
    - 变化：bigglobe `ConcentricRings...` 1/1→1/0、`RandomSpread...` 1/4→1/0（接口方法由
      兄弟混入提供）；`attachment.AbstractFurnaceBlockEntityMixin` 1/0/1→1/0/0（字段由兄弟先加）；
      CCA `MixinEmptyChunk` 1/1→1/0、`MixinWrapperProtoChunk` 1/1→1/0；
      `frostiful LivingEntityPowderSnowDisabler` 的接口边由更早兄弟混入加边（去重后不再重复记录）；
  - 仍余 **4 条 interface skipped**：
    1. `ServerCommonPacketListenerImplMixin -> class_8609`：抽象 `getAddon()`；shadow 目标类未保留
       real `abstract` 标志且同目标无兄弟混入实现（其子类目标 `class_3244` 的
       `ServerGamePacketListenerImplMixin` 实现）；需要真实 abstract 元数据或跨子类解析；
    2. `corgilib MixinChunkAccess -> class_2791`：字段 `scheduledRandomTick` 已存在（前序混入加）；
    3. `corgilib MixinLevelChunk -> class_2818`：接口方法 `corgilib$scheduleRandomTick` 未被混入
       声明（可能由父目标/兄弟方法实现，待核实）；
    4. `cca MixinTeam -> class_268`：接口方法 `getScoreboard()` 未被混入声明（待核实 sibling/父链）。
- 说明：接口织入变化不增加 `@Inject` 计数（applied/effective 不变）；收益是 Fabric attachment
  真实存储/同步方法、CCA chunk 组件、friends/thermoo/villagertradingplus/modernerbeta 接口边在
  目标类中可解析，属于运行期内容能力而非 hook 数量。

### 3.3 真实进服（13 根，`join-r91e-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（失败集与 r90 完全一致：cc-tweaked
  `content.command_expectations_met`/`content.mod_commands_usable`、streams-reflowing
  `content.mod_blocks_visible`/`content.mod_blocks_recognized`）；时长全部正常：
  big-globe 229.4 s、graveyard 155.3 s、fish 223.0 s、artifacts 120.5 s、friends 122.0 s、
  farmers 105.7 s、magic-vibe 104.1 s、decocraft 122.1 s、roadweaver 100.5 s、
  roguelike 101.2 s、prefab 104.7 s、cc 106.8 s、streams 103.0 s；
- 本轮接口/字段织入在 13 根真实进服包中同样生效（Fabric attachment 目标
  class_1297/1937/2586/2791 的 12 方法/3 字段 + 兄弟方法、CCA hybrid chunk 组件、friends/
  thermoo/villagertradingplus/modernerbeta 接口边），进服/初始化/命令路径无新增异常；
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
| `CommandExecutionSelfTest` | **504/504 PASS**（2052 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r90 一致；日志在 `build/tmp/lead17/rel-r91-*.log` 与 `build/rel-r91/`。

## 4. 残余边界（如实）

- 4 条 interface skipped 如 §3.2；其中 `corgilib`/`MixinTeam` 可继续核查兄弟/父链；
  `ServerCommon.getAddon` 需真实 abstract 目标信息（shadow 生成器丢失 abstract 标志）或跨子类
  方法解析。
- Attachment 织入使 Entity/Level/BlockEntity/ChunkAccess 目标各增加 12 方法/3 字段及 5/2/6/4
  方法；仍未实现真实 attachment persistent state 文件落盘/网络同步协议，仅方法体逻辑进入目标。
- 其余边界不变：VerifyError 2（fish MixinDataFixers、cc DataFixersMixin）、abstract 4
  （CarvedPumpkin、graveyard Creeper、ChunkHolder、MappedRegistry）、direct unavailable 4、
  fish MixinVillager 4 点缺失、45 条按规格跳过、重模组世界生成/配方/交易内容驱动、ARM64/长稳。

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
