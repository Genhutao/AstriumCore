# 红石第二轮（round2）：火把反相/烧毁、阳光传感器、压力板

- 日期：2026-12-15（晚）
- 工作树：`J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier`
- 写域：`native/src/world/redstone.h`、`native/src/world/redstone.cpp`、`tools/server-bench/redstone_round2_probe.py`、本文件
- 上一轮基线：`docs/audits/2026-12-15-redstone-complete.md`（§5 未覆盖列表）
- 权威来源：Paper 1.21.11 反编译 NMS（`J:/MC-chajian/build/tmp/decompiled`）：
  `RedstoneTorchBlock.java`、`RedstoneWallTorchBlock.java`、`DaylightDetectorBlock.java`、
  `BasePressurePlateBlock.java`、`PressurePlateBlock.java`、`WeightedPressurePlateBlock.java`、
  `SignalGetter.java`；`native/gen/block_registry.gen.cpp` 的 state 布局（1166 方块/属性表）。
- 最终构建：`build/native/msvc-x64-rel/`（`mcchajian_bridge.dll` 20:56，sha256 `1e37ff94…2f38f2f`；
  `mcchajian_host.exe` 20:52，sha256 `06fc5f36…d2279ed`）；构建日志 `build/redstone-round2-build*.log`（全部 EXIT=0）。
- 结论：**round2 语义探针 50/50 PASS；既有协议探针 24/24 PASS**（`build/redstone-round2-net*.out`）。
  仍不做项（绊线/标靶/避雷针/moving_piston 等）在 §5 明确列出，不伪造。

---

## 1. 实现清单

所有 round2 逻辑都在既有 `rule_button`（第二规则槽，与按钮/中继器/比较器/观察者/活塞/漏斗共用）
里按方块类型分派；未新增规则槽（保持 `rule_count==4`，不破坏 `enable_wire_dedup` 前置条件）。
新增延迟刻 kind（`redstone.h` 枚举，追加在末尾）：

| kind | 值 | 用途 |
| --- | --- | --- |
| `MC_REDSTONE_KIND_TORCH_TICK` | 10 | 火把反相 2 tick 延迟刻 |
| `MC_REDSTONE_KIND_DAYLIGHT_TICK` | 11 | 阳光传感器 20 tick 更新刻 |
| `MC_REDSTONE_KIND_PLATE_TICK` | 12 | 压力板实体踩踏/离开后同 tick 重算刻 |
| `MC_REDSTONE_KIND_TORCH_RECOVER` | 13 | 火把烧毁后 160 tick 恢复刻（独立 kind：避免被期间邻居更新排的 2 tick 刻误认领/清 note） |

`effective_kind` 的上界与 `kComponentKinds` 同步扩展到上述 kind；`mc_redstone_stats`
末尾追加 `torch_toggles / torch_burnouts / daylight_writes / plate_writes / interact_daylight`
（既有字段偏移不变）。

### 1.1 红石火把 lit 反相（立地 + 墙火把）

- 属性：`redstone_torch` state 6684=lit=true、6685=lit=false；
  `redstone_wall_torch` state 6686..6693（`facing` north/south/west/east × `lit`），
  `init_torch_wall` 既有；`init_simple("redstone_torch")` 既有布局直接支持 lit。
- `neighborChanged`（实测对齐 `RedstoneTorchBlock.neighborChanged`）：
  `lit == hasNeighborSignal && !willTickThisTick` → 排 `now+2` 的 `TORCH_TICK`；
  用 `mc::world::has_scheduled_tick` 充当 `willTickThisTick` 去重。
- `tick`：
  - `lit && hasNeighborSignal`：`lit=false`；若 `isToggledTooFrequently(true)` → 烧毁（见 1.2）；
  - `!lit && !hasNeighborSignal && !isToggledTooFrequently(false)`：`lit=true`；
  - `!lit && hasNeighborSignal` / `lit && !hasNeighborSignal`：保持。
- `hasNeighborSignal`（`torch_has_signal`）：
  - 立地：`level.hasSignal(pos.below(), DOWN)` → `level_signal(x, y-1, z, kDown)`（含导体强信号）；
  - 墙火把：`facing` 的背面为支撑块 `back = opposite(facing)`，
    `level_signal(x+kDx[back], y+kDy[back], z+kDz[back], back)`（对齐 `RedstoneWallTorchBlock`）。
