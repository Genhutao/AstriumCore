# 命令补齐第四轮（task-192）审计记录

日期：2026-12-16
范围：`java/rt/src/com/mcchajian/rt/command/**`、`java/rt/src/com/mcchajian/rt/**`（仅
`McEntity` 一个命令用最小改动）、`tools/server-bench/command_probe.py`、
`tools/gap-audit/allowlist.json`、本文件。
基线：第三轮已实现 58 个命令执行器；本轮新增 2 个真实执行器（58 → 60）并扩展
`/execute`，其余缺数据源的命令保持 `UnimplementedCommand` 且逐一复核更新原因。

## 一、本轮新增 / 扩展（真实语义）

### 1. `/execute` 扩展（`ExecuteCommand`，原地增强）

在第三轮 `as / at / positioned / run` 基础上新增（全部走真实状态/真实递归分发）：

| 子命令 | 实现语义 | 真实数据源 |
| --- | --- | --- |
| `if\|unless block <x y z> <block>[state]` | 逐上下文比较方块精确 state id | `BlockStates.resolve` + `World#getBlockAt` + `McBlock.rawStateId()` |
| `if\|unless blocks <x1 y1 z1> <x2 y2 z2> <dx dy dz> [all\|masked]` | 比较源/目标两个区域逐格 state（masked 忽略源空气）；体积上限 32768 | `McBlock.rawStateId()` + `BlockStates.positionError` |
| `if\|unless score <target> <objective> matches <range>` / `< <= = >= > <int>` | 读主计分板真实分数（未设置按 0） | `McScoreboard.getObjective/getScore/getScore()`（`isScoreSet` 判别） |
| `if\|unless entity <targets>` | 目标选择器/玩家名是否有匹配在线玩家 | `CommandSupport.playerTargets`（真实在线表） |
| `if\|unless biome <x y z> <biome>` | 比较该坐标真实群系 key | `World#getBiome` → `NativeBridge.worldBiomeAt`；群系表先触碰 `Biome.PLAINS` 初始化 |
| `if\|unless dimension <id>` | 本运行时单世界：仅 `minecraft:overworld` 为真（其他维度真实 false） | 运行时世界模型（单世界，无维度注册表） |
| `rotated <yaw> <pitch>` / `rotated as <targets>` | 写上下文 yaw/pitch（支持 `~` 相对） | 委托 Player 代理覆盖 `getYaw/getPitch/getLocation` |
| `facing <x y z>` / `facing entity <targets> [feet\|eyes]` | 由上下文位置（锚点=feet，`anchored eyes` 时 +真实眼高 1.62）计算 yaw/pitch | 真实 `Player#getLocation/getEyeHeight` + 三角函数 |
| `anchored feet\|eyes` | 局部坐标/朝向起点锚点（eyes 加真实眼高） | `Player#getEyeHeight()`（站立 1.62） |
| `positioned <x y z>` 增强 | 支持绝对、`~`/`~n` 相对、`^ ^ ^` 局部坐标（左/上/前，按 yaw/pitch 与锚点计算） | 同上；局部坐标可观测（探针用 `spawnpoint` 回执验证） |
| `positioned as <targets>` | 位置设为目标玩家位置（保留当前朝向/锚点） | `Player#getLocation` |
| 条件过滤 | 多上下文逐 context 求值（`as @a ... if ...`）；全不满足时输出 `Condition failed: if ...` 并返回 false；数据源缺失/未知目标明确报错 | 同上 |

**探针验证**（真实 host，非纯 JVM）：
- `if block` 真/假、`unless block`、`if blocks` 匹配/不匹配、`if entity` 真/假、
  `if dimension` overworld/下界、`if biome` 原点真/其他群系假、`if score` matches/`>=`/`=`/`unless <`
  （含 `/scoreboard` 真实建目标、设分、清理）；
- `rotated 0 0` + `positioned ^ ^ ^2` → `spawnpoint` 回执 `30, 100, 32`；
  `rotated 90 0` → `28, 100, 30`；`anchored eyes` → `30, 101, 32`（100+1.62 取整）；
  `facing 30 100 34` → `30, 100, 32`；`facing entity ProbeB feet` 局部 2 格后坐标改变；
  `positioned as ProbeB` → ProbeB 坐标（0, -59, 0）。

**诚实边界**：仅支持上述条件与变换；未支持 `store/align/in/on/summon/if function/if items/
if loaded/if predicate/if score <target> <op> <source>` 等（未知子命令/条件明确报
`Unsupported execute subcommand/condition` 或 `Unsupported score comparison`）。
`at/positioned/rotated/facing/anchored` 仍需 Player 执行者（控制台用 `as <player> ...`）。

### 2. `/playsound`（`PlaysoundCommand`，新增，58→59）

