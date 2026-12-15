# 红石完整化审计（中继器 / 比较器 / 观察者 / 活塞 / 支撑 / 交互 / QC）

- 日期：2026-12-15
- 工作树：`J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier`（分支 `protocol-393-play-verifier`）
- 最终构建：`build/lite-host/check61/final`（二进制 15:31:58；`redstone.cpp` 最后修改 15:31:27，已包含最终改动）
- 权威来源：Paper 1.21.11 服务端 oracle（`J:/MC-chajian/_testserver/paper.jar`，`tools/server-bench/redstone-oracle/run_oracle.py`）与反编译 NMS（`J:/MC-chajian/build/tmp/decompiled`）；不猜语义、不伪造事件。
- 结论：**新元件 C++ 探针对拍 59/59 一致；旧 oracle_golden 72/72 一致；协议探针 24/24 PASS；功能探针 45/45 PASS；性能达标**。

---

## 1. 实现清单（状态机 / 延迟 / 交互 / 限制）

实现集中在 `native/src/world/redstone.{h,cpp}`（`redstone.cpp` 4235 行，`redstone.h` 171 行），在既有方块刻引擎（`world/blockupdates`，多规则表 + 延迟最小堆）上以规则形式注册；引擎本身不改。安装期对每个元件做 state 属性布局（混合进制）往返自检与元数据表（1166 方块）哈希校验，任何一项不自洽整体拒绝安装（`meta=1` 表示通过）。

### 1.1 红石线（既有能力保留）
- 15 级衰减、连接形状（`up/side/none`、拐角补桩、trapdoor/hopper 支撑、上坡 UP）、失去支撑掉落（`wire_can_survive_on`：UP 面 sturdy 或 hopper）、右键 cross/dot 切换。
- 形状与功率在一次规则写回中完成；`getSignal` 的"水平方向仅该侧连接才给 power、UP 恒给、DOWN 不给"与 `RedStoneWireBlock.getSignal` 一致（含 CP_CMP 线在无南北连接时补桩导致东侧 `side` 的细节）。

### 1.2 红石灯
- 点亮立即（邻居变化时 `hasNeighborSignal`）；熄灭走 4 tick 复核刻（`LAMP_OFF_CHECK`），复核时仍无信号才灭；`LAMP_ON_CHECK` 处理放置即亮（`getStateForPlacement`）。
- 延迟刻到点用 `effective_kind` 认领（见 §1.8）。

### 1.3 拉杆 / 按钮 / 火把
- 拉杆：交互切换 `powered`；`face=floor/wall/ceiling` 支撑（失去支撑掉落）。
- 按钮：`stone_button`/`polished_blackstone_button` 20 tick，其余木/竹/绯红/诡异 30 tick；已按下时消费但不动作；按下经连接线程登记环 → tick 线程 `mc_redstone_tick_pump` 排绝对到期刻 `press_tick+20`（探针实测 `delta=20`）；失去支撑掉落。
- 红石火把/墙火把：作为信号源（含 `getDirectSignal` 仅 DOWN）与失去支撑掉落；**不做** `lit` 反相与烧毁（见 §5）。

### 1.4 中继器（repeater）
- 朝向：`facing` 为**输入侧**（Paper 1.21.11 `DiodeBlock.getInputSignal` 读 `pos.relative(FACING)`，输出在 opposite 侧）。方向由真实 oracle 实测确认：`build/redstone-oracle/scenario-direction.txt` / `oracle-direction.log`（`facing=west` + 西侧 lever → 通电；`facing=east` + 西侧 lever → 保持断电；comparator 同）。
- 延迟：`delay=1..4` → 排 `delay*2` tick 刻（2/4/6/8）；探针实测 1→+2、2→+4、3→+6、4→+8 tick；短脉冲展宽（`DiodeBlock.tick` 中 `!shouldTurnOn` 时再排 `delay*2` 补偿刻；1 tick 脉冲经 delay=4 → on@+8、off@+16）。
- 锁存：`locked = 侧向二极管（仅 repeater/comparator）输入 > 0`（`sideInputDiodesOnly=true`）；锁存时 `checkTickOnNeighbor` 不排刻、tick 不改 powered；解锁后按当前输入收敛（含 locked 位更新）。`locked` 属性在邻居变化时即时更新（`updateShape`）。
- 交互：右键 `delay 1→2→3→4→1`（只改状态，输出保持到下一次输入变化）；协议探针实测 `delay=2→3`。
- 放置：`shouldTurnOn` 时排 1 tick（`setPlacedBy` 语义）；探针 `/setblock` 语义见 §1.10。
- TickPriority：`shouldPrioritize`（前方是朝侧向的二极管）→ EXTREMELY_HIGH，其余按 HIGH / 关断 VERY_HIGH；引擎堆只按 `(due, seq)`，本模块用 sched note 记录 due，在 `handle_repeater_rule` 中仅对"同 tick 锁定侧 EXTREMELY_HIGH 中继器必须先于主中继器 HIGH 执行"的情形让主中继器顺延 1 tick（RP_LOCK oracle：`main locked=true powered=false`；无此补偿会先通电再锁）。

