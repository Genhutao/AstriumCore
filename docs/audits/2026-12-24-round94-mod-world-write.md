# 第 132 轮（round 94）：模组世界写接口 / 世界事实 / 可观测日志——roguelike `dungeon here` 推进到结构集动态注册表缺口

- 日期：2026-12-24（工作时段 07:50–10:30 +08:00）
- 目标：继续把重型模组从“可进服 / 可调配置命令”推进到真实世界中使用；本轮主攻 roguelike-dungeons 的 `/roguelike dungeon here`（真实写入世界），并补齐其真实依赖的 shadow 世界写接口、世界几何/维度事实、静态 ResourceKey 与运行时可观测性。
- 分支/提交：`protocol-393-play-verifier`（只推送该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件，本轮不暂存）。
- 轮次：goal round 94/128（goal 保持 active，不标完成）。

## 0. 结论（先看）

| 项 | round 93 基线（`cc6f589`） | **round 94（本轮）** |
| --- | --- | --- |
| MixinSelfTest | PASS 153 | **PASS 157 / FAIL 0**（`-Dmixtest.shadowDir=J:/MC-chajian/tools/codegen/gen-nms/build/tmp/compile-real -Dmcchajian.shadow.library=build/native/msvc-x64-rel/mcchajian_bridge.dll`） |
| `Level#setBlock` / `setBlockAndUpdate` | 未实现（C++ 表 `fn=nullptr`） | **已实现 C++ curated handler**（静默直写 store + slot refresh + 排队 Block Update 0x08；flags 不伪称） |
| `LevelReader#isEmptyBlock` | 未实现 | **已实现 C++ handler**（`mc_store_get==0`） |
| `Level.getMinY/getMaxY/getHeight/getSeaLevel` 等接口默认方法 | ServerLevel 壳槽位为 0 | **写入真实世界几何**：-64..319 / 高 384 / 海平面 63（下界 32） |
| `Level.dimensionTypeRegistration` + `BuiltinDimensionTypes` key | `null` → `WorldInfo.isOverworld` NPE | **真实 Holder + overworld/the_nether/the_end key**（供 `Holder.is` 判定） |
| `Holder.Reference/Direct.is(ResourceKey)` | 未实现（UOE） | **java_native 内联**（按 registry/identifier 语义比较；Direct=false） |
| `ChunkPos.hashCode/equals` | 未实现（`HashSet<ChunkPos>` UOE） | **java_native 内联**（真实 1.21.11 公式；ChunkSet 正常建集合） |
| `BuiltinStructureSets` / `BuiltinStructures` 静态 ResourceKey | 全部 `null`（`StructureLocator.<clinit>` List.of NPE） | **20 + 34 个静态 final key 由 runtime 写入**（Unsafe 静态写；先触发 `<clinit>` 再写） |
| 模组 SLF4J 日志 | 无 provider → NOPLogger，模组 catch 后写日志的异常全静默 | **真实 SLF4J 2.x provider**：`[mod-log] ERROR/WARN/INFO` 进宿主 stdout（`MCCHAJIAN_SLF4J_DEBUG` 开 debug/trace） |
| `/roguelike dungeon here` | 立即 NPE（isOverworld） | **推进到 `WorldInfo.getStructureLocation`：动态注册表 `minecraft:structure_set` 为空 → structure==null NPE**；仍无世界写入 |
| 重型 roguelike 目标 | MOD COMMAND ONLY（`/roguelike config reload`） | **MOD COMMAND ONLY**（`config reload` usable；`dungeon here` 阻塞在动态结构注册表，未伪造成功） |
| 重型 `--all` | 13/13 join，root init 全过 | **13/13 join，root init 全过**；最终跑 12/13 一次 clean，big-globe 已知 `command_tree` 瞬态 → 单根重试 clean（见 §5） |
| screen（large） | 19/19 init、95/95、targets 469 | **19/19 init、95/95、targets 469**（`large 19 32 0 675`） |
| REL r135（9 项） | r133 9/9 | **9/9**（selftest 504/504、command 466、container 66、crafting 15、func-op 45、func-nonop 36、harvest 44、mob 14、dimension 14；func-nonop 首跑 1 项时序失败，单独重试 36/36） |
| worldgen 探针 | 84/84（no-bot）/ 92/92（full） | **84/84 / 92/92**（未改 worldgen 代码，回归通过） |

