# 命令补齐第二轮（task-179）审计记录

日期：2026-12-15
范围：`java/rt/src/com/mcchajian/rt/command/builtin/` 新增真实命令执行器，并接入
`BuiltinCommandRegistry.IMPLEMENTED`；对应 `CommandExecutionSelfTest` 同步更新。

## 实现清单（10 个真实执行器）

| 命令 | 执行器 | 权限 | 真实路径 / 数据源 |
| --- | --- | --- | --- |
| `/title <targets> <title\|subtitle\|actionbar> <text...>`、`clear\|reset\|times <fadeIn> <stay> <fadeOut>` | `TitleCommand` | `minecraft.command.title` | `McPlayer.sendTitle`（0x70/0x6E/0x71）、`sendActionBar`（0x55）、`clearTitle`/`resetTitle`（0x0E）；目标支持 `@a/@p/@r/@s` 与玩家名（`CommandSupport.playerTargets`） |
| `/me <action...>` | `MeCommand` | `minecraft.command.me` | 遍历 `Server#getOnlinePlayers()` 广播 `* <name> <action>`；控制台同收一份（发送者为控制台时不重复） |
| `/teammsg`、`/tm` | `TeamMsgCommand` | `minecraft.command.teammsg` | 主计分板 `getEntryTeam(name)` 判定同队；仅向同队在线成员投递，真实连接走 `MessageBridge.sendTo` 定向包；无队伍明确报 `You are not in a team.`；同队仅自己在线如实说明 |
| `/tag <targets> <add\|remove\|list> [name]` | `TagCommand` | `minecraft.command.tag` | `Player#addScoreboardTag/removeScoreboardTag/getScoreboardTags`（`McEntity` 真实集合） |
| `/defaultgamemode <mode>` | `DefaultGameModeCommand` | `minecraft.command.defaultgamemode` | `Server#setDefaultGameMode` → `McServer.defaultGameModeOverride`，`getDefaultGameMode()` 读回同一份 |
| `/tps` | `TpsCommand` | `bukkit.command.tps`（真实权限表中 tps 为 Bukkit 专属） | `NativeBridge.readTicks()`（真实 tick 计数）+ `System.nanoTime()` 两次采样增量算 TPS 与墙钟 ms/tick；首次只建基线，不编造 20.0 |
| `/save-on`、`/save-off` | `SaveOnCommand` / `SaveOffCommand` | `minecraft.command.save-on` / `minecraft.command.save-off` | 进程内真实开关 `AutoSaveState`（`AtomicBoolean`），文案明确说明宿主无周期自动存档调度、不落盘 |
| `/trigger <objective> [add\|set] [value]` | `TriggerCommand` | `minecraft.command.trigger` | 玩家当前计分板 `getObjective` → 校验 `criteria=trigger` 且 `isModifiable` → `getScore(playerName).setScore(...)`（`McScore` 真实改分并下发更新） |
| `/summon <entity_type> [x y z]` | `SummonCommand` | `minecraft.command.summon` | `NativeBridge.worldSummon(type,x,y,z)`（>0 实体网络 id；<=0 失败）+ `NativeBridge.worldLastError()` 报因；无坐标用玩家 sender 位置，控制台必须给坐标；`EntityType.fromName` 校验类型 |

`/msg` 已有 `MsgCommand`（别名 `tell`、`w`），本轮未重复实现 `/tell`：`/tell` 与 `/msg`/`/w` 共用同一执行器。

## 未实现 / 诚实边界

1. **`/setworldspawn`（仍为 `UnimplementedCommand`）**：缺出生点写入数据源。
   `McWorld.getSpawnLocation()` 只读 `level.dat` 的 `SpawnX/Y/Z`（`McWorld` 内部
   `LevelDat` 只读快照），`NativeBridge` 无 setspawn 通路，`World#setSpawnLocation`
   未实现；`/spawnpoint` 只改单个玩家重生点，不能冒充全局出生点。`missingReason`
   已改为明确写"缺出生点写入数据源"。
2. **`/defaultgamemode`**：只做进程内覆盖（`McServer.setDefaultGameMode`）；本运行时
   没有写回 `server.properties` 的 API，native Join Game 也尚未消费该覆盖值。命令
   回执里如实说明，不宣称已持久化/新玩家已生效。
3. **`/tps`**：宿主未暴露 tick 耗时直方图（`McServer.getTickTimes` 仍 UOE），因此
   只给两次 `/tps` 采样之间的真实墙钟 TPS/ms 均值；首次调用只建立基线。窗口内命令
   自身耗时会被计入墙钟均值（已在输出注明）。
