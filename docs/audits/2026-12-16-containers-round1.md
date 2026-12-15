# 容器扩展第一轮：漏斗 hopper + 发射器/投掷器 dispenser/dropper · 2026-12-16

任务：task-190（容器扩展第一轮，用户点名"漏斗/发射器/酿造/附魔台/铁砧/切石机/锻造"）。
本轮范围：**A) hopper**（5 槽、8gt、上方容器/物品实体拉取、朝向前方容器推出、充能停止）；
**B) dispenser/dropper**（9 槽、红石触发 4gt、dropper 丢出/进容器、dispenser 放置方块/否则丢出、triggered 状态）；
**C) acceptor tick/通知接线**；**D) 无客户端 ctypes 探针**。
负责人：world2；未 commit/push。后续轮次（酿造台/附魔台/铁砧/切石机/锻造台等）未在本轮范围。

## 1. 交付文件与产物

| 文件 | 说明 | md5 |
| --- | --- | --- |
| `native/src/bridge/blockentity.h` | Kind 扩展 hopper/dispenser/dropper；Snapshot 增 `transfer_cooldown`/`triggered`；Edit 增 `transfer_cooldown`/`triggered`；`tick_containers`/`ContainerTickChange`；C API `mc_container_tick/set_slot/get_slot` | `23c19890774442c5df7299dac79a122b` |
| `native/src/bridge/blockentity.cpp` | BE kind/槽数/NBT、hopper/dispenser/dropper tick、物品实体/容器传输、红石邻居信号近似、方块状态读写、懒发现、C API | `56de9e1106b5c28a38f6a863fd19b6fe` |
| `native/src/net/acceptor.cpp` | `play_container_tick()`（tick_world 中 `play_furnace_tick()` 之后）：slots_changed → 比较器刷新；state_changed → 0x08；block_changed（发射器放置方块）→ 方块更新 + 红石通知 + 0x08 | `c70ea9b360f460ca396371b8e09399db` |
| `tools/server-bench/container_hopper_probe.py` | 无客户端 ctypes 探针（临时 fixture 副本；直接驱动 `mc_container_tick`） | `0583a27bac507487bd132c2b0ef2341d` |
| `docs/audits/2026-12-16-containers-round1.md` | 本审计 | — |

构建产物：
- `build/native/msvc-x64-rel/mcchajian_bridge.dll`：**2026-12-16 02:19:02**，15,344,640 B，md5 `179615fe4cb59f281da9286acb496559`
- `build/native/msvc-x64-rel/mcchajian_host.exe`：**02:16:33**（含 acceptor 接线；host 动态加载 bridge DLL）
- 构建命令：`powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900` → **EXIT 0**（`[build] 发布完成`，8 个产物）

未改动：`native/src/net/container_slots.*`、`container_transaction.*`、`native/src/world/furnace_rules.*`、`redstone.*`、`main.cpp`、`store.h/.cpp` 核心结构（store.cpp 已有 `apply_block`/`block_changed` 生命周期钩子，只需扩展 `kind_of_state`；`mc_be_load` 沿用通用 `Items` 计数）。

## 2. 实现摘要

