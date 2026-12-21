# 第 105 轮（B4-48）：动态注册表空视图 + LevelData/RespawnData 真实世界状态

基线：`4daf878`（B4-47；`screen-2ll9vbxr`：`large 19 32 0 658`、19/19、95/95、targets 469、
WARN 10；`rel-r104` 9/9 exit=0；`join-r104-final.log` 13/13 JOIN_OK、JOIN WARN 0、
事件 WARN 6、roadweaver 3 × `map_access_sync`、graveyard 4 × `chronicle`）。

本轮针对 B4-47 之后残余的「数据驱动动态注册表 not found」与「世界 LevelData 缺失」：
- farmers/friends/biomes SERVER_STARTING：`Registry minecraft:worldgen/template_pool not
  found in BuiltInRegistries`；
- roadweaver SERVER_STARTED：`worldgen/structure not found` → 补空视图后 `minecraft:dimension
  not found` → 再后 `Level.getLevelData()` null → `RespawnData` 访问器未建模；
- 其余：modernerb `MinecraftServer#registries()`、thermoo 自定义 `thermoo:environment`、
  cc `getWorldData`、cca scoreboard、streams tick `<local2>` null。

## 1. 实现

### 1.1 原版数据驱动动态注册表：真实存在但 Java 侧为空视图
- 新增 `DYNAMIC_REGISTRY_PATHS`（29 项原版数据驱动注册表）：`worldgen/biome`、
  `worldgen/configured_carver`、`worldgen/configured_feature`、`worldgen/placed_feature`、
  `worldgen/processor_list`、`worldgen/structure`、`worldgen/structure_set`、
  `worldgen/template_pool`、`worldgen/noise`、`worldgen/noise_settings`、
  `worldgen/density_function`、`worldgen/flat_level_generator_preset`、
  `worldgen/world_preset`、`worldgen/multi_noise_biome_source_parameter_list`、
  `dimension`、`dimension_type`、`enchantment`、`jukebox_song`、`painting_variant`、
  `banner_pattern`、`wolf_variant`、`cat_variant`、`frog_variant`、`chicken_variant`、
  `cow_variant`、`pig_variant`、`trim_pattern`、`trim_material`、`damage_type`。
- `registryAccessRegistry(key)`：内置注册表仍走真实 `BuiltInRegistries` 代理；动态注册表
  命中上述路径时返回 `emptyRegistryProxy`；**未知/自定义注册表（如 `thermoo:environment`）
  仍返回 null → `lookupOrThrow` 明确抛 not found**。
- `emptyRegistryProxy` 实现 `class_2378`（Registry）接口，按真实接口语义：
  - `key()` 返回真实 `ResourceKey`；`freeze()` 返回自身；`toString` 标明 `ShadowRegistry[empty:<id>]`；
  - 迭代/`stream()`/`keySet()`/`entrySet()`/`registryKeySet()`/`getTags()`/`getTagOrEmpty()`
    返回空集合/空流；`size()` 0；
  - `containsKey` false；`getValue`、`getKey`、`createIntrusiveHolder`、`wrapAsHolder` null；
    `get/getOptional/getAny/getRandom/getResourceKey` 返回 `Optional.empty()`；
  - `getValueOrThrow` 明确抛 `IllegalStateException("Missing element in empty registry <id>")`
    （不伪造条目）；`getId` -1；`register*` 等不可用返回 null。
- `registryAccessKeys()` / `registryAccessAll()` 纳入动态注册表 key 与空代理（真实
  RegistryAccess 的 key 集合/注册表流包含动态注册表，即使条目为空）。
- **语义边界（诚实）**：Java 侧动态注册表存在但**条目为空**；原生 C++ 世界生成数据未桥接到
  Java 注册表；查询不会抛 not found，也不会伪造任何模板/结构/生物群系条目。任何依赖真实
  worldgen 条目的逻辑仍会得到空集（需后续桥接 native 数据）。