**诚实结论**：本轮把 `/roguelike dungeon here` 的失败链从“isOverworld 立即 NPE”推进到**真正的数据驱动注册表缺口**（`minecraft:structure_set` 无数据 → `StructureSet` 为 null）；地下城**尚未实际生成/写入方块**。本轮新增的 `Level#setBlock` 世界写 handler 已编译进 C++ 分发表并有完整实现，但**尚未被模组路径实际走到**（canSpawn 在写世界前阻塞）；不得宣称“已在世界中生成地下城”。面上收益是：补齐了世界写/几何/维度/结构集静态 key/ChunkPos 语义与 SLF4J 可观测性，下一层的真实缺口已由真实模组日志完整暴露。

## 1. 本轮改动

```
 M native/src/bridge/shadowdispatch.cpp            +101   （世界写 handler + trace 诊断）
 M tools/codegen/gen-nms/dispatch/curated-methods.txt +24 （6 条新规则）
 M java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java +170（几何/维度/静态 key）
 M scripts/build-java-rt.ps1                       +4/-1 （递归复制 rt 资源含 META-INF/services）
 M tools/server-bench/heavy_join_probe.py          +1/-1 （env 白名单加 MCCHAJIAN_SHADOW_TRACE）
 A java/rt/src/com/mcchajian/rt/log/Slf4jBridgeProvider.java  （SLF4J 2.x provider）
 A java/rt/src/com/mcchajian/rt/log/Slf4jBridgeFactory.java
 A java/rt/src/com/mcchajian/rt/log/Slf4jBridgeLogger.java
 A java/rt/resources/META-INF/services/org.slf4j.spi.SLF4JServiceProvider
```

构建产物（不入库，按既有方式重建）：`build/fabric-r12z` shadow 树重建（含 java_native 内联、`classes-real-intermediary`），`tools/codegen/gen-nms/out/cpp` 与 `build/fabric-r12z/cpp` 的 dispatch 表一致（最终：`entries=38190, curated=239, cpp=239, java_native=1966, implemented=2205, fingerprint=0x55807477F5213032, layout=0x6BECA8462D450A65`；curated 5 条 unresolved 为本轮之前既有的无关条目）。

### 1.1 C++ 世界写分派（`native/src/bridge/shadowdispatch.cpp`，L2796+）

- `Level#setBlock(BlockPos,BlockState,int)` → `mc_shadow_h_level_set_block`；`Level#setBlockAndUpdate(BlockPos,BlockState)` → `mc_shadow_h_level_set_block_and_update`（同实现）。
  - 校验 receiver/`BlockPos`/`BlockState` 为 live shadow 对象，读 `BlockState.stateId` carrier（0..65535）。
  - 同状态返回 `false`（vanilla 语义）；否则 `mc_store_apply_silent(store,x,y,z,state)` 静默直写权威 C++ 段并 refresh slot（**不派发 EV_BLOCK2 破块/放块事件**，避免把模组世界写误派成 Bukkit BlockBreakEvent）；失败时给出明确 `fail(...)`（未装载区块/越界）。
  - 成功后 `mc::net::play_broadcast_block_update(x,y,z,state,-1)` 入队 Block Update(0x08)（tick 边界由既有播放态 flush 聚合/发送，同 tick 同 section ≥2 条走 0x52）。
  - `flags` 仅保留参数位：本运行时没有可暴露给模组写路径的独立光照/邻块更新调度，**不伪造 flags 分支**（注释写明）。
- `LevelReader#isEmptyBlock(BlockPos)`（Level 继承 default 方法）→ `mc_shadow_h_level_is_empty_block`：`mc_store_get == 0`。
- 另绑定同实现的接口/变体：`Level#setBlock(BlockPos,BlockState,int,int)`、`LevelWriter#setBlock(...int)`、`LevelWriter#setBlock(...int,int)`（模组可按 `LevelWriter` 接口或 4 参调用；4 参的 `recursion` 及 `flags` 均不伪造语义，只执行同一直写+广播）。
- `MCCHAJIAN_SHADOW_TRACE` 门控：`throw_unsupported` 与 handler failure 时把真实原因打到 stderr（host.log），供定位模组 catch 内部异常；不改变语义；heavy 探针 env 白名单已透传该变量（另 `MCCHAJIAN_CMD_DEBUG` 已在白名单，CommandBridge 会打印未捕获栈）。

### 1.2 curated 规则（`tools/codegen/gen-nms/dispatch/curated-methods.txt`，L2589+）

