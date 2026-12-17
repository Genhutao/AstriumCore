# 第 23 轮审计：世界数据包运行期管理 `/datapack`（真实启停 → 函数/标签查找即时生效）

日期：2026-12-18
基线：`34cf3b0`（第 22 轮；执行器 71，占位 12；`/datapack` 仍是"只有启动期扫描，无运行期启用/禁用"占位）。
目标：实现 `/datapack list|enable|disable`，并让启用/禁用**真实影响**运行时数据包内容消费方
（命令函数与函数标签 `#minecraft:load`/`#minecraft:tick` 查找，以及 `pack.mcmeta` 描述读取）。

## 结果

- 真实执行器 **71 → 72**；"明确报错"占位 **12 → 11**：
  `attribute data debug fillbiome loot place publish recipe setidletimeout spectate transfer`。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增检查 `server.datapack_command` **PASS**
  （9 项子条件全真）；`server.function_*`/`server.tick_control`/`server.mod_block_*` 等保持 PASS。
- `CommandExecutionSelfTest`：**350/350 PASS**（336 + 14 项 `/datapack` 断言）；`CommandSelfTest` 35/35；
  `TabTrim` 12/12。
- 三目标 join 回归：`fish-of-thieves` / `artifacts` / `big-globe` 均 `JOIN_OK`、`server.datapack_command`
  PASS（`server.mod_block_*` / `server.function_*` / `server.tick_control` 等保持 PASS；仅剩两项静态注册表边界失败）。
- 全量严格屏幕（heavy-r8 + r12z）：`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。

## 实测证据（fish-of-thieves join，`evidence.server_datapack`）

数据包 `r19probe`（`pack.mcmeta` 描述 `r19 probe datapack`，含 `r19probe:hello` 等函数与 `#minecraft:load`/`tick` 标签）实测：

```
/datapack list enabled          → Enabled data packs (1): r19probe ("r19 probe datapack")
/datapack list available        → No disabled data packs are available.
/datapack disable r19probe      → Disabled data pack r19probe (function/tag lookup reloaded; in-memory only, not persisted to level.dat)
/function r19probe:hello        → Unknown function: r19probe:hello
/datapack list enabled          → No data packs are enabled (world datapacks: none enabled; mod jar functions/tags are always consulted).
/datapack list available        → Available (disabled) data packs (1): r19probe ("r19 probe datapack")
/datapack enable r19probe       → Enabled data pack r19probe (position: last; function/tag lookup reloaded; in-memory only, not persisted to level.dat)
/function r19probe:hello        → [Server] r19-function-hello | Changed the block at 15, 100, 12 | Executed function r19probe:hello (2 commands, 0 nested function calls)
/datapack disable nope          → Unknown data pack: nope
```

9 项子条件（启用列表含包名与描述、可用列表初始为空、禁用确认、禁用后函数 Unknown、启用列表移除、
可用列表出现、重新启用确认、函数恢复完整执行、未知包拒绝）全部为真。

自测（临时数据包 `pack`）还覆盖：`enable pack first`（`position: first`）后 `Executed function` 恢复、
`already enabled` 拒绝、未知锚点 `Unknown data pack anchor: nope`、非法位置 `Invalid datapack position: middle`、
默认 `list` 等价 `list enabled`、未知动作 `Unknown datapack action: frobnicate`，以及禁用后
`list enabled` 为空、`list available` 出现包名。

## 实现

| 组件 | 说明 |
|---|---|
| `CommandFunctions`（数据包选择） | 新增 `DISABLED_PACKS`（运行期禁用集）与 `PACK_ORDER`（启用顺序）；`allPackDirs()`（全部包，按目录名排序）与 `datapackDirs()`（过滤禁用、按 `PACK_ORDER` 优先其余按名排序）分离；`datapackEntries()` 返回 `DatapackEntry(name, enabled, description)`（描述从 `pack.mcmeta` 解析字符串或 `{"text":...}`，缺失/不可读如实标注）；`enableDatapack(name, position)`（`ok`/`already_enabled`/`unknown`/`unknown_anchor`/`disabled_anchor`/`invalid_position`；`first`/`last`/`before:<name>`/`after:<name>`；启用前 `materializePackOrder()` 固化当前启用顺序）；`disableDatapack(name)`（`ok`/`already_disabled`/`unknown`）；启停后 `invalidateTagCache()` 使 `#minecraft:load`/`#minecraft:tick` 下次 tick 重新解析（load 重新执行一次）；`resetForTest()` 清空选择状态。 |
| `DatapackCommand`（新） | `/datapack [list [available\|enabled]]`、`/datapack enable <name> [first\|last\|before <name>\|after <name>]`、`/datapack disable <name>`；列表输出含包名与 `pack.mcmeta` 描述；启停回复明确标注 `function/tag lookup reloaded; in-memory only, not persisted to level.dat`；错误路径明确（未知包/已启用/已禁用/未知锚点/锚点被禁用/非法位置/未知动作/用法）；补全：动作、按状态过滤的包名、位置参数。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 71→72；`missingReason` 删除 `datapack` 占位（剩余 11）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 72；临时数据包补 `pack.mcmeta`；14 项 `/datapack` 断言；`gap` 测试改为检查仍为占位的 `/attribute`。 |
| `heavy_join_probe` | `write_probe_function_pack` 写 `r19probe/pack.mcmeta`；4b-quinquies 执行上述 9 条命令并判定 9 项子条件；证据 `evidence.server_datapack`；新增 `server.datapack_command`。 |

## 边界与未覆盖（如实）

- **仅当前进程生效，不写回 `level.dat`**：`DataPacks` 的 `Enabled`/`Disabled` 列表未持久化；重启后恢复为"全部世界数据包启用"（与 vanilla 的持久化启停不同，回复与文档均明确标注）。
- **真实作用范围 = 本运行时的数据包消费方**：命令函数（`.mcfunction`）与函数标签（`#minecraft:load`/`#minecraft:tick`）。本运行时没有由数据包驱动的世界生成/战利品表/配方/进度/谓词等消费方，因此这些内容不在启停影响范围内（不存在可重载的对应子系统）。
- **模组 jar 内函数/标签不受启停影响**（始终按已加载模组 jar 查找）；压缩包（zip）形式的世界数据包不支持（仅目录）；`enable` 的 `before/after` 只影响同名资源（函数/标签）解析优先级，不改变 `list` 排序。
- **标签缓存刷新时机**：启停后下一次 tick 生效（`#minecraft:load` 会重新运行一次，`#minecraft:tick` 列表重建），不是同步重载；禁用包不会终止已在执行中的函数调用（当前调用继续走完）。
- 剩余 11 个占位：`attribute data debug fillbiome loot place publish recipe setidletimeout spectate transfer`。
