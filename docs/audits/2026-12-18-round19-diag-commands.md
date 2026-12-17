# 第 19 轮审计：服务器诊断/性能命令 `/jfr` `/perf` `/timings`（真实执行器）

日期：2026-12-18
基线：`073cf60`（第 18 轮：模组实体 `/summon` 打通；剩余命令占位 19 个）。
目标：把低风险但需要真实数据源的 3 个原版/运维命令从"明确报错占位"升级为真实执行器，补齐真实 tick/性能数据源。

## 结果

- 真实执行器 **64 → 67**（剩余"明确报错"占位 **19 → 16**）：
  `attribute data datapack debug fillbiome function loot place publish recipe return schedule setidletimeout spectate tick transfer`。
- `CommandExecutionSelfTest`：**306/306 PASS**（285 + 21 项新增断言）；`CommandSelfTest` 35/35；`TabTrim` 12/12；`PermissionSelfTest` 54/54。
- `heavy_join_probe`（fish-of-thieves，真实宿主 + 模组）新增 3 项检查全部 PASS：
  `server.timings_report`、`server.perf_report`、`server.jfr_recording`；同时此前方块/物品/实体/命令检查保持 PASS。
- 产出真实文件（`build/heavy-join/fish-of-thieves/debug/`）：
  `diag.jfr`（112,885 B）、`perf-20261218-035630-266.jfr`（112,877 B）、`perf-20261218-035630-266.txt`（605 B），
  `.jfr` 文件头为 `46 4C 52 00`（`FLR\0`，JFR 二进制魔数）。

## 实现

| 组件 | 说明 |
|---|---|
| `TickTimings`（新，`com.mcchajian.rt.command`） | 真实墙钟 tick 间隔采样器：`Bootstrap.onTick` 每 tick 入口 `record(tick, System.nanoTime())`，环形缓冲 2400 个间隔（20 TPS ≈ 120s）；`snapshot()` 给出 samples/ticks/秒/TPS/avg/p50/p95/max/窗口 tick 范围；`reset()` 清空。**诚实口径**：测的是相邻 `onTick` 入口的墙钟间隔（含 native 世界 tick + Java onTick/插件/模组回调 + 宿主节拍等待），不是 native-only CPU 直方图，也不是 `McServer.getTickTimes`/Bukkit timings。 |
| `JfrRecordings`（新） | 真实 `jdk.jfr.Recording` 管理器：`start/stop/dump/activeNames/stopAll`；输出目录 `debug/`（根 = `NativePlayerData.serverDir()`，空则 cwd；系统属性 `mcchajian.debug.dir` 可覆盖，自测用）；相对文件名解析到 `debug/`，绝对路径原样；JFR 不可用/写盘失败如实抛错；`Bootstrap` 关闭路径 `stopAll()` 回收未停录制。 |
| `/jfr <start\|stop\|dump\|list> [name] [filename]` | `start` 启动录制（可带落盘文件）；`stop` 停止并落盘（未配置文件则明确提示用 `dump`）；`dump` 运行中落盘；`list` 列活动录制；重复启动/停止不存在录制/未知动作均明确报错。 |
| `/perf <start\|stop\|status>` | `start`：启动 JFR 录制 + 清空 tick 采样窗口；`stop`：停止 JFR 落盘 `debug/perf-<stamp>.jfr`，同时写 `debug/perf-<stamp>.txt`（真实 TPS、平均/p50/p95/max 墙钟 tick 间隔、窗口 tick 范围、数据来源与局限说明、JFR 文件大小）；JFR 保存失败时仍写报告并如实标注失败原因。 |
| `/timings [report\|reset]` | 输出 `TickTimings` 当前窗口报告（TPS、avg/p50/p95/max、窗口范围、来源与局限）；`reset` 清空样本；无样本时明确说明。 |
| `Bootstrap` | `onTick` 入口调用 `TickTimings.onTick(tick)`；关闭路径调用 `JfrRecordings.stopAll()`。 |
| 注册表 | `BuiltinCommandRegistry.IMPLEMENTED` 增加 3 个执行器；`missingReason` 移除 `timings` 并收窄 `debug` 文案（指向 `/jfr` `/perf` `/timings`）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 64→67；新增 21 项断言：timings 空样本/人工样本（2×50ms→TPS 20.00、avg/p50/max=50.00）/reset/未知动作；JFR start/stop（真实文件 + `FLR\0` 魔数 + 非空）/重复 start/stop 未运行/dump 运行中落盘/list；perf start/stop（真实 `.txt` 含 `TPS 20.00`、`avg=50.00` + `.jfr`）/未运行 stop/status/重复 start。临时目录在 finally 清理。 |
| `heavy_join_probe` | 4b-bis 段落：`/timings`、`/perf start`→0.35s→`/perf stop`、`/jfr start diag diag.jfr`→0.3s→`/jfr stop diag`；检查回复文本、`debug/perf-*.txt` 真实数据、`.jfr` 存在且魔数 `FLR\0`；证据写入 `evidence.server_diag`。 |