| 规则 | 类型 | 语义 |
| --- | --- | --- |
| `Level#setBlock:(BlockPos;BlockState;I)Z` / `setBlockAndUpdate` | cpp | 见 §1.1 |
| `Level#setBlock:(BlockPos;BlockState;II)Z`、`LevelWriter#setBlock:(BlockPos;BlockState;I)Z`、`LevelWriter#setBlock:(BlockPos;BlockState;II)Z` | cpp | 同一 handler（接口/4 参变体；flags/recursion 忽略，见 §1.1 说明） |
| `LevelReader#isEmptyBlock:(BlockPos)Z` | cpp | `state==0` |
| `Holder$Reference#is:(ResourceKey)Z` | java_native | key 非空且 registry/identifier 的 namespace+path 全部相等（runtime ResourceKey 未重写 equals，故按真实字段文本比较；Director 语义） |
| `Holder$Direct#is:(ResourceKey)Z` | java_native | vanilla `Holder.Direct.is(ResourceKey)` 恒 false |
| `ChunkPos#hashCode:()I` | java_native | `i=1664525*x+1013904223; i1=1664525*(z^-559038737)+1013904223; return i^i1`（真实 1.21.11 公式） |
| `ChunkPos#equals:(Object)Z` | java_native | `this==o` 或 x/z 字段相等 |

> 重要：`java_native` 规则只有**重生成 shadow Java 树**后才会内联到影子类；只重生成 C++ 表会得到 “implemented in Java (java_native, 0 JNI) and is not a valid native dispatch target”。本轮重建 `build/fabric-r12z`（`SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r12z`，52s，`FINGERPRINT: MATCH`）。

### 1.3 世界几何 / 维度事实 / 静态 key（`RealShadowRuntime.java`）

- `serverLevelFor` 给 ServerLevel 壳写 shadow 槽位（`ShadowMemory.writeI32`）：`getHeight=384`(slot 0)、`getMaxSectionY=19`(4)、`getMaxY=320`(8)、`getMinSectionY=-4`(12)、`getMinY=-64`(16)、`getSeaLevel=63`(20，下界 32)。`WorldEditor.findSurface` 从 320 起扫、`WorldInfo.getTopYInclusive/getBottomY` 得到真实边界。
- `BuiltinDimensionTypes.OVERWORLD/NETHER/END`（`class_7134.field_37666/67/68`）静态 key + `Level.field_36402` / shadow 槽位 80 写入 `Holder<DimensionType>`（`newHolderReference(dimKey, null)`；key registry=`minecraft:dimension_type`）。修复 `WorldInfo.isOverworld` 的 NPE。
- `seedStructureKeyStatics()`：映射自动生成 `BuiltinStructureSets` 20 字段与 `BuiltinStructures` 34 字段 → 小写 id；`newResourceKey(..., "minecraft:structure_set"/"minecraft:structure", ...)`。
  - 字段是 shadow `static final` → 反射 `Field.set` 抛 `IllegalAccessException: Can not set static final ...`；改用与 runtime 同一份 `Unsafe.putObject(staticFieldBase, staticFieldOffset, key)`，并调用 `setField_xxx` 静态槽位。
  - **类初始化顺序**：先 `Class.forName(c.getName(), true, loader)` 触发 `<clinit>` 再写；否则首个字段会被随后 `<clinit>` 重置（实测 `field_37146` 回读 null、`field_47410` 正常）。

### 1.4 真实 SLF4J 2.x 桥接（新日志能力）

- 现状（round 93）：classpath 只有 `slf4j-api`（2.0.16/2.0.17）、无 provider；`Log4j API could not find a logging provider`。模组在命令/事件里 `catch (Exception)` 后 `LOGGER.error(...)` 的内容全部被 NOPLogger 吞掉（roguelike `getDungeonHere` 正是 `try { generate } catch (Exception e) { LOGGER.error(...); stack.forEach(LOGGER::error) }`）。
- 新增：`com.mcchajian.rt.log.Slf4jBridgeProvider`（implements `SLF4JServiceProvider`）+ `Slf4jBridgeFactory` + `Slf4jBridgeLogger`（extends `AbstractLogger`），经 `META-INF/services/org.slf4j.spi.SLF4JServiceProvider` 发现；error/warn/info 始终输出，debug/trace 由 `MCCHAJIAN_SLF4J_DEBUG` 门控；带 Throwable 打印完整栈；格式 `[mod-log] LEVEL logger - msg`，写宿主 stdout（host.log）。
- `scripts/build-java-rt.ps1` 资源复制由“仅根文件”改为递归（保留 `vanilla-data.zip` 根文件并带入 `META-INF/services`）。
- 直接效果：本轮所有下层缺口都由真实模组自己的日志暴露（不再靠猜）；screen 中新增 10 条真实模组 WARN（fish-of-thieves 1 条 Simple Spawning Condition pack；roadweaver 9 条 `StructureIndexService: scan tile failed tile=[...]`，反映结构/动态数据缺失，原因未单独验证）。
- 注意：screen WARN 统计由“hook/event WARN 1”变为“总 11 行 = hook/event 1 + mod-log 10”；`large 19 32 0 675` / root init 19/19 不变（两次 build 的 RSS 675/678 波动）。

