# 第 107 轮（B4-50）：Fabric 动态注册表识别 + ServerLevel.getLevel() + 最后一条屏幕 WARN 的真实根因

基线：`8c036a9`（B4-49；`screen-x0_jy2zz`：`large 19 32 0 688`、19/19、95/95、
targets 469、WARN 2（thermoo `thermoo:environment` + streams tick `<local2>`）；
`rel-r106` 9/9 exit=0；`join-r106-final.log` 13/13 JOIN_OK failed=[]、事件 WARN 2
（cc allow-block-break state、streams tick）、roadweaver 3 × `map_access_sync`、
graveyard 4 × `chronicle`）。

本轮目标：清除屏幕最后两条 WARN 中的 thermoo 自定义动态注册表，并定位 streams tick
`<local2>` null 的真实来源。

## 1. 实现

### 1.1 Fabric 动态注册表识别（thermoo `thermoo:environment`）
- 定位：thermoo 在 `onInitialize` 中调用
  `FabricRegistryBuilder.createSimple(...).buildAndRegister()` 创建自定义**内建**注册表
  （temperature_effects / environment_component_type / environment_provider_type），同时用
  Fabric API `DynamicRegistries.register(ENVIRONMENT, CODEC)` /
  `DynamicRegistries.register(ENVIRONMENT_PROVIDER, CODEC)` 注册两个**数据驱动动态注册表**
  (`thermoo:environment` / `thermoo:environment_provider`)；真实服务端由数据包加载。
- 新增 `isFabricDynamicRegistryId(fullId)`：反射读取
  `net.fabricmc.fabric.impl.registry.sync.DynamicRegistriesImpl` 的公开集合
  `DYNAMIC_REGISTRY_KEYS` / `FABRIC_DYNAMIC_REGISTRY_KEYS`（经线程上下文 Fabric 类加载器；
  Fabric API 不在类路径时返回 false），比较 `registryIdText(ResourceKey)`。
- `registryAccessRegistry`：在原有 29 个原版动态路径之外，命中 Fabric 已注册动态注册表 key
  时同样返回空注册表视图（真实存在、数据包条目 Java 侧未加载；不伪造条目）；未注册的未知
  注册表仍返回 null → not found。
- 结果：thermoo `EnvironmentLookupImpl.addProvidersToBiomes` 中
  `registryAccess.lookupOrThrow(ENVIRONMENT)` 得到空注册表；`biomes` 空流遍历完成；
  `SERVER_STARTED` 监听器无 WARN。

### 1.2 BuiltInRegistries 根自定义注册表回退（保留能力）
- `lookupCustomRegistry(fullId)`：从 `class_7923` 根注册表字段（`field_41170`
  WRITABLE_REGISTRY / `field_41167`）通过 `method_63535` / `method_10223` 按
  ResourceLocation 查找真实注册对象；若命中且为 `class_2378` 返回该真实注册表（含模组条目）。
- 当前屏幕中 thermoo 的两个动态注册表不在 BuiltInRegistries 根（走 DynamicRegistries），
  该回退未被命中；对通过 `buildAndRegister()` 注册进根的自定义内建注册表生效。
- 两者都不命中才返回 null（明确 not found）。

### 1.3 ServerLevel.getLevel() 与 streams `<local2>` 根因
- 通过 `FabricEventHooks.hookFailed` 新增 env 门控（`MCCHAJIAN_CMD_DEBUG=1`）异常堆栈，
  单根 streams 得到真实栈：
  `StreamsWorldgen.engine(SR:2440) ← ProprietaryNiceJohn_006.proprietary1 ←
  StreamsReflowingFabric.allRightsReserved1 ← ServerTickEvents END_SERVER_TICK`。
- 调用链：`server.overworld()`（已是真实 ServerLevel 壳）→
  `StreamsWorldgen.engine(LevelReader)` 内 `param.method_8410()`（`LevelReader.getLevel()`）
  得到 null → `local2.method_14178()`（getChunkSource）NPE。
- 修复：新增 `ServerLevel.getLevel()`（`method_8410()Lnet/minecraft/class_3218;`）语义重写
  → `serverLevelSelf` 返回 `this`（真实语义：ServerLevel 的 getLevel 即自身）。
- 结果：streams tick 越过 null level，推进到真实缺口：
  `ServerChunkCache.randomState()`（`class_3215.method_41248()Lnet/minecraft/world/level/levelgen/RandomState;`）
  未建模 —— 需要真实噪声/地形 RandomState（`RandomState`/noise router/surface system），
  不是简单对象壳；这是 streams 噪声引擎的下一层真实阻塞。

