# 第 21 轮审计：世界 tick 控制 `/tick`（冻结 / 单步 / 冲刺 / 目标速率 / 查询）

日期：2026-12-18
基线：`516a4c2`（第 20 轮：执行器 70，占位 13；`/tick` 仍为"缺 native 冻结/步进控制接口"占位）。
目标：实现真实的 `/tick` 控制：冻结世界 tick、单步推进、冲刺（无节拍等待）、目标速率与真实查询。

## 结果

- 真实执行器 **70 → 71**；"明确报错"占位 **13 → 12**：
  `attribute data datapack debug fillbiome loot place publish recipe setidletimeout spectate transfer`。
- `heavy_join_probe`（fish-of-thieves，真实宿主 heavy-r8）新增检查 `server.tick_control` **PASS**；
  此前 `server.function_*` / `server.schedule_command` / `server.return_control` / 诊断 / 模组内容检查保持 PASS。
- `CommandExecutionSelfTest`：**336/336 PASS**（328 + 8 项 `/tick` 断言：usage、未知动作、非法 rate/区间、非法 step、非法 sprint 时间、独立 JVM 无 native 时 query/freeze 诚实报不可用不伪造状态）。
- 全量严格屏幕（heavy-r8 宿主 + r12z）：`initialized=95 failed=0`，`strict root-init=19/19`，exit=0。
- 回归（新标准 rel 宿主，含 tick 控制）：`mob_probe` pass=True（13 项，`failed=[]`）；`functional_probe`
  op 41/41、nonop 32/32（`failed=[]`）；红石 44/44、流体 12/12；`CommandSelfTest` 35/35、`TabTrim` 12/12、
  `PermissionSelfTest` 54/54。

## 实测证据（fish-of-thieves join，`build/heavy-join/fish-of-thieves/result.json` → `evidence.server_tick`）

tick 号序列（`/tick query` 的 `current tick`，来自宿主 header 真实读数）：

```
freeze 前        : t0 = 217
freeze 后 0.25s  : t1 = 224
freeze 后 +0.70s : t2 = 224   ← 冻结期间 tick 号完全不动（0.7s 无世界 tick）
/tick step 3 +0.5s: t3 = 227  ← 恰好推进 3（224 → 227），随后自动回到冻结
/tick unfreeze +0.45s: t4 = 240  ← 恢复推进
/tick rate 40 +0.35s : t5 = 267  ← 40 TPS 生效（约 +27 tick）
/tick rate 20 + sprint 10t + 0.55s: t6 = 306  ← 冲刺 + 正常节拍共 +39 tick
```

原始回复：

```
/tick query (冻结前): "Tick query: current tick 217, target rate 20 per second (50.00 ms/tick) | Frozen: no |
  TPS (last window): 20.68 over 103 ticks (4.981s, avg 48.36 ms/tick; wall-clock from Bootstrap.onTick)"
/tick freeze         : "Froze the game (world tick paused; commands and network keep being served; use /tick step <n> or /tick unfreeze)"
/tick query (冻结中): "Tick query: current tick 224, target rate 20 per second (50.00 ms/tick) | Frozen: yes | ..."
/tick step 3         : "Stepping 3 tick(s) while frozen"
/tick query (单步后): "Tick query: current tick 227, ... | Frozen: yes | ..."
/tick unfreeze       : "Unfroze the game (world tick resumed)"
/tick rate 40        : "Set target tick rate to 40 per second (25.00 ms/tick)"
/tick rate 20        : "Set target tick rate to 20 per second (50.00 ms/tick)"
/tick sprint 10t     : "Sprinting for 10 tick(s) (as fast as possible; world tick pacing temporarily skipped)"
```

probe 判定：`frozen`（t2==t1）、`step`（t3==t1+3）、`unfreeze`（t4>t3）、`rate`（t5>t4+4 且回复确认）、`sprint`（t6≥t5+8 且回复确认）全部为真。

## 实现