### 1.5 比较器（comparator）
- 输入：`diode_input_signal`（背侧普通信号，wire 取 `POWER`）+ `back` 方块 analog 输出（容器）优先；`back` 为导体且普通输入 < 15 时再读 `back` 后方第二格容器的 analog。
- 侧输入：`diode_alternate_signal`（顺/逆时针侧，非二极管：`is_powered_block` 15 / wire power / 信号源 `getDirectSignal`）；`alt > input` → 输出 0。
- 模式：`compare`（`alt > input ? 0 : input`，相等取 input）与 `subtract`（`input - alt`）。
- 延迟：`checkTickOnNeighbor` 发现"计算输出 ≠ 缓存"或"powered ≠ should"→ 排 2 tick（`COMPARATOR_TICK`）；tick 时更新进程内输出缓存 + `powered` + 通知 front 一带；实测 lever 触发 +2 tick、容器插入 +2 tick。
- 容器读数：`chest/trapped_chest/furnace/blast_furnace/smoker`（`mc::containers::read`），公式 `floor(Σ count/min(64,maxStack) / slotCount * 14) + 1`（`items.json` 非 64 堆叠表）；oracle `oracle-container.log`（9 剑 + 8×64 石 → power=10）与 CP_CHEST（64 石 + 64 石 + 16 蛋 → power=2）均一致。
- 容器内容变化通知：`mc_redstone_notify_container_change`（tick 线程；熔炉 tick 后调用）与 `mc_redstone_queue_container_change`（连接线程容器点击 commit；tick 泵消费）→ 复刻 `Level.updateNeighbourForOutputSignal`（水平四向相邻比较器，或隔一个导体的第二格比较器 → `checkTickOnNeighbor` 排 2 tick）。
- 交互：右键 `mode compare↔subtract`；随后立即 `refreshOutputState`（经 refresh 环在 tick 泵排同 tick 的 `COMPARATOR_TICK`，不享 2 tick 延迟）；协议探针实测 `subtract→compare` 后输出立即刷新（powered=true）。
- 输出缓存：进程内开放寻址表（4096 槽），无 BlockEntity 持久化；移除/替换时清零；未命中时按输入即时重算（带递归深度 8 保护）。
- 侧输入/输出方向：`diode_signal_toward` 要求 `FACING == dir`（`dir` 为查询块→二极管方向），即输出在 opposite(FACING) 侧，与 oracle 一致。

### 1.6 观察者（observer）
- 朝向：`facing` 为被观察/检测侧（front = pos + facing）；输出在 opposite 侧（`getSignal: FACING == side`）。
- 行为：front 邻居状态变化且当前 `!powered` → 排 2 tick（`OBSERVER_TICK`）→ 到点置 `powered=true` 并再排 +2 → 到点置 `powered=false`（2 tick 高 + 2 tick 低）。Oracle 实测触发 45 → 47 高、49 低；native 探针同 tick 对齐（`M.OBS.*`：46 false、47 true/wire 15、48 true、49 false/wire 0）。
- front 缓存：`obs_cache`（2048 槽）记录上次见到的 front state；仅在 front 变化时起振，避免被邻居更新（含导线/活塞）误触发。
- 放置：on_world_change 记录初始 front（之后 front 变化才起振）；`/setblock` 放置后直接改 front（如 stone→air/air→stone）触发一次脉冲。
- 交互：观察者没有右键交互（vanilla 无 `useWithoutItem`）；不实现。

