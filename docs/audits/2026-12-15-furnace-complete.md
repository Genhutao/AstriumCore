# 熔炉烧炼闭环实测（2026-12-15）

## 范围与结果

用真实 block-entity（`mc::containers`）+ 原版 1.21.11 燃料/烧炼规则，把熔炉从“GUI 打开但空转（UOE）”
补成可烧炼闭环。协议级探针 `tools/server-bench/furnace_probe.py` 在一次性世界副本上 10/10 检查 PASS
（宿主 `build/lite-host/check42/final/mcchajian_host.exe`，`build/furnace-probe/result.json`）：

| 检查 | 结果 |
| --- | --- |
| 放熔炉（(0,-59,0)，state=5127） | PASS |
| 右键打开窗口（type=14 / 39 槽） | PASS |
| 初始 Container Set Data(0x13) 四槽（0,0,0,0） | PASS |
| 创造槽给 RAW_IRON + COAL | PASS |
| shift-click RAW_IRON → 输入槽 0 | PASS |
| COAL → 燃料槽（点燃即消耗，日志 `lit 0->1600`） | PASS |
| 进度 `0x13`（cook 0/0→1/200 → 199/200） | PASS |
| 200 tick 产出 IRON_INGOT（输出槽 2） | PASS |
| 熔炉方块 `lit` 状态 5127→5126（Block Update 0x08） | PASS |
| shift-click 输出 → 玩家背包（最终 slot 38 = iron_ingot ×1） | PASS |

宿主日志证据（`build/furnace-probe/host.log`）：

```
furnace GUI: hit=(0,-59,0) state=5127 -> Open Window(0x39) windowId=1 type=14 ... slots=39 -> sent
furnace GUI: tick active (layout=AbstractFurnaceMenu, slots=3+36, timers lit=0/0 cook=0/0 ...)
furnace tick: pos=(0,-59,0) lit 0->1600 cook 0/0->1/200 slots_changed=1 block_state=5126
furnace tick: pos=(0,-59,0) lit 1402->1401 cook 199/200->0/200 slots_changed=1 block_state=5126
```

## 实现要点

- `native/gen/furnace_data.gen.cpp`（生成器 `tools/regigen/gen_furnace_data.py`）：
  - 原版 1.21.11 `FuelValues.vanillaBurnTimes`（反编译源码）→ 45 个燃料物品的精确燃烧 tick；
    含 `#logs_that_burn` 等标签展开与 `.remove(NON_FLAMMABLE_WOOD)`；`lava_bucket` 留下 `bucket`。
  - 1505 项物品 registry id ↔ `minecraft:name`（供容器描述符分类）。
  - 烧炼标签成员（`logs_that_burn` / `smelts_to_glass` / `leaves`）。
- `native/src/world/furnace_rules.{h,cpp}`：燃料查询、烧炼配方查询（读活的原生配方表：1470 条，
  `smelting`/`blasting`/`smoking`；含 `#tag` 原料）、cook time（200/100/100）、`lit` 方块属性编码。
- `native/src/bridge/blockentity.cpp`：`tick_furnaces()` 按原版 `AbstractFurnaceBlockEntity.serverTick`
  推进每个已跟踪熔炉（点燃/耗燃料/进度/产出/未点燃时进度 -2/timers 与物品落盘、点亮状态写 store + dirty）。
- `native/src/net/acceptor.cpp`：
  - `open_menu_window` 熔炉分支读取 block-entity 真实 3 槽 + timers，发送 `Open Window` + `0x12` + 4×`0x13`；
  - `sync_stored_window` 允许熔炉窗口提交点击（复用 `container_slots`/`container_tx`，含 smeltable/fuel 分类回调）；
  - `play_furnace_tick()`（`Acceptor::tick_world` 每 tick）：广播 lit 方块更新；给打开对应窗口的玩家发
    `0x13` 进度；产出/槽变时用该玩家 `InventoryEntityScope` 重取背包并发送 `0x12` 权威重同步；
  - 修正 tick 线程读背包未设 `InventoryEntityScope` 会读到默认玩家背包的缺陷。

## 跨重启持久化（`tools/server-bench/furnace_persistence_probe.py`，5/5 PASS）

- 首轮：放熔炉、raw_iron 入输入槽、coal 点火，烧约 80 tick 后关窗退服；宿主优雅退出（写回 block-entity）。
- 重启同一世界：重新打开熔炉，初始 `0x13` 显示 `lit=1520/1600`、`cook=81/200`、输入槽 `raw_iron×1`；
  继续烧炼后输出 `iron_ingot×1`（`build/furnace-persist/result.json`、`host.log`）。
- 探针 `0x13` 解析已修正为协议真实字段（VarInt window + i16 property + i16 value，大端）。

## 已知边界

- 快速移动用 shift-click（mode=1）验证；光标 pickup/place（mode=0，`allow_cursor`）仍未开启，
  普通点击仍走“拒绝 + 权威回滚”，后续可接光标持久化。
- 燃料/配方数据来自 1.21.11 原版（烧炼 200、高炉/烟熏 100 tick）；datapack 自定义 `cookingtime`
  未在配方表存储，暂按默认时长。
- 熔炉方块 `lit` 状态光照发射仍属 state 级光照范围（红石/光照任务处理）；本轮只验证 `0x08` 状态变更。
- 未测：关闭后离线烧炼、跨重启计时器恢复、漏斗/投掷器自动进出料（本运行时没有漏斗方块实体）。
