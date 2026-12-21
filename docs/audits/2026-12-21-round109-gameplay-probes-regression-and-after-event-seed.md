# 第 109 轮（B4-52）：主玩法探针全量回归 + AFTER 破块事件真实参数 + ServerLevel.getSeed()

基线：`61fb2bd`（B4-51；`screen-tl_7l44_`：`large 19 32 0 680`、19/19、95/95、
targets 469、WARN 1（streams `randomState`）；`rel-r108` 9/9 exit=0；
`join-r108b-final.log` 13/13 JOIN_OK failed=[]、事件 WARN 1（streams `randomState`）、
roadweaver 3 × `map_access_sync`、graveyard 4 × `chronicle`）。

本轮两部分：
1. 对目标 1 点名的红石/流体/漏斗/analog 主玩法项在当前最终二进制上做**全量探针复测**
   （协议级 + ctypes 级），确认 100+ 轮运行时/模组兼容改动后无回归；
2. 两个真实运行时语义补齐：`PlayerBlockBreakEvents.AFTER` 真实五参数、
   `ServerLevel.getSeed()` 真实世界种子（为 streams 噪声引擎下一层 `getSeed → randomState`
   链路准备）。

## 1. 主玩法探针回归（15:29–15:34，全部通过）

| 能力 | 探针命令（工作区根） | 结果 |
| --- | --- | --- |
| 协议级红石更新/元件 + moving_piston 中间态 | `redstone_probe.py --host build/lite-host/heavy-r5/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --plugins build/cmd-probe/plugins --out build/redstone-r109-net --seconds 45 --piston-anim` | **26/26 PASS**，`build/redstone-r109-net/result.json` `pass=true`（`piston_extend/retract_moving_piston_0x08`、repeater/comparator/observer/lamp/sticky/unpushable 全 true） |
| 红石火把烧毁/反转/恢复、压力板、阳光传感器 | `redstone_round2_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll --region J:/MC-chajian/fixtures/world-20261209/region` | **50/50 PASS, 0 FAIL**（`build/tmp/lead17/rs2-r109.log`） |
| 绊线/绊线钩、trapped_chest 比较器、粘性/普通活塞时序 | `redstone_round3_probe.py --dll … --region … --trapped-region build/redstone-oracle/run-round3/oracle-world/region` | **48/48 PASS, 0 FAIL (piston_anim=on)**（`rs3-r109.log`） |
| 漏斗/发射器/投掷器（链式 8gt、锁存、实体吸取、掉落回退） | `container_hopper_probe.py build/native/msvc-x64-rel/mcchajian_bridge.dll` | **24/24 PASS**（`hopper-r109.log`） |
| 流体（水/岩浆流动、草方块润湿/屋顶） | `fluids_round2_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll` | **12/12 PASS**（`fluids-r109.log`） |
| analog 源（43 方块 / 407 state / 比较器与红石线） | `analog_sources_probe.py --dll … --region build/analog-r41-region` | **1817/1817 PASS**（`blocks=43 states=407 checks=1780 failed=0`，`comparator_writes=286 wire_writes=3618`；`analog-r109.log`） |

- 合计 **1977 项检查全绿**。说明：ctypes 探针驱动同一 native bridge/store（不经过 Java
  运行时）；协议级红石探针经真实 host + 插件 + 客户端协议；它们验证目标 1 的红石剩余项、
  流体、漏斗/发射器/投掷器、analog 源在当前源码/构建下均未回归。
- 测试夹具只读/临时副本：`build/analog-r41-region` 为 fixture 副本；fixture 原目录未修改。

## 2. 运行时语义补齐

### 2.1 `PlayerBlockBreakEvents.AFTER` 真实五参数
- 此前 AFTER 事件（`block-break-after`）经 `dispatchFiveNull()` 传全 null；若模组注册 AFTER
  监听器，同样会在 `state.getBlock()`/`player`/`pos` 处 NPE。
- 改为 `FabricEventHooks.fireBlockBreakAfter(world, player, pos, state, blockEntity)`；
  `HookSet.fireBlockBreakAfter(...)` 透传；`Hook.dispatchArguments(a,b,c,d,e)` 经 handler
  MethodHandle 直接调用 invoker；`dispatchFiveNull` 保留为 `dispatchArguments(null×5)`。
- `Bootstrap` 两处有效 AFTER 派发点（`dispatchBukkit` 取消回滚分支之后的 else、方块破坏
  派发成功路径）传入与 BEFORE 同源的真实参数：
  - `eventWorldLevel(bukkitWorld)`（真实维度 ServerLevel 壳）；
  - 玩家：dispatchBukkit 路径 actor 未知 → null；方块破坏路径 → `eventPlayer(eventPlayer)`；
  - `eventBlockPos(x,y,z)`、`eventBlockState(prevState)`（真实 BlockState + 模组真实 Block
    身份，见 B4-51）；BlockEntity 暂 null。
- `afterManagedBreak()` 当前无调用点，保留空参调用传 null（不伪造）。