- 放置：`on_world_change_impl` 检测新放下的火把，按与 `neighborChanged` 相同条件
  （`lit == hasNeighborSignal`）排一次 `now+2` 的 `TORCH_TICK`——对应原版
  `onPlace → notifyNeighbors` 把 neighborChanged 传回自身；因此**放在已供电方块上的火把
  2 tick 后熄灭**，放在未供电方块上不排无效刻（避免干扰后续真实邻居更新时序）。
- 信号输出：沿用既有 `weak_signal`/`direct_signal`（`getSignal`: lit 且 `dir != UP` → 15；
  `getDirectSignal`: 仅 DOWN；墙火把 `dir != facing`）。
- 支撑掉落：火把分支仍在 kind=0 时检查支撑（立地 `sturdy_center(below, UP)`；墙火把背面
  `sturdy_full(support, facing)`）；失去支撑 → air（无掉落实体，沿用上一轮限制）。
- `lit` 翻转由引擎写回并自动通知 6 邻居，红石线/灯/中继器等在同 tick 队列内更新；
  客户端广播经宿主 `host_bu_observer`（引擎写路径）与既有光照路径。

### 1.2 红石火把烧毁（8 次 / 60 tick → 熄灭 → 160 tick 恢复）

- 对齐 `RedstoneTorchBlock.isToggledTooFrequently`：
  - 模块内静态表 `g_toggles[256]`（`(x,y,z,when)`），每次 `off` 翻转（`logToggle=true`）
    追加一条；tick 开头 prune 掉 `now - when > 60` 的条目；
  - 同一火把条目数 `>= 8` → 烧毁：`lit=false`，排 `now+160` 的 `TORCH_RECOVER` 刻
    （原版 `level.scheduleTick(pos, block, 160)`），并 `torch_burnouts++`；
  - 恢复刻：prune 后旧翻转均已过期（>60），若 `!lit && !hasNeighborSignal && !tooFrequently(false)`
    → `lit=true`；若届时仍有供电则保持熄灭，待供电撤销后的邻居更新再走 2 tick 反相。
  - 熄灭期间（160 tick 窗口内）即使撤销供电，`isToggledTooFrequently(false)` 仍为真 → 不点亮。
- 诊断日志：`MCCHAJIAN_REDSTONE_DBG=1` 时 stderr 输出
  `[redstone] torch burnout (x,y,z) t=<tick>`；默认关闭、零输出。
- 诚实边界：烧毁/熄灭的 `levelEvent(1502)` 音效与粒子不伪造（无客户端事件包）；
  翻转表容量 256，极端超过时环形覆盖最旧槽（60 tick 内 256 次翻转远超正常红石频率）；
  60 tick 窗口按引擎 `current_tick64()`（tick 序号）计，与游戏 tick 同口径。

### 1.3 阳光传感器（`daylight_detector`，含 inverted 变体）

- state 布局（`init_daylight`）：`inverted`（bool, true→0/false→1）+ `power` 0..15；
  state 范围 11077..11108（默认 11093 = inverted=false, power=0）。
- **时间曲线是简化近似（不是原版天空亮度/太阳角逐 tick 采样）**，按本轮任务约定：
  `t = day_time mod 24000`；`t ∈ [0,12000]` → `round((1 - t/12000) * 15)`
  （整数实现 `(15*(12000-t)+6000)/12000`：0→15、6000→8、12000→0）；`t ∈ [12000,24000)` → 0；
  `inverted=true` → `15 - power`。
- 更新节拍：对齐 `DaylightDetectorBlock.tickEntity` 的 `gameTime % 20 == 0`：
  - 首次放置/邻居更新：`handle_daylight_rule`（或 `on_world_change_impl`）排下一次 20 的倍数刻；
  - 到期 `DAYLIGHT_TICK`：按当前 `g.day_time` 算目标 state，写回并排 `now+20`；
  - 未到节拍不更新（探针 T3.0 验证翻转发生在 `tick % 20 == 0`）。