### 1.2 LevelData（`class_5217`）与 RespawnData（`class_5217$class_12064`）
- `RealShadowSemantics` 重写 `Level.getLevelData()`（`method_8401`）→ `serverLevelData`：
  返回真实接口代理（`class_5217`）：
  - `getRespawnData`（`method_74893`）→ 真实 `RespawnData` 壳（`Unsafe.allocateInstance`
    + `shadowBind(ShadowMemory.allocate(16))`，与构造器 `super(16)` 一致）：
    - `comp_4915` = 真实 `class_4208`（GlobalPos，构造器 `(ResourceKey, BlockPos)`）：
      维度键取该 Level 的 `field_25176`（缺省 overworld）、坐标/yaw/pitch 取
      `NativeBridge.worldSpawn()` 真实出生点（不可用时用 (0,64,0)/0/0 初始值，不伪称读取
      level.dat）；`comp_4917` yaw、`comp_4916` pitch；
  - `getGameTime`（`method_188`）→ `NativeBridge.worldtimeGameTime()`；
    `getDayTime`（`method_217`）→ `NativeBridge.worldtimeDayTime()`（非 tick 线程/原生
    不可用时回退 0，不编造时间）；
  - `getDifficulty`（`method_207`）→ `NativeBridge.worldDifficulty()`（0..3）映射
    `class_1267` 的 `PEACEFUL/EASY/NORMAL/HARD` 真实枚举；
  - `isRaining/isThundering/isHardcore/isDifficultyLocked` 返回 false；
    `setRaining/fillCrashReportCategory` 无操作（天气写入/崩溃报告未桥接）。
- 新增目标 `class_5217$class_12064`（RespawnData）重写访问器：
  - `pos`（`method_74897`）→ `respawnDataPos`（GlobalPos.comp_2208）；
  - `dimension`（`method_74894`）→ `respawnDataDimension`（GlobalPos.comp_2207）；
  - `comp_4915`/`comp_4917`/`comp_4916` → GlobalPos/yaw/pitch 字段读取。

## 2. 单根实测（真实失败 → 进展）

### 2.1 roadweaver（SERVER_STARTED 逐步推进 → 零 WARN）
1. 动态空注册表前：`worldgen/structure not found`；
2. 加入动态空视图后：`Registry minecraft:dimension not found`（`dimension` 未列入）；
3. 加入 `dimension` 后：`Level.getLevelData()` 为 null → `RespawnData.getRespawnData()` NPE；
4. 建 LevelData 代理 + RespawnData 后：`RespawnData#pos()` 未建模（`method_74897`）；
5. 补 RespawnData 访问器后：**roadweaver 单根零事件 WARN**、`failed=[]`、
   `custom_payloads_received` = 3 × `roadweaver:map_access_sync`；JOIN/SERVER_STARTED/
   SERVER_STOPPING/tick-end 全部真实执行完成。
- 说明：空动态注册表使 `discoverFromLevel` 得到空 structure 集合（不伪造结构）；出生点/时间/
  难度来自宿主真实状态（`worldSpawn`/`worldtime`/`worldDifficulty`）；这是「空注册表 + 真实
  LevelData」下的真实完成，不代表 Java 侧拥有 worldgen 条目。

### 2.2 单根动态注册表效果（屏幕观察）
- farmers-delight / friends-and-foes / biomeswevegone 的 SERVER_STARTING
  `worldgen/template_pool` WARN 全部消失（空注册表查询不再抛 not found）；
- roadweaver SERVER_STARTED `worldgen/structure`/`dimension` WARN 消失（见 2.1）。

### 2.3 构建与自测
- 构建成功；`MixinSelfTest` **PASS 153 / FAIL 0**。