## 2. 实测

### 2.1 屏幕收敛（最终 `screen-8of3eagw/large/screen.log`）
- `large 19 32 0 671`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **671 MiB**。
- 织入统计与 B4-49（`screen-x0_jy2zz`）同口径对比：applied 469、inject skipped 244、
  modifyArg 34、VerifyError 2、interface 172、transform 461、spec skipped 45、
  direct unavailable 1 —— **全部不变**；新增 `method_8410` 重写未引入新 VerifyError/
  初始化失败。
- 事件 WARN **2 → 1**：
  - 清除：thermoo SERVER_STARTED `Registry thermoo:environment not found`；
  - 剩余唯一 1 条：streams tick-end
    `ServerChunkCache#randomState()` 未建模（`methodId=0x54DF47A3`），堆栈见 §1.3。
- 过程记录：首版 `lookupCustomRegistry` 未命中 thermoo（其环境注册表属 Fabric 动态注册表
  而非根内建）；改用 DynamicRegistriesImpl key 集合后清除。

### 2.2 单根 streams（`join-r107-streams2.log`）
- `failed=[]`、`custom=[]`；JOIN 无 WARN；tick-end 唯一 WARN 从
  `class_3218.method_14178 because <local2> null` 推进为
  `ServerChunkCache#randomState()` 未建模。
- 说明：`method_8410` 修复前 `level` 为 null 使引擎在入口即 NPE；修复后真实进入引擎
  区块源路径并停在随机状态/地形生成。

### 2.3 构建与自测
- 构建成功；`MixinSelfTest` **PASS 153 / FAIL 0**。

### 2.4 REL 9 项顺序回归（`build/rel-r107/`，`rel-r107-*.log`，13:35–13:43）

最终构建全部 9 项一次顺序通过（exit=0，无重试）：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2460 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

### 2.5 重型 13 根真实进服（最终 `join-r107-final.log`，13:43–14:12）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过；
  11 根 `world_command_only`、`roguelikedungeons` `command_only`、
  `streams-reflowing`/`roadweaver` `wire_only`。
- **逐根 `custom_payloads_received`**：
  - `roadweaver`：3 × `{"channel":"roadweaver:map_access_sync","bytes":1}`（零事件 WARN）；
  - `the-graveyard-fabric`：4 × `{"channel":"graveyard:chronicle","bytes":2}`；
  - 其余 11 根 `[]`。
- **事件 WARN 仍 2 条（内容推进）**：
  - `cc-tweaked`：allow-block-break `state` null（需真实方块状态；未变）；
  - `streams-reflowing`：tick-end 从 `class_3218.method_14178 because <local2> null`
    推进为 `ServerChunkCache#randomState()`（`method_41248`）未建模；
  - 无 SERVER/JOIN/初始化/建壳 WARN；thermoo/cca 不在 13 根重型闭包内，屏幕已清零。

## 3. 残余边界（本轮实测暴露 / 仍未建模）

- **streams 地形/噪声引擎**：`ServerChunkCache.randomState()`（`method_41248`）/
  `RandomState` / noise router / surface system 未建模；这是 streams tick-end 唯一剩余
  屏幕 WARN，需真实地形随机状态（工作量大于对象壳）。
- **cc allow-block-break**：重型 WARN 中 `state` 为 null；破坏事件需真实方块状态视图。
- **Fabric 自定义内建注册表**：根回退已实现但当前屏幕未命中（thermoo 走动态注册表）；
  真正通过 `buildAndRegister()` 注册且被模组查询的内建注册表待后续案例验证。
- **动态注册表内容**：Java 侧仍为空（原版 + Fabric 动态注册表都无数据包条目；原生 C++ 世界
  生成数据未桥接）。
- 既有：`DimensionDataStorage` 仅内存；`getGenerator`/区块内容未建模；WorldData
  feature flags 空掩码/游戏规则默认值/天气写入未桥接；CreativeModeTabs 无操作；
  CCA Scoreboard 构造器注入未落地（手动容器）；fish 枚举扩展 mixin；Component 流 codec；
  `PacketSender`；DataFixers VerifyError；ChunkHolder `updateFutures*`；ARM64 等不变。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
MCCHAJIAN_CMD_DEBUG=1 python -B -X utf8 tools/server-bench/heavy_join_probe.py \
  --slug streams-reflowing --shadow build/fabric-r12z/classes-real-intermediary
```
