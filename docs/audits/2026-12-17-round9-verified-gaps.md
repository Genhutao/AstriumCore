# 2026-12-17 第 9 轮：验证覆盖与真实缺口清单

## 先纠正上一版本文档的错误

本文档初版断言「漏斗/发射器自动搬运未实现」，依据是 `redstone.cpp` 里 28 处 `hopper` 全是
名字/支撑面判定、没有 transfer 代码。**这个结论是错的**，因为我只搜了 `redstone.cpp`。

真实情况：容器 tick 系统在 `native/src/bridge/blockentity.cpp`：

```c
// 容器 tick（tick 线程）：推进已跟踪/已装载区块内的 hopper 传输与 dispenser/...
int mc_container_tick(struct mc_chunk_store* store);
```

`acceptor.cpp:16620` 的 `play_container_tick()` 调用 `mc::containers::tick_containers(store, changes)`，
把变更转成方块更新广播、比较器通知、堆肥等级事件。整条链路是通的。

实测：

| 探针 | 结果 |
|---|---|
| `container_hopper_probe.py` | **24/24 PASS**（发射器放方块、单次触发、占位掉落、非方块物品） |
| `container_round2_probe.py` | **57/57 PASS**（漏斗/发射器/投掷器/酿造/熔炉/锻造/切石机/GUI 类型） |
| `compost_hopper_probe.py` | **10/10 PASS**（含重启后 30 槽位与六等级一致） |

结论更正为：**容器扩展（漏斗/发射器/投掷器/酿造/熔炉/锻造/切石机/堆肥桶）已完整实现并验证**，
不是缺口。教训：判断某子系统缺失前，必须搜 `blockentity.cpp` / `containers` 命名空间，不能只看
`redstone.cpp` 的局部引用。

## 本轮验证通过的玩法子系统（全部真实探针）

| 子系统 | 探针 | 结果 |
|---|---|---|
| 红石（含 moving_piston 动画/火把烧毁/压力板/绊线/阳光传感器） | `redstone_round2_probe.py` + `redstone_round3_probe.py` | **50/50 + 44/44 PASS** |
| 流体（水岩反应/黑曜石/草退化/源移除衰减） | `fluids_round2_probe.py` | **12/12 PASS** |
| 世界模拟（重力/随机刻/火/树叶/作物/流体衰减） | `worldsim_probe.py` | **PASS**：ticks=140 water_writes=118 lava_writes=104 gravity_falls=5 random_writes=2699 fire_ticks=11 |
| 生物（157 类型/召唤/追击/近战/击杀掉落/自然刷怪） | 内置 `MCCHAJIAN_MOBS_PROBE=1` | **RESULT PASS fail=0** |
| 容器（漏斗/发射器/投掷器/酿造/熔炉/锻造/切石机） | `container_hopper_probe.py` + `container_round2_probe.py` + `compost_hopper_probe.py` | **24/24 + 57/57 + 10/10 PASS** |
| 模组方块世界层 | `heavy_join_probe.py` | 6 模组从 JAVA-ONLY 变 `at least one world command succeeded` |

累计 **197 项探针检查全通过**，覆盖目标 1 的红石、流体、物理/重力/随机刻/火、容器扩展四类。

## `mob_probe.py` 的失败是探针坐标问题，不是实现缺陷

`mob_probe.py` 报：

```
FAIL summon_feedback / add_entity_zombie
宿主日志：/summon zombie 11.50 -59.00 8.50
        -> "Failed to summon zombie: chunk is not loaded at target position"
```

但内置 C++ 探针在**同一 store、同一 fixture** 上全部 PASS（summon/chase/melee/player-kill/
natural-spawn）。差别是坐标：内置探针先用 `surface` 找真实可站立地面 `(8,8)` 再召唤；
`mob_probe.py` 写死 `11.50,-59.00,8.50`，该坐标在这份 flat 存档里没有已装载区块
（`--store-area 4` 只装 4×4，且 flat 预设下 worldgen 按设计**永不**生成缺失区块）。

所以 `/summon` 本身是好的，报错文案也诚实（没说成功）。这是**探针目标坐标**的问题。

## 目标 1 仍然真实的缺口

### 20 个命令无执行器

`BuiltinCommandRegistry.missingReason` 清单（实测 20 个）：

```
datapack timings fillbiome forceload function schedule return attribute data loot
place recipe spectate setidletimeout tick transfer debug jfr perf publish
```

逐个核对，它们**各自缺的是子系统而不是执行器**：

| 命令 | 缺什么 |
|---|---|
| `forceload` | chunk ticket 子系统（NativeBridge 无按坐标强制加载/卸载/查询 ticket 的接口） |
| `attribute` | 玩家属性系统（`McEntity` 只有 health，无 base value + modifier） |
| `function` / `schedule` | 数据包函数运行期加载与执行器（`McScheduler` 有 tick 驱动，但没有函数体来源） |
| `data` | 方块实体/实体的完整 NBT 数据源（`Nbt.java` 有编解码，但没有可枚举的实体 NBT） |
| `loot` | loot table 求值器 |
| `recipe` | 配方运行期解锁状态 |
| 其余 | 结构放置、群系写入、数据包生命周期、tick 控制、跨服传输、诊断采集等各自数据源 |

当前 `missingReason` 已写清缺什么并返回明确错误，不伪造成功——这是正确状态。

### 多维度（下界/末地）

`join_game.cpp` 有维度名常量，`play_state.cpp` 有 `append_play_respawn`（支持维度切换的线缆），
但**只有一个 store**（overworld）。真多维度需要每维度独立 store + 传送时 store 切换 + 各自
region 目录。架构级改动。

## 下一步优先级

1. 多维度（目标 1 点名项，架构级但边界清晰）；
2. 20 个命令按子系统逐个补（`forceload` 的 chunk ticket 最小可先做）；
3. 物品/实体层：协议约束已确认（静态注册表），不投入。
