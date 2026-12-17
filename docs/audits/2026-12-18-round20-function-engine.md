# 第 20 轮审计：数据包函数引擎 `/function` `/return` `/schedule` + `#load`/`#tick` 标签

日期：2026-12-18
基线：`b649b67`（第 19 轮：真实执行器 67，占位 16；`/function` `/return` `/schedule` 仍是明确报错占位）。
目标：实现真实数据包函数引擎（读取世界数据包/模组 jar 的 `.mcfunction` 与函数标签，逐行真实分发命令，
支持返回值、定时执行与 load/tick 标签）。

## 结果

- 真实执行器 **67 → 70**；"明确报错"占位 **16 → 13**：
  `attribute data datapack debug fillbiome loot place publish recipe setidletimeout spectate tick transfer`。
- `CommandExecutionSelfTest`：**328/328 PASS**（306 + 22 项新增断言）；`CommandSelfTest` 35/35；`TabTrim` 12/12；`PermissionSelfTest` 54/54。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增 4 项检查全部 PASS：
  `server.function_command`、`server.return_control`、`server.schedule_command`、`server.function_load_tick_tags`；
  此前方块/物品/实体/命令/诊断检查保持 PASS（仅两项静态注册表边界仍失败）。

## 实测证据（fish-of-thieves join，`build/heavy-join/fish-of-thieves/result.json`）

探针在 `stage_world` 后向隔离世界写入真实数据包 `world/datapacks/r19probe/`（`data/r19probe/function/*.mcfunction`
与 `data/minecraft/tags/function/{load,tick}.json`），然后：

| 测试 | 实际回复（原始） | 结论 |
|---|---|---|
| `/function r19probe:hello`（`say` + `setblock 15 100 12 stone`） | `[Server] r19-function-hello \| Changed the block at 15, 100, 12 \| Executed function r19probe:hello (2 commands, 0 nested function calls)`；`Block Update 0x08 @ (15,100,12)` 收到 | 函数逐行真实执行，`say` 广播与 `setblock` 世界写入生效 |
| `/function r19probe:returner`（`say before` / `return 7` / `say after`） | `[Server] r19-before-return \| Function r19probe:returner returned 7 (2 commands, 0 nested function calls)`；`r19-after-return-should-not-run` 未出现 | `return 7` 终止函数，后续行未执行，返回值透传到命令回复 |
| `/function r19probe:nested`（外层 `say` + `function r19probe:hello` + 外层 `say`） | `r19-nested-outer`、`r19-function-hello`、`r19-nested-after` 均出现；`Executed function r19probe:nested (5 commands, 1 nested function calls)` | 嵌套函数真实执行；命令计数含子树（3 外层 + 2 子层），嵌套调用计数 1 |
| `/return 5`（函数外） | `You can only use /return inside a function.` | 函数外 `/return` 明确拒绝 |
| `#minecraft:load`（`setblock 0 100 0 gold_block`） | 进服后 `/execute if block 0 100 0 gold_block run say r19-load-observed` → `[Server] r19-load-observed` | 首个 tick 真实执行 load 标签函数并写入世界 |
| `#minecraft:tick`（`setblock 1 100 0 gold_block`） | `/execute if block 1 100 0 gold_block run say r19-tick-observed` → `[Server] r19-tick-observed` | 每 tick 真实执行 tick 标签函数 |
| `/schedule function r19probe:scheduled 6t` | `Scheduled function r19probe:scheduled to run in 6 ticks (replace; at tick 177)`；约 0.95s 后收到 `[Server] r19-scheduled-ran` | 到期以控制台（服务器）身份真实执行 |
| 再次调度 40t 后 `/schedule clear r19probe:scheduled` | `Cleared 1 scheduled function(s) for r19probe:scheduled` | 清除待执行条目 |

自测还验证了：`return fail`（`Function r19test:failer returned fail (1 commands, 0 nested function calls)`）、
`return run function r19test:returner` 返回值透传（`returned 7 (3 commands, 1 nested function calls)`）、
宏行 `$say ...` 明确拒绝（`... uses macro line ...; mcfunction macro arguments are not supported`）、
`/function <name> extra` 明确拒绝、load 只跑一次而 tick 每 tick 跑、unknown function / invalid time / invalid
schedule mode / clear 无条目等错误路径。

## 实现

