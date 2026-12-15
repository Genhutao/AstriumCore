# 红石第三轮（round3）：绊线/绊线钩、moving_piston 中间态、更多 analog 源与事件边界

- 日期：2026-12-15（晚）
- 工作树：`J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier`
- 写域：`native/src/world/redstone.h`、`native/src/world/redstone.cpp`、
  `tools/server-bench/redstone_probe.py`、`tools/server-bench/redstone_round3_probe.py`、本文件
  （另同步了 `tools/server-bench/redstone_round2_probe.py` 的 `mc_redstone_stats` ctypes 结构体大小，
  因本轮在 `mc_redstone_stats` 末尾追加字段——不改则 `mc_redstone_stats_get` 越界写栈）。
- 未改 `main.cpp` / `acceptor.cpp` / `blockupdates.cpp` / `store.cpp` / Java；未 commit/push。
- 权威来源：Paper 1.21.11 反编译 NMS（`J:/MC-chajian/build/tmp/decompiled`）：
  `TripWireBlock.java`、`TripWireHookBlock.java`、`PistonBaseBlock.java`、`SignalGetter.java`；
  真实 Paper 服务端 oracle（`tools/server-bench/redstone-oracle/run_oracle.py`，本轮新增场景
  `build/redstone-round3-oracle/scenario-round3.txt` 与诊断场景
  `build/redstone-round3-oracle/diag/`，日志 `build/redstone-round3-oracle/oracle-round3.log`）。
- 最终构建：`build/native/msvc-x64-rel/`（`mcchajian_bridge.dll` 22:36，sha256
  `daa3a917…0c5e2230c7`；`mcchajian_host.exe` 22:33，sha256 `8c782785…63c7db3`）；
  构建日志 `build/redstone-round3-build1.log`（全量/含 host，EXIT=0）、`build/redstone-round3-build2.log`
  （增量，仅既有 `redstone.cpp(1901)` C4100 x/z 两条 warning）。
- 结论：**round3 ctypes 探针 48/48 PASS（piston_anim=on）+ 5/5 PASS（piston_anim=off）；
  协议探针默认 24/24 PASS、加 `--piston-anim` 26/26 PASS；round2 50/50 PASS；functional op 41/41 PASS；
  mob 13/13 PASS；宿主内建红石 C++ 探针 + oracle 对拍 72/72 golden、59/59 components、old15 全过、
  RESULT PASS**。Paper oracle 往返状态（tripwire attach/触发/释放/破坏、sticky/normal 活塞
  moving_piston 时序、trapped_chest comparator 读数）与本实现逐项一致（见 §6）。

---

## 1. 实现清单

本轮仍折叠进既有 3 条红石规则（`rule_wire` / `rule_lamp` / `rule_button`），未新增规则槽，
宿主总规则数保持 7/8（火把支撑 1 + 红石 3 + worldplay 3）。`redstone.h` 新增 2 个 kind（14、15）
与 `mc_redstone_stats` 末尾 4 个计数；`effective_kind` 上界扩到 15，`kComponentKinds` 加入
`TRIPWIRE_TICK`（`PISTON_ANIM_FINAL` 不加入——它在 `rule_wire` **首部**直接认领，邻居传播到
`rule_button` 时按普通邻居更新处理）。

### 1.1 绊线（tripwire）+ 绊线钩（tripwire_hook）

来源：`TripWireBlock.java` / `TripWireHookBlock.java`（逐条对照，状态级移植）。

- **state 布局**（`init_tripwire` / `init_hook`，注册表实测）：
  - `tripwire`：`attached / disarmed / east / north / powered / south / west`（2^7=128 态，
    范围 9398..9525，默认 9525 = 全 false）；
  - `tripwire_hook`：`attached / facing(north,south,west,east) / powered`（12 态，
    范围 9382..9397，默认 9391 = attached=false, facing=north, powered=false）。
  - 钩的 `FACING` 指向线；支撑块在 `opposite(FACING)`（`canSurvive` = `isFaceSturdy(support, FACING)`）。
- **连接形状**：`shouldConnectTo(neighbor, dir)` = neighbor 是绊线，或 neighbor 是
  `FACING == opposite(dir)` 的钩。`tripwire_sides_state` 重算四侧；邻居更新（kind=0）只重算四侧。
- **多块写入**：复用活塞的 `g_plan` 计划表（`plan_add/plan_commit` + `rule_wire` 首部
  `plan_take`，同 tick 落盘并触发邻居/广播）。`calculateState` 需要同时更新两端钩 + 整条线
  的 `attached`，因此走计划表；当前规则坐标若也在计划里，先取出作用返回值（避免二次写）。
- **钩 calculateState**（`tripwire_calculate`）：从钩沿 `FACING` 扫描 1..41；遇到对向钩记
  `i`；非绊线且非 `searchRange` → 断线（`flag2=false`）；`flag3 |= !disarmed && powered`；
  `flag2 &= !disarmed`（searchRange 处）；`flag2 &= i>1; flag3 &= flag2`；写对端钩
  （`facing=opposite`）、写本钩（仅 `!attaching`）、`attached` 变化时刷新 1..i-1 的线；
  `i1 == searchRange` 时排 10 tick 钩复核刻。