## 2. `/roguelike dungeon here` 逐层推进证据（真实模组）

命令：`tools/server-bench/heavy_join_probe.py --slug roguelikedungeons --shadow build/fabric-r12z/classes-real-intermediary`（单根约 100–110s；玩家 HeavyProbe 位于 `(0.5,-59,0.5)`；world fixture `fixtures/world-20261209` 为只读源，每次 `stage_world` 重置）。

| 阶段（按时间） | 真实阻断（模组日志/栈） | 本轮处理 | 结果 |
| --- | --- | --- | --- |
| `WorldInfo.isOverworld` | `Cannot invoke class_6880.method_40225 because return of class_3218.method_40134 is null`（`WorldInfo.java:63`） | 写 `dimensionTypeRegistration` Holder + BuiltinDimensionTypes key；`Holder.Reference.is` | 推进 |
| `StructureLocator.<clinit>` | `ExceptionInInitializerError` ← `List.of(null)`（`BuiltinStructureSets.TRIAL_CHAMBERS` 静态字段 null） | `seedStructureKeyStatics`（Unsafe static final + `<clinit>` 顺序） | 推进 |
| `ChunkPos.hashCode` | `shadow: net/minecraft/world/level/ChunkPos#hashCode()I [methodId=0x7E7AC6E3] is not implemented in C++`（`ChunkSet.<init>` → HashSet.add） | `ChunkPos#hashCode/equals` java_native + 重生成 shadow 树内联 | 推进（HashSet 正常） |
| `WorldInfo.getStructureLocation`（当前） | `Cannot invoke "net.minecraft.class_7059.comp_511()" because "structure" is null`（`WorldInfo.java:111`）；栈：`StructureLocator.scan:31` → `ExclusionZones.scan:39` → `Dungeon.canSpawn:75` → `Dungeon.generate:50` → `RoguelikeCommandDungeon.lambda$getDungeonHere$2:39` | **未处理（诚实阻塞）**：`minecraft:structure_set` 是数据驱动动态注册表，当前 `serverRegistryAccess` 为空视图；`Registry.getValue(key)` 返回 null | **阻塞**：canSpawn 未通过，`generate` 不进入写世界阶段 |

**当前真实错误原文（probe15 host.log，已存 `build/tmp/lead17/rl-dungeon-evidence/host-probe15.log`）**：

```
[mod-log] ERROR roguelike - Cannot invoke "net.minecraft.class_7059.comp_511()" because "structure" is null
[mod-log] ERROR roguelike - com.greymerk.roguelike.editor.WorldInfo.getStructureLocation(WorldInfo.java:111)
[mod-log] ERROR roguelike - com.greymerk.roguelike.util.StructureLocator.lambda$scan$1(StructureLocator.java:33)
[mod-log] ERROR roguelike - com.greymerk.roguelike.dungeon.layout.ExclusionZones.scan(ExclusionZones.java:39)
[mod-log] ERROR roguelike - com.greymerk.roguelike.dungeon.Dungeon.canSpawn(Dungeon.java:75)
[mod-log] ERROR roguelike - com.greymerk.roguelike.dungeon.Dungeon.generate(Dungeon.java:50)
[mod-log] ERROR roguelike - com.greymerk.roguelike.commands.RoguelikeCommandDungeon.lambda$getDungeonHere$2(RoguelikeCommandDungeon.java:39)
```