| 组件 | 说明 |
|---|---|
| `native/src/host/tick_control.{h,cpp}`（新） | 进程级 tick 控制状态（原子量）：`frozen`、`rate`（1..10000，默认 20）、`sprint_remaining`、`pending_steps`；`should_run_world_tick()`（未冻结或仍有单步欠账）、`note_world_tick_done()`（消耗单步/递减冲刺）、`sprinting()`、`set_frozen()`（解冻清空欠账与冲刺）、`step()/sprint()/set_rate()/reset()`。 |
| `native/src/host/main.cpp` hold 循环 | 冻结且无单步时：**跳过**方块刻/光照 flush/`mc_bridge_begin_tick`/世界时间/astrium 事件/`g_net->tick_world`，**仍调用 `jvm.tick(hold_index)`**（使 `Bootstrap.onTick → CommandBridge.processPending` 执行网络命令，`/tick unfreeze` `/tick step` 可用）并排空命令队列，按速率周期等待；不推进 `hold_index`。真实世界 tick 路径：每个执行 tick 后 `note_world_tick_done()`；节拍周期 = `1e6 / rate` 微秒；`sprinting` tick 不等待节拍并在结束后从当前时刻重新对齐（不积压欠账）。启动阶段固定 `--ticks` 的初始 tick 不归 `/tick` 管（早于 players/serving 窗口）。 |
| `native/src/host/jvm_host.cpp` | 新增 JNI：`worldTickFrozen/worldTickRate/worldTickSprintRemaining/worldTickPendingSteps/worldTickFreeze/worldTickSetRate/worldTickSprint/worldTickStep`，绑定进 `NativeBridge` 方法表。 |
| `NativeBridge` | 8 个 native 声明。 |
| `TickCommand`（新） | `/tick <query\|rate <rate>\|freeze\|unfreeze\|step [ticks]\|sprint [time]>`：真实调用 native；`query` 汇总宿主 tick 号 + native 状态 + `TickTimings` 墙钟 TPS（无样本如实说明）；`rate` 校验 1..10000 并回报实际生效值；`step` 仅冻结时可用并校验 1..1000000；`sprint` 未冻结时可用，时间单位 `t/s/d`（缺省 1s=20t）；重复冻结/未冻结解冻/未冻结单步/冻结冲刺均明确报错；独立 JVM 无 native 绑定时报 "Tick control is unavailable ... not bound"，不伪造状态。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 70→71；`missingReason` 删除 `tick` 占位。 |
| `CommandFunctions.onTick` | 冻结期间宿主以同一 tick 号重复调用 JVM tick：`onTick` 对 `tick == lastTick` 直接返回，避免 `#minecraft:tick` 函数与 `/schedule` 在冻结期间重复触发（只随真实世界 tick 推进）。 |
| `heavy_join_probe` | 4b-quater：`/tick query`→`freeze`→两次 query（0.25s/0.7s）→`step 3`→query→`unfreeze`→`rate 40`→query→`rate 20`→`sprint 10t`→query；按 tick 号差与回复文本判定 5 项子条件；证据 `evidence.server_tick`。 |

## 边界与未覆盖（如实）

- **冻结语义范围**：冻结暂停 hold（对外服务）循环里的世界/游戏 tick（方块刻、光照、begin_tick 事件、时间、实体/生物、网络世界同步、tick 号）；JVM tick（插件 `onTick`、Bukkit 调度器、`Bootstrap.onTick` 内命令处理、`FabricEventHooks` 回调）仍在每次循环以**相同 tick 号**运行以服务命令，因此依赖 tick 号的 Java 逻辑不会推进（`TickTimings` 不采样、`/schedule` 与 `#tick` 不触发），但插件 `onTick` 仍会被调用（数量与真实世界 tick 解耦）。启动阶段 `--ticks` 初始 tick 不受 `/tick` 控制。
- 冲刺只跳过节拍等待（尽快跑 tick），不改变单 tick 内容；`rate` 上界 10000（周期 100µs），未与 vanilla 的 tick 命令完全对齐（无 `sprint` 的 `TimeArgument` 全部单位/`step` 的 float 秒等，`t/s/d` 足够）。
- 长时间冻结期间不做世界同步（Set Time 等暂停）；网络 keepalive/连接线程独立运行。
- 剩余 12 个占位：`attribute data datapack debug fillbiome loot place publish recipe setidletimeout spectate transfer`。