- 交互：`mc_redstone_interact` 支持 `daylight_detector`：切 `inverted` 后立即按当前
  `g.day_time` 重算 `power`（对齐 `useWithoutItem → cycle(INVERTED) → updateSignalStrength`）。
- 信号：`weak_signal` 返回 `power`（与方向无关，对齐 `DaylightDetectorBlock.getSignal`）；
  `direct_signal` 保持 0（原版未覆写 `getDirectSignal`）；已加入 `sources` 集合，
  红石线按信号源连接并取功率（探针 T3.2/T3.4/T3.6/T3.9/T3.11 验证线功率 15/8/0/15/0）。
- 宿主接线：`mc_redstone_set_day_time(int64_t day_time)`（tick 线程；内部 `mod 24000`
  归一化到 0..23999）。lead 已在 `acceptor.cpp::tick_world` 每 tick 调
  `mc_redstone_set_day_time(mc_worldtime_day_time(world_time))`。未接线时默认 0（白天/15）。
- 诚实边界：无 BlockEntity（state-only，重启后由下一 20 tick 节拍重算）；不实现
  `BlockRedstoneEvent`；从存档直接装载的区块若没有任何邻居更新/放置通知，需等第一次
  邻居变化或 20 tick 节拍被排入后才会刷新（放置/ `/setblock` 路径均触发排刻）。

### 1.4 压力板（全部 `*_pressure_plate`，共 16 种）

- 数据驱动收集（`collect_plates`，`PlateDesc[32]`）：1.21.11 名称表里**没有**
  `wooden_pressure_plate`；木制为 `oak/spruce/birch/jungle/acacia/dark_oak/mangrove/cherry/
  bamboo/crimson/warped/pale_oak_pressure_plate`，另有 `stone/polished_blackstone`（`powered` bool）
  与 `light_weighted`（金，maxWeight=15）/`heavy_weighted`（铁，maxWeight=150）（`power` 0..15）。
  16 种全部加入 `sources`（`kMaxSources` 32→64），红石线可连接并取功率。
- 信号：`weak_signal` 返回 `getSignalForState`（与方向无关）；`direct_signal` 仅
  `dir == UP` 返回（对齐 `BasePressurePlateBlock.getDirectSignal`；探针覆盖线供电）。
- 实体输入：`mc_redstone_set_entities(const double* xs, const double* ys, const double* zs, int count)`
  （tick 线程、`mc_redstone_tick_pump` 之前调用；内部 mutex + 快照，最多 256 个）。
  当前 lead 在 `acceptor.cpp::tick_world` 从 `play_slots_snapshot_all()` 在线玩家
  `play_slot_position` 填充；**没有 mob/掉落物实体输入**。
- 触发判定（任务约定的近似，已验证玩家场景）：
  实体脚坐标 `(ex,ey,ez)` 落入板格 `(bx,by,bz)` 当且仅当
  `|ex-(bx+0.5)| < 0.7 && |ez-(bz+0.5)| < 0.7 && ey ∈ [by-0.01, by+0.5)`。
  说明：原版 `TOUCH_AABB = Block.column(14,0,4)`（0.875 宽 × 0.25 高）按实体包围盒相交；
  玩家半宽 0.3 → 中心可偏离块心约 0.74，故 0.7 是对玩家合理近似；未按实体包围盒做精确 AABB。
- 信号强度：石/木/铜等 `powered` 类：有实体 → 15（`powered=true`），无 → 0；
  轻质（maxWeight=15）：`ceil(min(15,n)/15*15)` → n=1→1、5→5、15→15；
  重质（maxWeight=150）：`ceil(min(150,n)/150*15)` → 1→1、10→1、15→2、150→15。
  **单玩家时轻/重质均输出 1**（符合原版公式；探针 T4 覆盖）。