### 1.7 活塞 / 粘性活塞 / 活塞头 / 漏斗
- 信号：`PistonBaseBlock.getNeighborSignal`——除 facing 外 5 邻居 `hasSignal`；`hasSignal(pos, DOWN)`；准连接 QC：`above = pos+UP` 的 5 个非 DOWN 邻居 `hasSignal(..., dir2)`（导线 2 格上方经 `getSignal(UP)=power` 触发 QC）。
- 结构解析：逐条移植 `PistonStructureResolver`：push 上限 12、不可推（obsidian/crying_obsidian/respawn_anchor/reinforced_deepslate、硬度 -1、block-entity、`PushReaction BLOCK`、`PUSH_ONLY` 方向、未收回的活塞）、`DESTROY`（如红石线）直接销毁、slime/honey 粘连与分支、收回时粘性拉回 `P+facing*2`（仅 `NORMAL` 或活塞；不可推则只收回 head）。
- 收回 start 修正：`resolve()` 收回时 `startPos = pistonPos.relative(facing, 2)`（原实现误用 `push_dir*2` 取到活塞背后 → sticky 拉回失败；本会话修复）。
- 即时结算：base 状态与移动计划在 `PISTON_CHECK`/邻居更新时计算；计划项经 `g_plan` 表 + `PISTON_WRITE` 延迟刻（`rule_wire` 首部 `plan_take` 优先落盘）写回；**不建 moving_piston 动画/移动方块实体**（见 §5）。
- 已实测：推 1 块、推 12 块（3..14→4..15、head@3）、13 块拒绝、obsidian 拒绝、DESTROY 红石线、粘性伸出+收回拉回、粘性阻挡拉回（P+2 为 obsidian → 只收 head，obsidian 留在 P+2）、QC（导线上方 2 格通电 → 活塞伸出）。
- 漏斗：`enabled = !hasNeighborSignal`（`HopperBlock.checkPoweredState`；邻居变化规则 + 放置/被活塞移动后 `HOPPER_CHECK` 排刻）。QC 场景 oracle `hopper[enabled=false]` 一致。
- 活塞头：`piston_head` 的 facing/type/short 状态由 `piston_head_state` 构造；失去 base 支撑或 base 不再 extended/朝向不符 → 掉落（air）。

### 1.8 延迟刻认领（`sched notes` + `effective_kind`）
- 引擎 `process_one` 会把"当前条目的 kind"传播给它写入后登记的 6 邻居（`enqueue_neighbors(..., kind)`）。因此观察者 tick（kind=5）写回后会把 kind=5 传给导线，导线再传回观察者；若规则只按 `kind` 判断，观察者会把邻居更新误当 tick 而反复翻转（调试实测同一 tick 翻转 8 次、`observer_writes=240`），中继器/比较器/按钮/灯也可能被邻居传播的 kind 误触发。
- 修复：所有红石延迟刻统一走 `redstone_schedule()` 并登记 `(x,y,z,kind,due)`；规则入口用 `effective_kind(x,y,z,kind,now,allowed)`——仅当本坐标存在已到期（`due <= now`）的对应 note 时才认领为延迟刻并清除，否则按 `kind=0`（邻居变化）处理；未到期 note 不被邻居传播抢走。`rule_lamp` 只认领灯 kinds，`rule_button` 只认领组件 kinds。
- 效果：观察者 2 tick 脉冲精确、观察者/中继器/比较器/按钮不再被邻居 kind 污染；`RP_LOCK` 的 TickPriority 补偿照常工作。

### 1.9 世界变更通知接线
| 写路径 | 触发点 | 说明 |
|---|---|---|
| 引擎自身写回（红石线/灯/中继器/比较器/观察者/活塞/支撑掉落/漏斗/按钮复位） | `native/src/host/main.cpp` `host_bu_observer`（`old!=new` 时） | 调用 `mc_redstone_on_world_change(x,y,z,old,new)`；随后 0x08 广播 + 光照 dirty |
| 网络放置/破坏、交互、容器托管放置/破坏、`/setblock`·`/fill`·插件 `setType`（经 `queueEngineChange`） | `native/src/net/play_state.cpp` `play_light_flush` 的 tick 线程 pending 变更 drain 循环 | 每条已提交变更：`mc_world_updates_notify(...)` + `mc_redstone_on_world_change(...)`（同时驱动引擎邻居通知与光照重建） |
| `/setblock`/`/fill`（Java `StoreView.setState` 快路径） | `java/rt/.../McBlock.java` `setBlockState` → `NativeBridge.queueEngineChange` → `native/src/host/jvm_host.cpp` `mc_jni_queueEngineChange` → `play_light_mark_change` | 把 old→new 送入同一 tick 边界环（lead 接线；`/setblock` 不经过 `play_store_write_block`） |
| 连接线程容器点击 commit | `native/src/net/acceptor.cpp` `commit_inventory_click` 成功后 `mc_redstone_queue_container_change` | 进 64 槽 mutex 环，`mc_redstone_tick_pump` 在 tick 线程消费并排比较器刻 |
| 熔炉 tick 内容/计时变化 | `native/src/net/acceptor.cpp` `play_furnace_tick` 每个 change | tick 线程直接 `mc_redstone_notify_container_change` |
| 探针/测试 | `mc_redstone_probe_set`、`probe_put_cmd`、`probe_chest_set` | 探针直接调用上述入口 |