**最终态复核（probe16 配置命令 / probe17 `dungeon here`，run 于 09:49–09:54，包含最终表/Java/native）**：
- seed 修复后 `MCCHAJIAN_CMD_DEBUG=1` 回读：`field_37146 = villages readback=ResourceKey[minecraft:structure_set / minecraft:villages]`、`field_47410 = trial_chambers readback=ResourceKey[minecraft:structure_set / minecraft:trial_chambers]`（修复前首字段回读 null）。
- 临时加入 `roguelike dungeon here` 单测：同一条 `WorldInfo.getStructureLocation` → `structure is null` 栈再次出现，`failed=[]`（探针本身按 `registered` 期望通过），无 `sendSuccess`；随后目标已恢复为仅 `roguelike config reload`（防重型回归引入失败期望）。证据：`build/tmp/lead17/rl-dungeon-evidence/{host-probe16-final.log,host-probe17-final.log,result-probe17.json,rl-dungeon-probe17-final.log}`。

**关于世界方块证据的更正（重要）**：本轮中途曾把 `build/heavy-join/roguelikedungeons/world/region` 中 y=100 的 `gold_block/stone/oak_stairs/oak_log/emerald_block/diamond_block` 误判为地下城产物。核对：
- 源夹具 `fixtures/world-20261209`（只读）扫描：仅 `dirt_path × 34`（`(33,-60,35)` 一带），**没有 y=100 结构块**；
- 探针自身在 y=100 布置大量测试夹具：`heavy_join_probe.py` L1263 `r19place:place_test`（stone/oak_stairs/oak_log 9 块）、L3229–3236 `deep0_diamond`/`deep1_emerald`（diamond_block(43,100,10)、emerald_block(46,100,8) 等），以及 `r19probe` 等；
- 因此该 y=100 方块来自探针测试，不是地下城。当前 `/roguelike dungeon here` 在 `canSpawn` 抛异常，**并未写入任何地下城方块**；`[sendSuccess]` 诊断也只出现在 `/roguelike config reload`（`reply_lines=1 "Configurations reloaded"`），`dungeon here` 的 `sendSuccess` 从未执行（异常在 `generate` 内被模组 catch 后只写 LOGGER）。世界存档/r.0.0 的改动来自探针自身测试。

## 3. 剩余真实阻塞与下一步

1. **数据驱动动态注册表（structure_set / structure / 等）**：`serverRegistryAccess` 对动态注册表返回空视图（既有设计，见 `RealShadowRuntime.java` L5651+ `emptyRegistryProxy`；`isDynamicRegistryId` 列表含 `worldgen/structure_set`）。`WorldInfo.getStructureLocation` 需要 `Registry<StructureSet>.getValue(BuiltinStructureSets.*)` 非 null，且 `StructureSet.comp_511()` 返回真实 `StructurePlacement`（`isStructureChunk`/`getPotentialStructureChunk`）。
   - 真实实现方向：加载原版数据包 `data/minecraft/worldgen/structure_set/*.json` + `structure/*.json`（可从真实 server jar/vanilla datapack 提取，作为真实数据资源入库），在 RegistryAccess 中提供只读注册表条目与 placement 语义；**不以空壳/伪造 placement 冒充**。
   - 完成后 `canSpawn` 才会进入写世界；届时才能实测 `Level#setBlock`、`isEmptyBlock`、Block Update 0x08 与后续 `WorldEditor` 调用（如 `getBlockEntity`/`setBlockEntity`/`playSound` 等新缺口）。
  - 注：`WorldInfo.getStructureLocation` 并非搜索真实结构，而是用 `StructureSet.comp_511()`（placement）的 `isStructureChunk` + `getPotentialStructureChunk` 计算候选点；因此需要真实的 `StructurePlacement` 语义，不能用空壳冒充。
2. `Level#setBlock`/`isEmptyBlock` 已实现但**尚未经真实模组路径执行**；下一轮结构集解锁后需补：世界写入断言（真实地下城方块坐标/Block Update 0x08 包/持久化区域回读），并把重型 roguelike 目标从 `config reload` 升级为 `dungeon here` 的可用+世界内容检查。
3. 静态 key/几何事实缺少自测覆盖：建议下一轮在 runtime selftest 或独立诊断探针中加 `BuiltinStructureSets` 20/34 字段非空 + `field_37146` 回读断言（本轮 probe11 已观察到首个字段被 `<clinit>` 重置的 bug，已修源码，待重建后验证）。
4. screen 新增 10 条真实模组 WARN（roadweaver 结构索引、fish-of-thieves spawning condition pack）未定位，可能与动态注册表/数据包缺失同源，待后续验证。