- **updateSource**（`tripwire_update_source`）：从线/钩坐标向南、向西扫描到"面向本线"的钩，
  用 override state（放置/破坏/实体触发时的线 state）调 `calculateState`。放置/破坏/实体触发/
  10 tick 复核都走这条路径。
- **实体触发**（`mc_redstone_set_entities` 玩家/生物坐标，复用 round2 实体表）：
  - `mc_redstone_tick_pump`：快照实体 → `floor(x), floor(y+0.01), floor(z)` 发现未登记的绊线
    （`g_tw_track[64]`）→ 对每条受跟踪线：若未 powered 且实体在碰撞形状内 → 排**本 tick**的
    `TRIPWIRE_TICK`；若已 powered 且无复核刻 → 补排 `base+10`；
  - 形状判定（`tripwire_entity_count`）：`attached` 时 `y ∈ [by-0.01, by+0.16)`，否则
    `[by-0.01, by+0.5)`；水平 `ex ∈ (bx-0.3, bx+1.3)`、`ez ∈ (bz-0.3, bz+1.3)`（线宽满格 +
    实体半宽 0.3 的 AABB 相交近似）。**仅接入 `set_entities` 的坐标；当前宿主只喂在线玩家**，
    mob/掉落物触发见 §5。
  - `handle_tripwire_rule`（`TRIPWIRE_TICK`）：重算四侧 → 实体存在性 → `powered = inside`
    （对应 `TripWireBlock.checkPressed`；`disarmed` 线自身仍可 powered，但钩的 `flag3` 忽略它）
    → `updateSource` 同步钩/线 `attached` → 有实体则排 `now+10` 复核（对齐原版
    `checkPressed` 末尾 `if (flag) scheduleTick(pos, this, 10)`；实体离开后最多 10 tick 释放，
    已与 oracle 对拍：tick 26 进入、36 复核仍在内、46 复核释放）。
- **放置/破坏**：
  - `on_world_change_impl`：新绊线登记跟踪并排 `now` 的 `TRIPWIRE_TICK`；新钩排 `now` 的
    `TRIPWIRE_TICK`；**拆线** → `updateSource(oldState.setValue(POWERED,true))`（原版
    `affectNeighborsAfterRemoval`），并排 `now+10` 钩复核；**拆钩** → 若 `attached||powered`
    则 `calculateState(attaching=true)` 让对端钩与线 `attached=false`。
  - 钩失去支撑（`updateShape` 语义）：kind=0/tick 时检查 `sturdy_full(support, facing)` →
    不支持则掉落 air（`support_drops++`）。
- **信号**：`weak_signal(hook)` = `powered ? 15 : 0`（与方向无关）；
  `direct_signal(hook)` = `powered && FACING == dir ? 15 : 0`（对齐 `TripWireHookBlock`）；
  绊线自身不是信号源；`tripwire_hook` 在 sources 集合中（红石线连接形状/取功率已生效）。
- **断线/剪线（disarmed）**：`calculateState` 的 `flag4 = !disarmed`、`flag2 &= !disarmed`、
  `flag3 |= flag4 && powered` 已移植；探针 A5.4/A5.5 验证 `disarmed=true` 的线自身可
  powered 但钩不 powered 且整线 detach。
  **未接**：原版 `playerWillDestroy` 用剪刀破坏时把 `disarmed=true` 写入——破坏路径未把
  玩家手持物品传给 C++ 规则（写域外），故"用剪刀剪线"不会自动设置 disarmed；通过
  `/setblock`/插件写入 `disarmed=true` 的状态语义正确。未伪造。
- **未做**：绊线/绊线钩的 `EntityInsideBlockEvent`/`PlayerInteractEvent(PHYSICAL)`/
  `EntityInteractEvent`、`BlockRedstoneEvent`、音效/粒子（`TRIPWIRE_CLICK_ON/OFF`、
  `TRIPWIRE_ATTACH/DETACH`）——见 §1.4 与 §5。

### 1.2 moving_piston 中间态（默认开启；`MCCHAJIAN_PISTON_ANIM=0` 关闭）

来源：`PistonBaseBlock.java`（`moveBlocks` / `triggerEvent`）+ oracle 实测
（`build/redstone-oracle/oracle-piston-retract.log` 与本轮 `oracle-round3.log`）。

- 状态映射（`init_moving_piston`）：`moving_piston` 范围 2109..2120（`facing` 6 向 × `type`
  normal/sticky）；`moving_piston_state(facing, sticky)` 构造。
- 动画表 `g_anim[128]`（坐标 → 终态 + due）；kind `MC_REDSTONE_KIND_PISTON_ANIM_FINAL=15`，
  `due = now + 2`。`rule_wire` 首部 `anim_take(x,y,z,current_tick64(), &final)` 写回终态
  （`due` 未到则忽略提前的邻居传播，留给到期刻；外部覆盖 `moving_piston` 时
  `on_world_change_impl` 清动画条目）。