### 2.4 全量屏幕（最终 `screen-h3c30779/large/screen.log`）
- 摘要：`large 19 32 0 661`；`discovered=110 skipped=15 loaded=95 initialized=95
  failed=0 jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **661 MiB**。
- 织入统计与 B4-47（`screen-2ll9vbxr`）同口径对比：applied 469、inject skipped 244、
  modifyArg skipped 34、VerifyError 2、interface 172、transform 461、spec skipped 45、
  direct unavailable 1 —— **全部不变**；新增 `class_5217$class_12064` 目标未引入
  新 VerifyError/初始化失败，无 `[world]` 建壳失败。
- 事件 WARN **10→6**（清除 4 类）：
  - 已清除：farmers/friends/biomes 的 `worldgen/template_pool`（3 条）、roadweaver
    `worldgen/structure`（1 条）；
  - 剩余 6 条：modernerb SERVER_STARTING `MinecraftServer#registries()`
    （`LayeredRegistryAccess` 未建模）、cc SERVER_STARTED `getWorldData`
    （`MinecraftServer.method_27728()` null）、thermoo SERVER_STARTED
    `thermoo:environment not found`（自定义注册表未注册）、cca SERVER_STARTED/STOPPED
    `ComponentProvider`（getScoreboard 未建模）、streams tick-end `<local2>` null
    （`class_3218.method_14178`）。

### 2.5 REL 9 项顺序回归（`build/rel-r105/`，`rel-r105-*.log`，11:46–11:55）

最终构建全部 9 项一次顺序通过（exit=0，无重试）：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（8521 ms，系统负载偏高；功能全过） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

### 2.6 重型 13 根真实进服（最终 `join-r105-final.log`，11:55–12:25）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过
  （无 command_tree 瞬时失败）；11 根 `world_command_only`、`roguelikedungeons`
  `command_only`、`streams-reflowing`/`roadweaver` `wire_only`。
- **逐根 `custom_payloads_received`**：
  - `roadweaver`：3 × `{"channel":"roadweaver:map_access_sync","bytes":1}`（JOIN 全程无 WARN）；
  - `the-graveyard-fabric`：4 × `{"channel":"graveyard:chronicle","bytes":2}`；
  - 其余 11 根 `[]`。
- **事件 WARN 仅 3 条（B4-47 重型 6 条 → 本轮 3 条）**：
  - `cc-tweaked`：SERVER_STARTED `getWorldData`（`MinecraftServer.method_27728()` null）
    + allow-block-break `state` null；
  - `streams-reflowing`：tick-end `<local2>` null（`class_3218.method_14178`）；
  - **roadweaver 零事件 WARN**（SERVER_STARTED 已从 `worldgen/structure` → 空动态注册表 +
    LevelData/RespawnData 完整走通）；farmers/friends 的 SERVER_STARTING 模板池 WARN 已消失；
  - 无 JOIN WARN、无 `cannot create`/初始化/nativePtr 错误。

## 3. 残余边界（本轮实测暴露 / 仍未建模）

- **动态注册表内容**：空视图（Java 侧无条目）；worldgen/biome/structure/template_pool 等真实
  数据只在原生 C++；依赖非空注册表条目的逻辑仍无内容可读（不抛 not found，但为空）。
- **自定义/模组注册表**：`thermoo:environment` 等仍 not found（自定义注册表未接入）；
  `MinecraftServer#registries()`（LayeredRegistryAccess）未建模 → modernerb SERVER_STARTING。
- **WorldData/Scoreboard**：`MinecraftServer.getWorldData()`、`getScoreboard()` 等未建模 →
  cc SERVER_STARTED、cca 组件。
- **天气/世界数据写入**：`LevelData.setRaining` 无操作、`isRaining/isThundering` 恒 false；
  `worldtime` 非 tick 线程回退 0；天气/存档写入未桥接。
- 既有：`DimensionDataStorage` 仅内存（不读/写磁盘）；`ServerChunkCache.getGenerator()`
  /`getChunk`/区块内容未建模 → streams tick `<local2>` null；fish `MixinDataFixTypes` 枚举
  扩展、Component 流 codec、`PacketSender`、DataFixers VerifyError、ChunkHolder
  `updateFutures*`、ARM64 等不变。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug roadweaver \
  --shadow build/fabric-r12z/classes-real-intermediary
```
