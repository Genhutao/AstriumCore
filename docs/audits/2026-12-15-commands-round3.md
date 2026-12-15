# 命令补齐第三轮（task-186）审计记录

日期：2026-12-15
范围：`java/rt/src/com/mcchajian/rt/command/**`、`tools/server-bench/command_probe.py`、
`tools/gap-audit/allowlist.json`、本文件。
基线：第二轮已实现 48 个命令执行器；本轮新增 10 个真实执行器（48 → 58），
其余缺底层能力的命令保持 `UnimplementedCommand` 并更新缺失原因。

## 一、本轮新增真实命令（10 个）

| 命令 | 执行器 | 权限 | 真实路径 / 数据源 | 协议/状态证据 |
| --- | --- | --- | --- | --- |
| `/bossbar add\|remove\|list\|get\|set` | `BossBarCommand` | `minecraft.command.bossbar` | `BossRegistry.createKeyed/removeBossBar/bossBar` + `McKeyedBossBar`（setTitle/setColor/setStyle/setProgress/setVisible/addPlayer/removePlayer）→ `BossWire` 真实 `boss_event(0x09)` | 探针解 0x09 ADD（含更新后标题）与 REMOVE；`get value/max/color/style/players` 与 `list` 校验真实状态；`add` 默认 max=100/value=0，value 换算 progress=value/max |
| `/scoreboard objectives ...`、`/scoreboard players ...`、`/scoreboard teams ...` | `ScoreboardCommand` | `minecraft.command.scoreboard` | 主计分板 `McScoreboard`：`registerNewObjective/getObjective/unregister/setDisplaySlot/clearSlot/getScore/setScore/resetScore/getScores/getEntries`；`teams` 直接转发 `TeamCommand` | 探针解 0x6C Set Score（`ProbeA`/`sbprobe`=7，`ProbeB` 3→7）、0x60 Set Display Objective、0x4D Reset Score、0x68 Remove Objective；`get/list` 回执校验 |
| `/team add\|remove\|list\|join\|leave\|empty\|prefix\|suffix\|color\|friendlyfire\|option` | `TeamCommand` | `minecraft.command.team` | 主计分板 `McTeam`：`registerNewTeam/unregister/addEntry/removeEntry/setPrefix/setSuffix/setColor/setAllowFriendlyFire/setOption` → 0x6B `set_player_team` | 探针 0x6B：join / modify（prefix `[P]`）/ leave；`team list <team>` 回执校验 display/prefix/color/friendlyFire/members；`/teammsg` 同队投递验证见下 |
| `/damage <target> <amount> [cause]` | `DamageCommand` | `minecraft.command.damage` | `Player#damage(double)` → `McEntity.damage` → `NativeBridge.entityDamage`（C++ 池结算），`getHealth()` 读回同一池内存 | 探针连续三次 `/damage ProbeB`：20.0→16.0、16.0→14.0、14.0→13.0，证明血量真实持久；cause 仅做 vanilla 名称校验并回显（本运行时无可构造 DamageSource，不伪造来源特有结算） |
| `/clone <x1> <y1> <z1> <x2> <y2> <z2> <dx> <dy> <dz> [replace\|masked]` | `CloneCommand` | `minecraft.command.clone` | 源格 `McBlock.rawStateId()` 读取 → 目标格 `McBlock.setBlockState(state, true)`（与 /setblock、/fill 同一条写入+BlockUpdate 路径）；先读完再写，重叠安全；体积走 `max_block_modifications` | 探针 `/cmdstate block` 验证 stone 复制、replace 覆盖 glass、masked 跳过空气不写目标；0x08 BlockUpdate 在 (15,100,15) |
| `/execute [as <targets>] [at <targets>] [positioned <x> <y> <z>] run <command...>` | `ExecuteCommand` | `minecraft.command.execute` | 子命令按序应用后经 `CommandRegistry.dispatch` 真实递归分发；`at`/`positioned` 用委托 `Player` 动态代理覆盖 `getLocation/getWorld/getX/Y/Z`，其余方法转发真实玩家 | 探针：`execute run seed`、`execute positioned 6 100 6 run setblock ...`（0x08 + /cmdstate）、`execute positioned 31 100 31 run spawnpoint` → `31, 100, 31`、`execute as ProbeA at ProbeB run spawnpoint` → ProbeB 坐标；`as ProbeB`（非 OP）内层 seed 被真实权限拒绝；不支持子命令明确报错 |
| `/random roll\|value <range>` | `RandomCommand` | `minecraft.command.random` | `ThreadLocalRandom.nextLong(min, max+1)`；支持 `a..b`、单值、`<min> <max>` | 探针校验 `1..6` 落在范围、`value 42` 精确、单值 5、非法范围/动作报错 |
| `/locate biome <biome>` | `LocateCommand` | `minecraft.command.locate` | `World#getBiome(x,y,z)` → `NativeBridge.worldBiomeAt` 真实存档群系；在发送者周围 ±64 格按 4 格步长扫描取最近；群系解析先触发 `Biome.PLAINS` 常量初始化再查 `McBiomeRegistry`（支持 `plains`/`minecraft:plains`） | 探针先从回执读出发送者所在群系 key，再精确 `/locate biome <key>` 命中：校验坐标在 ±64、距离与坐标一致、重复调用确定性；未知群系/结构定位明确报错 |
| `/spreadplayers <centerX> <centerZ> <spreadDistance> <maxRange> <respectTeams> <targets>` | `SpreadPlayersCommand` | `minecraft.command.spreadplayers` | `Player#teleport(Location)`（写实体池 + 0x46 同步）；y 用 `World#getHighestBlockYAt(x,z)+1` 真实扫描；`respectTeams=true` 按主计分板 `getEntryTeam` 分组同点 | 探针：`@a` 同队（ProbeA/ProbeB 已在 `probes` 队）→ 两者 0x46 落点完全一致、在 20±8 内、y 合法；`false` 回执无 respect 后缀；错误参数/非 OP 拒绝 |
| `/item replace\|give\|clear ...` | `ItemCommand` | `minecraft.command.item` | `PlayerInventoryImpl` 真实 41 槽：`getItemInMainHand/setItemInMainHand/getItemInOffHand/setItemInOffHand/getItem/setItem/addItem/clear`；槽名 mainhand/offhand/head/chest/legs/feet/hotbar.N/inventory.N/0..40 | 探针：replace mainhand → `/cmdstate hand` `diamond_sword count=1` + 0x14 Set Container Slot；ProbeB mainhand bread×3 后 `from entity` 复制到 ProbeA（bread×3）；`give`；clear mainhand → `empty`；offhand replace/clear；错误槽/物品/玩家拒绝 |