- **扩展**（`piston_update` extend 分支）：终态计划（head + 被推方块 dest + 源/破坏 air）在
  `build_plan` 之后转换：
  - base：仍立即返回 `piston[extended=true]`（与 vanilla `moveBlocks` 返回后 `setBlock(pos, extended=true)` 一致）；
  - head 位置 → `moving_piston[facing, type=normal|sticky]`（终态 `piston_head[facing,type,short=false]`）；
  - 被推方块 dest → `moving_piston[facing, type=normal]`（终态=原方块 state）；
  - 源位置/被破坏位置 → air（同 tick）；2 tick 后 `PISTON_ANIM_FINAL` 落终态。
  - 计划仍经 `plan_commit`（`PISTON_WRITE`）同 tick 落盘 → observer 广播/邻居传播；每个
    moving 位置排 `now+2` 的 `PISTON_ANIM_FINAL` 刻。
- **收回**（retract 分支）：
  - base → `moving_piston[facing, type=normal|sticky]`（终态 `piston[extended=false]`）；
  - 粘性拉回目标位置（含链条中被拉方块 dest）→ `moving_piston[facing, type=normal]`
    （终态=被拉方块 state）；源位置 → air（同 tick）；
  - 普通活塞/无拉回：head 位置 → air（同 tick）；base 2 tick 后落 `extended=false`；
  - 2 tick 后 `PISTON_ANIM_FINAL` 落终态。
- 动画表满（>128 个同时移动位）→ 该次回退旧的即时结算（终态正确，仅无中间态），不丢终态。
- **开关**：`MCCHAJIAN_PISTON_ANIM` 未设置/非 `0`/`false` → 开启；`=0` 关闭（即时结算旧时序）。
  - 默认开启的理由：实测 24/24 协议、functional 41/41、mob 13/13、round2 50/50、宿主内建
    C++ 探针 + oracle 对拍全部通过；且内建探针 `M.PISTON.t46` 由旧的终态变为
    `moving_piston`，与 oracle watch tick=46 一致（见 §6）；`M.*` 不参与 compare（只比 S.*），
    S.* 终态在 t105 前早已完成。
- **验证**：ctypes 探针 B1-B5（normal/sticky × extend/retract：moving 中间态 → +1 tick 仍
  moving → +2 tick 终态；`MCCHAJIAN_PISTON_ANIM=0` 时同 tick 终态）；协议探针
  `--piston-anim` 断言 0x08/0x52 收到 moving_piston（extend: x=4/x=5；retract: base x=3）。
- **诚实边界（不做/未验证）**：
  - **移动方块实体（PistonMovingBlockEntity）不做**：不写 BE/不移动实体/不参与碰撞与光照；
    协议只广播 `moving_piston` 方块状态。真实原版客户端对 `moving_piston` 无 BE 时不会渲染
    滑动中的方块（`moving_piston` 模型为空，靠 BE 渲染）→ 客户端表现是 2 tick 的"方块消失"
    再落终态，而非平滑滑动；`observer`/状态机/协议可见中间态已实现。
  - 无 `PISTON_EXTEND/RETRACT` 音效、无 `BlockPistonExtendEvent/BlockPistonRetractEvent`、
    被 DESTROY 方块无掉落物（沿用上一轮限制）。
  - 时序：相对 "触发 setblock 命令的 tick" 本实现 moving 出现在 T、终态 T+2；oracle 中
    moving 出现在 T+1、终态 T+3（命令在 tick T 执行、引擎邻居更新同 tick；Paper 侧 watch
    采样晚 1 tick）。**中间态持续 2 tick、状态形状、终态与 oracle 逐项一致**；绝对 tick 偏移
    沿用上一轮"base 早 1 tick"的既有偏差（本轮未改触发路径）。
  - 收回时若粘性拉回 `r.resolve()` 失败/无头：仅 base 走 moving_piston，head 位置按计划清 air。
  - 动画期间若外部把 moving 位置改写：`anim_forget` 清终态；若外部在 moving 位置放新块并
    另有同坐标动画到期，按外部状态覆盖（未做冲突仲裁，极端竞态未测）。

### 1.3 更多可计算 analog 源