## 4. 本轮验证命令与结果

- 构建：
  - `scripts/build-java-rt.ps1` → ok（含 SLF4J provider 与 `META-INF/services` 复制）。
  - `scripts/build-native.ps1 -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300` → ok（一次 `fatal error C1060` 编译堆不足，重试成功；属环境瞬时，改表后编译约 35s）。
  - shadow 重建：`SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh build/fabric-r12z` → 52s，38190 entries，`FINGERPRINT: MATCH`。
- 单根调试（`build/tmp/lead17/rl-dungeon-probe*.log`、`rl-dungeon-evidence/`）：见 §2。
- 回归（最终态，seed 修复 + LevelWriter 表绑定之后）：
  - `MixinSelfTest`：`RESULT: PASS (157 checks)`（0 FAIL；命令见 §0，日志 `build/tmp/lead17/selftest-r132d.log`）。
  - worldgen：`--no-bot` 84/84；full 92/92（`build/worldgen-r133`；native 桥更新后重跑）。
  - screen large：`large 19 32 0 675`，19/19 root-init，95/95 init，targets 469，`G1-OK`（`build/heavy-pack/screen-xyt8fd8y`；总 WARN 11 = hook/event 1 + mod-log 10）。
  - REL r135：8/9 步骤一次通过；第 6 步 func-nonop 首跑 `chest_click_responded` 单项失败（`exit=1`），**同命令单独重试 36/36 全通过**（`build/rel-r135/func-nonop-retry`，瞬态）；其余：selftest 504/504、crafting 15/15、container 66/66、command 466/466、func-op 45/45、harvest 44/44、mob 14/14、dimension 14/14（`build/rel-r135`，日志 `build/tmp/lead17/rel-r135-*.log`）。
  - 早期 r134（seed 修复前）也全通过（9/9，`build/rel-r134`），用作交叉核对。
  - 重型 `--all`：见 §5（最终跑 12/13 clean + big-globe 单根重试 clean）。
## 5. 重型 `--all` 回归（最终态）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（每根 1GiB/4core 限额；日志 `build/tmp/lead17/join-r135-final.log`）。

| slug | 状态 | 结果 |
| --- | --- | --- |
| cc-tweaked | world_command_only | failed=[] |
| artifacts | world_command_only | failed=[] |
| farmers-delight-refabricated | world_command_only | failed=[] |
| magic-vibe-decorations | world_command_only | failed=[] |
| the-graveyard-fabric | world_command_only | failed=[]（`/chronicle reset` + `/horde trigger` 等 met，与 round 93 一致） |
| streams-reflowing | wire_only | failed=[]（仅 WARN，无世界内容） |
| prefab | world_command_only | failed=[] |
| friends-and-foes | world_command_only | failed=[] |
| decocraft | world_command_only | failed=[] |
| roadweaver | wire_only | failed=[]（3×`roadweaver:map_access_sync`） |
| roguelikedungeons | command_only | failed=[]（目标保持 `/roguelike config reload`；`dungeon here` 单独实测见 §2） |
| big-globe | world_command_only | 首跑 failed=`['client.command_tree_received']`；**单根重试** failed=[]（`join-r135-bigglobe-retry.log`，229.3s） |
| fish-of-thieves | world_command_only | failed=[] |

- 最终跑 12/13 一次 clean；唯一失败是既有已知瞬态 `client.command_tree_received`（Declare Commands 0x10 在高负载下偶发未被 bot 收到，随机根；单根重试即 clean，非本轮引入）。更早的 r134 首轮（seed 修复前）同样 12/13 一次 clean、仅 cc-tweaked 同类瞬态（`join-r134-final.log`），两轮交叉核对均无本轮回归。
- 重型运行启用真实 SLF4J 桥接后，模组 error/warn 日志进入 host.log（例如 fish-of-thieves 的 Simple Spawning Condition pack WARN、roadweaver 的 StructureIndexService WARN），未改变任何探针检查口径/结果。
- **诚实边界**：13 根重型仍没有任何一根完成“真实模组自定义方块写入世界”的闭环（roadweaver/streams 仅 WIRE，roguelike 仅 COMMAND，其余为既有 mod 方块放置/命令/事件能力）；本轮把 roguelike 推进到世界写之前的最后已知数据缺口（动态注册表/结构放置），C++ `Level#setBlock` 尚待下一轮在模组路径上实测。

