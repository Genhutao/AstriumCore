# 第 41 轮审计：红石剩余项全量实测复核（moving_piston 动画 / 火把烧毁 / 压力板 / 绊线 / 阳光传感器 / 事件 / analog 源）

日期：2026-12-18
基线：`4251fc3`（第 39/40 轮）。本轮不改红石实现，只做**全量实测复核**并归档证据：
确认目标 1 点名的红石剩余项在最终二进制（heavy-r21 / rel18）上全部真实工作、探针全绿、无待补缺口。

## 实测结果（全部通过）

| 能力 | 探针 / 命令 | 结果 |
|---|---|---|
| **moving_piston 动画（活塞伸缩中间态广播）** | `tools/server-bench/redstone_probe.py --host build/lite-host/heavy-r5/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --plugins build/cmd-probe/plugins --out build/redstone-r41-net --seconds 45 --piston-anim` | **26/26 PASS**（`piston_extend_moving_piston_0x08`、`piston_retract_moving_piston_0x08` 含 0x08 Block Update / 0x52 Section Blocks Update 两路解码；`piston_head_placed`、`piston_retract_clears_head`、`piston_retract_leaves_pushed_block`、`sticky_pushes`、`sticky_pulls_back`、`unpushable_blocks_piston`、`lever_drops_without_support` 等全 true） |
| **火把烧毁 / 反转 / 恢复** | `redstone_round2_probe.py`（ctypes，rel17/rel18） | **50/50 PASS**：红石火把/墙火把 2-tick 反转；8 次快速翻转触发烧毁（`torch_burnouts>=1`）；烧毁后保持熄灭；160 tick 窗口后自动恢复；初始亮/线缆供电/断电全部断言通过 |
| **压力板** | 同上 `redstone_round2_probe.py` | **50/50 PASS**：石质/木质压力板 powered 状态、轻/重加权压力值、实体站立触发与离开释放（`plate_writes`） |
| **绊线 / 绊线钩** | `redstone_round3_probe.py`（ctypes，rel17） | **44/44 PASS**（`piston_anim=on`）：tripwire attach/trigger/release、tripwire_hook 朝向/供电/切断、trapped_chest comparator 读数、sticky/normal piston 时序 |
| **阳光传感器** | `redstone_round2_probe.py` | **50/50 PASS**：白天/夜晚功率曲线、`inverted` 反转、20-tick 节拍（`daylight_writes`） |
| **协议级红石更新与元件 / 比较器 / 中继器 / 观察者** | `redstone_probe.py`（协议级） | **26/26 PASS**：repeater 放置/延迟开/关/交互档位；comparator compare/subtract/交互模式；observer 脉冲与静止；lamp 联动；所有广播（0x08/0x52）到达客户端。**注意：这是协议级方块更新/事件，不含 Bukkit `BlockRedstoneEvent`/活塞事件（仍缺，见 complete-gap-inventory §1.1 A7）** |
| **analog 源（43 种方块 / 407 state）** | `analog_sources_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll --region build/analog-r41-region`（fixture 副本） | **1817/1817 PASS**（`blocks=43 states=407 lanes=direct,stone checks=1780 failed=0`，`passed=1817 comparator_writes=286 wire_writes=3618`）：炼药锅/堆肥桶/蛋糕/蜡烛蛋糕/重生锚/蜂巢蜂箱/末地传送门框/铜灯各氧化涂蜡变体/铜傀儡雕像；比较器直读/隔导体读数/减法与侧输入；直邻与隔一导体通知 |
| round2 协议级（历史） | 2026-12-15 文档 | 24/24 default / 26/26 `--piston-anim`（与本次 26/26 一致，行为未回归） |

关键日志/产物（相对 `build/`）：
- `redstone-r41-net/result.json`：`pass=true, checks=26, failed=[]`（`piston_extend_moving_piston_0x08`、`piston_retract_moving_piston_0x08`、repeater/comparator/observer/lamp/sticky/unpushable 全 true）。
- `tmp/lead15/analog-r41.log`：`[matrix] blocks=43 states=407 lanes=direct,stone checks=1780 failed=0` / `[analog] passed=1817 failed=0 comparator_writes=286 wire_writes=3618`。
- `tmp/lead15/rs2-r40.log`（回归批次）：`round2 probe: 50/50 PASS, 0 FAIL`；`tmp/lead15/rs3-r40.log`：`round3 probe: 44/44 PASS, 0 FAIL (piston_anim=on)`；`tmp/lead15/rsnet-r41.log`：协议探针 26/26。

## 结论与边界

- 用户列出的红石剩余项（moving_piston 动画、火把烧毁、压力板、绊线、阳光传感器、红石事件、analog 源）在当前二进制上**均已真实实现并通过协议级/ctypes 级双通道实测**，本轮无新增红石缺口。
- 既有边界（第 15 轮文档，未变化）：红石仅主世界（单 store 架构）；跨区块强加载/红石线 15 格信号衰减边界等以既有探针为准；本运行时无独立物理开关（`applyPhysics` 仅保留语义）；sculk sensor / calibrated sculk sensor / target block / lightning rod 等 1.21 新增红石元件未在目标清单内（未实现，若后续需要单列）。