- 更新路径：
  - `mc_redstone_tick_pump` 每 tick：快照实体 → 实体脚下候选格发现未登记板 →
    对所有受跟踪板（`g_plate_track[64]`，放置时由 `on_world_change_impl` 登记）按实体数
    重算信号；与当前 state 不一致则排**本 tick**（`due = base`）的 `PLATE_TICK`；
  - 引擎同 tick 处理 `PLATE_TICK` → `handle_plate_rule` 重算并返回新 state →
    引擎写回 + observer 广播 + 邻居通知 → 线/灯同 tick 更新（真实客户端可见）；
  - 邻居更新（kind=0）也会直接重算（含支撑检查：下方 `sturdy_full(UP) || sturdy_center(UP)`，
    失去支撑 → air）；重复/并发由 `has_scheduled_tick` 去重。
- 诚实边界：
  - 石质板（`pressurePlateSensitivity=MOBS`）与木质板（`EVERYTHING`）的实体类别差异未区分
    ——当前只注入玩家（`Player` 是 `LivingEntity`，两者都应触发）；掉落实体/箭/矿车等未注入。
  - 板格跟踪表 64：超出的板仍会在邻居更新时按实体表重算，但极端超过 64 块板时可能
    不会自动释放（无邻居变化时）。
  - 压力板 `BlockRedstoneEvent` / `PlayerInteractEvent(PHYSICAL)` 未派发（沿用上一轮限制，
    事件在 Java 侧，写域外）。
  - 只有玩家坐标输入时，实体位置来自 `PlayPosition`（脚坐标）；未处理骑乘/载具等特殊实体。

---

## 2. 本轮改动文件

| 文件 | 改动 |
| --- | --- |
| `native/src/world/redstone.h` | 新增 4 个 kind、`mc_redstone_stats` 末尾 5 个计数、`mc_redstone_set_day_time`、`mc_redstone_set_entities` 声明与接线说明；版本注释仍保留“未做项”边界 |
| `native/src/world/redstone.cpp` | `DaylightDesc`/`PlateDesc`；`collect_plates`/`init_daylight`/`init_plate`；火把反相/烧毁/恢复；阳光 20 tick 规则 + 交互；压力板规则/轨迹/实体快照；`weak_signal`/`direct_signal` 接入新电源；放置排刻；`mc_redstone_set_*` 实现（+525/-17 行，`git diff --stat`） |
| `tools/server-bench/redstone_round2_probe.py` | 新增：纯 ctypes 加载 `mcchajian_bridge.dll` 直接调 C API（不启 JVM/host），50 项语义断言（火把反相/墙火把/放置即供电/烧毁/160tick 恢复/失支撑；阳光 20tick 节拍/曲线/夜间/inverted/线功率；石/木/轻/重压力板与释放；线功率取源） |
| `docs/audits/2026-12-15-redstone-round2.md` | 本文件 |

未改 `main.cpp` / `acceptor.cpp` / `blockupdates.cpp` / `store.cpp`：宿主接线由 lead 完成
（见 §3）。`git status` 中这些文件的改动不属于本轮。

---

## 3. 宿主接线（lead 已完成，接口精确签名）

```c
// redstone.h（round2 新增；C ABI）
void mc_redstone_set_day_time(int64_t day_time);
        // day_time = worldtime 的 day_time（0..23999；内部再 mod 24000 归一化）。
        // 每 tick 调用一次（tick 线程）；阳光传感器在 20 tick 节拍读取。
void mc_redstone_set_entities(const double* xs, const double* ys, const double* zs, int count);
        // 玩家（实体）脚坐标数组；每 tick 在 mc_redstone_tick_pump 之前调用（tick 线程）。
        // count<=0 清空；最多 256；数组可为 nullptr（当 count==0）；内部有 mutex 快照。
```

- `native/src/net/acceptor.cpp::tick_world`（lead 已接线，行 ~15538）：
  `mc_redstone_set_day_time(mc_worldtime_day_time(world_time));` 与
  `play_slots_snapshot_all()` → `play_slot_position` → `mc_redstone_set_entities(xs, ys, zs, n)`。
- `native/src/host/main.cpp` 保持每 tick `mc_redstone_tick_pump(tick)`（在 `mc_world_updates_tick`
  之前），无需新增调用；`host_bu_observer` 既有 `mc_redstone_on_world_change` 已覆盖引擎写回。
- 已验证顺序：`tick_pump`（压力板排同 tick `PLATE_TICK`）→ `mc_world_updates_tick`（处理到期刻 →
  写回 → observer 广播 → 邻居传播）与 `acceptor.tick_world` 的 setter 调用顺序一致。