说明：`/teammsg`、`/tm` 第二轮已实现（`TeamMsgCommand`）；本轮探针补了协议级验证：
ProbeB（非 OP）在同队内发 `/teammsg` → ProbeA 收到 `ProbeB whispers to your team: ...`，
发送者收到 `You whisper to your team: ...`；ProbeA 发时 ProbeB 同样收到。

## 二、未实现命令（保持 `UnimplementedCommand`，原因已更新）

| 命令 | 缺失原因（`BuiltinCommandRegistry.missingReason` 与文档一致） |
| --- | --- |
| `playsound` / `stopsound` | 缺客户端音效发包通道：`McPlayer.playSound/stopSound` 明确 UOE（Java 无 0x73 Sound Effect 包发送路径），native 无命令侧音效广播接口；不伪造播放/停止 |
| `particle` | 缺客户端粒子发包子道：Java 侧无 particle 网络包发送接口，`McWorld/McPlayer` 粒子 API 未实现 |
| `recipe` | 配方表可查（`RecipeRegistry.getRecipeById`），但 `McPlayer.discoverRecipe/undiscoverRecipe` 明确 UOE，`RecipeBook` 会话私有于 `PlayerProgression`，无真实 give/take 写路径；不伪造解锁成功 |
| `schedule` / `function` / `return` | 无 datapack function 加载/执行上下文；`McScheduler` 只服务插件任务，不能解析/执行 function 宏与命令队列 |
| `attribute` | 无属性修饰符注册表/基础值数据源 |
| `battle` 其余：`setworldspawn`、`fillbiome`、`forceload`、`place`、`data`、`loot`、`ride`、`spectate`、`setidletimeout`、`tick`、`transfer`、`debug`/`jfr`/`perf`、`publish`、`datapack`、`timings` | 维持第二轮/既有诚实缺口原因（无写入/子系统数据源），本轮未伪造 |