### 2.1 Block entity / 持久化（`blockentity.*`）
- `Kind` 追加 `hopper`(6)/`dispenser`(7)/`dropper`(8)（既有枚举值不变）；`entity_id` = `minecraft:hopper|dispenser|dropper`；`kind_of_state` 动态 `mc_reg_find_block` 识别；`container_slots(kind)`：hopper=5、dispenser/dropper=9、furnace 族=3、chest/trapped=27。
- NBT：`Items` 列表读写完全复用既有 `encode_stack/decode_stack/update_entity`（槽位校验按 `slot_count`）；hopper 额外读写 `TransferCooldown`（int，兼容 short，clamp ≥0）；dispenser/dropper 兼容读写 `Triggered`（byte）；`Edit` 增加可选 `transfer_cooldown`/`triggered` 指针（既有点击/红石调用方默认 nullptr，行为不变）。
- 生命周期：普通 store 写路径（`commit`/`apply_silent`/compare_exchange→`apply_store_write`）已对 `kind_of_state` 变化调用 `apply_block` / `block_changed`（store.cpp:857/1307），所以放置 hopper/dispenser/dropper 自动建 BE、破坏自动移除；**未改 store 核心**。
- **懒发现**：`tick_containers` 首次看到某 (store,chunk) 时用 `mc_store_visit_chunks` + `mc_store_chunk_section_mask` + `mc_store_section_ptr` 扫已分配段一次，对 hopper/dispenser/dropper 调 `read()`；若无 NBT 实体（如旧存档/`apply_silent` 程序化放置）则 `block_changed(none,kind)` 建空 BE（等价"放置即新建"）。每个 chunk 只扫一次；新放置的容器经 `apply_block` 直接入 repository。
- 持久化复用既有 `capture_for_save/apply_chunk` + `mc_world_dirty_mark_chunk` 机制（与箱子/熔炉相同）；本轮探针未做"重启 host 后 NBT 往返"的独立验证（既有 `furnace_persistence_probe.py` 覆盖同一机制），见 §5。

### 2.2 漏斗 hopper（`tick_containers` 内）
- 冷却：`TransferCooldown` 每 tick 递减；`cooldown<=0` 且未充能且 facing 合法时执行一次传输；成功（push 或 pull 任一）→ `cooldown=8`，否则 `0`（vanilla + Paper `hopperCheck=1`：失败后下一 tick 可重试；无 `cooldownWhenFull` 的额外 8gt 惩罚）。
- 顺序按 vanilla `HopperBlockEntity.tryMoveItems`：**先 push 后 pull**（空漏斗只 pull；满漏斗仅当 push 成功后才 pull；满目标 push 失败不影响 pull）。任务原文"先拉后推"按 vanilla 语义落地为先推后拉，探针按 8gt 节拍验证（t1 拉入、t9 推出+拉入、t17、t25）。
- push：hoppers 槽按序找首个非空；目标 = `pos + facing`（`facing` 由方块状态解析：down/north/south/west/east/up）；目标方块为容器（chest/trapped_chest/hopper/dispenser/dropper；furnace 族只允许 input 槽 0）；按 `insert_one_stack` 合并同类（id+payload 相同且未满 max stack）或空槽；目标=自身时跳过。
- pull：优先取上方 `(x,y+1,z)` 容器（furnace 族只允许 output 槽 2；其余全部槽）；上方不是容器时取上方物品实体（itemdrop 侧车：`mc_itemdrop_active_slots` + `mc_itemdrop_view_at`，AABB 近似：x/z 在 hopper 方块内、y ∈ [hopper_y+0.9, hopper_y+2.0]）；物品实体堆叠 2+ 时拆 1：despawn 原实体、按剩余 count 原位重建并保留位置/速度/拾取延迟（不保留 age/NBT/flags，见 §5）。
- 充能：`neighbor_signal(pos)`（6 邻域）：红石块；红石线 `power>0`；拉杆/按钮/压力板/绊线钩/探测铁轨/避雷针 `powered=true`；红石火把 `lit=true`；中继器/比较器/观察者 `powered=true`；阳光传感器/标靶 `power>0`。充能时把 hopper 方块状态 `enabled` 镜像为 `false`（`compare_exchange` + dirty + 变更广播），不传输；解除后 `enabled=true` 并下一 tick 恢复（若 cooldown 已 0 立即拉取）。
- 变更输出：`ContainerTickChange{position,kind,revision,slot_count,slots,slots_changed,state_changed,block_state}`；提升/接受的源/目标容器也会各发一条 `slots_changed=true`，供 acceptor 刷新其相邻比较器。

### 2.3 发射器 / 投掷器 dispenser / dropper
- 红石触发：`powered = neighbor_signal(pos) || neighbor_signal(pos.above())`（对应 vanilla `DispenserBlock.neighborChanged` 的 `hasNeighborSignal(pos) || hasNeighborSignal(pos.above())`，含上方准连接近似）。
  - **上升沿**（`powered && !powered_prev`）：`triggered` 方块状态镜像为 `true`（`compare_exchange` + dirty）；`action_delay=4`；本充能周期 `action_fired=false`。
  - 充能保持期间每 tick 递减 delay；到 0 且尚未发射 → 发射一次并置 `action_fired=true`；**持续充能不会重复发射**。
  - **下降沿**：`triggered=false`，清 delay/fired；再次充能重新触发（探针覆盖两轮循环）。
  - 无电源且已有 `triggered=true` 时也会复位（加载/异常状态容错）。