- **真实路径**：Java 侧按 774 `sound_effect(0x73)` 实测布局编码 payload：
  `VarInt(soundRegistryId+1)` + `VarInt(SoundSource ordinal)` + `i32×3`（坐标 ×8 定点）
  + `f32 volume` + `f32 pitch` + `i64 seed`；经
  `NativeBridge.sendPlayPacket(targetEntityId, 0x73, payload)` 定向发给每个目标玩家的真实
  PLAY 连接（`target=0` 广播语义之外按连接直发，不伪造本地播放状态）。
- **注册表子集**：运行时没有完整 sound 名→registry id 表；仅内置 native 已固化验证的
  10 个 sound id（`block.chest.open=329`、`block.chest.close=327`、`block.grass.break=722`、
  `block.stone.break=1535`、`block.stone.place=1540`、`entity.player.attack.strong=1244`、
  `entity.player.hurt=1251`、`entity.zombie.hurt=1807`、`entity.zombie.death=1800`、
  `entity.skeleton.hurt=1429`）；未知声音名明确报 `Unknown sound` 并列出可选项，不猜 id。
- **参数**：sound/source/targets `[x y z]`（支持 `~`，未给位置时按每个目标自身位置）
  `[volume]` `[pitch]` `[minVolume 0..1]`；`minVolume` 只校验（0x73 不携带该字段，命令按
  目标列表直接投递，不做距离筛选）。
- **探针验证**：`/playsound block.chest.open block @a 10 100 10 0.8 1.2` → ProbeA/ProbeB
  均收到 0x73，解码 `holder=330(=329+1)`、`source=4(BLOCK)`、定点坐标 `(80,800,80)`、
  `volume≈0.8`、`pitch≈1.2`；`/playsound block.chest.close block ProbeB`（省略位置）→
  ProbeB 收到 `holder=328` 且坐标为 ProbeB 当前坐标 ×8 定点；未知声音/来源、非 OP 拒绝。
- **未实现**：`/stopsound` 保持 `UnimplementedCommand`——native 只有 0x73 编码器，Stop Sound
  的 774 包 ID 与 payload 布局在 native/Java 均无已验证真源；猜包 ID/布局会发错包或触发
  客户端协议错误，故不伪造停止。

### 3. `/ride`（`RideCommand`，新增，59→60）

- **真实路径**：
  - `mount`：`vehicle.addPassenger(target)`（`McPlayer` 覆写 → 刷新 native 乘客侧车
    `EXT_PASSENGER_*` → 宿主广播 `Set Passengers(0x69)`），乘客侧
    `McEntity.bindVehicleForCommand(vehicle)` 维护 `getVehicle()`；若目标已在骑乘先真实
    `leaveVehicle()`（旧载体 0x69 同步更新）。
  - `dismount`：`target.leaveVehicle()`（`McPlayer` 覆写从载体 `removePassenger` → 0x69
    空乘客列表），并清空载体指针。
- **最小共享改动**：`McEntity` 新增 `bindVehicleForCommand(Entity)`（仅设私有
  `vehicle` 指针，与既有 `addPassenger/leaveVehicle/getVehicle` 配套；3 行，未改
  mixin/mod/acceptor/native）。
- **诚实边界**：乘客侧车只对**在线玩家载体**刷新 0x69（`EXT_PASSENGER` 仅收集
  `McPlayer` 乘客、`McPlayer.publishPassengerState` 为唯一刷新点）；非玩家载体（生物/
  矿车等）无骑行数据源，本命令只接受在线玩家 target/vehicle，其他情况明确报
  `Player not found` / 多人选择器错误，不伪造骑乘。
- **探针验证**：`/ride ProbeA mount ProbeB` → `Mounted ProbeA on ProbeB`，ProbeB 收到
  0x69 `vehicle=ProbeB.entity_id, passengers=[ProbeA.entity_id]`；`/ride ProbeA dismount`
  → 0x69 `vehicle=ProbeB.entity_id, passengers=[]`；未骑乘 dismount、自骑、缺载体、非 OP
  均明确报错。

### 4. `/bossbar`、`/scoreboard`、`/team`、`/damage`、`/clone`、`/random`、`/locate`、
`/spreadplayers`、`/item`、`/title` 等

第三轮 58 个实现保持不变；探针 380 基线检查全部继续通过（本轮总数 422）。

## 二、未实现命令（逐一复核并更新 `missingReason`）

