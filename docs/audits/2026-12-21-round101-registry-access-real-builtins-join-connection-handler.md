# 第 101 轮（B4-44）：真实 BuiltInRegistries 支撑的 RegistryAccess + join/quit 连接 handler/玩家身份语义

基线：`2236db2`（B4-43；`screen-e3vo9z2q`：19/19 root init、95/95 初始化、abstract/interface 0、
applied 878、targets 469、RSS 650；`join-r100-final.log`：13/13 JOIN_OK、13/13 failed=[]；
`rel-r100` 全绿）。

本轮针对 B4-43 暴露的真实事件残余做两类推进：
1. **RegistryAccess 不再是空代理**：`MinecraftServer.registryAccess()` 现在解析到
   `BuiltInRegistries` 的真实 Registry 代理（89 个静态注册表，读写同一 RegistryData）；
   `lookupOrThrow/registryOrThrow/lookup/listRegistryKeys/registries/freeze` 均真实语义；
   动态世界生成注册表（biome / template_pool 等只在 native 侧）仍明确抛
   `IllegalStateException`，不返回空壳冒充。
2. **join/quit 事件的真实连接 handler 与玩家身份**：`ServerPlayConnectionEvents.JOIN/
   DISCONNECT` 不再传 null handler；构造 `class_3244` 连接 handler 壳（`field_14140` /
   `getPlayer()` 绑定进服玩家壳），并建模 `Entity/Player` 的 name/UUID/GameProfile/
   permissions、`ServerPlayer.sendSystemMessage`；使 join 监听器越过 null handler 进入真实
   模组逻辑（随后暴露真正的下一层缺口：出站网络发送、ServerLevel/世界对象）。

## 1. 根因与目标（来自 B4-43 的真实 WARN）

全量屏幕 `screen-e3vo9z2q` / 重型 `join-r100-final.log` 的真实监听器失败：
- `templatePoolRegistry is null`（farmersdelight / friends&foes / biomeswevegone）、
  `biomeRegistry is null`（thermoo）：`server.registryAccess()` 是空代理，所有 lookup 返回
  null；
- `MinecraftServer#registries() LayeredRegistryAccess`（moderner_beta）：未建模；
- `MinecraftServer#getLevel` / `getAllLevels()` 为 null（roadweaver SERVER_STARTED/STOPPING）；
- `ServerPlayConnectionEvents.JOIN`：`handler` 为 null，监听器读
  `handler.field_14140` 或调用 `handler.method_32311()` → NPE；解码后 roadweaver 进入
  `MapNetworkFabric.syncMapAccess(player)` → `ServerPlayer.field_13987`（连接 handler）为 null
  → 发送网络包 NPE；streams 进入 `ServerPlayer#level()` 未建模；
- `CommandSourceStack.getServer()` 已返回门面，但门面 `registryAccess` 仍空、`getPlayerList`/
  `getScoreboard`/`getAllLevels` 等未建模。

## 2. 实现

### 2.1 真实 RegistryAccess（`RealShadowRuntime.serverRegistryAccess`）
- `registryAccessRegistry(ResourceKey)`：`registryIdText(key)` → 去掉 `minecraft:` 前缀 →
  `BUILTIN_PATH_TO_FIELD` → `builtinRegistryProxy(field)`（`BuiltInRegistries` 字段类型 +
  `builtinRegistry` 的 JDK Proxy；与 `BuiltInRegistries.X`、`Registry.register` 共用同一
  `RegistryData`）。
