# 第 103 轮（B4-46）：ServerLevel / MinecraftServer 世界状态真实视图 + Level 维度键 + ChunkPos/实体位置

基线：`2730eb5`（B4-45；`screen-hdie_kb2`：19/19 root init、95/95 初始化、applied 469、
targets 469、RSS 670；`rel-r102b` 9 项全绿；`join-r102b-final.log` 13/13 JOIN_OK
failed=[]；roadweaver 首个 OP join 真实发出 map_access_sync）。

本轮针对 B4-45 残余的核心阻塞：**世界对象/服务器状态未建模**：
- `ServerPlayer#level()`（method_51469）未建模 → decocraft/streams/graveyard/roadweaver
  非 OP 进服的 JOIN 均 WARN 在此；
- `MinecraftServer#getLevel/getAllLevels/getPlayerList` 未建模 / `Level.OVERWORLD/
  NETHER/END` 静态键为 null → roadweaver SERVER_STARTED `getLevel(null)`、
  SERVER_STOPPING `getAllLevels()` NPE、tick-end `getPlayerList()` NPE；
- `Entity.chunkPosition/blockPosition/level`、`ChunkPos` 数学未建模 → tick-end 后续 NPE。

## 1. 实现（真实对象壳 + 真实位置/维度数据，不编造坐标）

### 1.1 Level 维度静态键（`Level.OVERWORLD/NETHER/END`）
- `ShadowClassLoader` 定义 `class_1937` 后调用 `RealShadowRuntime.registerClass`；
  新增 `seedLevelDimensionKeys`：把 `field_25179/25180/25181` 播种为真实 `ResourceKey`
  （registry `minecraft:dimension`，identifier `minecraft:overworld` /
  `minecraft:the_nether` / `minecraft:the_end`）；仅填仍为 null 的字段。
- 之前模组读 `Level.OVERWORLD` 得到 null，`getLevel(null)` 报
  “null reference argument”；现在为稳定真实键对象。
- **真实失败与修复**：初版 `seedLevelDimensionKeys` 把 `"minecraft:overworld"` 传给
  `dimensionKey`，而后者无条件再拼 `"minecraft:"`，产生非法
  `minecraft:minecraft:overworld`；单根 roadweaver 中播种异常被 catch 后静默失败
  （`Level.OVERWORLD` 仍为 null → `getLevel(null)` 提前返回，看似"无 WARN"）。合并屏
  `screen-fn1pmb59` 中暴露为 `cannot create ServerLevel shell overworld` 与 tick-end
  `ExceptionInInitializerError`；单根 `moderner-beta` 复现日志：
  `[world] seedLevelDimensionKeys failed: IllegalArgumentException: Non [a-z0-9/._-]
  character in path of location: minecraft:minecraft:overworld`。修复：`dimensionKey`
  规范化（已有 `minecraft:` 前缀不再重复）；复测 `moderner-beta` 单根
  （`screen-oaa4wjv9`）播种成功，SERVER_STARTED 进入 `getChunkSource` 真实缺口。

### 1.2 ServerLevel 壳（真实 `class_3218` 实例）
- `serverLevelFor(dimension)`：创建一次 `class_3218` 无参实例并缓存：
  - `field_13959` = 共享 `MinecraftServer` 门面（`serverFacade()`）；
  - `field_25176` = 该维度真实 `ResourceKey`。
- `RealShadowSemantics` 新增目标 `class_1937`（Level）/`class_3218`（ServerLevel）：
  - `method_27983`（dimension()）→ `levelDimensionKey` 读 `field_25176`；
  - `method_8503`（getServer()）→ `levelServer` 读 `field_13959`（未绑定返回 null）。
- 宿主支持三维度（overworld / the_nether / the_end）；`ServerLevel` 仅建模其已承载的真实
  状态（服务器/dimension/继承的 AttachmentTargetsMixin 接口）；未建模的世界方法仍按真实
  dispatch 失败，不伪造。