- 发射物品选择：取**首个非空槽**（vanilla 为随机非空槽；本轮确定性取首槽，探针可复现，偏差见 §5）。
- **dropper**：先看朝向前方 `(pos+facing)` 是否为容器：是则向目标容器插入 1 个（furnace 目标只允许 input 槽 0）；插入失败或前方非容器 → 以 `mc_itemdrop_spawn(store, 目标中心, item_id, 1)` 丢出 1 个（`item_id` 由 `furnace_item_id_by_name` 查网络物品 id；速度朝 facing 约 0.25 格/tick + 轻微上抛）。物品消耗：成功插入或成功 spawn 才减 1。
- **dispenser**：物品名 → 方块映射：先按同名（`minecraft:<name>` 去前缀查 `mc_reg_find_block`），少量特殊映射 `redstone→redstone_wire`、`wheat_seeds→wheat`、`carrot→carrots`、`potato→potatoes`、`beetroot_seeds→beetroots`、`string→tripwire`；若映射到方块且目标格为空气或 `mc_reg_gen_state_replaceable(target)`（空气/草/花/雪层/水/火等可替换）→ **延迟放置**该方块默认态；否则（非方块物品 / 目标不可替换 / 越界）→ 同 dropper 丢出 1 个。放置块经**释放 repository 锁后**的 `mc::store_detail::write_now` 走真实 store 写路径（若落点是容器会正确触发 `apply_block` 建 BE），并输出 `block_changed` 变更。
- 变更输出：BE 槽位变化 `slots_changed`；`triggered` 状态变化 `state_changed`（block_state=新状态）；放置方块单独一条 `block_changed`（`block_position`/`block_old_state`/`block_new_state`）。

### 2.4 acceptor tick 接线（`acceptor.cpp`）
- 新增 `play_container_tick()`，在 `Acceptor::tick_world` 中 `play_furnace_tick()` 之后调用（tick 线程；无变更时 `tick_containers` 返回 0，零成本）。
- 对每条变更：
  - `slots_changed` → `mc_redstone_notify_container_change(pos)`（相邻比较器刷新模拟输出；漏斗/发射器内容变化可驱动比较器读取——`kind_of_state` 已含新 Kind，比较器 `containers::read` 自动支持 5/9 槽）；
  - `state_changed` → `broadcast_play_block_update(pos, block_state)`（0x08；hopper enabled / dispenser·dropper triggered）；
  - `block_changed`（发射器放置方块）→ `mc_world_updates_notify` + `mc_redstone_on_world_change` + `broadcast_play_block_update`（0x08 + 方块更新引擎 + 红石观察者/QC）。
- 未改红石/活塞逻辑；未改 `main.cpp`。

### 2.5 C API（`blockentity.h`）
```c
int mc_container_tick(struct mc_chunk_store* store);          // 推进一 tick；返回变更条数
int mc_container_set_slot(struct mc_chunk_store* store, int x, int y, int z, int slot,
                          const char* item, int count);       // 0 成功；count=0 清空
int mc_container_get_slot(struct mc_chunk_store* store, int x, int y, int z, int slot,
                          char* item_out, int item_cap, int* count_out);
```
- `set_slot` 通过 `containers::read` + `commit`（CAS revision；stale 重试一次）；BE 不存在时先 `block_changed(none,kind)` 建空 BE；返回 0/负值。
- `get_slot` 读 `containers::read`；空槽写 count=0/id 空串；cap 不足返回 -2（id 截断 NUL 结尾）。
- 用途：acceptor 每 tick 调 `tick_containers`（非 C API 直调，带完整变更信息）；无客户端探针用上述 C API 驱动。

## 3. 探针与实测