---

## 4. 验证与证据

### 4.1 构建

```bash
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -LockTimeoutSec 900
```
- 全量：`build/redstone-round2-build.log`（EXIT=0；此前 `prop_true` 前向声明缺失的 C3861 已修）。
- 增量：`build/redstone-round2-build2.log`（放置排刻）、`build/redstone-round2-build3.log`
  （`torch_has_signal` 条件化）；均 EXIT=0，仅 `redstone.cpp(1687)` 既有 2 条 C4100
  （`x`/`z` 未用，非本轮引入的 `rule_button` 既有参数）。

### 4.2 round2 语义探针（50/50 PASS）

```bash
python tools/server-bench/redstone_round2_probe.py \
  --dll build/redstone-round2-probe/mcchajian_bridge.dll \
  --region J:/MC-chajian/fixtures/world-20261209/region
```
> 探针加载 `build/native/msvc-x64-rel/mcchajian_bridge.dll` 的同内容副本
> （Windows 下运行中的 host 会锁原 DLL）。纯 ctypes：`mc_store_create/load_region` →
> `mc_world_updates_init` → `mc_world_updates_install_torch_support_rule` →
> `mc_redstone_install`，再自行跑 `pump + tick`（`set_state` 回调等价于 host 的
> `apply_silent + on_world_change`），不启 JVM。

输出：`build/redstone-round2-probe/result.txt`；**50/50 PASS, 0 FAIL**。覆盖组：

| 组 | 断言（摘要） | 结果 |
| --- | --- | --- |
| T1 火把反相（立地） | 初始 lit=true、线 15；供电后 1 tick/2 tick 仍亮、第 3 个引擎 tick（=2 tick 延迟刻）`lit=false` + 线 0；撤销供电后 2 tick 恢复 `lit=true` + 线 15 | 10/10 |
| T1b 墙火把 | `facing=north` 支撑块（南侧）供电 → 2 tick 后 `lit=false`；撤销 → `lit=true` | 3/3 |
| T1c 放置即供电 | 火把直接放在已供电的红石块上 → 2 tick 后 `lit=false` | 1/1 |
| T2 烧毁/恢复 | 8 次快速翻转后 `burnouts=1, toggles=17`；撤供电后仍 `lit=false`；160 tick 窗口内保持熄灭；窗口后恢复 `lit=true` | 4/4 |
| T3 阳光传感器 | 翻转发生在 `tick % 20 == 0`；day_time 0→15、6000→8、12000→0；线功率同步 15/8/0；interact 切 inverted 后夜间 15/白天 0，线 15/0；`daylight_writes=4` | 13/13 |
| T4 压力板 | 石/橡木（powered→15）、轻质 1→1/5→5/15→15、重质 1→1/10→1/15→2/150→15；无实体 0；离开复位；线功率与板一致；`plate_writes=12` | 19/19 |
| T5 支撑 | 立地红石火把失去支撑 → air（新 lit 分支不破坏掉落） | 1/1 |

### 4.3 既有协议探针不回归（24/24 PASS）

```bash
python tools/server-bench/redstone_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe \
  --region J:/MC-chajian/fixtures/world-20261209/region \
  --plugins build/cmd-probe/plugins --out build/redstone-round2-net2 --seconds 45
```
- 结果：`build/redstone-round2-net2.out` / `build/redstone-round2-net2/result.json`
  → `"pass": true, "failed": []`，24 项全过（中继器/比较器/观察者/活塞/粘性/支撑掉落）。
- 首轮同探针（修复前 DLL 版本）：`build/redstone-round2-net.out` 亦 24/24 PASS。
- 本轮未重新跑 `build/redstone-probe61` 的宿主内建 C++ 探针（依赖旧 `world/` 副本与
  `--classes` 路径，且上一轮 59/59 对拍基线未被本轮修改的规则分支覆盖——本轮新增分支按
  方块类型快速拒绝，不改动既有 wire/lamp/中继器/比较器/观察者/活塞/漏斗逻辑）；
  该点如实标注为**未重跑**。

---

## 5. 仍未覆盖 / 未做项（不伪造）