- **陷阱箱（trapped_chest）——已有能力，本轮补验证（无需改代码）**：
  - `mc::containers::Kind` 已含 `trapped_chest`（`native/src/bridge/blockentity.h`，本轮只读）；
    `kind_of_state` 映射 `trapped_chest` → `Kind::trapped_chest`；`container_analog_signal`
    对任意 `kind != none` 走 `mc::containers::read` + 27 槽公式 `floor(f/slot_count*14)+1`。
  - 验证：Paper oracle 场景在 `(2,-59,50)` 放 `trapped_chest` + 9 把钻石剑 + 8 组石头 64
    （18 槽）→ `comparator[facing=west,mode=compare]` **powered=true**、红石线 **power=10**
    （`oracle-round3.log` tick=70）。用 oracle 存盘世界（BE 18 项，`mc_be_load` 读到
    `minecraft:trapped_chest 2 -59 50 item_count=18`）跑 C++：comparator powered=true、
    红石线 power=10，与 oracle 完全一致（round3 探针 C0-C3）。
  - 容器内容变化刷新：玩家点击 commit 路径（`acceptor.cpp commit_inventory_click`）对任意
    容器 kind 调 `mc_redstone_queue_container_change` → 相邻比较器 2 tick 刷新；熔炉 tick 同。
  - 限制：双箱合并 (`type=left/right`) 未合并读数（`mc::containers::read` 单 BE 快照，沿用
    上一轮限制）；比较器输出缓存仍为进程内表、无 BE 持久化；`/item replace block` 在本宿主
    Java 侧未实现（`ItemCommand` 只支持 entity 背包；本轮未改 Java），因此不能用该命令在
    live 服务器里直接造箱子内容做协议实测——本轮用 oracle 世界 + `mc_be_load` 验证 C++ 读数。
- **探测铁轨（detector_rail）**：仍 **未实现**。原版需矿车实体/铁轨形状（`DetectorRailBlock`
  按矿车 AABB 计 signal 0..15，且改变 `powered` 并强充能下方）；C++ 无矿车实体/铁轨物理输入，
  `mc_redstone_set_entities` 当前只喂玩家（且无矿车类型/速度/占用信息）→ 保持 0 输出
  （sources 列表仅作导线连接目标）。不伪造。
- **堆肥桶 / 炼药锅**：仍 **未实现**。`mc::containers` 仓库只读 chest/trapped_chest/furnace/
  blast_furnace/smoker；堆肥桶 `level`、炼药锅 `level`+`cauldron` 内容的 BE 数据未接入
  （无 `mc::containers::Kind`/NBT 读取）→ comparator 读数返回 0/无 analog。记录为未覆盖。
- **红石块（redstone_block）**：既有 `is_powered_block` weak=15、direct=0（`PoweredBlock`
  只覆写 `getSignal`），无需改动；`control_input_signal` 已特判 15。
- **标靶（target）/ 避雷针（lightning_rod）**：仍 **未实现**。缺弹射物命中（arrow/trident
  轨迹与命中点）与雷击事件数据源；两者仍是 sources 列表中的连接目标、信号 0。不伪造。
- **陷阱箱** 之外的 analog：物品展示框、唱片机、讲台、末影箱等仍未接（沿用上一轮限制）。
- **附注（观察到的 vanilla 行为）**：oracle 场景中 `kill` 猪会掉落猪排物品实体；若掉落物落在
  绊线形状内会继续触发绊线（第一轮场景里掉落的猪排漂到相邻线格使 `wire5` 也 powered）。
  这与 `getEntities` 不排除 ItemEntity 一致；本实现只在 `set_entities` 提供坐标时触发，
  当前宿主只喂玩家 → live 主机中掉落物/生物暂不会触发（见 §5 接入点）。

### 1.4 事件（BlockRedstoneEvent / PlayerInteractEvent）：调查结论与接入点

**结论：本轮不生产、不伪造这两个事件；不改 Java/acceptor/main（写域外）。** 调查结果：

1. **现有事件机制**：
   - 桥事件类型（`native/include/mcchajian/bridge/abi.h`，append-only）：1 `EV_TICK`、
     2 `EV_BLOCK`、3 `EV_BLOCK2`、4 `EV_BLOCK_PLACE`、5 `EV_BLOCK2_WIDE`、
     6 `EV_BLOCK_PLACE_WIDE`、7 `EV_ENTITY_DAMAGE`；C API `mc_bridge_push_event(bridge, event)`；
     Java 侧 `EventRing` + `Bootstrap.drainEvents` 消费。
   - `org.bukkit.event.player.PlayerInteractEvent` 已存在；`org.bukkit.event.block` 下只有
     `Action/BlockBreakEvent/BlockEvent/BlockPlaceEvent`——**没有 `BlockRedstoneEvent` 类**。
   - `PlayerInteractEvent` 目前只从网络动作派生（`Bootstrap`：LEFT/RIGHT_CLICK_BLOCK 由
     EV_BLOCK / EV_BLOCK_PLACE 链派生）；`play_redstone_toggle_block`（`play_state.cpp`）
     明确**不**发 EV_BLOCK2/EV_BLOCK_PLACE（避免误发 Break/Place 事件），因此右键拉杆/按钮
     当前不派发 `PlayerInteractEvent`。`play_light_mark_change`/引擎写回路径也没有
     EV_BLOCK2（规则写回走 `host_bu_observer` 直接广播 0x08，不入事件环）。
