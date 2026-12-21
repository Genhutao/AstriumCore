# 第 108 轮（B4-51）：真实方块破坏事件参数（World/Player/BlockPos/BlockState/Block）

基线：`8bd2049`（B4-50；`screen-8of3eagw`：`large 19 32 0 671`、19/19、95/95、
targets 469、WARN 1（streams `randomState`）；`rel-r107` 9/9 exit=0；
`join-r107-final.log` 13/13 JOIN_OK failed=[]、事件 WARN 2（cc allow-block-break `state`
null、streams `randomState`）、roadweaver 3 × `map_access_sync`、graveyard 4 × `chronicle`）。

本轮目标：清除重型唯一非 streams WARN —— cc `allow-block-break` 的 `state` null
（`PlayerBlockBreakEvents.BEFORE` 5 参数此前全传 null）。

## 1. 实现

### 1.1 事件派发：5 参数真实化
- `FabricEventHooks.allowBlockBreak()` 旧实现经 `allowFiveNull()` 对
  `PlayerBlockBreakEvents.BEFORE` 传 `(world=null, player=null, pos=null, state=null,
  blockEntity=null)`。
- 改为五参 `allowBlockBreak(world, player, pos, state, blockEntity)`：
  - `HookSet.fireAllowBlockBreak(...)` 透传；
  - `Hook.allowArguments(a,b,c,d,e)` 经 handler MethodHandle 直接调用 invoker（保持 0 反射
    路径）；`allowFiveNull()` 保留为 `allowArguments(null×5)` 兼容包装。
- `Bootstrap` 三处破块派发点（`dispatchBukkit(BlockEvent)`、方块破坏派发、交互破坏派发）
  传入真实事件实参。

### 1.2 真实参数来源（`RealShadowRuntime`）
- **World**：`eventWorldLevel(bukkitWorld)` → 按 Bukkit `World.Environment`
  （NETHER/THE_END/其余）返回对应维度真实 `ServerLevel` 壳（`serverLevelFor`）。
- **Player**：`eventPlayer(bukkitPlayer)` → `Player` 时用 `playerShellFor`
  创建连接绑定 `ServerPlayer` 壳；actor 为 null/非玩家时返回 null（不伪造玩家）。
  三处调用点：dispatchBukkit 路径 actor 未知 → null；其余两处传真实 `eventPlayer`/`player`。
- **BlockPos**：`eventBlockPos(x,y,z)` → 真实 `class_2338(x,y,z)`。
- **BlockState**：`eventBlockState(stateId)`：
  - 真实 `class_2680` 壳：`Unsafe.allocateInstance` + 绑定 296B shadow 内存
    （与 `class_2680.<init>()` 的 `super(296)` 一致），调用真实 `shadowStateId(stateId)`
    写入运行时 state id（`class_2680.shadowStateId` 读写偏移 292）；
  - 把 `StateHolder.owner`（`field_24739`，`getBlock()` 直接读取的 Object 字段）设为对应
    **真实 Block 对象**，使 `BlockState.getBlock()`（`method_26204`）走真实 owner 路径：
    - 模组方块：`contentFind("minecraft:block", runtimeBlockIdForState(stateId))` 命中时
      返回模组注册的真实 Block 实例（身份正确，`instanceof CableBlock` 等生效）；
    - 原版/未知方块：按 block id 共享一个真实 `class_2248` 影子壳（绑定 160B shadow 内存，
      与 `class_2248.<init>()` 的 `super(160)` 一致）；仅作真实 Block 身份，不伪造原版方块
      行为（未建模的 Block 方法仍按真实 dispatch 失败）；
  - 每个 state id 缓存同一 BlockState 壳；未知 state id 回退 `minecraft:air` 方块壳。
- **BlockEntity**：暂传 null（Java 侧尚无方块实体视图；不伪造）。

## 2. 实测

### 2.1 cc-tweaked 单根（`join-r108-cc.log`）
- `cc-tweaked`：`failed=[]`、**事件 WARN 0 条**（此前 `allow-block-break listener failed:
  NPE ... "state" is null`）；`build/heavy-join/cc-tweaked/host.log` 中
  `WARN fabric-hook|WARN fabric-api event` 计数 = 0。
- CC `PlayerBlockBreakEvents.BEFORE` 监听器 `state.getBlock()` 拿到真实 Block（非 null），
  `instanceof CableBlock` 判定正常、不再 NPE；无其它新增 WARN。

### 2.2 全量屏幕（`screen-tl_7l44_/large/screen.log`）
- `large 19 32 0 680`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **680 MiB**。
- 织入统计与 B4-50（`screen-8of3eagw`）同口径对比：applied 469、inject skipped 244、
  modifyArg 34、VerifyError 2、interface 172、transform 461、spec skipped 45、
  direct unavailable 1 —— **全部不变**。