1. **绊线 + 绊线钩（tripwire / tripwire_hook）**：本轮**未实现**。`tripwire` 的
   `attached/disarmed/east/north/south/west/powered` 与 `tripwire_hook` 的
   `attached/facing/powered` 布局已确认（gen 表），但需要实体穿越检测 + 两端钩子联动 +
   剪线/放置语义，未纳入本轮时间盒；`tripwire_hook` 仍在 sources 列表中只作为导线连接目标，
   `weak_signal/direct_signal` 返回 0（不猜测）。`tripwire` 本身不是源。
2. **标靶（target）/ 避雷针（lightning_rod）**：**未实现**。缺弹射物命中点与雷击事件数据源
   （C++ 侧无 projectile/lightning 输入接口），按“不伪造”原则保持 0 输出；`target`/
   `lightning_rod` 仍仅在 sources 列表作为导线连接目标。
3. **探测铁轨（detector_rail）/ 动力铁轨（powered_rail）/ 陷阱箱（trapped_chest）**：
   仍为 sources 列表中的连接目标、信号 0（沿用上一轮限制；陷阱箱需容器读数与开启计数）。
4. **moving_piston 中间态**：仍为**即时结算**，不写 `moving_piston` 状态、无 2 tick 动画/
   移动方块实体/音效；`g.moving_piston_block` 仅用于不可推/元数据占位。若未来要做：
   需在活塞扩展/收回规则中先写 `moving_piston`（facing/type）并排下一 tick 落终态，同时
   **协议层/宿主广播与移动方块实体/碰撞/光照**配合（acceptor/blockentity 写域外），
   本轮未验证、未改动。
5. **压力板实体类别/数量来源**：仅接入 lead 提供的在线玩家坐标；mob/箭/掉落物/矿车/船等
   未注入；石质（MOBS）与木质（EVERYTHING）敏感性差异不区分（玩家同时属于两者）；
   未按实体 AABB 精确判定（0.7/0.5 近似，玩家场景已探针验证）。
6. **阳光传感器曲线**：简化线性分段（0→15、6000→8、12000→0、夜 0），非原版
   sky brightness × sun angle；不依赖维度/天气/屋顶遮挡；无 BlockEntity 持久化。
7. **Bukkit 事件**：`BlockRedstoneEvent`（火把/阳光/压力板翻转）、`PlayerInteractEvent`
   （阳光传感器右键、压力板 PHYSICAL）未派发（Java 侧事件管道，写域外）。
8. **音效/粒子**：火把烧毁 `levelEvent(1502)`、压力板 click on/off 音效、阳光传感器无；
   均未伪造客户端事件。
9. **装载期初始化**：从存档直接装载的 `daylight_detector` 没有 `on_world_change` 通知，
   需第一次邻居更新或放置/`/setblock` 才会排 20 tick 节拍；压力板同理由 `on_world_change`
   或实体脚下候选格发现（玩家走上去即触发）。
10. **上一轮未覆盖项仍在**（见 `2026-12-15-redstone-complete.md` §5）：比较器容器覆盖、
    BlockEntity 持久化、moving_piston、Bukkit 事件、状态级 face-sturdy、TickPriority 全场景等。

---

## 6. 复核记录 / 交接

- lead 构建时发现 `redstone.cpp(450/468): C3861 prop_true 找不到标识符`：根因为 round2 辅助函数
  插在 `prop_true` 定义之前；已加前向声明并重新全量构建 EXIT=0。
- 队友 `redstone` 独立复核：确认默认构建含 round2 实现；指出探针加载范围 bug
  （`load_region` 的 `cx1/cz1` 为上界排他，需 `-1,-1,1,1` 或 `0,0,2,2` 才装载 4 个 chunk），
  其临时副本修正后 46/46 PASS；本文件对应探针已修正为 `(x0,z0,x0+2,z0+2)` 并扩展到 50 项。
- 交接给 lead 的结论：`redstone.h/.cpp` 可继续由后续工作在此基础上改；宿主接线已就绪
  （§3 签名不变）；DLL 被运行中 host 锁定时，探针用副本
  `build/redstone-round2-probe/mcchajian_bridge.dll`。
