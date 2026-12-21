# 第 104 轮（B4-47）：DimensionDataStorage 内存数据存储 + SavedData 脏标记 + ServerChunkCache 空区块源

基线：`f0724bb`（B4-46；`screen-x440hixp`：`large 19 32 0 667`、19/19、95/95、
targets 469、WARN 11；`rel-r103c` 9/9 exit=0；`join-r103c-final.log` 13/13 JOIN_OK
failed=[]、WARN 10、JOIN WARN 3 均停在 `ServerLevel.getDataStorage()` null；
roadweaver 3 条 `map_access_sync`；tick-end 停在 `getChunkSource()` null）。

本轮针对 B4-46 的两条最大残余：
- `ServerLevel.getDataStorage()`（`method_17983`）返回 null → decocraft/graveyard/streams
  的 JOIN 监听器 `DimensionDataStorage.computeIfAbsent` NPE；
- `ServerLevel.getChunkSource()`（`method_14178`）返回 null → roadweaver/streams tick-end
  `ServerChunkCache.getChunkNow`/`getGenerator` NPE；`SavedData#setDirty()` 未建模。

## 1. 实现（真实对象壳 + 真实工厂/内存语义，不读不写磁盘持久化）

### 1.1 DimensionDataStorage（`class_26`）
- `serverLevelDataStorage`：分配真实 `class_26` 壳（`Unsafe.allocateInstance` +
  `shadowBind(ShadowMemory.allocate(40))`，与 `class_26.<init>() → super(40)` 一致），
  `field_134` 指向运行时缓存表。
- `RealShadowSemantics` 新增目标 `class_26`：
  - `method_17924`（computeIfAbsent(factory)）→ `dataStorageComputeIfAbsent`：
    key = `factory.comp_3644`（DataFixTypes 枚举，缺失时用 factory 身份）；命中缓存返回
    同一 `SavedData`；未命中调用 `factory.comp_3642`（`Supplier`）的 `get()` 创建真实
    `SavedData` 并写入缓存；
  - `method_20786`（get(factory)）→ `dataStorageGet`；
  - `method_123`（set(factory, data)）→ `dataStorageSet`。
- **语义边界（诚实）**：只实现内存态空存储：不读取世界 `data/*.dat` 旧数据、不把
  `SavedData` 写回磁盘；`computeIfAbsent` 对同一 factory 类型返回同一实例（真实缓存语义），
  新实例来自模组自己的 `SavedData` 构造器/Supplier。

### 1.2 SavedData 脏标记（`class_18`）
- 新增目标 `class_18`：`method_79`（isDirty）→ `savedDataIsDirty` 读 `field_72`；
  `method_80`（setDirty()）→ 置 `field_72=true`；`method_78(boolean)` → 写 `field_72`。
- 仅内存脏标记，不触发磁盘保存；避免 streams 的 `setDirty` 因未建模 dispatch 失败。

### 1.3 ServerChunkCache（`class_3215`）
- `serverLevelChunkSource`：分配真实 `class_3215` 壳（`allocateInstance` +
  `shadowBind(204)`，与 `class_3215.<init>() → super(204)` 一致）。
- `RealShadowSemantics` 新增目标 `class_3215`：
  - `method_21730`（getChunkNow(int,int)，返回 `class_2818`/LevelChunk）→ `serverChunkNow`
    返回 null：Java 侧没有已加载的 `LevelChunk`（host 区块在 C++ 世界；不伪造区块）。
- `ServerLevel.getChunkSource()`（`method_14178`）→ 上述壳。
- **未建模**：`getGenerator()`（`method_12129` → `class_2794` ChunkGenerator）、
  `getChunk(...)`、`getChunkFuture` 等仍按真实 dispatch 失败；因此依赖噪声生成器/区块内容
  的模组监听器仍会 WARN（不伪造地形/生成器）。

## 2. 单根实测（真实失败 → 进展）

### 2.1 roadweaver
- JOIN（OP / 非 OP / 重连）：全部 `fabric send flushed`，探针收到 **3 条**
  `roadweaver:map_access_sync`；JOIN 无 WARN。
- SERVER_STARTED：仍为 `Registry minecraft:worldgen/structure not found in
  BuiltInRegistries`（动态注册表 native-only，真实缺口）。
- **tick-end：无 WARN** —— 此前 `ServerLevel.getChunkSource()` 为 null；现在返回真实
  `ServerChunkCache` 壳，`getChunkNow(x,z)` 返回 null（未加载），监听器正确处理空区块后
  正常完成。
- 注：`getChunkNow` 返回类型实际为 `class_2818`（LevelChunk），首版按 `class_2791` 写错
  描述符导致未命中重写；修正后 dispatch 由 helper 接管（`method_21730` 不再进 C++）。

### 2.2 decocraft
- JOIN：`failed=[]`，**零事件 WARN** —— `player.level().getDataStorage()` 非空，
  `computeIfAbsent` 经真实 factory 创建 `SavedData` 成功，监听器走完；无出站载荷。

### 2.3 the-graveyard-fabric
- JOIN：`failed=[]`，**零事件 WARN**；探针真实收到 **4 条** `graveyard:chronicle`
  （各 2 字节）—— 墓园模组通过 `getDataStorage().computeIfAbsent(Chronicle)` 创建/取回
  数据，并在加入时通过 Fabric S2C 网络把 Chronicle 同步给客户端；B4-45 的出站
  custom_payload 路径被真实重型模组数据同步使用。
- 局限：Chronicle 数据为内存态（未从世界存档加载/保存）。