### 2.2 `ServerLevel.getSeed()`（`method_8412`）
- 新增语义重写：`ServerLevel.getSeed()J` → `serverLevelSeed(level)`，返回 `worldSeed()`
  —— 与 `WorldOptions.seed()` 同一真实来源：`BukkitBridge.world().getSeed()`（level.dat /
  世界单例真实种子；不可用时回退 0，不伪称）。
- 目的：streams `StreamsWorldgen.engine` 在 `randomState()` 之后立即调用
  `level.getSeed()`（`method_8412`）；该语义补齐后，streams 下一层仅剩噪声/地形
  `RandomState`（`method_41248`）本身。

## 3. 实测

### 3.1 构建与自测
- 构建成功；`MixinSelfTest` **PASS 153 / FAIL 0**。

### 3.2 全量屏幕（`screen-hjv9h1qr/large/screen.log`）
- `large 19 32 0 694`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **694 MiB**。
- 织入统计与 B4-51（`screen-tl_7l44_`）同口径对比：applied 469、inject skipped 244、
  modifyArg 34、VerifyError 2、interface 172、transform 461、spec skipped 45、
  direct unavailable 1 —— **全部不变**。
- 事件 WARN **1 条（未变）**：streams tick-end `ServerChunkCache#randomState()`
  （`method_41248`）未建模；无新增 WARN。

### 3.3 REL 9 项顺序回归（`build/rel-r109/`，`rel-r109-*.log`，15:38–15:46）

最终构建全部 9 项一次顺序通过（exit=0，无重试）：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2550 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

### 3.4 重型 13 根真实进服（`join-r109-final.log`，15:46–16:16）

- **13/13 `JOIN_OK`、13/13 `bridge_ok=true`**；12/13 一次 `failed=[]`；
  `friends-and-foes` 在合并批次中仅 `client.command_tree_received` 瞬时失败（已知探针
  未捕获 `Declare Commands 0x10` 的偶发时序噪声，与 r102b/r104 同类）；单根重跑
  **`failed=[]`**、`custom=[]`、零 WARN（`join-r109-friends-retry.log`）。
- **逐根 `custom_payloads_received`**：
  - `roadweaver`：3 × `{"channel":"roadweaver:map_access_sync","bytes":1}`（零事件 WARN）；
  - `the-graveyard-fabric`：4 × `{"channel":"graveyard:chronicle","bytes":2}`；
  - 其余 11 根 `[]`。
- **事件 WARN 1 条（与 B4-51 相同）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`（`method_41248`）未建模；无 JOIN/SERVER/初始化/建壳
  WARN。

## 4. 残余边界（本轮实测暴露 / 仍未建模）

- **streams 噪声/地形引擎**：`ServerChunkCache.randomState()`（`method_41248`）→
  `RandomState`/noise router/surface system 未建模；这是唯一剩余屏幕/重型 WARN。
  B4-50/B4-52 已补齐其前置链路：`LevelReader.getLevel()`、`ServerLevel.getSeed()`、
  `ServerChunkCache.getChunkNow()`；`RandomState` 需真实动态注册表噪声设置/世界生成数据，
  当前 Java 侧动态注册表为空视图（原生 C++ 世界生成未桥接），不能伪造噪声。
- **AFTER 事件无现有监听器**：当前 95 模组合并屏中仅 cc/prefab 使用
  `PlayerBlockBreakEvents.BEFORE`（无 AFTER 注册），故 AFTER 真实参数已实现但未被真实模组
  消费验证；待出现 AFTER 监听器时以 WARN 清零/实测确认。
- **`ServerLevel.getSeed()`**：语义与 `WorldOptions.seed()` 同源（后者已由
  modernerb SERVER_STARTING 路径真实消费）；streams 在 `randomState()` 处先失败，尚未走到
  `getSeed()`（下一层可验证）。
- 既有：动态注册表为空视图；`DimensionDataStorage` 仅内存；WorldData 特性掩码/规则默认值/
  天气未桥接；CreativeModeTabs 无操作；CCA Scoreboard 构造器注入未落地（手动容器）；
  fish 枚举扩展 mixin；Component 流 codec；`PacketSender`；DataFixers VerifyError；
  ChunkHolder `updateFutures*`；ARM64 等不变。

## 5. 复现

```bash
# 主玩法回归（本轮）
python -B -X utf8 tools/server-bench/redstone_probe.py --host build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --region J:/MC-chajian/fixtures/world-20261209/region --plugins build/cmd-probe/plugins \
  --out build/redstone-r109-net --seconds 45 --piston-anim
python -B -X utf8 tools/server-bench/redstone_round2_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll \
  --region J:/MC-chajian/fixtures/world-20261209/region
python -B -X utf8 tools/server-bench/redstone_round3_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll \
  --region J:/MC-chajian/fixtures/world-20261209/region \
  --trapped-region build/redstone-oracle/run-round3/oracle-world/region
python -B -X utf8 tools/server-bench/container_hopper_probe.py build/native/msvc-x64-rel/mcchajian_bridge.dll
python -B -X utf8 tools/server-bench/fluids_round2_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll
python -B -X utf8 tools/server-bench/analog_sources_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll \
  --region build/analog-r41-region
```