- `mc_redstone_tick_pump(tick_index)` 在 `host_blockupdates_tick` 每 tick 调用（引擎队列为空也调用），消费按钮按下环、比较器 refresh 环、容器变化环；`press_tick+20` 绝对到期刻。
- `mc_redstone_on_world_change` 的放置语义由 `placement_ticks` 区分：`true`（玩家/插件放置：新中继器/比较器 `shouldTurnOn` 时排 1 tick、灯排 1 tick 点亮复核、观察者记 front、活塞 `PISTON_CHECK`、漏斗 `HOPPER_CHECK`、比较器移除清缓存、QC 重算）；`false`（`/setblock` 语义 + C++ 探针：不排 setPlacedBy 的 1 tick 刻，仅邻居更新触发延迟刻）。

### 1.10 交互 / 协议接线
- `mc_redstone_interact`（连接线程调用，只读 store + 状态计算）：拉杆切换、按钮按下登记、中继器 delay 循环、比较器 mode 切换 + refresh 环、红石线 cross/dot 切换；返回 1 = 消费本次右键。
- `play_redstone_toggle_block`（`play_state.cpp`）：经统一写锁 `play_store_write_block_mutex` 写 `mc_store_apply_silent`，成功后标脏 + `play_light_mark_change`（下一 tick 由引擎/on_world_change 结算）+ `play_broadcast_block_update`；不扣物品、不放块、不派发 EV_BLOCK2/EV_BLOCK_PLACE。
- `acceptor.cpp` Use Item On：先调 `play_redstone_toggle_block`，命中即回 Block Changed Ack 并结束；未命中才进入容器/门/放块路径。
- 注意：`/setblock` 放置的中继器/比较器若输入已通电，live 路径会按 `placement_ticks=true` 在 1 tick 后通电（Paper `/setblock` 不调 setPlacedBy、会等邻居更新）；玩家物品放置语义与 vanilla 一致。C++ 探针为与 oracle `/setblock` 对齐使用 `placement_ticks=false`。

---

## 2. 与 Paper 1.21.11 oracle 对拍

### 2.1 Oracle 场景与产物（真实 Paper 1.21.11 服务端，`build/redstone-oracle/`）

| 场景文件 | 日志 | 覆盖 |
|---|---|---|
| `scenario-components.txt` | `oracle-components.log`（41 个 S.* 探针 + 100 条 watch） | RP 延迟/锁存/解锁、比较器 compare/subtract/alt>input/箱子读数、观察者脉冲、活塞/不可推/粘性/QC、5 种支撑掉落、时序 lane（delay=1,2,4、比较器、短脉冲、观察者、活塞、QC） |
| `scenario-extra.txt` | `oracle-extra.log` | setblock-only 不触发（A）、12 块推（B）、13 块失败（C）、粘性拉回（D）、DESTROY 红石线（F，E lane 作废已由 extra2 重做）、delay=3 时序（G） |
| `scenario-extra2.txt` | `oracle-extra2.log` | 粘性阻挡拉回（E：P+2 放 obsidian → 只收 head，obsidian 留在 P+2） |
| `scenario-piston-retract.txt` | `oracle-piston-retract.log` | 普通活塞收回（base `extended=false`、x=4 air、x=5 oak_planks） |
| `scenario-direction.txt` | `oracle-direction.log` | 1.21.11 `facing` = 输入侧方向确认（repeater/comparator 各 facing=west/east） |
| `scenario-container.txt` | `oracle-container.log` | 27 槽箱子 9 剑 + 8×64 石 → comparator powered=true、wire power=10（容器公式） |
| `scenario-qc-container.txt` / `scenario-qc2.txt` | `oracle-qc-*.log` | 上一轮 QC/容器补充探针 |

> 上次 `oracle-container.log` 曾疑似"未见场景结果"；本次核对确认 **oracle 实际跑出了数据**（`[rs-probe] S.CNT.comparator/wire/chest` + `[rs-scene] END tick=80`），并新增 direction/extra/extra2/piston-retract 场景，均有 `[rs-probe]`/`[rs-watch]` 输出。

### 2.2 自动对拍：`build/redstone-oracle/compare-report.json`（PASS）

命令：

```bash
# 1) 内建探针（check61）
cd build/redstone-probe61 && MCCHAJIAN_REDSTONE_PROBE=1 ./mcchajian_host.exe 40 --fast --no-probe \
  --classes ".../java/rt/build/classes;.../java/demo/build/classes" \
  --store-attach world/region --store-area 4 > host2.log 2>&1
# 2) 对拍
python tools/server-bench/redstone-oracle/compare_probe.py --log build/redstone-probe61/host2.log \
  --golden build/redstone-oracle/oracle_golden.json --out build/redstone-oracle/compare-report.json
```

结果（`compare-report.json`）：