### 2.4 streams-reflowing
- 初测 JOIN 越过 `getDataStorage()` 后失败于
  `SavedData#setDirty()V` 未建模；补齐脏标记后 JOIN 无 WARN，`failed=[]`。
- tick-end 仍 WARN：`Cannot invoke "class_3218.method_14178()" because "<local2>" is
  null` —— 该模组 tick 逻辑在某个本地 `ServerLevel` 变量为 null 时直接取区块源
  （位于其噪声/地形引擎路径；本轮未查到该 local 的赋值来源，不臆测修复）。
- 无出站载荷（`custom=[]`）。

### 2.5 构建与自测
- 构建成功；`MixinSelfTest` **PASS 153 / FAIL 0**。

### 2.6 全量屏幕（最终 `screen-2ll9vbxr/large/screen.log`）

- 摘要：`large 19 32 0 658`；`discovered=110 skipped=15 loaded=95 initialized=95
  failed=0 jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **658 MiB**。
- 织入统计与 B4-46（`screen-x440hixp`）同口径对比：applied 469、inject skipped 244、
  modifyArg skipped 34、VerifyError 2、interface 172、transform 461、spec skipped 45、
  direct unavailable 1 —— **全部不变**；新增 `class_26`/`class_3215`/`class_18` 目标未引入
  新 VerifyError/初始化失败，无 `[world]` 建壳失败、无 `cannot create ServerLevel shell`。
- 事件 WARN **11→10**：
  - SERVER_STARTING ×4（farmers/friends/biomes 的 `worldgen/template_pool`、modernerb
    `MinecraftServer#registries()`）；
  - SERVER_STARTED ×4（roadweaver `worldgen/structure`、cc `getWorldData`、thermoo
    `thermoo:environment`、cca scoreboard）—— **modernerb SERVER_STARTED 的
    `ServerLevel.getChunkSource()`/`getGenerator()` WARN 消失**（区块源壳非空）；
  - tick-end ×1（streams：`class_3218.method_14178()` 的 `<local2>` 为 null）；
  - SERVER_STOPPED ×1（cca scoreboard）。

### 2.7 REL 9 项顺序回归（最终 `build/rel-r104/`，`rel-r104-*.log`，10:47–10:56）

最终构建全部 9 项一次顺序通过（exit=0，无重试）：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2601 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

### 2.8 重型 13 根真实进服（最终 `join-r104-final.log`，10:56–11:27）

- **13/13 `JOIN_OK`、13/13 `bridge_ok=true`**；11/13 一次 `failed=[]`；`artifacts`、
  `farmers-delight-refabricated` 在合并批次中仅 `client.command_tree_received` 失败
  （探针偶发未捕获 `Declare Commands(0x10)`，与此前 cc/magic/roadweaver 同类瞬时噪声；
  两根单根重跑均 **`failed=[]`**，farmers 仅余自身 `worldgen/template_pool` WARN）。
  - `artifacts` 重跑：`failed=[]`、`custom=[]`，零 WARN；
  - `farmers` 重跑：`failed=[]`、`custom=[]`，仅 `SERVER_STARTING` template_pool WARN。
- **逐根 `custom_payloads_received`**：
  - `roadweaver`：3 × `{"channel":"roadweaver:map_access_sync","bytes":1}`；
  - `the-graveyard-fabric`：4 × `{"channel":"graveyard:chronicle","bytes":2}`；
  - 其余 11 根 `[]`。
- **事件 WARN 仅 6 条（B4-46 重型 10 条 → 本轮 6 条；JOIN WARN 3 → 0）**：
  - SERVER_STARTED ×2：cc `getWorldData`、roadweaver `worldgen/structure`；
  - SERVER_STARTING ×2：farmers/friends `worldgen/template_pool`；
  - tick-end ×1：streams `<local2>` null（`class_3218.method_14178`）；
  - allow-block-break ×1：cc `state` null；
  - **所有 13 根的 JOIN 监听器均无 WARN**（decocraft/graveyard/streams 均越过
    `getDataStorage()` 并完成数据创建/同步）；roadweaver tick-end 无 WARN。

## 3. 残余边界（本轮实测暴露 / 仍未建模）

- **数据持久化**：`DimensionDataStorage` 不读磁盘、不落盘；`SavedData` 仅内存态
  （`setDirty` 不触发保存），重进世界/重启后模组数据不保留。这是与真实服务端存储的
  明确差距（世界名/路径已有 `serverWorldPath`，但 NBT 旧数据反序列化/保存未做）。
- **区块/生成器**：`ServerChunkCache.getGenerator()`（`method_12129`）、`getChunk(...)`、
  `ChunkGenerator`/噪声/生物群系/结构生成未建模；streams tick-end 仍停在本地 level 为
  null 后取区块源；任何读取区块内容/方块实体/光照的监听器仍会失败。
- **动态世界生成注册表**：`worldgen/template_pool`（farmers/friends/biomes）、
  `worldgen/structure`（roadweaver SERVER_STARTED）、`thermoo:environment`、
  `MinecraftServer#registries()` 等仅 native 侧；`getChunkSource().getGenerator()`
  缺失使 modernerb SERVER_STARTED 止于 `class_3215.method_12129`。
- 其它既有：`getWorldData/getScoreboard`、cca scoreboard、allow-block-break
  `state`、fish `MixinDataFixTypes` 枚举扩展、Component 流 codec、`PacketSender`、
  DataFixers VerifyError、ChunkHolder `updateFutures*`、ARM64 等不变。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
for slug in roadweaver decocraft the-graveyard-fabric streams-reflowing; do
  python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug "$slug" \
    --shadow build/fabric-r12z/classes-real-intermediary
done
```
