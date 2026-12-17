# 第 30 轮审计：`/debug`（真实 tick 分析器）与 `/publish`（专用服已托管端口语义）

日期：2026-12-18
基线：`529120f`（第 29 轮；执行器 77，占位 6；`/debug`、`/publish` 仍是"未实现"占位）。
目标：补齐两个剩余命令占位：
1. `/debug start|stop` 对齐原版 1.21.11 `DebugCommand` 的 **tick 分析器**语义：真实逐 tick 墙钟采样、
   真实 seconds/ticks/TPS、按原版文案回复、写出 `debug/profile-results-<时间戳>.txt`；`/debug function`
   命令级 trace 未实现，明确报错不伪造；
2. `/publish` 对齐原版 1.21.11 语法与**专用服语义**（jar 逐字节核对：`DedicatedServer.isPublished()`
   恒为 true，故 `/publish` 报 `Multiplayer game is already hosted on port <端口>`；不重绑监听、不伪造 LAN 发布）。

## 结果

- 真实执行器 **77 → 79**；"明确报错"占位 **6 → 4**：`data fillbiome place recipe`。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增检查 `server.debug_profiler`、`server.publish_command`
  **PASS**（14/14 子条件，见下）；`artifacts` / `big-globe` 同样 PASS；三目标 join 均 `JOIN_OK`，
  仅剩 2 项静态注册表边界失败。
- `CommandExecutionSelfTest`：**406/406 PASS**（393 + 13 项）；`CommandSelfTest` 35/35、`TabTrim` 12/12、
  `PermissionSelfTest` 54/54。
- 全量严格屏幕（heavy-r11 + r12z，Java-only 改动后）：`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。
- 本轮为 Java-only（无 native 改动）；native 相关回归沿用第 29 轮同一二进制（红石 44/44、流体 12/12、
  `mob_probe` pass、`functional_probe` 41/41 & 32/32、`container_round2` 57/57）。

## 实测证据（fish-of-thieves，`evidence.server_debug_publish`）

| 命令 / 观测 | 实际结果 |
|---|---|
| `/publish`（OP，宿主 `--net-port 0` 随机端口） | `Multiplayer game is already hosted on port <实际监听端口>`（与探针连接端口逐字一致；原版 `commands.publish.alreadyPublished`） |
| `/publish allowCommands maybe` | `Invalid allowCommands: maybe (expected true or false)` |
| `/publish allowCommands true gamemode nope` | `Invalid gamemode: nope (expected survival, creative, adventure, or spectator)` |
| `/publish allowCommands true gamemode survival port 70000` | `Invalid port: 70000 (expected 0..65535)` |
| `/publish port 25565` | `Usage: /publish [allowCommands <true|false>] ...`（原版嵌套链要求 `allowCommands` 在前） |
| `/debug` | `Usage: /debug <start|stop|function <name>>` |
| `/debug stop`（未运行） | `The tick profiler hasn't started` |
| `/debug start` | `Started tick profiling`；再次 start → `The tick profiler is already started` |
| 运行 ~0.9s 后 `/debug stop` | 实测：`Stopped tick profiling after 1.40 second(s) and 28 tick(s) (20.00 tick(s) per second)`；写出真实 `debug/profile-results-20261218-051714-695.txt`：`started_tick=747 ended_tick=774`、`seconds=1.400 ticks=28 tps=20.00`、`# tick interval_ms` 后为真实逐 tick 间隔（如 `747 50.119`、`748 49.699`、`749 50.488`…） |
| 再次 `/debug stop` | `The tick profiler hasn't started` |
| `/debug function r19probe:hello` | `Debug function tracing is not implemented: ... nothing was traced. ...`（明确不伪造 Traced 回复/文件） |
| `/debug bogus` | `Unknown debug action: bogus (expected start, stop, or function).` |

## 实现

| 组件 | 说明 |
|---|---|
| `DebugProfiler`（新，`com.mcchajian.rt.command`） | 激活期间 `Bootstrap.onTick(tick)` 逐 tick 采样 `System.nanoTime()` 间隔；`stop()` 计算真实 `seconds`/`ticks`/`tps`，写 `debug/profile-results-<yyyyMMdd-HHmmss-SSS>.txt`（真实采样汇总 + 每 tick 毫秒行；目录复用 `JfrRecordings.debugDir()`，支持 `mcchajian.debug.dir` 覆盖；写失败如实返回 null 并打印错误）；`shutdown()` 若仍运行则停止落盘；`reset()`。未收到任何 tick 时 `ticks=0`、`tps=0.00`（不伪造）。 |
| `DebugCommand`（新） | `/debug start|stop|function <name>`：原版文案（`Started tick profiling`、`The tick profiler is already started`、`The tick profiler hasn't started`、`Stopped tick profiling after %.2f second(s) and %d tick(s) (%.2f tick(s) per second)`）；`function` 明确报未实现；未知动作/参数错误/usage；补全。权限 `minecraft.command.debug`。 |
| `PublishCommand`（新） | 原版 1.21.11 嵌套链 `/publish [allowCommands <bool>] [gamemode <mode>] [port <0..65535>]`；专用服 `isPublished()==true` → `Multiplayer game is already hosted on port <Server.getPort()>`（`McServer.getPort()` 取宿主导出的真实监听端口）；无监听端口/未配置时回退 `Unable to host local game`（= 原版 `publishServer()` 返回 false）；参数校验与错误文案；不创建/重绑任何 LAN 监听；补全。权限 `minecraft.command.publish`。 |
| `Bootstrap` | `onTick` 调 `DebugProfiler.onTick(tick)`（`TickTimings.onTick` 之后）；`shutdown` 调 `DebugProfiler.shutdown()`。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 77→79；删除 `debug`、`publish` 占位（剩余 4）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 79；13 项新断言：`/debug` usage、stop-not-running、start、重复 start、注入 2 个真实采样（间隔 60ms）后 stop 回复含 `2 tick(s)` 且文件含 `ticks=2`/`started_tick=100 ended_tick=101`、二次 stop、function 未实现、未知动作；`/publish` 无端口回退 `Unable to host local game`、非法 bool/gamemode/port、错误参数链。 |
| `heavy_join_probe` | 4b-undecies：`/publish` 真实端口断言 + 4 项非法参数；`/debug` 全流程 + 解析 reply（秒/ticks/TPS，ticks≥8）+ 读取 `out/debug/profile-results-*.txt` 校验 `ticks=N`/`# tick interval_ms`/`started_tick=`；`server.debug_profiler`、`server.publish_command`。 |

## 边界与未覆盖（如实）

- `/debug function <name>` **未实现**：本运行时无"命令级 trace"（把函数内每条命令及其耗时写入 trace 文件）的执行器；
  明确报错且不生成文件（不伪造 `Traced N command(s) ...`）。`/debug start|stop` 是 tick 级墙钟分析器
  （不对单条命令分桶，非原版 `ProfileResults` 的命令树格式；结果文件为自定义文本格式而非原版
  `debug/profile-results-*.txt` 的逐命令耗时格式——文件名同前缀，内容为真实逐 tick 采样汇总）。
- `/publish` 为**专用服语义**：不实现单人集成服的"开 LAN 端口/UPnP 发布"（本运行时无单人集成服模式，
  监听端口在启动期已绑定）；带参数形式仅做原版语法/范围校验后按专用服语义报已托管端口。
- `/debug stop` 回复严格为一条原版文案（结果文件路径只写入宿主 stdout 日志，不额外发聊天行）。
- 剩余 4 个占位：`data fillbiome place recipe`。