命令（worktree 根，构建后）：
```powershell
python tools/server-bench/container_hopper_probe.py
```
探针在临时 fixture 副本的 chunk (0,0) 高空 (y 240..262) 搭场景（`mc_store_set+commit` 真实写路径建 BE；不写 fixture；不启动 host/JVM/客户端），直接 `mc_container_tick` 逐 tick 驱动，槽位读写走 `mc_container_set/get_slot`，掉落物用 `mc_itemdrop_active_slots/view_at` 断言。

实测输出（2026-12-16 02:19，DLL `179615fe…`）：
```text
[container-probe] init.symbols                           PASS  hopper=457 dispenser=358 dropper=365 item_ids stone=1 pickaxe=938 diamond=898
[container-probe] helper.slot_roundtrip                  PASS  slot0=minecraft:stonex3 bad_slot_rc=-1 air_rc=-1
[container-probe] chain.t1_pull_one                      PASS  upper/hopper/lower=(2, 1, 0) changes=2
[container-probe] chain.t8_cooldown_holds                PASS  upper/hopper/lower=(2, 1, 0)
[container-probe] chain.t9_push_and_pull                 PASS  upper/hopper/lower=(1, 1, 1)
[container-probe] chain.t17_second_item_lands            PASS  upper/hopper/lower=(0, 1, 2)
[container-probe] chain.t25_all_delivered                PASS  upper/hopper/lower=(0, 0, 3)
[container-probe] hopper.idle_noop                       PASS  changes=0
[container-probe] hopper.full_dest_blocks_push           PASS  dest_full=True hopper=1 upper=0
[container-probe] hopper.unstackable_no_merge            PASS  dest[0]=1 dest[1]=1 hopper=0
[container-probe] hopper.stack_to_64_then_next_slot      PASS  dest[0]=64 dest[1]=1 hopper=0
[container-probe] hopper.pull_above_push_side            PASS  t1 hopper/side=(1, 0) t9 hopper/side=(0, 1)
[container-probe] hopper.powered_stops_enabled_false     PASS  minecraft:hopper[enabled=false,facing=down]
[container-probe] hopper.unpowered_resumes               PASS  minecraft:hopper[enabled=true,facing=down]
[container-probe] hopper.pulls_item_entity_split         PASS  t1 hopper=1 items=[(1, 10.5, 251.2, 6.5)] t9 hopper=2 items=0
[container-probe] dropper.4gt_delay_and_drop             PASS  t3=(1, 0, True) t4 slot=0 items=1 id/count/pos_ok=True/True triggered=True
[container-probe] dropper.triggered_resets_unpowered     PASS  minecraft:dropper[facing=east,triggered=false]
[container-probe] dropper.inserts_into_facing_chest      PASS  t4=(1, 1) held14=(1, 1) second_cycle=(0, 2)
[container-probe] dispenser.clean_start_no_items         PASS  items=0
[container-probe] dispenser.places_block_after_4gt       PASS  t3=(2, True, True) t4 placed=True
[container-probe] dispenser.single_trigger_per_power_cycle PASS  held: target_stone=True slot=0 items=0
[container-probe] dispenser.triggered_resets_unpowered   PASS  minecraft:dispenser[facing=east,triggered=false]
[container-probe] dispenser.drop_fallback_when_target_occupied PASS  target_stone=True slot=0 items=[(1, 1, 5.5, 251.0, 13.5)]
[container-probe] dispenser.drops_non_block_item         PASS  target_air=True slot=0 items=[(898, 9.5, 250.5, 13.5)]
[container-probe] RESULT PASS (24/24 checks passed)
```
覆盖点：
- 链路 `chest→hopper→chest`：t1 拉 1（upper 2/hopper 1/lower 0）、t8 冷却保持、t9 推 1 拉 1（1/1/1）、t17（0/1/2）、t25 全交付（0/0/3）→ 8gt 节拍与 push-then-pull；
- 空转 0 变更；满目标不 push（27×64 全满保持，hopper 持 1）；不可堆叠（钻石镐不合并，进空槽）；堆叠（63+1→64 再进下一槽）；上方拉+侧推；充能停止（`enabled=false`）与恢复；
- 物品实体拉取（2 个拆分：t1 拿 1 剩 1 原位；t9 拿完）；
- dropper：4gt 延迟（t3 未发、t4 发出）、掉落物 id/count/位置（目标格中心 (5.5,250.5,10.5)）、triggered 上升/下降沿、进前方箱子、持续充能仅一次、断电再充能二次触发；
- dispenser：4gt 延迟放置方块（目标格 `stone`）、持续充能仅一次、断电触发状态复位、目标被占 → 丢出回退（itemdrop 碰撞把实体抬到目标石头上方 y≈251.0，x/z 居中）、非方块物品（钻石）丢出；
- 槽位 helper 往返与非法参数（slot=27、air 上 set → -1）。

