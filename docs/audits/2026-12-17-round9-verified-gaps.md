# 2026-12-17 第 9 轮：验证覆盖与真实缺口清单

## 本轮验证通过的玩法子系统（全部真实探针，非估算）

| 子系统 | 探针 | 结果 |
|---|---|---|
| 红石（含 moving_piston 动画） | `redstone_round3_probe.py` | **44/44 PASS** |
| 红石（压力板/火把掉落/红石线/阳光传感器） | `redstone_round2_probe.py` | **50/50 PASS** |
| 流体（水岩反应/黑曜石/草退化） | `fluids_round2_probe.py` | **12/12 PASS** |
| 世界模拟（重力/随机刻/火/树叶/作物/流体衰减） | `worldsim_probe.py` | **PASS 0 failures**，ticks=140 water_writes=118 lava_writes=104 gravity_falls=5 random_writes=2699 fire_ticks=11 |
| 生物（157 类型/召唤/追击/近战/击杀掉落/自然刷怪） | 内置 `MCCHAJIAN_MOBS_PROBE=1` | **RESULT PASS fail=0** |
| 模组方块世界层 | `heavy_join_probe.py` | 6 模组从 JAVA-ONLY 变 `at least one world command succeeded` |

红石累计 94 项全通过（round2 50 + round3 44），包含目标 1 明确点名的 `moving_piston` 动画、
火把烧毁、压力板、绊线、阳光传感器、analog 源。

## `mob_probe.py` 的失败是探针坐标问题，不是实现缺陷

`mob_probe.py` 报：

```
FAIL summon_feedback / add_entity_zombie
ERROR RuntimeError('summon did not produce Add Entity')
宿主日志：/summon zombie 11.50 -59.00 8.50
        -> "Failed to summon zombie: chunk is not loaded at target position"
```

但内置 C++ 探针在**同一个 store、同一份 fixture** 上全部 PASS，包括 `summon`、`chase`、
`melee`、`player-kill`、`natural-spawn`。

差别是坐标：内置探针先用 `surface` 找到真实可站立地面 `(8,8)` 再召唤；`mob_probe.py` 用写死的
`11.50,-59.00,8.50`。该坐标在这份 flat 存档里没有已装载区块（`--store-area 4` 只装 4×4，且 flat
预设下 worldgen 按设计**永不**生成缺失区块，见 `worldgen.cpp` 的 `flat_world` 分支）。

所以 `/summon` 本身是好的，报错文案也是诚实的（它没说成功）。这是**探针目标坐标**的问题，
本轮不据此声称生物子系统有缺口，也不去改实现迁就探针。

## 目标 1 仍然真实的缺口

### 漏斗/发射器自动搬运（未实现）

- `container_slots.cpp` 有 `MenuKind::hopper` 的 **GUI 槽位**（5 槽），可以手动移物；
- 但**没有**每 tick 的自动吸取/推送逻辑：`redstone.cpp` 里 `hopper` 只作为红石支撑面出现
  （28 处全是名字/支撑判定），没有任何 transfer 代码。

要补齐需要：方块实体物品存储 + tick 搬运规则（吸取上方/侧面、推入下方、冷却 8 tick、
比较器输出）+ 实体拾取。这是子系统级工作，约 500+ 行 C++，需要独立的完整回归。

### 20 个命令仍无执行器

`BuiltinCommandRegistry.missingReason` 的清单（实测 20 个）：

```
datapack timings fillbiome forceload function schedule return attribute data loot
place recipe spectate setidletimeout tick transfer debug jfr perf publish
```

逐个核对后，**它们各自缺的是子系统而不是执行器**：

| 命令 | 缺什么 |
|---|---|
| `forceload` | chunk ticket 子系统（NativeBridge 无按坐标强制加载/卸载/查询 ticket 的接口） |
| `attribute` | 玩家属性系统（`McEntity` 只有 health，无 base value + modifier） |
| `function` / `schedule` | 数据包函数运行期加载与执行器（`McScheduler` 有 tick 驱动，但没有函数体来源） |
| `data` | 方块实体/实体的完整 NBT 数据源（`Nbt.java` 有编解码，但没有可枚举的实体 NBT） |
| `loot` | loot table 求值器 |
| `recipe` | 配方运行期解锁状态 |
| `place` / `fillbiome` / `datapack` / `tick` / `transfer` / `debug` / `jfr` / `perf` / `publish` / `timings` / `spectate` / `setidletimeout` / `return` | 各自的数据源（结构放置、群系写入、数据包生命周期、tick 控制、跨服传输、诊断采集等） |

这解释了为什么不能靠「补 20 个执行器类」解决 —— 每个都要先有数据源。当前 `missingReason`
的文案已经写清缺什么，且返回明确错误而不是伪造成功，这是正确的状态。

### 多维度（下界/末地）

`join_game.cpp` 有维度名常量，`play_state.cpp` 有 `append_play_respawn`（支持维度切换的线缆），
但**只有一个 store**（overworld）。真多维度需要每维度独立 store + 传送时的 store 切换 + 各自的
region 目录。这是架构级改动。

## 下一步优先级

1. 漏斗/发射器自动搬运（目标 1 点名项，边界清晰，可独立验证）；
2. 物品/实体层：协议约束已确认（静态注册表），不投入；
3. 多维度：架构级，需要独立一轮。