```
[golden]     72/72 match, 0 known deviation, 0 mismatch
[old15]      wire15=True button20=True lamp4=True lamp_on=True delta20=True fail=[]
[components] 59/59 match, 0 mismatch
             note: 2 native-only 采样键（无 oracle 同名 probe）：S.C.x15、S.OBS.lamp
[perf]       15line median 18.20µs / 100elements median 117.30µs / floor 33.91µs
RESULT: PASS fail=0
```

- 59/59 的构成：`oracle-components.log`（S.RP_*/S.CP_*/S.PISTON*/S.STICKY*/S.QC*/S.SUP*/S.OBS* 等）+ `oracle-extra.log`（S.A/B/C/D/F + S.G@tick50）+ `oracle-extra2.log`（S.E）；`S.P.*`（普通活塞收回）由协议探针 24 项 + `oracle-piston-retract.log` 验证。
- 探针 tick 对齐方式：oracle `at T` 命令（`/setblock`/触发）在引擎 tick `BASE+T` 之前写入并同 tick 处理邻居更新；oracle `watch` 的 tick 编号与 native `M.*` 采样一一对应。例：RP_ON：tick20 放 lever/repeater/wire → `M.RP_ON.repeater.t23=false`、`t24=true`（`delay=2` → +4）；RP1/CPT `t46=false`、`t47=true`；RP2 `t47=false`、`t49=true`；RP4 `t52=false`、`t53=true`；SHORT `t53=true`、`t61=false`；OBS `t46=false, t47=true/wire15, t48=true, t49=false/wire0`；CP_CHEST：tick25 插 64 石 → 输出 1；tick45 再插 64 石 + 16 蛋 → t47 输出 2；RP_LOCK `t22 main locked=true powered=false, side powered=true`。
- 已知时序差异（非状态差异）：活塞采用即时结算，`M.PISTON.*` 在触发 tick 的下一 tick 即为终态（`piston_head`/`stone`/`piston_head sticky`），而 oracle 先经过 2 tick `moving_piston`（base +1、终态 +3）；终态与 oracle 完全一致。详见 §5。

### 2.3 旧 `oracle_golden` 与旧 15 语义回归
- `build/redstone-oracle/oracle_golden.json`（Paper 存档 NBT 真值，72 键 / 14 车道）：**72/72 一致**（上一轮记录的 `H.wire_x5` 历史瞬态形状差异本轮探针输出与 golden 一致，0 known deviation）。
- 15 级衰减序列 `P15.wire_x2..17 = 15,14,...,0` 逐格一致；`P15` 单 tick 结算 `single_tick_settled=1`。
- 拉杆→灯 `L.lamp_after_lever_on=lit=true`；灯关断 `+3 lit=true / +4 lit=false`；按钮 `+19 powered=true / +20 powered=false`、`delta=20`。

---

## 3. 协议探针（`/setblock` + `/cmdstate` + 右键，真实网络路径）

脚本：`tools/server-bench/redstone_probe.py`（`--debug` 透传 `MCCHAJIAN_REDSTONE_DBG=1`）。  
笔数：24 项；最终构建 check61；证据：`build/redstone-probe-net5/result.json`（`pass: true`, `failed: []`）、`build/redstone-probe-net5.out`。

覆盖与结果（24/24 PASS）：
- 中继器：`repeater_placed`、`lever_toggled_on`、`repeater_on_after_delay`（delay=2）、`lamp_on_from_repeater`、`repeater_off_after_delay`、`lamp_off_after_delay`、`repeater_interact_delay`（右键 delay 2→3）。
- 比较器：`comparator_compare_output`、`comparator_subtract_zero`、`comparator_interact_mode`（右键 subtract→compare 且立即刷新）。
- 观察者：`observer_pulsed`、`observer_rests_unpowered`、`observer_lamp_pulsed`、`observer_lamp_final_off`（2 tick 脉冲 + 灯 4 tick 关断）。
- 活塞：`piston_extended`、`piston_pushed_block`、`piston_head_placed`、`piston_retracted`、`piston_retract_clears_head`、`piston_retract_leaves_pushed_block`（普通活塞收回只移除 head，planks 留在 x=5）、`sticky_pushes`、`sticky_pulls_back`、`unpushable_blocks_piston`（obsidian）。
- 支撑：`lever_drops_without_support`（移支撑 → air）。

调试发现的协议层事实：
- 原脚本场景互相污染：comparator subtract lane 在 `(3,100,5)` 留了 redstone_block，紧邻 z=6 普通活塞 lane，导致活塞一放下就被残留红石供电（`piston_update (3,100,6) signal=1`，此时 planks 尚未放置 → 只生成 head 计划；随后 planks `/setblock` 又覆盖 head）。已在脚本中逐场景清场修复。
- 原脚本普通活塞收回断言写成 sticky 语义（期望 x=5 air、x=4 planks）；vanilla/Paper 为 x=4 air、x=5 planks（`oracle-piston-retract.log`），已修正断言名 `piston_retract_clears_head` / `piston_retract_leaves_pushed_block`。

