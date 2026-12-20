# 第 94 轮（B4-37）：ServerCommon `getAddon` 子类混入接口放行 + 抽象接口方法直接分发

基线：`33c262e`（B4-36；`screen-hhk7bpn4`：interface-woven 169 / interface skipped 1 /
applied 874 / direct unavailable 4 / targets 467 / RSS 657）。

本轮清掉**最后一条 interface skipped**（Fabric networking
`ServerCommonPacketListenerImplMixin -> class_8609: getAddon() not implemented`），并把
`handleCustomPayloadReceivedAsync` 从 direct unavailable 变为**真实直接复制 handler**；
`onPlayPong` 也从潜在不安全的 holder 路径转为 direct 复制。结果：**interface-woven 169→170、
interface skipped 1→0、direct unavailable 4→3、inject skipped 244→243（effective +1）**；
19/19 root init、95/95 初始化保持。

## 1. 根因

1. **class_8609 真实为 abstract，但 shadow 生成器剥离 `ACC_ABSTRACT`**：`class_8609
   implements class_8706`，接口 `NetworkHandlerExtensions` 的抽象方法 `getAddon()` 不在目标
   类自身/父链，而由子类目标的混入实现：
   - `class_3244`（ServerGamePacketListenerImpl）：`ServerGamePacketListenerImplMixin`
     声明 `getAddon()LAbstractNetworkAddon;` + bridge 返回 `ServerPlayNetworkAddon`；
   - `class_8610`（ServerConfiguration...）：`ServerConfigurationPacketListenerImplMixin` 同；
   - `class_3248`（ServerLogin...）：`ServerLoginPacketListenerImplMixin` 同（该 shadow 类
     还丢失了 `extends class_8609`，raw 上为 ShadowBase，属既有层级生成缺口）。
   接口织入器只把 shadow 目标当 concrete，且 `descendantMethods` 不存在 → 报抽象接口方法未实现。
2. **direct handler 无法解析抽象接口方法**：`DirectInjectSupport.rewriteMethod` 仅沿目标继承链
   找具体方法或 `findInterfaceDefaultMethod` 找 **default** 接口方法。`getAddon` 是抽象接口
   方法，哪怕接口边已加，也没有 default 实现可绑；`handleCustomPayloadReceivedAsync` 复制
   失败 → direct unavailable（`onPlayPong` 因 `checkThisUsage` 误判为“自身 helper 调用”而未被
   标 direct-only，留在 holder 路径，holder 实例同样没有 `getAddon` 具体实现，属潜在
   AbstractMethodError）。
3. **`chain` 关系判定**：`descendantMixinMethods` 需按 raw super 链识别子类目标；`class_3244`
   与 `class_8610` 均 `extends class_8609`，可提供 `getAddon()L...AbstractNetworkAddon;`。

## 2. 实现

### 2.1 `ShadowClassLoader.descendantMixinMethods(target)`

- 遍历 `registry.targets()`，沿 `source.readClass` 的 raw `superName` 链判定严格子类
  （`isStrictSubclassOf`，上限 128 层，不加载类）；
- 收集每个子类目标混入应用将提供的方法签名（`name+desc`）：`inlineSource` 中非
  abstract/static 方法 + `info().accessors()` 的 accessor 生成方法（如 `TeamAccessor` 模式）；
- 按目标缓存（`ConcurrentHashMap`），解析失败忽略该混入/返回已收集部分。

### 2.2 `InterfaceMixinWeaver` 子类实现放行

- `apply` 新增 6 参重载（5 参旧签名委托空集），`MixinTransformer` 在目标变换开头计算
  `descendantMixinMethods` 并传入；
- `wanted` 循环：接口抽象方法（`impl == null && entry.getValue()`）在
  `targetAbstract || descendantMethods.contains(sig)` 时继续（只加接口边、不移植）；
- 抽象 helper 缺失时，若 `descendantMethods.contains(callee)` 同样放行（由子类具体实现）。

### 2.3 `DirectInjectSupport` 抽象接口方法解析

- 原 `findDefaultInInterface` 泛化为 `findMethodInInterface(..., allowAbstract)`：
  `findInterfaceDefaultMethod` 保持 `false`；新增 `findInterfaceMethod(..., true)` 允许
  非 static/private 的抽象方法；
- `rewriteMethod` 在 default 查找失败后回退 `findInterfaceMethod(..., true)`；命中后
  `call.owner = iface; opcode = INVOKEINTERFACE; itf = true`
  （`handle`/`onPong` 复制体实际调用：
  `invokeinterface NetworkHandlerExtensions.getAddon:()LAbstractNetworkAddon;`）。

### 2.4 `MixinRegistry.checkThisUsage`：未解析的自身调用不再静默放行

- handler 通过 `this` 调用混入自身未声明、且不在 `all`（Handler 集合）中的方法（继承目标的
  抽象/接口方法，如 `onPlayPong` 调 `getAddon()`）时，原逻辑 `helper == null` 直接通过；
  现将该情况抛 `MixinException("calls inherited/interface method ... via this (needs
  target-merged dispatch)")`：
  - 若该 handler direct-eligible（`copyBlockReason` 通过、`DirectInjectSupport.prepare`
    可复制）→ 标为 direct-only，走 target-merged 直接复制；
  - 否则混入被跳过（不会留 holder 运行期 AbstractMethodError）。
- 全量屏幕未产生任何新增跳过（abstract/interface 仍 4、shadow skipped 仍 2）。

## 3. 验证

### 3.1 自测