- 代理方法：
  - `method_30530` / `method_46751` / `method_46762`（registryOrThrow / lookupOrThrow）→
    真实 Registry 代理；未知 registry key 抛
    `IllegalStateException("Registry <id> not found in BuiltInRegistries ...")`；
  - `method_46759`（lookup）→ `Optional.ofNullable(registry)`；
  - `method_55282`（listRegistryKeys）→ 89 个内置注册表 `ResourceKey` 流；
  - `method_40311` / `method_62678`（registries/listRegistries）→ 全部真实 Registry 代理流
    （惰性构建一次；对应 `BuiltInRegistries` 静态字段；worldgen/biome、template_pool 等动态
    注册表不在此集合中，因为原版把它们放在动态世界生成层而非 BuiltInRegistries）；
  - `method_40316`（freeze）→ 自身。
- 边界：**动态注册表（biome/template_pool/configured_feature 等）仍在 native 侧**（
  `ModRegistrySync` 把它们登记进 C++ runtime registry；Java 侧没有对应 RegistryData），
  因此 `lookupOrThrow(Registries.TEMPLATE_POOL/BIOME)` 明确抛异常并记真实 WARN；本轮不
  伪造空/假条目。静态注册表（block/item/entity/feature/enchantment/...）查询可用真实
  `Registry` 内容。

### 2.2 连接 handler 与玩家身份
- `RealShadowRuntime`：
  - `playerShellFor(bukkitPlayer, playerClass)`：创建绑定 Bukkit 玩家的 ServerPlayer 壳并
    写入 `PLAYER_SENDERS`（`playerForSender` 复用）；
  - `connectionHandler(bukkitPlayer)`：创建 `class_3244`（ServerGamePacketListenerImpl）
    影子壳，`field_14140` 设为玩家壳；`connectionHandlerPlayer(handler)` 读取该字段；
  - `entityNameComponent` / `entityNameString` / `entityUuid` / `entityUuidString` /
    `playerGameProfile`：绑定玩家返回真实名字/UUID/GameProfile；未绑定实体返回
    Unknown/null/全零 UUID，不冒用身份；
  - `playerPermissions(player)`：复用 `permissionSetFor`（绑定 Bukkit 玩家的真实
    PermissionSet 代理，`hasPermission` 查 Bukkit 权限）；
  - `playerSendSystemMessage(player, component[, overlay])`：把 Component 文本经真实
    `commandSendText` 发回绑定 Bukkit 玩家（协议层 system_chat）。
- `RealShadowSemantics` 新增目标：
  - `net/minecraft/class_1297`（Entity）：`getName/getDisplayName`（method_5477/5476）、
    `getScoreboardName`（method_5820）、`getStringUUID`（method_5845）、`getUUID`
    （method_5667）；
  - `net/minecraft/class_1657`（Player）：除 `nameAndId` 外补 `getGameProfile`
    （method_7334）、`permissions`（method_75004）及 Entity 身份方法；
  - `net/minecraft/class_3222`（ServerPlayer）：`sendSystemMessage(Component)` /
    `sendSystemMessage(Component, boolean)`（method_64398/43502）、`permissions` 与身份方法；
  - `net/minecraft/class_3244`（ServerGamePacketListenerImpl）：`getPlayer`（method_32311）
    → `field_14140`。
- `FabricEventHooks`：
  - `onJoin(Object bukkitPlayer)` / `onQuit(Object bukkitPlayer)` 新重载（旧无参保留）；
    `PlayerEventDispatcher` 传真实 `join.player` / `quit.player`；
  - `Hook.dispatchConnection(bukkitPlayer)`：按 handler 接口 SAM 参数类型填充：
    `class_3244` → 真实连接 handler 壳；`MinecraftServer` → 共享门面；
    `PacketSender` 仍为 null（无出站 PacketSender 语义）；用
    `MethodHandle.invokeWithArguments(List)` 适配 2/3 参数签名（DISCONNECT 为 2 参，
    JOIN 为 3 参）。

## 3. 实际验证（真实失败 → 进展）

- **roadweaver join**：B4-43 `Cannot read field "field_14140" because "handler" is null`
  → 本轮越过 handler/玩家读取，进入 `MapNetworkFabric.syncMapAccess(player)`；随后失败于
  `ServerPlayer.field_13987`（玩家→连接的 handler 字段）为 null（`method_14364(Packet)` NPE）
  —— 出站 Fabric 网络发送路径未建模，如实 WARN；`failed=[]` 进服结果不变。
