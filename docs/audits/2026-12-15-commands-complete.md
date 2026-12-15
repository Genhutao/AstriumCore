# 原版内置命令补齐实测（2026-12-15）

## 结果

- `BuiltinCommandRegistry` 真实执行器 **18 → 38**（已知命令名 86 不变；其余仍为显式 `UnimplementedCommand`）。
- `CommandExecutionSelfTest`：**152/152 PASS**（原 37 项；新增命令成功/参数错误/权限/未知输入/边界）。
- 协议级探针 `tools/server-bench/command_probe.py`（check50，一次性世界副本）：**244/244 PASS**，
  证据 `build/cmd-probe-run2/result.json`、`build/cmd-probe-run2.stdout`、`host.log`。
- 原有 `functional_probe.py` OP 45/45、非 OP 36/36 仍通过；`CommandSelfTest` 35/35、`TabTrimSelfTest` 12/12 通过。

## 新增真实执行器（按批次）

| 类别 | 命令 | 真实行为/证据 |
| --- | --- | --- |
| 世界编辑 | `/setblock`、`/fill` | 真实写 store（含 `[prop=val]` 属性状态解析，`BlockStates` + `NativeBridge.blockStateString`）；发 `BlockUpdate 0x08`/`SectionBlocksUpdate 0x52`；`fill` 支持 replace/keep/destroy/hollow/outline 与 `commandModificationBlockLimit` 上限；`destroy` 产生真实掉落物实体（Add Entity 0x01） |
| 规则 | `/gamerule advance_time` / `doDaylightCycle` / `max_block_modifications` / `commandModificationBlockLimit` | `advance_time` 写 worldtime；`doDaylightCycle` 别名映射；fill 上限真实生效；`keepInventory` 等无真实行为规则保持 `No live executor`，查询读 level.dat 真值 |
| 玩家状态 | `/effect give\|clear`、`/xp`/`/experience`、`/enchant` | 真实 potion 效果侧车 + `Update/Remove Mob Effect 0x82/0x4C`；XP 等级/经验 + `Set Experience 0x65`；43 条真实附魔表 + ItemMeta + 背包 `0x14` 重同步；不兼容物品/等级超限/未知附魔明确报错 |
| 管理 | `/kick`、`/ban`、`/ban-ip`、`/pardon`、`/pardon-ip`、`/banlist`、`/whitelist`、`/op`、`/deop` | `kick`/封禁在线玩家发真实 `Disconnect 0x20`；ban/ip/whitelist 读写 `banned-players.json`/`banned-ips.json`/`whitelist.json`（重启/重登仍生效）；op/deop 原子写 `ops.json` 并即时重算权限 |
| 服务器 | `/stop`、`/save-all`、`/reload`、`/plugins`、`/version`、`/tellraw` | `/stop` 让宿主优雅退出 rc=0；`/save-all` 触发 `worldSave` 并真实写脏区块（region 文件变化）；`/reload` 重载插件/配置（重载后命令仍可用）；`plugins`/`version`/`tellraw` 真实回执/广播 |

探针关键断言（`cmd-probe-run2.stdout` 摘要）：

- `setblock.props store state`、`fill` 的 store/BlockUpdate/掉落物断言通过；
- `enchant.hand diamond_sword sharpness:2`、`enchant inventory sync 0x14`、不兼容 `stone cannot support that enchantment`、空手目标 `ProbeB is not holding any item`；
- `ban.online ProbeB received Disconnect 0x20`、重登被拒、`pardon` 后可重进；`save-all changed region files on disk`、`stop host exited gracefully (rc=0)`。

## 已知边界

- 仍占位的命令：`summon`、`setworldspawn`、`defaultgamemode`、`bossbar`、`playsound`、`save-off/save-on`、`titles`、`particle`、`recipe`、`data`、`clone`、`spreadplayers` 等（共 86 已知名中约 48 个仍为显式占位）；`/gamerule` 仅对真实接线规则生效，其余明确 `No live executor`。
- `/enchant` 的附魔兼容/互斥用真实表 + `EnchantmentCompatData`；特殊附魔（如绑定诅咒/消失诅咒）交互按现有 ItemMeta 语义，未覆盖铁砧/附魔台。
- `/effect` 即时效果（instant_health/instant_damage）明确拒绝；`/xp` 经验球掉落未实现。
- `/save-all` 写回当前已装载 store；`save-off/save-on` 未实现。
- `/tellraw` 仅 ComponentJson → System Chat；复杂 click/hover 交互未验证。
- 以上均为 Windows x64 协议代理/一次性世界副本证据，不代表 ARM64/真实客户端 GUI 体验。