2. **为什么不能只靠 C++ 侧改**：
   - `redstone.cpp` 只持有 `mc_chunk_store*`；bridge 指针是 `store.cpp` 的私有字段
     （`mc_store_bind_bridge` 存入、无公开 getter），写域不允许改 `store.cpp/store.h`；
   - `BlockRedstoneEvent.setNewCurrent()` 的**取消/改写语义**需要 Java→C++ 回写（根据事件
     结果决定是否写世界/写哪个 current），现有 C++ 规则是同步求值、无等待 Java 的返回通道；
     单向 push 只能"通知"不能"取消/改写"，不能假装等价；
   - 物理触发（压力板/绊线）的取消同样需 Java 事件结果返回后才决定是否 `powered=true`。
3. **接入点（供 lead / 后续任务，建议 ABI，尚未实现/未验证）**：
   - `native/include/mcchajian/bridge/abi.h` 追加（append-only，不 bump ABI）：
     - `MC_EV_REDSTONE_CHANGE = 8`：`a` = 宽坐标打包（同 type 5 布局），`b` = `oldCurrent(0..15) |
       newCurrent(8..15) | sourceKind(16..23)`（sourceKind：torch/lever/button/repeater/
       comparator/observer/plate/tripwire/hook/...），`reserved` = 方块 state（可选）；
     - `MC_EV_PHYSICAL_INTERACT = 9`：`a` = 宽坐标打包，`b` = 实体网络 id（玩家/生物，
       0xFFFFFFFF=未知），`reserved` = sourceKind（pressure_plate/tripwire/tripwire_hook）。
   - C++ 生产点：`redstone.cpp` 中实际改变供电/被触发的写回处（`rule_lamp`、`rule_button`
     的 lever/button/torch/repeater/comparator/observer/plate/tripwire/hook 分支）在
     `old != new` 且影响信号时 push；需在 `redstone.h` 增
     `void mc_redstone_set_event_sink(struct mc_bridge* bridge)`（main.cpp 在 install 前注入
     `mc_bridge*`）或 `store.h` 增 `mc_store_bridge()` getter（store.cpp 写域）；
     `play_redstone_toggle_block`（play_state.cpp）在 interact 前后 push
     `MC_EV_PHYSICAL_INTERACT`（玩家右键）。
   - Java 消费点：`Bootstrap.drainEvents` 新增 case；新增真实
     `org/bukkit/event/block/BlockRedstoneEvent.java`（Paper API：`void setNewCurrent(int)`、
     `int getOldCurrent()`、`int getNewCurrent()`）；物理触发复用已有
     `PlayerInteractEvent(player, Action.PHYSICAL, ...)` 与 `EntityInteractEvent`；
     `EventRing`/`NativeBridge` 同步新 type 常量。
   - 取消/改写回写：需 Java→C++ 命令/结果环（如 `MC_CMD_REDSTONE_RESULT`）或在 Java 侧
     记录取消并在 C++ 延迟 1 tick 决策（设计变更，未验证）；若不回写，则只能在文档声明
     "仅通知、不阻止/不改写"，不等价于 Bukkit 语义。
   - 当前 live 主机只有 `EV_BLOCK2`/`EV_BLOCK_PLACE` 等破/放块事件；任何"已派发
     BlockRedstoneEvent/PHYSICAL"的说法在本轮均为**不实**，故不实现。

---

## 2. 本轮改动文件

| 文件 | 改动 |
| --- | --- |
| `native/src/world/redstone.h` | `MC_REDSTONE_KIND_TRIPWIRE_TICK=14`、`MC_REDSTONE_KIND_PISTON_ANIM_FINAL=15`；`mc_redstone_stats` 末尾追加 `tripwire_writes / hook_writes / piston_anim_moves / piston_anim_finalize` |
| `native/src/world/redstone.cpp` | +712/-12 行：`TripwireDesc/HookDesc/MovingPistonDesc`、`init_tripwire/init_hook/init_moving_piston`、`tripwire_calculate/update_source/sides_state/entity_count`、`handle_tripwire_rule/handle_tripwire_hook_rule`、`moving_piston_state`、`g_anim` 动画表与 `anim_*`、`piston_update` 扩展/收回动画分支、`rule_wire` 的 `PISTON_ANIM_FINAL` 认领与计划统计、`weak/direct_signal` 钩信号、`tick_pump` 绊线实体检测、`on_world_change_impl` 放置/破坏重算、`MCCHAJIAN_PISTON_ANIM` 开关 |
| `tools/server-bench/redstone_round3_probe.py` | 新增：纯 ctypes 探针 48 项（A 绊线/钩/实体/释放/断线/重挂/剪线状态/拆钩/支撑；B 活塞动画 normal/sticky × extend/retract + 关闭开关；C 陷阱箱 from oracle world BE） |
| `tools/server-bench/redstone_probe.py` | +58 行：`updates_since` 增加 0x52 Section Blocks Update 解码（原只解 0x08）；新增 `--piston-anim` 时记录并断言 moving_piston 广播（默认运行仍恰好 24 项，行为不变） |
| `tools/server-bench/redstone_round2_probe.py` | 仅同步 `mc_redstone_stats` ctypes 结构体追加 4 个 u64（保证 50/50 探针不越界） |
| `docs/audits/2026-12-15-redstone-round3.md` | 本文件 |