---

## 4. 回归与性能

### 4.1 功能探针（45 项）
`build/functional-probe-final3.out`（check61，`--plugins build/functional-probe-op/plugins`，op 模式，45 checks）：**45/45 PASS, failed=[]**。包含状态协议、进服区块、战斗/血量、聊天/私聊、内置命令、创造槽位、放块/破块、箱子/工作台/熔炉 GUI、天气/难度/游戏规则/边界、give/clear/kill 等；未改 Java 命令与模组。  
（注：用 `build/cmd-probe/plugins` 跑时缺少 `DemoGradle.jar`，`cmd_plugin_gradle` 会失败；该插件集不含 DemoGradle，与红石无关。）

### 4.2 内建探针输出（check61，`build/redstone-probe61/host2.log`）
- 242 行 `[redstone-probe]`（含 61 个 `S.*` oracle 对拍键、82 个 `M.*` 时序键、旧 15 格/灯/按钮/性能/统计）；`G1-OK`，无 `FAIL`。
- stats：`wire_evals=42510 wire_writes=34577 lamp_writes=10 lamp_off_sched=2 button_releases=1 lever_toggles=2 repeater_writes=14 comparator_writes=5 observer_writes=2 piston_extend=7 piston_retract=3 support_drops=5 meta=1`。
  - `piston_extend=7` = PISTON、STICKY、QC、B(12 块)、D、E、F；`piston_retract=3` = STICKY、D、E。
  - 支撑掉落 `support_drops=5`（wire/lever/button/wall torch/torch）；`observer_writes=2`（一高一低，无多翻）。
- 旧语义：15 线 `15..0`、灯 +4、按钮 `delta=20`（见 §2.3）。

### 4.3 性能（48 轮 median，release，`host2.log`）

| 指标 | 最终 check61（`host2.log`） | 参考：check52（同机较空闲） | 参考：check61 首次（并发构建负载） | 阈值 |
|---|---|---|---|---|
| 15 格线单 tick 结算 median | 18.20 µs（best 17.80，p95 28.50） | 16.50 µs | 32.50 µs（worst 1061，受并发构建干扰） | ≤ 50 µs |
| 100 活跃元件 median | 117.30 µs（best 115.30） | 106.40 µs | 204.40 µs | ≤ 1000 µs |
| 引擎固定下限（100 待更新条目） | 33.91 µs | 28.98 µs | 63.81 µs | 记录值 |

> 三组数据说明性能波动主要来自并发构建/多 agent 负载（check61 第一次运行 avg 被单次 1 ms 停顿拉高；复跑恢复到 18.2/117.3 µs）。新元件使单 tick 成本较旧 15 格基线略增（中继器/比较器/观察者/活塞规则快速拒绝 + 仅实际到点刻进规则），均在阈值内。

---

## 5. 仍不做项与已申报限制（不伪造、不假装）