4. **`/save-on`、`/save-off`**：宿主没有周期自动存档调度（全仓无 autosave 调度，
   `McWorld.isAutoSave/setAutoSave` 为明确 UOE），开关只记录进程内状态；手动
   `/save-all` 仍真实走 `NativeBridge.worldSave()` 写回脏区块。命令输出明确说明，
   不伪造后台落盘。
5. **`/summon`**：依赖 lead 在 `NativeBridge.java` / `jvm_host.cpp` 补齐
   `worldSummon(String,double,double,double)` 与 `worldLastError()` 绑定；本命令
   端按约定签名调用，失败原因原样透传，未绑定时明确报 `Summon data source unavailable`。

## 自测同步

`CommandExecutionSelfTest`：
- `EXPECTED_IMPLEMENTED` 38 → 48（第一批 18 + 第二批 20 + 第三批 10）。
- 移除 `/save-off`、`/defaultgamemode` 的 "no executor" 断言；`/setworldspawn` 保留
  Unimplemented 断言并追加"缺出生点写入数据源"。
- 新增第三批断言：`title` 缺玩家/@a 空结果/未知 action、`teammsg` 控制台拒绝、
  `tag` 缺玩家/未知 action、`defaultgamemode` 非法值 + 真实写入并读回、`save-off/on`
  状态切换、`tps` 真实采样或明确未绑定、`trigger` 控制台拒绝、`summon` 未知类型与
  控制台缺坐标。

## 验证命令

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
java -cp "java/rt/build/classes;$(cat tools/codegen/deps-cp.txt)" \
  com.mcchajian.rt.command.CommandExecutionSelfTest
```

## 实际结果（2026-12-15）

- 编译：`scripts/build-java-rt.ps1` → `[java-build] ok`（rt 编译通过；lead 已补
  `NativeBridge.worldSummon/worldLastError` 声明与 `jvm_host.cpp` RegisterNatives 绑定，
  已核对 `native/src/host/jvm_host.cpp:1797/2525`）。
- 自测：`CommandExecutionSelfTest` → `[command] selftest RESULT: PASS (164/164, 929ms)`，
  exit code 0；覆盖 `registry.implemented==48`、`gap.setworldspawn` 明确原因、
  title/teammsg/tag/defaultgamemode/save-on/save-off/tps/trigger/summon 新断言。
- 首轮自测唯一失败为 `title.unknown action`：当时先解析目标再校验 action，已改为
  先校验 action（非法 action 不被 "Player not found" 掩盖），重编译后全过。
- 未做提交（按任务约束，无 git commit/push）。

## Lead 侧最终验证与修正（2026-12-15 21:15）

- `/summon` 的 JNI 已真实绑定：`NativeBridge.java` 声明 `worldSummon(String,double,double,double)I`
  / `worldLastError()Ljava/lang/String;`，`jvm_host.cpp` RegisterNatives（`mc_jni_worldSummon`
  → `mc_mobs_summon`，`mc_jni_worldLastError` → `mc_mobs_last_error`）。宿主协议探针
  `tools/server-bench/mob_probe.py` 实测 13/13 PASS：`/summon zombie` 回执含 network entity id、
  客户端收到 Add Entity(type=150)、未知类型/未装载区块返回明确错误。
- 命令协议探针（新宿主 `build/native/msvc-x64-rel/mcchajian_host.exe`）：
  `python -B tools/server-bench/command_probe.py --host ... --world-dir build/functional-probe-listener/world --plugins build/cmd-probe/plugins --out build/final-cmd-r2 --seconds 60`
  → `{"pass": true, "checks": 244, "failed": [], "host_exit": 0}`（244/244，含 /ban、/whitelist、
  /save-all、/stop、插件重载、世界写回）。
- 自测：`CommandExecutionSelfTest` → `164/164 PASS`（`build-java-rt.ps1` 重建后复跑）。
- 顺带修复一个独立 JVM 下的真实缺陷：`NativePlayerData.available()/ensureInitialized()` 在
  **非宿主 JVM 且无服务端根目录**时不再把可 `System.load` 到的 bridge DLL 当作可用数据源
  （原先会进入 native 初始化并触发 `msvcp140` 访问违例；宿主路径因 `MCCHAJIAN_ENTITY_POOL`
  必然存在而不受影响）。命令层因此稳定走 `data source unavailable ... not faking success` 路径。