## 三、测试与门禁

1. **Java 编译**：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1`
   → `[java-build] ok`。
2. **命令自测** `CommandExecutionSelfTest`：`EXPECTED_IMPLEMENTED` 48 → 58；
   新增 10 条命令的用法/错误路径/纯 JVM 可验证真实效果断言（bossbar 创建/设置/get/list/remove、
   scoreboard 目标与分数读写、team 创建/属性/加入/移除、damage 参数校验、clone 参数校验、
   execute run/错误路径、random 范围、locate 错误、spreadplayers 参数校验、item 错误路径）。
   结果：`[command] selftest RESULT: PASS (218/218)`。
3. **协议探针** `command_probe.py`（`--seconds 60`）：
   - 基线 244 检查全部保留并通过；
   - 新增 136 检查（bossbar/scoreboard/team/teammsg/damage/clone/execute/random/locate/
     spreadplayers/item），共 **380 检查全 PASS**；`build/final-cmd-r3/result.json`
     `{"pass": true, "checks": 380, "failed": [], "host_exit": 0}`。
4. **缺口门禁** `scripts/verify-gap.ps1`：`GAP RESULT: PASS (FAIL=0, WARN=5, INFO=2)`；
   `allowlist.json` 新增 10 条 `aliases() -> return List.of();` 登记（无别名=空表，真实值），
   未登记静默假值 0。

## 四、诚实边界与实现备注

- **`/damage` 的 cause**：只做 vanilla 伤害类型名校验并回显；`McPlayer.damage(double, DamageSource)`
  在本运行时也仅转调 `super.damage(amount)`，无伤害来源注册表，因此不声称火焰/摔落等来源特有结算。
- **`/bossbar` 的 max/value**：Bukkit `BossBar` 只暴露 0..1 progress；命令层按 vanilla
  max（默认 100）维护 `MAX_BY_KEY` 并把 `value/max` 真实写入 progress 下发 0x09；
  `get max/value` 读回命令层 max 与真实 progress 换算值。bossbar 状态为进程内（重启不保留），
  与 `McScoreboardManager` 主计分板同一边界。
- **`/execute` 子集**：只支持 `as`/`at`/`positioned`/`run`；`at`/`positioned` 需要 Player
  执行者（控制台用 `execute as <player> ...`）；未支持 `if/unless/store/align/anchored/rotated/
  facing/in`，遇到明确报 `Unsupported execute subcommand`。`~` 相对坐标只在 `positioned` 参数
  解析，不重写内层命令参数（内层 `/setblock ~ ~ ~` 仍由 SetBlockCommand 自行拒绝，探针未伪造）。
- **`/locate biome` 扫描范围**：只扫描 ±64 格、4 格步长（覆盖已装载存档的 4×4×4 群系单元）；
  未命中时回执给出原点群系 key 与"仅已装载群系可搜索"；`/locate structure` 明确不支持。
- **`/spreadplayers`**：y 取 `getHighestBlockYAt+1`（真实扫描）；同队同点通过主计分板队伍判定；
  未实现 vanilla 的完整碰撞/安全落点求解（如实说明为随机方形取点 + 最小间距尝试 64 次）。
- **`/item`**：`replace ... from entity ...` 8 参数形态（vanilla `item replace entity <target>
  <slot> from entity <source> <slot>`）；`item give` 为本运行时便捷扩展（等价 /give 的
  `addItem` 路径），`item clear <target> [slot]` 默认 mainhand。
- **测试期并发**：构建中途曾遇到非本任务文件 `ShadowClassLoader.java` 的瞬时编译错误
  （另一并行任务编辑中），未改动该文件；其修复后重编译通过。