## 实测证据（fish-of-thieves join，`build/heavy-join/fish-of-thieves/result.json`）

```
server.timings_report PASS:
  "Timings report (wall-clock tick intervals from Bootstrap.onTick) | Ticks: 107 in 3.390s window,
   TPS: 31.57, current tick: 107 | Tick interval ms: avg=31.68 p50=46.14 p95=62.07 max=65.10
   (samples=107, ticks 0..107) | Source: wall-clock inter-tick interval ..."
server.perf_report PASS:
  start: "Profiling started (session 20261218-035630-266): JFR recording + tick timing sampler; ..."
  stop : "Profiling stopped (session 20261218-035630-266): 15 ticks, TPS 25.14, avg 39.78 ms/tick;
          wrote ...\debug\perf-20261218-035630-266.txt and ...\perf-20261218-035630-266.jfr"
  perf-*.txt: "AstriumCore perf report / window: 15 ticks, 0.597 s, TPS 25.14 /
               tick wall-clock interval ms: avg=39.78 p50=49.91 p95=50.84 max=50.84 (samples=15) /
               window ticks: from 115 to 130 (current tick 130) / data source: ... / jfr: ... (112877 bytes)"
server.jfr_recording PASS:
  start: "Started JFR recording 'diag' (will save to ...\debug\diag.jfr)"
  stop : "Stopped JFR recording 'diag' (saved ...\debug\diag.jfr, 112885 bytes)"
  files: perf_jfr_magic_ok=True, diag_jfr_magic_ok=True
```

（TPS/avg 由真实 tick 时刻算出：宿主 `--fast` 启动阶段含较短间隔，故窗口 TPS 可高于 20；`p50=49.91ms` 反映稳态 20 TPS 节拍。数值原样记录，未修饰。）

## 复现

```
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
python -B tools/server-bench/heavy_join_probe.py --slug fish-of-thieves \
  --shadow build/fabric-r12z/classes-real-intermediary \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
# 自测
java -cp "java/rt/build/classes;java/demo/build/classes;<deps>" com.mcchajian.rt.command.CommandExecutionSelfTest
```

## 边界与未覆盖（如实）

- `/timings` 是墙钟 tick 间隔统计，不是 Bukkit/Paper timings 采样器（无 per-plugin/per-event 热点分解），
  也不是 native-only CPU 直方图；窗口内命令自身耗时计入。
- `/jfr` 抓取的是本 JVM（含 Java 侧模组/插件/命令/网络 JNI 回调）的真实 JFR 事件；native C++ 代码的
  采样不在 JFR 内（JFR 只覆盖 JVM 线程栈/事件）。录制期间会有约 1–2% 的 JFR 开销。
- `/perf` 的报告仅含 tick 墙钟统计 + JFR 文件，不等同原版 profiler 的逐 tick 细分报告；JSON 报告未实现。
- 剩余占位 16 个：`attribute data datapack debug fillbiome function loot place publish recipe return
  schedule setidletimeout spectate tick transfer`（按第 15 轮分类：`function/return/schedule` 需命令函数引擎；
  `tick` 需 native 冻结/步进写接口；`fillbiome` 需 biome 写回；`debug` 需调试订阅；其余见清单）。