- **streams-reflowing join**：B4-43 `field_14140 handler null` → 本轮进入
  `ServerPlayer#level():LServerLevel` 未 curated dispatch（streams 的 join 逻辑需要真实
  ServerLevel），如实 WARN；`failed=[]` 不变。
- **farmersdelight SERVER_STARTING**：`Registry minecraft:worldgen/template_pool not found in
  BuiltInRegistries [path=worldgen/template_pool mapped=null keys=89]` 调试确认动态模板池
  不在 BuiltInRegistries；升级后错误改为明确的动态注册表未建模（见 §2.1），不伪造。
- 重建 `scripts/build-java-rt.ps1` 成功；`MixinSelfTest` **PASS 153 / FAIL 0**。
- 单根重跑（roadweaver/streams）：`JOIN_OK; root init; MOD WIRE DATA ONLY; failed=[]`；
  仅剩上述真实 WARN。

### 3.1 全量屏幕（`screen-6y70fthl/large/screen.log`）

- 摘要：`large 19 32 0 670`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **670 MiB**（B4-43 为 650；
  新增 `registryAccessAll()` 惰性构建 89 个 BuiltInRegistries 代理，增加约 20 MiB 常驻）。
- 与 B4-43（`screen-e3vo9z2q`）对比：targets 469、applied 878、interface-woven 170/0、
  abstract/interface 0、VerifyError 2、direct unavailable 1、inject skipped 244、modifyArg
  skipped 34、MRV skipped 24、spec 45、shadow 2、mixin skipped 33 **全部保持不变**；
  无新增初始化失败。
- 事件 WARN（11 API + 1 hook）仍在，但错误内容变化体现真实进展：
  - thermoo：`biomeRegistry is null` → `Registry thermoo:environment not found in
    BuiltInRegistries [path=thermoo:environment mapped=null keys=89]`（走到自定义动态注册表
    查询，暴露 mod 自定义 registry 也不在静态 BuiltInRegistries）；
  - farmersdelight/friends&foes/biomeswevegone：`templatePoolRegistry is null` →
    `Registry minecraft:worldgen/template_pool not found ...`（`registryAccess` 不再返回
    null；动态模板池不在 BuiltInRegistries）；
  - modernerb `MinecraftServer.registries()`（LayeredRegistryAccess）、roadweaver
    `getLevel(ResourceKey)`（ResourceKey 参数 null + 未建模 ServerLevel）、cc
    `getWorldData()/enabledFeatures`（CreativeModeTabs 未建模）、cca
    `getScoreboard()`（ComponentProvider）、tick-end `getPlayerList()` 仍为真实未建模项
    （WARN 隔离，不阻断初始化/进服）。

### 3.2 重型 13 根真实进服（`join-r101-final.log`，06:39–07:08）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**（与 B4-43 持平，无回归）；
  11 根 `world_command_only`、`roguelikedungeons` `command_only`、`streams-reflowing`/
  `roadweaver` `wire_only`。
- 耗时：cc-tweaked 106.5 s、artifacts 120.1 s、farmers-delight 105.9 s、magic-vibe 104.5 s、
  graveyard 155.0 s、streams 102.2 s、prefab 104.4 s、friends&foes 121.7 s、decocraft 122.6 s、
  roadweaver 101.7 s、roguelike 101.3 s、big-globe 228.3 s、fish 222.6 s。