1. **moving_piston 动画 / 移动方块实体 / 音效 / BlockPistonExtend|RetractEvent**：不实现。活塞在触发后的同一/下一 tick 直接落终态（base 状态 + 目标/源/head 一次性写回）；终态与 Paper 一致，但中间态 `moving_piston`（2 tick 动画）不存在。因此 C++ 探针中活塞的 base 变化比 oracle 早 1 tick、终态早 2 tick。被 `DESTROY` 的方块直接消失（不产生掉落实体/掉落物）。
2. **红石火把 lit 反相 + 8/60 tick 烧毁/恢复**：未实现；火把只按当前 `lit` 状态作为信号源，失去支撑会掉落。
3. **Bukkit 事件**：`PlayerInteractEvent`（右键红石元件）与 `BlockRedstoneEvent` 未派发（事件管道在 Java 侧，本任务写域外；未伪造任何事件）。放置/破坏仍走既有 `BlockPlaceEvent`/`BlockBreakEvent`（`play_redstone_toggle_block` 不派发 EV_BLOCK2/EV_BLOCK_PLACE）。
4. **比较器容器读数覆盖**：只接 `mc::containers` 支持的 chest/trapped_chest/furnace/blast_furnace/smoker；双箱合并、漏斗、发射器/投掷器、酿造台、唱片机、物品展示框等 analog 源未接（返回 0 或无 analog）。物品堆叠上限按 `items.json`（非 64 表 293 项）；带组件/NBT 物品按 `count` 计。
5. **比较器输出缓存无 BlockEntity 持久化**：仅进程内表；重启/重载后按输入即时重算；跨存档不保留缓存值（最终输出仍由输入重算，行为一致）。
6. **容器内容变化的比较器刷新路径**：已接容器点击 commit（连接线程环→tick 泵）、熔炉 tick（tick 线程）、C++ 探针显式通知；其他绕过这两条路径的直接容器内容写（需逐一核对，如某些命令/插件直写容器实现）可能仍要等下一次方块/邻居变化才刷新比较器输出。`/setblock`/`/fill` 已通过 `queueEngineChange` 覆盖。
7. **支撑/face-sturdy 按默认 state 采样**：元数据表（piston reaction / hardness / block-entity / 六向 FULL+CENTER face-sturdy / light emission）来自 Paper 默认 state 探针；slab/stairs/trapdoor 等状态改变导致的支撑面差异未逐 state 建模（完整方块/hopper/trapdoor 已按默认态精确）。红石线自身悬空支撑按 `canSurviveOn` 实现。
8. **其它电源**：压力板/绊线/阳光传感器/探测铁轨/标靶/避雷针/陷阱箱等仅作为导线连接形状的目标（source 列表），不产生信号（0）。漏斗 `enabled` 已实现（红石锁定）；漏斗物品传输属既有容器/漏斗子系统，不在本模块。
9. **TickPriority**：仅实现"锁定侧中继器 EXTREMELY_HIGH 先于主中继器 HIGH"这一经 oracle 验证会影响结果的情形（顺延 1 tick）；其余同 tick 多延迟刻的相对次序仍按引擎 `(due, seq)`；未在其它未测竞态场景逐一证明与 vanilla 相同。
10. **`/setblock` 放置语义**：live 路径对放置的中继器/比较器/灯按 `setPlacedBy` 排 1 tick（见 §1.9/§1.10）；Paper `/setblock` 不调 setPlacedBy。影响仅限"放置时输入已通电"的 1 tick 提前量（玩家放置一致）。
11. **光照**：灯 emission 由既有 `light_data.gen.h`/`light.cpp`/`play_light_mark_change` 生效；本模块不做客户端光照包验证（由既有光照/区块包路径覆盖）；协议探针只校验 0x08 方块更新与方块状态。
12. **活塞/粘性边界**：slime/honey 粘连与分支按 `PistonStructureResolver` 移植，但移动后的方块实体/碰撞/光照/实体推动未实现；活塞推方块实体（箱子等）与可移动 BE 不支持（按 block-entity 不可推）；`PUSH_ONLY`/`BLOCK`/`DESTROY` 依据默认 state 元数据。
13. **方向约定**：Paper 1.21.11 `facing` 是输入侧（repeater/comparator）/检测侧（observer）；活塞 `facing` 是伸出方向。实现以 oracle + 反编译为准；已剔除"把输入改到背后"的误修（原实现正确）。

---

## 6. 本会话修复的缺陷清单

1. **sticky 收回 resolve 起点**：`PistonResolver::resolve()` 收回时 `startPos` 误用 `push_dir(=opposite(facing))*2`（取到活塞背后）；改为 `facing*2`（`PistonStructureResolver` ctor）。修复后粘性拉回/阻挡拉回与 oracle extra2 一致。
2. **延迟刻 kind 传播误判**：见 §1.8（观察者 8 连翻、中继器/比较器/按钮/灯可能被邻居传播 kind 误触发）。引入 `sched note` + `effective_kind` 认领；观察者恢复精确 2 tick 脉冲（`observer_writes=2`）。
3. **RP_LOCK TickPriority 次序**：同 tick 主中继器(HIGH)先于锁定侧中继器(EXTREMELY_HIGH)执行会先通电再锁；加 `sched_note_due` + 顺延 1 tick 补偿（oracle：`main locked=true powered=false`）。
4. **漏斗 `enabled`**：新增 `HopperDesc`/`hopper_set_enabled`/`HOPPER_CHECK` + 邻居规则 `enabled = !hasNeighborSignal`；QC oracle `hopper[enabled=false]` 一致。
5. **比较器容器读数刷新**：新增 `comparator_schedule_if_needed`、`mc_redstone_notify_container_change`（tick 线程）、`mc_redstone_queue_container_change`（任意线程环）；接入 `commit_inventory_click` 与 `play_furnace_tick`；CP_CHEST oracle 输出 1→2 时序一致。
6. **探针对拍基础设施**：`redstone.cpp` 内建探针新增 `run_probe_components()`（Y=220，oracle-components 逐 lane）与 `run_probe_components_extra()`（Y=240，oracle-extra/extra2 逐 lane），`M.*` 时序采样、`S.*` oracle 键、旧场景保持；`compare_probe.py` 自动对拍 golden/oracle/old15/perf。
7. **协议探针**：修正 repeater/comparator 的 `facing`（1.21.11 输入侧）；逐场景清场（消除 `(3,100,5)` 残留 redstone_block 对 z=6 活塞供电）；普通活塞收回断言改为 vanilla 语义；新增 `--debug`。
8. **接线**：`host_bu_observer` 与 `play_light_flush` drain 调 `mc_redstone_on_world_change`；`/setblock`/`/fill` 经 `queueEngineChange` 入环；`acceptor.cpp` 加 `redstone.h` 与容器变化通知。