- `build/tmp/lead17/mixinself-r94a.log`：**PASS 153 / FAIL 0**。

### 3.2 单根 big-globe 转储（`dump-r94`）

- 摘要：`discovered=46 skipped=7 loaded=39 initialized=39 failed=0 targets=249`；
  `strict root-init=1/1`。
- `class_8609` 变换后：
  - `implements net.minecraft.class_8706, net.fabricmc.fabric.impl.networking.NetworkHandlerExtensions`；
  - 两个 direct 复制 handler：`mcchajian$direct$20704db7(class_2817, CallbackInfo)`
    （handleCustomPayload）、`mcchajian$direct$ba4a21aa(class_6374, CallbackInfo)`（onPlayPong）；
  - `method_52392`/`method_52394` HEAD 分别调用这两个 handler，随后才走
    `ShadowDispatch.v_1` 影子默认体；
  - handler 体内：`invokeinterface NetworkHandlerExtensions.getAddon:()LAbstractNetworkAddon;`
    → `instanceof ServerConfigurationNetworkAddon` → `checkcast` →
    `ServerConfigurationNetworkAddon.handle(...)` / `onPong(...)`；`handle` 另经
    `field_45012`（目标已有字段）→ `MinecraftServer.method_74432()` → `method_74448`，
    并按需 `CallbackInfo.cancel()`。
- `class_3244`：`ServerGamePacketListenerImplMixin` 实现
  `public AbstractNetworkAddon getAddon()` + `public ServerPlayNetworkAddon getAddon()`，
  运行时具体实例可落到子类实现。

### 3.3 全量屏幕（`screen-3sxi48eq/large/screen.log`）

- 摘要：`large 19 32 0 661`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=467`；`strict root-init=19/19`；RSS **661 MiB**。
- 与 r93（`screen-hhk7bpn4`）对比：
  - interface-woven：**169 → 170**；interface skipped：**1 → 0**；
    `ServerCommonPacketListenerImplMixin -> class_8609` 新增 `interfaces=1 methods=0 fields=0`；
  - direct dispatch unavailable：**4 → 3**；inject skipped：**244 → 243**（移除
    `ServerCommon ... handleCustomPayloadReceivedAsync direct dispatch unavailable`）；
    ServerCommon transform `inject=2` 两 handler 均 direct；
  - applied 874、abstract 4、VerifyError 2、modifyArg skipped 34、modifyReturnValue skipped 24、
    spec skipped 45、handler skipped 0、shadow skipped 2 均不变；无新增 skipped 行、lost=0；
  - 其余接口织入（attachment ×4、CCA MixinTeam/MixinWorldChunk、corgilib ×2 等）保持。

### 3.4 真实进服（13 根，`join-r94-final.log`）与 REL 回归

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`

- 13/13 目标 `JOIN_OK`；**11 个干净 PASS**（失败集与 r91/r93 一致：cc-tweaked
  `content.command_expectations_met`/`content.mod_commands_usable`、streams-reflowing
  `content.mod_blocks_visible`/`content.mod_blocks_recognized`）；时长：
  big-globe **281.3 s**、graveyard 158.8 s、fish 243.5 s、artifacts 121.7 s、friends 125.2 s、
  farmers 108.4 s、magic-vibe 105.1 s、decocraft 126.6 s、roadweaver 104.8 s、
  roguelike 107.4 s、prefab 106.1 s、cc 108.2 s、streams 104.4 s；
  - big-globe 较前轮（229–232 s）偏慢约 50 s、fish 243.5 s 亦偏高；本轮
    `descendantMixinMethods` 对每个带混入的目标遍历 `registry.targets()`，且
    `isStrictSubclassOf` 每次重新读 raw 父链（无 immediate-super 缓存），是首要可疑开销
    （另含机器/并发波动）。**列为下一轮优先优化项**（immediate-super 缓存或仅在接口织入
    需要时懒计算），不影响本轮正确性/通过；
- ServerCommon `handleCustomPayloadReceivedAsync`/`onPlayPong` 直接复制、class_8609 接口边
  在 13 根进服包中无新增初始化/进服异常；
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
| `CommandExecutionSelfTest` | **504/504 PASS**（2378 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **41/41**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **32/32**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14** |
| `dimension_probe.py` | **14/14 PASS** |

9 项全绿，与 r91/r93 一致；日志在 `build/tmp/lead17/rel-r94-*.log` 与 `build/rel-r94/`。

## 4. 残余边界（如实）

- 3 条 direct unavailable：`artifacts LivingEntityMixin`（`getLastEquipmentItems`）、
  `critters LeashableMixin`、`fish MixinV3439`；本轮只解决 ServerCommon。
- 抽象类未保留 `ACC_ABSTRACT`、部分子类 raw super 丢失（`class_3248 extends ShadowBase`）
  仍存在；本轮以子类混入方法集合兜底 class_8609，未恢复真实层级/标志。
- ServerCommon 两个 handler 已 direct 复制；真实运行期 payload/pong 需要子类实例为
  `class_3244/class_8610/class_3248` 且其 getAddon 覆盖实现存在；heavy 进服探针不主动发
  custom payload/pong，运行期行为边界仍以代码级/dump 证据为准。
- VerifyError 2（fish `MixinDataFixers`、cc `DataFixersMixin`）、abstract 4（CarvedPumpkin、
  graveyard Creeper、ChunkHolder、MappedRegistry）、fish MixinVillager 4 点缺失、45 条按规格
  跳过；重模组世界层/配方/交易驱动、ARM64/长稳。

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