未改 `main.cpp` / `acceptor.cpp` / `blockupdates.cpp` / `store.cpp` / Java / 其他文件。

---

## 3. 宿主接线与接口（均无需新增宿主调用）

- **绊线**：复用既有 `mc_redstone_set_entities`（`acceptor.cpp::tick_world` 已接在线玩家坐标）。
  当前宿主只喂玩家；若要让**生物/掉落物**触发绊线，只需在 `acceptor.cpp` 的同一循环把
  mob/掉落物坐标也填进 `xs/ys/zs`（最多 256；API 不变）——本轮写域外，未改。
  无玩家/实体时绊线仍正常放置/连接/破坏/被红石触发（钩 powered 后线信号 15 已验）。
- **活塞动画**：默认开启，无需 env；`MCCHAJIAN_PISTON_ANIM=0` 可退回旧即时结算（对照/回退用）。
- **陷阱箱**：`mc::containers` 已支持，无需接线；容器内容变化经既有
  `mc_redstone_queue_container_change`/`mc_redstone_notify_container_change`（acceptor 已有）。
- **API 签名不变**：`mc_redstone_set_day_time`、`mc_redstone_set_entities` 保持 round2 签名；
  `mc_redstone_stats` 末尾追加字段（C ABI 结构体变大，调用方需按新头文件编译；ctypes 探针已同步）。

---

## 4. 验证与证据

### 4.1 构建

```bash
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -LockTimeoutSec 900
```
- 全量（含 host/DLL）：`build/redstone-round3-build1.log` EXIT=0；
- 增量（仅 DLL）：`build/redstone-round3-build2.log` EXIT=0；
- 最终产物：`build/native/msvc-x64-rel/mcchajian_bridge.dll`（22:36，`daa3a917…`）、
  `mcchajian_host.exe`（22:33，`8c782785…`）；探针使用同内容副本
  `build/redstone-round3-probe/mcchajian_bridge.dll`（sha256 相同）。

### 4.2 round3 语义探针（ctypes，48/48 + 5/5）

```bash
python tools/server-bench/redstone_round3_probe.py \
  --dll build/redstone-round3-probe/mcchajian_bridge.dll \
  --region J:/MC-chajian/fixtures/world-20261209/region \
  --trapped-region build/redstone-oracle/run-round3/oracle-world/region
# 关闭动画对照：
MCCHAJIAN_PISTON_ANIM=0 python tools/server-bench/redstone_round3_probe.py ... --skip-tripwire
```
- 输出：`build/redstone-round3-probe/result.txt`（**48/48 PASS, 0 FAIL，piston_anim=on**）、
  `result-anim-off.txt`（**5/5 PASS，piston_anim=off**）。
- 覆盖：A1 放置连接（attached/四侧/线供电）；A2 实体进入（wire powered、双钩 powered、
  红石线 15，10 tick 复核保持）；A3 实体离开后 10 tick 释放；A4 断线（`powered=true` override
  临时给钩供电 → +10 tick 缺口 detach、剩余线 attached=false、线功率 0）；A5 重放线重挂、
  四侧重算、`disarmed` 线语义；A6 拆钩 detach、支撑掉落；B1-B5 normal/sticky 扩展/收回
  moving_piston 中间态 + 2 tick 终态 + 计数（moves=8/finalize=8）；C0-C3 oracle 世界
  `trapped_chest` BE → comparator powered=true、红石线 power=10（与 oracle 一致）。

### 4.3 既有协议探针（24/24；`--piston-anim` 26/26）

```bash
# 默认：与上一轮完全相同的 24 项
python tools/server-bench/redstone_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe \
  --region J:/MC-chajian/fixtures/world-20261209/region \
  --plugins build/cmd-probe/plugins --out build/redstone-round3-net --seconds 45
# round3：额外断言 moving_piston 中间态广播（0x08 + 0x52 均解码）
python tools/server-bench/redstone_probe.py ... --out build/redstone-round3-net-anim2 \
  --seconds 45 --piston-anim
```
- 默认：`build/redstone-round3-net/result.json` → `pass=true, checks=24, failed=[]`。
- `--piston-anim`：`build/redstone-round3-net-anim2/result.json` → `pass=true, checks=26, failed=[]`；
  `piston_extend_updates` 含 `(3,100,6,base) (4,100,6,2111) (5,100,6,2111) (4,100,6,piston_head) (5,100,6,oak_planks)`；
  `piston_retract_updates` 含 `(3,100,6,2111) (4,100,6,0) (3,100,6,2064)`（2111 =
  `moving_piston[facing=east,type=normal]`）。**注**：宿主对同 section ≥2 个脏位置合并发
  0x52 Section Blocks Update，单条才发 0x08；`updates_since` 已同时解码两种包（原先只解
  0x08，导致移动中间态被漏计——这是探针盲区，不是服务端未广播；`--debug` 日志证实
  `plan_commit item=(4,100,6) state=2111` 等已写回）。