| 组件 | 说明 |
|---|---|
| `CommandFunctions`（新，`com.mcchajian.rt.command`） | 数据包/模组 jar 函数与标签读取（`<world>/datapacks/<pack>/data/<ns>/function/<path>.mcfunction`、`data/<ns>/tags/function/<tag>.json`、模组 jar 内同路径 zip 条目；`mcchajian.datapacks.dir` 可覆盖根目录，自测用）；逐行经 `CommandRegistry.dispatch` 真实分发；函数调用帧（`ThreadLocal` 栈）支持 `/return`；`#` 注释/空行/前导 `/` 处理；depth ≤100、单次顶层命令链 ≤65536（超限明确报错）；`/schedule` 队列；`#minecraft:load`（首个 tick 一次）与 `#minecraft:tick`（每 tick）标签（`values` 字符串或 `{"id":...}`、嵌套 `#` 递归展开深度 8）；`resetForTest`/`shutdown`。 |
| `FunctionCommand` | `/function <name>`：顶层回复 `Executed function <id> (<N> commands, <M> nested function calls)` 或 `Function <id> returned <value\|fail> (...)`；嵌套调用不发聊天回复（与 vanilla 一致）；未知函数/宏/额外参数/深度超限明确报错；补全列世界数据包函数。 |
| `ReturnCommand` | `/return <int>\|fail\|run <command>`：仅函数内可用；`run function <name>` 透传子函数返回值，其它命令按成功=1/失败=0；不自行发聊天消息。 |
| `ScheduleCommand` | `/schedule function <name> <time> [append\|replace]`（`t`/`s`/`d`，校验函数存在与时间/模式合法性）；`/schedule clear <name>`；回复目标 tick 与清除条数。 |
| `ModLoader.loadedJarPaths()` | 只读快照：已发现模组的 jar 路径（按需 zip 查函数/标签条目）。 |
| `Bootstrap` | `onTick` 在 Bukkit 调度器之后调用 `CommandFunctions.onTick(tick)`；关闭路径 `CommandFunctions.shutdown()`。 |
| 注册表 | `IMPLEMENTED` 67→70；`missingReason` 删除 `function/schedule/return` 占位。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 70；临时数据包 + `mcchajian.datapacks.dir` 覆盖；22 项断言（上列全部语义 + 计数 + 标签次数 + 调度到期/清除）。 |
| `heavy_join_probe` | `write_probe_function_pack(world)` 在 `stage_world` 后写入 `r19probe` 数据包；4b-ter 段落执行上述 8 组命令，校验回复/区块更新/`execute if block` 观察；证据 `evidence.server_functions`。 |

## 回归

- `artifacts` / `big-globe` / `fish-of-thieves` join：均 `JOIN_OK`、`world_command_only`、`host.clean_exit` PASS；
  三个目标上 `server.timings_report` / `server.perf_report` / `server.jfr_recording` /
  `server.function_command` / `server.return_control` / `server.schedule_command` /
  `server.function_load_tick_tags` 全部 PASS；方块/物品/实体检查与第 18/19 轮一致。
- `CommandSelfTest` 35/35、`CommandExecutionSelfTest` 328/328、`TabTrim` 12/12、`PermissionSelfTest` 54/54。

## 边界与未覆盖（如实）

- **函数宏参数未实现**：行首 `$` 的宏函数与 `/function <name> <arguments>` 会明确报错；`with` 子命令未实现。
- **标签语义简化**：只解析 `values`（字符串或 `{"id": ...}`），不实现 `replace` 合并规则；嵌套 `#` 标签按简单递归展开（深度 8）；不支持 zip 形式的数据包（只读目录与模组 jar 条目）。
- **模组 jar 函数来源**：读取路径已实现（zip 条目按需查找），但本轮真实证据全部来自世界数据包（被测模组未提供 mcfunction 函数）；模组 jar 内的函数/标签未做真实模组实测。
- `/return run <command>` 的 `<command>` 参数由命令分发器按空格切分后再拼接，含引号/空格的复杂子命令可能被重新分词（与 `/execute run` 同一边界）。
- `/schedule` 不支持 append 的重复条目去重报告（按条追加）；到期函数以控制台身份执行，控制台无位置来源，函数内使用 `execute if block` 等位置条件时需 `as @a at @s` 或绝对坐标命令（`setblock` 等直接可用）。
- 剩余 13 个占位：`attribute data datapack debug fillbiome loot place publish recipe setidletimeout spectate tick transfer`。