## 4. 回归结果（最终 DLL 02:19:02 / host 02:16:33）

| 门禁 | 结果 |
| --- | --- |
| `scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900` | **EXIT 0**（发布 8 产物；0 error） |
| `tools/server-bench/container_hopper_probe.py` | **24/24 PASS**（0 fail） |
| `tools/server-bench/redstone_round2_probe.py --dll … --region fixture` | **50/50 PASS，0 FAIL** |
| `tools/server-bench/redstone_round3_probe.py --dll … --region fixture --trapped-region build/redstone-oracle/run-round3/oracle-world/region` | **48/48 PASS，0 FAIL**（`piston_anim=on`；含 C1–C3 trapped_chest comparator oracle；不带 `--trapped-region` 时 44/44） |
| `functional_probe.py --mode op --seconds 24`（out `build/func-r2-op2`） | **41/41 true，failed=[]，pass=True**，placed/broken=true，host_exit=0 |
| `mob_probe.py --out build/mob-probe-r1`（结果 `build/mob-probe-r1/mob_probe.json`） | **13/13 true，failed=[]，pass=True**，host_exit=0 |
| `furnace_probe.py` / `furnace_persistence_probe.py` / `container_cursor_probe.py` | 未跑（本轮改动未触及 furnace/cursor 路径；`functional_probe` 覆盖 chest/crafting/furnace GUI 打开/点击；见 §5） |

说明：functional op / mob probe 中场景不含 hopper/dispenser/dropper，因此 `play_container_tick` 走"无变更零成本"路径，验证了接线不破坏既有 host tick/网络；**未做真机客户端 hopper/dispenser 交互/网络 0x08 抓包**（见 §5）。

## 5. 未覆盖 / 诚实边界