| 命令 | 第四轮复核结论（保持 Unimplemented，不伪造） |
| --- | --- |
| `setworldspawn` | 无出生点写通路：`McWorld.getSpawnLocation` 只读 `level.dat` 的 `SpawnX/Y/Z`（只读快照）；`NativeBridge` 无 spawn 写 JNI；`World#setSpawnLocation` 三个重载 UOE；`worldSave` 只写 region 脏区块不改 level.dat 出生点；只改 Java 缓存/只写 level.dat 都无法让运行时出生点生效 |
| `stopsound` | 见上：缺 Stop Sound 包 ID/布局已验证真源（native 仅 0x73 编码器）；`McPlayer.stopSound` 为 UOE |
| `recipe` | `RecipeRegistry` 实测已挂载 1470 条配方，但 `RecipeBookWire` 仅对 `minecraft:crafting_table` 有已验证 0x48 显示元数据（display id 284），其余配方无法真实下发；`RecipeBook` 无 undiscover、无已验证 `Recipe Book Remove(0x49)` 编码；`PlayerProgression.Session/book` 私有且依赖 `bookSent`。只做单一配方或只改内存会造成客户端不同步 |
| `fillbiome` | `McWorld.setBiome` 三个重载 UOE；native 只有只读 `mc_attrs_biome()`，无群系调色板写回 region 通路 |
| `forceload` | 无 chunk ticket 子系统：store 只装载启动期区域；`NativeBridge` 无按坐标强载/卸载/查询 ticket 接口 |
| `data` | 无方块实体 NBT 视图（方块实体仅 native 侧解析，Java 无 BlockEntity 对象）；`McEntity.getPersistentDataContainer` UOE；`/tag` 只做实体标签、`/item` 只做槽位 |
| `tick` | `McServer.getServerTickManager` 未实现；`NativeBridge` 只有 `readTicks/unsafeTicks` 读数，无 tick rate/freeze/step 写接口 |
| `spectate` | 无 Set Camera 实体镜头跟随包/旁观状态机；仅切 spectator+传送不能跟随目标移动，不等于 vanilla `/spectate` |
| `transfer` | `McPlayer.transfer` UOE；无 Transfer 包编码与重连下发路径 |
| `particle` | native 无 particle 包编码器；`McPlayer/McWorld` 粒子 API 未实现 |
| `publish` | 无 LAN 发布/端口运行期重绑子系统（acceptor 启动期绑定端口） |
| `setidletimeout` | 无 idle 计时/空闲超时配置（native 仅 keepalive 存活） |
| `attribute`、`schedule/function/return`、`datapack`、`timings`、`loot`、`place`、`debug/jfr/perf` | 维持既有诚实缺口（无属性修饰符表 / 无 datapack function 执行上下文 / 无运行期 datapack 管理 / 无 timings / 无 loot table / 无结构模板 / 无调试采集数据源） |

## 三、测试与门禁

1. **编译**：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1`
   → `[java-build] ok`。
2. **命令自测** `CommandExecutionSelfTest`：`EXPECTED_IMPLEMENTED` 58 → 60；新增
   execute 条件（entity/dimension/score/block/biome 错误路径）、rotated/anchored 控制台
   拒绝、playsound 参数校验、ride 错误路径断言。
   结果：`[command] selftest RESULT: PASS (245/245)`。
3. **协议探针** `command_probe.py --seconds 60`（`build/final-cmd-r4`）：
   380 基线全保留通过 + 新增 42 检查（execute 扩展 26、playsound 8、ride 8）=
   **422 检查全 PASS**，`{"pass": true, "checks": 422, "failed": [], "host_exit": 0}`。
4. **缺口门禁** `scripts/verify-gap.ps1`：`GAP RESULT: PASS (FAIL=0, WARN=5, INFO=2)`；
   `allowlist.json` 追加 2 条 `aliases() -> return List.of();` 登记（PlaysoundCommand、
   RideCommand，无别名=空表真实值），未登记静默假值 0。

## 四、实现备注

- **`/execute` 的局部坐标**：`^left ^up ^forward` 按当前 yaw/pitch 与锚点（feet/eyes）
  计算；三轴必须同为 `^`，与绝对/`~` 混用明确报错。`if blocks` 的坐标只支持绝对/`~`。
- **`/execute if dimension`**：仅按运行时单世界模型判定 overworld；未来接入多维度时
  需改为读真实维度 key，当前不读取世界名冒充。
- **`/playsound` 的 `minVolume`**：校验 0..1；0x73 包不含该字段，本实现所有 targets
  都直接收到包，不模拟距离筛选（回执中标注 `minVolume validated; direct delivery`）。
- **`/ride` 的载体范围**：仅在线玩家载体；`McEntity.bindVehicleForCommand` 是唯一共享
  文件改动（3 行方法，不触碰 mixin/mod/acceptor/native）。
- **并发**：本轮构建期间 `mixin/**` 等共享文件由 worldsim 并行修改，如遇瞬时编译错误
  等待重试；最终 `build-java-rt.ps1` 0 error。
- 未 commit/push。