### 1.3 MinecraftServer 世界/玩家列表状态
- 新增 `RealShadowSemantics` 重写：
  - `method_3847`（getLevel(ResourceKey)）→ `serverGetLevel`：`minecraft:overworld` /
    `minecraft:the_nether` / `minecraft:the_end` 返回对应 ServerLevel 壳，未知维度返回
    null（与原版 getLevel 一致，不伪造维度）；
  - `method_3738`（getAllLevels()）→ `serverGetAllLevels`：三维度壳的不可变列表
    （实现 `Iterable`，真实 Iterable 语义）；
  - `method_3760`（getPlayerList()）→ `serverGetPlayerList`：真实 `class_3324`
    （PlayerList）无参实例（单例）；
  - `class_3324.method_14571`（getPlayers()）→ `playerListPlayers`：遍历
    `PlayerRegistry.online()`，为每个在线真实 `McPlayer` 创建连接绑定的 ServerPlayer 壳
    （`playerShellFor`，含 `field_13987` 连接 handler），不返回虚构玩家。
- `ServerPlayer.method_51469`（level()）→ `serverPlayerLevel`：按绑定 Bukkit 玩家的
  `World.Environment`（NETHER→the_nether、THE_END→the_end、其余→overworld）返回对应
  ServerLevel 壳；无世界信息回退 overworld，不猜测其它维度。

### 1.4 实体位置/世界与 ChunkPos 数学
- `Entity` 身份重写扩展：
  - `method_24515`（blockPosition()）→ `entityBlockPosition`：绑定玩家真实
    `Location.getBlockX/Y/Z` → 真实 `class_2338`（BlockPos）；未绑定玩家返回 null（不编造
    坐标）；
  - `method_31476`（chunkPosition()）→ `entityChunkPosition`：真实 `Location` 的
    `blockX>>4, blockZ>>4` → 真实 `class_1923`（ChunkPos）；未绑定返回 null；
  - `method_73183`（level()）→ `entityLevel`（绑定玩家按维度返回 ServerLevel 壳）。
- 新增目标 `class_1923`（ChunkPos）重写（真实 MC 位运算语义）：
  - `method_8331(II)J`（asLong）→ `((long)x<<32)|(z&0xffffffffL)`；
  - `method_8324()J`（toLong）→ 读 `field_9181`/`field_9180`；
  - `method_8325(long)/method_8332(long)`（getX/getZ）→ 高/低 32 位；
  - `method_8326/8328/8327/8329`（min/max block X/Z）→ `(chunk<<4)` 与 `+15`。

## 2. 实测（roadweaver 单根，真实失败 → 进展）

### 2.1 世界状态第一版（Level 键 + ServerLevel 壳 + getLevel/getAllLevels/getPlayerList）
- **JOIN 全部无 WARN**（seed 修复后）：
  - 首次 OP 进服 `fabric send flushed target=1`；
  - 第二次非 OP 进服 `fabric send flushed target=2` —— 此前非 OP 在 `player.level()` 处
    NPE；现在 `player.level().getServer()` → `getPolicy(server)` → `getStorageLevel`
    （`getLevel(OVERWORLD)`）→ 空 attachment → DEFAULT policy → 发送 `allowed=false`
    载荷；
  - 重连 target=4 同样 `flushed`；探针 `custom_payloads_received` 收到 3 条
    `roadweaver:map_access_sync`（首次/非 OP/重连，每次 1 字节 boolean）。
  - 注：第三次连接 target=3 在首屏未完成前被探针关闭 → `fabric send dropped ... after
    60 ticks`（真实连接已断，未伪称送达）。
- **SERVER_STOPPING 无 WARN**：`getAllLevels()` 返回三维度壳列表，清理逻辑正常完成。
- **SERVER_STARTED**：seed 修复后 `getLevel(OVERWORLD)` 返回真实 ServerLevel 壳，
  `discoverFromLevel(level)` 先失败于 `level.registryAccess()` 为 null（`access is null`
  → `RegistryAccess.lookupOrThrow` NPE）；随后建模 `Level.registryAccess()`
  （`field_42475`/`method_30349` → 真实 RegistryAccess）后，真实失败变为
  `Registry minecraft:worldgen/structure not found in BuiltInRegistries` —— 即
  dynamic 世界生成注册表仍只在 native 侧（诚实 WARN，不伪造结构）。