### 4.4 回归

| 探针 | 命令/产物 | 结果 |
| --- | --- | --- |
| round2 ctypes | `build/redstone-round2-probe/result-round3.txt` | **50/50 PASS** |
| functional op | `--out build/redstone-round3-func-op --mode op --seconds 24`，`result.json` | **41/41 PASS, failed=[]** |
| mob | `build/redstone-round3-mob`，`mob_probe.py --seconds 45` | **13/13 PASS** |
| 宿主内建红石 C++ 探针 | `build/redstone-round3-cpp/host.log`（`MCCHAJIAN_REDSTONE_PROBE=1 ... 40 --fast --no-probe --classes ... --store-attach world/region --store-area 4`） | 242 行探针输出、`G1-OK`、`FAIL` 0 |
| oracle 对拍（C++） | `compare_probe.py --log build/redstone-round3-cpp/host.log --golden build/redstone-oracle/oracle_golden.json --out build/redstone-round3-oracle/compare-report.json` | **golden 72/72 match（0 known deviation）、old15 全真、components 59/59 match、perf 达标、`RESULT: PASS fail=0`** |

内建 C++ 探针时序变化（与 oracle 更接近，非回退）：`M.PISTON.t46` 由旧终态变为
`(4,220,39) moving_piston[facing=east,type=normal]`、`(5,220,39) moving_piston[...]`，
与 oracle watch tick=46 一致；S.PISTON/S.STICKY 在 t105 的终态不变（compare 59/59 全过）。

### 4.5 Paper oracle 对拍（round3 场景）

- 场景：`build/redstone-round3-oracle/scenario-round3.txt`（A 绊线 + 猪、B 陷阱箱、
  C normal 活塞、D sticky 活塞；forceload 平地）。运行方式：`run_oracle.py scenario ... --tag round3`
  因首次下载 mojang jar 慢，实际复用了既有 `run-container` 的 `libraries/cache` 在
  `build/redstone-oracle/run-round3` 直接起 Paper；日志已存
  `build/redstone-round3-oracle/oracle-round3.log`（`server2.log` 同名副本）。
- 对拍结果（oracle vs 本实现，状态字符串逐字一致）：

| 项 | Paper oracle | 本实现 |
| --- | --- | --- |
| 绊线初始连接（tick 12） | 钩 `attached=true,powered=false`（facing east/west）；三条线 `tripwire[attached=true,disarmed=false,east=true,north=false,powered=false,south=false,west=true]` | round3 A1.1-A1.4 完全一致 |
| 实体进入（pig, tick 26） | wire4 `powered=true`；双钩 `powered=true`；相邻红石线 `power=15`；wire3/wire5 保持 false | A2.1-A2.3 完全一致（实体所在格线 powered，钩 powered，线 15） |
| 实体离开后释放 | 复核刻 tick 36 仍在内 → tick 46 `powered=false`、钩 `powered=false`、线 0、attached 保持 true | A3.1-A3.4（`+10 tick` 复核释放；实体仍在时保持） |
| 断线（tick 54 拆 wire4） | tick 54：钩临时 `powered=true`、线 15、wire3 east=false、wire5 west=false；tick 56（释放 tick 排的钩复核刻到期）：双钩 `attached=false,powered=false`、剩余线 `attached=false`、线 0 | A4.1-A4.4 完全一致（含"释放 tick 排的钩复核刻早于断线新排刻"这一时序） |
| 拆钩（tick 66 探针） | 对端钩与线 `attached=false,powered=false`；支撑移除掉钩 | A6.1-A6.3 |
| 陷阱箱 comparator（tick 70） | comparator `powered=true`；红石线 `power=10`；chest `trapped_chest[facing=north,type=single,waterlogged=false]` | C1-C3：powered=true、power=10 一致 |
| normal 活塞 extend | tick 26 base `piston[extended=true,facing=east]`、x4/x5 `moving_piston[facing=east,type=normal]`；tick 28 x4 `piston_head[short=false,type=normal]`、x5 stone；tick 36 retract base `moving_piston[facing=east,type=normal]`、x4 air；tick 38 base `piston[extended=false,facing=east]` | B1/B2：base 立即 extended=true、head/dest moving → +1 tick 仍 moving → +2 tick 终态；retract base moving、head air、+2 tick extended=false（相对触发 tick 的偏移见 §1.2） |
| sticky 活塞 extend/retract | tick 26 base `sticky_piston[extended=true]`、x4 `moving_piston[type=sticky]`、x5 `moving_piston[type=normal]`；tick 28 x4 `piston_head[type=sticky]`、x5 stone；tick 36 base `moving_piston[facing=east,type=sticky]`、x4 `moving_piston[facing=east,type=normal]`、x5 air；tick 38 base `sticky_piston[extended=false]`、x4 stone、x5 air | B3/B4：逐状态一致（x4 type=sticky on extend、dest type=normal、pull-back dest moving→stone） |