---

## 7. 改动文件与证据索引

### 7.1 源码 / 工具
- `native/src/world/redstone.cpp`, `native/src/world/redstone.h` — 规则/元件/探针/延迟刻认领/容器通知。
- `native/src/host/main.cpp` — `host_bu_observer` 调用 `mc_redstone_on_world_change`。
- `native/src/net/play_state.cpp` — `play_light_flush` drain 循环调用 `mc_redstone_on_world_change`（同步 `mc_world_updates_notify`）。
- `native/src/net/acceptor.cpp` — `commit_inventory_click` / `play_furnace_tick` 容器变化通知（最小改动，保留容器/光标/合成代码）。
- `native/src/host/jvm_host.cpp` + `java/rt/src/com/mcchajian/rt/NativeBridge.java` + `java/rt/src/com/mcchajian/rt/bukkit/McBlock.java` — `queueEngineChange`（`/setblock`/`/fill` → `play_light_mark_change`；lead 接线）。
- `tools/server-bench/redstone_probe.py` — 协议探针 24 项（facing/清场/收回断言/--debug）。
- `tools/server-bench/redstone-oracle/` — Paper 插件与 `run_oracle.py`、场景 `scenario-{components,extra,extra2,piston-retract,direction,container,...}.txt`、`compare_probe.py`。

### 7.2 证据文件（均在 `build/`）
- `build/redstone-oracle/compare-report.json` — 最终对拍报告（PASS：golden 72/72、old15 全过、components 59/59、perf）。
- `build/redstone-oracle/oracle_golden.json` — 旧 72 键 golden 副本。
- `build/redstone-oracle/oracle-{components,extra,extra2,piston-retract,direction,container}.log` + `scenario-*.txt` — Paper oracle 原始输出。
- `tools/server-bench/redstone-oracle/compare_probe.py` — 对拍脚本（golden / old15 / oracle S.* / perf）。
- `build/redstone-probe61/host.log`、`host2.log` — check61 内建探针（242 行；`host2.log` 为最终 perf 对拍输入，`G1-OK`）。
- `build/redstone-probe-net5/result.json`、`host.log`、`build/redstone-probe-net5.out` — check61 协议探针 24/24 PASS。
- `build/functional-probe-final3.out`、`build/functional-probe-final3/` — check61 功能探针 45/45 PASS。
- `build/redstone-probe52/host.log`、`build/redstone-probe56/host.log`、`build/redstone-probe56/host2.log` — 开发期对照（check52/check60）。
- `build/redstone-check61-build.log` — 最终构建日志（EXIT=0；仅 2 条既有 C4100 未用参数 warning）。

### 7.3 复现命令
```bash
# 构建（不覆盖他人 check 目录；全局锁串行）
powershell -File scripts/build-native.ps1 -Preset msvc-x64-rel \
  -ShadowDispatchTableDir J:/MC-chajian/tools/codegen/gen-nms/out/cpp \
  -ShadowDispatchBuildDir build/lite-host/check62

# 内建探针（需一次性 world 副本 + deps-cp.txt，见 build/redstone-probe61/）
cd build/redstone-probe61 && MCCHAJIAN_REDSTONE_PROBE=1 ./mcchajian_host.exe 40 --fast --no-probe \
  --classes ".../java/rt/build/classes;.../java/demo/build/classes" \
  --store-attach world/region --store-area 4 > host.log 2>&1

# 对拍
python tools/server-bench/redstone-oracle/compare_probe.py --log build/redstone-probe61/host.log \
  --golden build/redstone-oracle/oracle_golden.json --out build/redstone-oracle/compare-report.json

# 协议探针 24 项
python tools/server-bench/redstone_probe.py --host build/lite-host/check61/final/mcchajian_host.exe \
  --region J:/MC-chajian/fixtures/world-20261209/region --plugins build/cmd-probe/plugins \
  --out build/redstone-probe-net5 --seconds 45

# 功能探针 45 项
python tools/server-bench/functional_probe.py --host build/lite-host/check61/final/mcchajian_host.exe \
  --region J:/MC-chajian/fixtures/world-20261209/region --plugins build/functional-probe-op/plugins \
  --out build/functional-probe-final3 --mode op --seconds 35

# Paper oracle（单场景）
python tools/server-bench/redstone-oracle/run_oracle.py scenario \
  build/redstone-oracle/scenario-components.txt --tag components
```