- **tick-end**：`chunkPosition()` 最初 null → 建模后越过 `ChunkPos.asLong(II)` 未建模
  → 补齐 ChunkPos 数学后最终停在
  `ServerLevel.getChunkSource()`（`class_3218.method_14178()`）返回 null →
  `ServerChunkCache.getChunk`（`class_3215.method_21730(II)`）NPE。
  - 这是下一层真实世界数据缺口：需要 Java 侧真实区块/方块实体视图（供
    `SignTextService.onChunkReady` 读取路牌/方块）；未伪造 chunk 数据。
- roadweaver 单根最终结果（`build/heavy-join/roadweaver/result.json`）：
  - `failed=[]`、`JOIN_OK`、`bridge_ok=true`、`content_state=wire_only`；
  - `evidence.custom_payloads_received` = 3 × `{"channel":"roadweaver:map_access_sync",
    "bytes":1}`；
  - `/roadweaver mapaccess info` 正常返回（`registered_other` 但 expectation met）。
- 构建成功；`MixinSelfTest` **PASS 153 / FAIL 0**。

### 2.2 单根 `moderner-beta`（合并屏失败复现 / 修复确认）
- 初版 seed 失败：`screen-fn1pmb59/large` 中 modernerb SERVER_STARTED
  `cannot create ServerLevel shell overworld`、tick-end `ExceptionInInitializerError`、
  roadweaver SERVER_STOPPING 同样无法建壳；
- 修复 `dimensionKey` 后 `screen-oaa4wjv9/moderner-beta`：`moderner-beta 1 2 0 281`、
  `strict root-init=1/1 ok`；SERVER_STARTED 的 WARN 变为
  `ServerLevel.getChunkSource()` 相关未建模（`class_3215.method_12129`），无初始化错误。
- 第二个合并屏失败（`screen-q7rbo8wt`）：`dimensionKey` 修复后仍 `cannot create ServerLevel
  shell overworld: InvocationTargetException`，堆栈定位到 `class_3218.<init>` 的构造器注入
  `fishofthieves` `BaitPreserveSavedData.<clinit>` → `FOTDataFixTypes.SAVED_BAIT_PRESERVE`
  → `Enum.valueOf(class_4284, "FISHOFTHIEVES_SAVED_BAIT_PRESERVE")` 抛
  `No enum constant`：fish 的 `MixinDataFixTypes` 枚举扩展（向 `class_4284` 追加枚举常量）
  未被 Mixin 引擎支持，合并包里一构造 ServerLevel 就触发该无关初始化失败。
- 修复：`serverLevelFor` 改用 `allocateShadowInstance` **绕过构造器**分配 `class_3218`
  （不执行任何模组构造器注入），再 `shadowBind(ShadowMemory.allocate(680))` 绑定与
  `class_3218.<init>() → super(680)` 相同的真实 shadow 内存；并设置
  `field_13959/field_25176/field_42475`。未建模的世界方法仍走真实 C++ dispatch
  （有绑定内存，不再出现 nativePtr=0 错误）。这同时避免为了建世界壳而依赖任意模组的
  构造器 hook；fish 枚举扩展仍是独立未支持项（不阻断世界壳）。

### 2.3 全量屏幕（最终 `screen-x440hixp/large/screen.log`）

- 摘要：`large 19 32 0 667`；`discovered=110 skipped=15 loaded=95 initialized=95
  failed=0 jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **667 MiB**。
- 织入统计与 B4-45（`screen-hdie_kb2`）同口径对比：applied 469、inject skipped 244、
  modifyArg skipped 34、VerifyError 2、interface 172、transform 461、spec skipped 45、
  direct unavailable 1 **全部不变**；新增 `class_1937/class_3218/class_3324/class_1923`
  目标未引入新 VerifyError/初始化失败。
- 事件 WARN 从 12 条降为 **11 条**（roadweaver SERVER_STOPPING 已修复，无新增）：
  - SERVER_STARTING ×4：farmers/friends/biomes 的 `worldgen/template_pool` 动态注册表、
    modernerb `MinecraftServer#registries()`；
  - SERVER_STARTED ×5：roadweaver `worldgen/structure` 动态注册表、cc `getWorldData`、
    thermoo `thermoo:environment`、cca `getScoreboard`、modernerb
    `ServerLevel.getChunkSource()`（`class_3215.method_12129` null）；
  - tick-end ×1：`ServerLevel.getChunkSource()`（`class_3218.method_14178` null）；
  - SERVER_STOPPED ×1：cca scoreboard。