- 诊断场景 `build/redstone-round3-oracle/diag/`（两 lane：`tp` 移走猪 / `kill` 猪+杀掉落物）：
  两 lane 均在 tick 46 释放（26 进入 → 36 复核 → 46 释放），与 round3 探针 A3 的
  `+10 tick` 复核释放一致。**观察**：若只 `kill` 猪而不清理掉落物，猪排 ItemEntity 会留在
  绊线形状内（或漂到相邻线格）继续触发绊线（vanilla `getEntities` 不排除 ItemEntity）——
  第一版主场景中这导致 z=2 lane 在 tick 52 仍 powered；改为 `tp` 离场后与实现一致。
  这同时说明：live 主机若只喂玩家坐标，则掉落物/生物不会触发绊线（见 §5）。

---

## 5. 未覆盖 / 诚实边界（不伪造）

1. **绊线/绊线钩事件与音效**：`PlayerInteractEvent(PHYSICAL)`、`EntityInteractEvent`、
   `EntityInsideBlockEvent`、`BlockRedstoneEvent`、`TRIPWIRE_*` 音效/粒子未做（原因/接入点见 §1.4）。
2. **剪刀剪线（shears disarm）**：破坏路径无手持物品信息；`disarmed` 状态语义已实现并探针验证
   （A5.4/A5.5），但玩家用剪刀破坏自动置 `disarmed=true` 未接。
3. **绊线实体来源**：只用 `mc_redstone_set_entities` 的坐标；当前 `acceptor` 只喂在线玩家，
   **mob/掉落物/箭等不会触发 live 绊线**（API 已可承载；接入点：`acceptor.cpp::tick_world`
   rs_slots 循环旁追加 mob/item 坐标；写域外未改）。实体形状为 AABB 近似（脚坐标 + 0.3 半宽 /
   0.16·0.5 高），未按实体真实宽度/高度/`isIgnoringBlockTriggers` 分类（ArmorStand/Display/
   Marker 等忽略触发器实体在 live 未接入，探针未区分）。
4. **moving_piston**：无移动方块实体/BE（客户端无滑动渲染，只有 2 tick 状态空窗）、无碰撞/
   实体推动/光照重算、无音效、无 `BlockPistonExtend|RetractEvent`；DESTROY 无掉落物；
   相对 oracle 的 tick 偏移沿用"base 早 1 tick"（中间态时长/状态/终态一致）。
5. **analog 源**：`detector_rail`（无矿车实体/铁轨形状）、`composter`/`cauldron`（`mc::containers`
   无对应 BE 读取）、`target`/`lightning_rod`（无弹射物/雷击源）、物品展示框/唱片机/讲台/末影箱
   仍 0 或未接；`trapped_chest` 双箱合并未支持；比较器缓存仍进程内、无 BE 持久化。
6. **容器内容变化刷新路径**：玩家点击 commit / 熔炉 tick 已通知；`/item replace block` 未实现
   （Java `ItemCommand` 仅 entity 背包），故 live 协议层无法直接造箱子内容；本轮用 oracle 世界
   + `mc_be_load` 验证 C++ 读数。
7. **规则时序/性能**：内建 C++ 探针对拍 perf：15line median 20.4µs、100elements 132.6µs、
   engine_floor 37.3µs（并发/负载下与基线 18.2/117.3/33.9µs 有 ±2–15µs 波动，门限内）；
   新增绊线/移动活塞逻辑仅在对应方块/事件路径执行，`rule_wire` 仅多一次 kind 比较与
   `is_hook/is_tripwire` 计划统计（计划落盘路径）。
8. **上一轮未覆盖项仍在**（`docs/audits/2026-12-15-redstone-round2.md` §5 与更早 complete 文档）：
   Bukkit 红石/物理事件、比较器容器覆盖、moving_piston 实体、状态级 face-sturdy、TickPriority
   全场景等。

---

## 6. 复核记录 / 交接

- 本轮无队友并行写权；由 redstone2 独占 `redstone.{h,cpp}`（task-187）。
- 实现顺序：先 tripwire/hook（ctypes 断言驱动，A 组）→ moving_piston（B 组 + 协议 `--piston-anim`
  + 内建 C++/oracle 对拍）→ trapped_chest 验证（oracle 世界 BE + C 组）→ 事件调查（仅文档/交接）→
  回归（round2/functional/mob/C++ 对拍）。
- 交接 lead：
  - 无新增宿主接线必须项；**可选**：① `acceptor.cpp::tick_world` 把 mob/掉落物坐标加入
    `mc_redstone_set_entities`（否则 live 绊线只被玩家触发）；② 若希望 live 客户端滑动动画，
    需移动方块实体（BE）与 PistonMovingBlockEntity 渲染/碰撞（写域外，未做）。
  - 事件接入点见 §1.4（需 `abi.h`/Java/`acceptor`/`main` 配合；本轮未改、未伪造）。
  - `MCCHAJIAN_PISTON_ANIM=0` 可回退旧即时活塞时序；默认开启已过全部回归。