- **join 监听器进展**（真实 WARN 证据）：
  - decocraft / streams-reflowing / the-graveyard-fabric：B4-43 的
    `handler null`（`field_14140` / `method_32311` NPE）全部消失；监听器已拿到真实
    handler/player，继续进入 `ServerPlayer#level():LServerLevel` 未 curated dispatch
    （需要真实 ServerLevel/世界对象）——
    `UnsupportedOperationException: shadow: ServerPlayer#level() ... methodId=0x4D483B5A`；
  - roadweaver：B4-43 `handler null` → 本轮进入 `MapNetworkFabric.syncMapAccess(player)`
    真实网络发送，失败于 `player.field_13987`（ServerPlayer 内连接 handler 字段）为 null 的
    `method_14364(Packet)` NPE（出站网络发送未建模）。
- 其它 WARN 与 B4-43/屏幕一致：farmersdelight `template_pool`（动态注册表）、cc
  SERVER_STARTED `getWorldData`、thermoo 等；tick-end `getPlayerList` 与 allow-block-break
  仍为真实未建模项；均隔离不阻断进服/命令。

### 3.3 REL 9 项顺序回归（`build/rel-r101/`，`rel-r101-*.log`，06:30–06:38）

本轮一次顺序跑中 8 项直接通过，`command_probe.py` 唯一失败项为
`plugins lists CommandStateProbe + DemoPlugin`（465/466：`/plugins` 回复在真实插件输出
`Server Plugins (2):` 后只捕到 `- CommandStateProbe 1.0.0` 一行，`DemoPlugin` 行缺失）；
**立即单跑同一命令重试 466/466 PASS、failed=[]、host_exit=0**（`rel-r101-command-retry.log`）。
该现象与以往轮次记录的插件输出/启动时序瞬时噪声同类（本轮运行时改动不触及插件列表/控制台
输出路径；重试同二进制同世界通过），保留首次失败与重试日志如实记录。

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2315 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | 首次 **465/466**（`plugins lists ...` 输出截断）；单跑重试 **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

- 说明：`command_probe` 重试结果在 `build/rel-r101/command-retry/result.json`；首次日志
  `rel-r101-command.log`、重试 `rel-r101-command-retry.log` 均保留。

## 4. 残余边界（本轮实测暴露）

- **动态世界生成注册表**（biome/template_pool/configured_feature/placed_feature 等）仍只在
  native `ModRegistrySync` 中；Java `RegistryAccess` 无法查询，farmersdelight 村莊结构、
  thermoo biome、friends&foes/biomeswevegone 的 SERVER_STARTING 仍失败（真实 WARN）。要真正
  可用需要：把动态注册表条目解析成真实 shadow 对象（StructureTemplatePool/Biome/...）或在
  Java 侧建立数据驱动 RegistryData；工作量较大，未在本轮伪造。
- **出站网络发送**：`ServerPlayNetworking.send(player, payload)` / `ServerGamePacketListenerImpl.send(Packet)`
  未建模；roadweaver join 的 `syncMapAccess`、可能的 CCA 组件同步仍失败；`PacketSender` 仍
  传 null。
- **ServerLevel / 世界对象**：`MinecraftServer.getLevel/getAllLevels/getPlayerList/getScoreboard/
  getWorldData` 仍返回 null 或无法派发；roadweaver `level()`、modernerb `getAllLevels()`、
  cca scoreboard、tick-end 玩家列表监听器仍失败（真实 WARN）。
- `RegistryAccess` 静态注册表内容目前仅包含已登记到 `RegistryData` 的条目（mod 注册 +
  少量 seeded vanilla 注册表）；未 seed 的 vanilla 静态注册表条目为空；世界生成注册表不
  在 Java 侧。
- 既有：fish `MixinV3439`/`MixinDataFixers`、cc `DataFixersMixin` VerifyError、ChunkHolder
  `updateFutures*` 缺失；streams worldgen 仅 Java 注册；MappedRegistry remap/unmap 运行期
  路径未验。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug roadweaver \
  --shadow build/fabric-r12z/classes-real-intermediary
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug streams-reflowing \
  --shadow build/fabric-r12z/classes-real-intermediary
```