- 合并屏历史失败（`screen-fn1pmb59` seed 双前缀；`screen-q7rbo8wt` fish 构造器 hook）均在
  最终 `screen-x440hixp` 中消除：无 `cannot create ServerLevel shell`、无
  `ExceptionInInitializerError`、无 nativePtr=0。

### 2.4 REL 9 项顺序回归（最终 `build/rel-r103c/`，`rel-r103c-*.log`，09:52–10:00）

最终构建全部 9 项一次顺序通过（exit=0，无重试）：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（1674 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

- 说明：中间构建（`build/rel-r103/`，09:31–09:39）同样 9 项 exit=0、selftest 504/504
  （1728 ms）、command 466/466；最终构建（含 `serverOverworld`/shadowBind 修复）
  复跑全绿。

### 2.5 重型 13 根真实进服（最终 `join-r103c-final.log`，10:00–10:29）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**；11 根 `world_command_only`、
  `roguelikedungeons` `command_only`、`streams-reflowing`/`roadweaver` `wire_only`。
- **逐根 `custom_payloads_received`**：仅 `roadweaver` 收到 3 条
  `{"channel":"roadweaver:map_access_sync","bytes":1}`（首次 OP / 非 OP / 重连），其余 12 根 `[]`。
- **事件 WARN 10 条**（B4-45 `join-r102b` 为 12 条；roadweaver SERVER_STOPPING 消失、
  roadweaver JOIN 全部成功）：
  - `roadweaver`：SERVER_STARTED `worldgen/structure` 动态注册表未建模；tick-end
    `ServerLevel.getChunkSource()`（`method_14178`）null；
  - `decocraft` / `streams-reflowing` / `the-graveyard-fabric`：JOIN 从
    `ServerPlayer#level()` 越过到 `ServerLevel.getDataStorage()`
    （`class_3218.method_17983()`）返回 null → `DimensionDataStorage.computeIfAbsent`
    （`class_26.method_17924`）NPE；streams tick-end 同样 `getChunkSource` null；
  - `farmers-delight` / `friends-and-foes`：SERVER_STARTING `worldgen/template_pool`
    动态注册表；`cc-tweaked`：SERVER_STARTED `getWorldData` + allow-block-break `state`；
  - 无 `cannot create ServerLevel shell`、无 `ExceptionInInitializerError`、无
    `nativePtr=0`、无 SERVER_STOPPING/STOPPED WARN。
- 结论：**join 监听器 4 条 WARN → 3 条且全部越过 `player.level()`**；roadweaver 的 JOIN/
  SERVER_STARTED 世界对象阶段全部真实执行（仅余动态注册表/区块源缺口）；tick-end
  `getPlayerList()` 已返回真实在线玩家绑定壳，监听器越过玩家/区块坐标进入
  `getChunkSource`。

## 3. 残余边界（本轮实测暴露 / 仍未建模）

- **世界区块数据**：`ServerLevel.getChunkSource()` / `ServerChunkCache.getChunk*` /
  `LevelChunk` / 方块实体（路牌等）未建模；roadweaver tick-end 的
  `SignTextService.onChunkReady` 等读取区块内容失败（真实 WARN）。这是 Java 世界数据
  桥的下一个主体，工作量大于本轮。
- **其它世界方法**：`ServerLevel` 仅 `dimension/getServer`（及继承 AttachmentTargets 接口）
  可用；`getBlockState/setBlockState/getChunk/...` 仍按真实 dispatch 失败；
  `MinecraftServer.overworld()/getScoreboard()/getWorldData()` 未建模。
- JOIN 残余：streams/decocraft/graveyard 在 `player.level()` 之后进入各自世界/同步逻辑
  （如 streams `level.getServer().overworld().getChunkSource().getDataStorage()`），仍会
  在未建模世界方法处 WARN（见重型结果）；roadweaver join 已完全无 WARN。
- 动态世界生成注册表（biome/template_pool）只在 native；Component 流 codec
  （`class_8824.field_48540`）未建模（CC 表格仍走文本回退）；`PacketSender` 为空；
  `getWorldData/getScoreboard`、fish/cc DataFixers VerifyError、ChunkHolder
  `updateFutures*`、ARM64 等既有阻塞不变。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug roadweaver \
  --shadow build/fabric-r12z/classes-real-intermediary
```