- 事件 WARN **1 条**（与 B4-50 相同）：streams tick-end
  `ServerChunkCache#randomState()`（`method_41248`）未建模；无新增 WARN。

### 2.3 回归暴露与修复（plugin-only 宿主）
- 首次 REL r108（14:26–14:29）中 `container`/`command`/`func-op`/`nonop`/`harvest`/
  `dimension` 失败；`command` 在 `setblock 11 100 10 oak_stairs[...]` 触发破块/方块更新路径，
  host.log 显示：
  `IllegalStateException: real-shadow: shadow class net/minecraft/class_3218 is not available`
  @ `serverLevelFor ← eventWorldLevel ← dispatchBukkit2 ← Bootstrap.onTick`。
- 根因：`Bootstrap` 在调用 `FabricEventHooks.allowBlockBreak(...)` 时**急切求值**事件参数
  helper；REL/plugin-only 宿主（demo/CommandStateProbe，无 Fabric 模组、无 shadow 层）中
  `shadowClass("class_3218")` 不可用 → 抛错并经 `dispatchBukkit2` 冒泡，宿主 onTick 失败、
  连接中断。
- 修复（fail-safe）：`eventWorldLevel` / `eventBlockState` 捕获 shadow 层不可用并返回 null
  （`eventBlockPos`/`eventPlayer` 原有 catch 已返回 null）；plugin-only 宿主既无 Fabric 监听器，
  破块路径保持原行为；模组宿主中 shadow 层已加载，仍返回真实参数。
- 修复后：构建成功、`MixinSelfTest` **PASS 153 / FAIL 0**；REL/重型重跑见 §2.4/§2.5
  （首次失败日志保留在 `build/tmp/lead17/rel-r108-*.log`）。

### 2.4 REL 9 项顺序回归（修复后重跑，`build/rel-r108/`，14:40–14:49）

fail-safe 修复后全部 9 项一次顺序通过（exit=0，无重试）：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2207 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS**（修复前曾在 open_window 处断连） |
| `command_probe.py` | **466/466 PASS**，`host_exit=0`（修复前止于 oak_stairs setblock） |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

- 说明：首次 r108 失败日志已被重跑覆盖（`rel-r108-*.log` 为修复后结果）；失败摘要见 §2.3
  （container 断连、command 28/33 后在 oak_stairs setblock 断连等）。

### 2.5 重型 13 根真实进服（最终 `join-r108b-final.log`，14:50–15:18，fail-safe 修复后）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过；
  11 根 `world_command_only`、`roguelikedungeons` `command_only`、
  `streams-reflowing`/`roadweaver` `wire_only`。
- **逐根 `custom_payloads_received`**：
  - `roadweaver`：3 × `{"channel":"roadweaver:map_access_sync","bytes":1}`（零事件 WARN）；
  - `the-graveyard-fabric`：4 × `{"channel":"graveyard:chronicle","bytes":2}`；
  - 其余 11 根 `[]`。
- **事件 WARN 仅 1 条（B4-50 重型 2 条 → 本轮 1 条）**：
  - `cc-tweaked` allow-block-break `state` null WARN **已清除**（本轮核心目标；cc 单根与最终
    重型均 0 WARN）；
  - 唯一剩余：`streams-reflowing` tick-end `ServerChunkCache#randomState()` 未建模
    （与屏幕同一项）。
- 无 SERVER/JOIN/初始化/建壳 WARN。

## 3. 残余边界（本轮实测暴露 / 仍未建模）

- **streams 地形/噪声引擎**：`ServerChunkCache.randomState()`（`method_41248`）/
  `RandomState`/noise router 未建模——屏幕与重型唯一剩余 WARN。
- **BlockState/Block 深度**：
  - 仅破块事件路径按运行时 state id 构造；世界一般查询（`World.getBlockState` 等）未接入
    该映射；
  - 原版 Block 为共享 160B 影子壳，只保证身份/`instanceof`，未建模其行为方法；
  - `BlockEntity` 参数仍为 null；`block-break-after`（AFTER）仍为五 null 派发（当前无 WARN）。
- 既有：Fabric 动态注册表为空视图；`DimensionDataStorage` 仅内存；WorldData 特性掩码/
  游戏规则默认值/天气未桥接；CreativeModeTabs 无操作；CCA Scoreboard 构造器注入未落地
  （手动容器）；fish 枚举扩展 mixin；Component 流 codec；`PacketSender`；DataFixers
  VerifyError；ChunkHolder `updateFutures*`；ARM64 等不变。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
MCCHAJIAN_CMD_DEBUG=1 python -B -X utf8 tools/server-bench/heavy_join_probe.py \
  --slug cc-tweaked --shadow build/fabric-r12z/classes-real-intermediary
```