1. **GUI 未接线（本轮最大缺口）**：hopper（vanilla 5 槽 GUI）与 dispenser/dropper（vanilla 3×3 9 槽 GUI）**没有**接入 `container_window`/`container_slots` 点击事务；玩家右键不会打开容器窗口，不能直接放入/取出物品。物品进入途径：漏斗/投掷器自动传输、BE NBT 存档、或 C API/命令写入。既有 chest/crafting/furnace GUI 与 `container_slots`/`container_transaction` 未改（functional op PASS）。后续轮次需加 `MenuType.HOPPER=16`/`GENERIC_3x3=6` 窗口、45/50 槽序列与点击映射。
2. **dispenser 行为为任务约定的简化**：vanilla 1.21.11 dispenser 默认对普通方块物品是**丢出**（仅注册特殊行为：桶/打火石/骨粉/TNT/刷怪蛋/矿车/船/潜影盒/装备/弹射物等）；本实现按 task 要求"可放置方块则放置，否则丢出"：任意同名方块物品放入可替换朝向格（默认态），否则丢出；**未实现**特殊行为（桶倒流体、打火石点火、骨粉催熟、TNT 点燃、刷怪蛋、弹射物、装备穿戴、矿车/船放置、潜影盒放置、剪刀/蜂蜜瓶等）——这些一律按普通物品丢出。发射器选槽取首个非空（vanilla 随机非空槽）。
3. **容器槽位过滤简化**：hopper 从上方容器拉取：furnace 族只取 output 槽 2，其余容器全部槽；hopper 向朝向容器推出：furnace 族只进 input 槽 0（vanilla 侧面应进 fuel 槽 1，本轮未做）；dropper 向朝向容器插入同理。无 double chest 合并/分半逻辑（两个 chest 各自独立 BE）；无 `WorldlyContainer` 面规则。
4. **物品堆叠上限为名称启发式**：无生成 max_stack 表；`item_max_stack_by_name` 按名称家族近似（工具/武器/盔甲/船/矿车/床/药水/书/带内容桶=1；蛋/雪球/末影珍珠/蜂蜜瓶/旗帜/告示牌/空桶/盔甲架=16；其余 64）。`minecraft:diamond_pickaxe`=1、`stone`=64、`egg`=16 已探针覆盖；其它冷门物品可能偏差。
5. **物品实体拆分近似**：hopper 从物品实体堆叠拆 1 时使用 despawn + 原位 spawn(剩余 count) + 恢复速度/拾取延迟；不保留 age、NBT payload、flags、thrower；AABB 为近似（x/z 在方块内、y∈[+0.9,+2.0]），不做实体边界盒交集；不吸收容器实体的物品（无 entity container）。
6. **红石充能近似**：hopper/dropper 用直接 6 邻域（dispenser 另加 `pos.above()` 的 6 邻域模拟 QC）状态解码；未做红石线朝向/中继器方向性/比较器侧向的精确信号传播（相邻任意 powered 中继器/比较器/观察者即视为有信号）；无强充能方块传导、无 quasi-connectivity 全规则；`enabled`/`triggered` 方块状态由本模块 tick 维护（若外部/红石规则同时改写同属性，以 compare_exchange 结果为准）。
7. **持久化验证**：NBT 字段（Items/TransferCooldown/Triggered）读写与 dirty/save 走既有 `capture_for_save/apply_chunk`；`mc_container_tick` 变更会标脏 chunk。探针未做 host 重启后的 NBT 往返断言（既有 `furnace_persistence_probe.py` 验证同一保存机制；本轮未跑）。
8. **懒发现边界**：每个 (store,chunk) 首次 tick 扫一次段；已扫过的 chunk 中若用 `apply_silent`（绕过 `apply_block`）新增容器，不会被 tick 发现（正常 `mc_store_set+commit` / 网络放置 / `apply_block` 会立即入 repository）；发现时对无 NBT 实体建空 BE（`changed=true`，存档会写出空 `Items` 实体）。首次 tick 需扫描全部已装载 chunk 的已分配段（一次性成本；functional/mob 24s 门禁无异常，但未单独量化大世界首 tick 扫描耗时）。
9. **未验证项**：无真机客户端网络会话（hopper enabled / dispenser triggered 的 0x08 广播、掉落物 Add Entity 可见性、漏斗/发射器无 GUI 的交互）；未做比较器读取 hopper/dispenser 模拟输出的端到端探针（代码路径 `kind_of_state`+`containers::read` 已支持 5/9 槽、`slots_changed` 已发 `mc_redstone_notify_container_change`，但未实测比较器信号）；未做 hopper 互相传输/循环、朝上漏斗对单箱（push+pull 原地循环）场景；未做区块未装载/跨区块边界、破坏容器时掉落内容物（`removed` 快照由既有 store 路径处理，本轮未新增掉落策略；hopper/dispenser/dropper 破坏掉落未测）；未做 hopper 矿车/漏斗矿车。
10. **性能**：`tick_containers` 每 tick 遍历 repository 全部条目（非 hopper/dispenser/dropper 仅两次 Kind 比较）；无独立基准；functional/mob/redstone 回归无回退。若后续大世界容器多，可维护独立 tickable 位置表优化。

## 6. 复现命令
```powershell
# 构建
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
# 新探针
python tools/server-bench/container_hopper_probe.py
# 回归
python tools/server-bench/redstone_round2_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll --region J:/MC-chajian/fixtures/world-20261209/region
python tools/server-bench/redstone_round3_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll --region J:/MC-chajian/fixtures/world-20261209/region --trapped-region build/redstone-oracle/run-round3/oracle-world/region
python -B tools/server-bench/functional_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/func-r2-op2 --mode op --seconds 24
python -B tools/server-bench/mob_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/mob-probe-r1
```
