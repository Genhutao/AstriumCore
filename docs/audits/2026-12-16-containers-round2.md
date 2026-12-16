# 容器扩展第二轮：hopper/dispenser GUI 窗口 + 酿造台（brewing stand） · 2026-12-16

任务：task-193（容器第二轮，接续 world2 的 task-190 / commit a04f0c1）。
本轮范围：**A) hopper / dispenser·dropper 真实容器 GUI**（右键开窗、槽位映射、pickup/quick_move/swap、
关闭/断开落盘、防复制、与 tick 协同）；**B) 酿造台 BE+tick+配方+NBT 持久化+破坏掉落**；
**C) 无客户端 ctypes + 协议 bot 混合探针**；**D) 回归与诚实边界**。
负责人：containers2（task-193 owner 仍登记 world2，无法 claim，由 lead 改派；未 commit/push）。

## 1. 交付文件与产物

| 文件 | 说明 | md5 |
| --- | --- | --- |
| `native/src/bridge/blockentity.h` | `Kind::brewing_stand`；Snapshot 增 `brew_time`/`brew_fuel`；Edit 增 `brew_time`/`brew_fuel`；C API `mc_container_set_slot_nbt`/`mc_container_get_slot_nbt`/`mc_brewing_state`/`mc_brewing_potion` | `fc133e5db0d3440334605118e24e1e6e` |
| `native/src/bridge/blockentity.cpp` | brewing kind/3 槽/NBT（BrewTime short + Fuel byte）/tick/配方调用/发现；`apply_edits_locked` 支持 brew 计时；C API 实现 | `45af429c87126d7fcddf59df4dbcba57` |
| `native/src/world/brewing_rules.h`（新） | 酿造常量（3 槽、20gt/次、20 次/烈焰粉）+ 配方/载荷 C 规则接口 | `b2b57abb2f48dc1936a742040cd03801` |
| `native/src/world/brewing_rules.cpp`（新） | 药水配方表（water→awkward/…、awkward→效果、红石/萤石/发酵蛛眼/火药/龙息）、`potion_contents` 磁盘 NBT 载荷解析/构造 | `2b1f90be1c5ce088e1019f2a150e4866` |
| `native/src/net/container_slots.h` | 保留并整理前一位 agent 残留：`MenuKind::hopper, dispenser`（恢复 LF 行尾；仅 3 行 diff） | `c08fcf131ad52a2bd21f374258f07e20` |
| `native/src/net/container_slots.cpp` | `valid_top_count` 5/9；`quick_move` hopper/dispenser 容器↔玩家互移（同 chest 规则）；8 行 | `084bcb6cbd372fd320407d1e3709639d` |
| `native/src/net/acceptor.cpp` | hopper（MenuType 16，5+36=41 槽）/ dispenser·dropper（MenuType 6，9+36=45 槽）开窗、槽映射、点击事务、关窗、tick→GUI 重同步；managed 破块内容物掉落直解析 item id；非 managed 破块内容物掉落 | `66b1df442b41b5bbc730ba8d49558db2` |
| `tools/server-bench/container_round2_probe.py`（新） | 混合探针：ctypes（酿造 23 项）+ 协议 bot（hoppers/dispenser GUI 25 项），共 48 项 | `40e92b0de42a90828fb9d7f9f93a4108` |
| `docs/audits/2026-12-16-containers-round2.md` | 本审计 | — |

构建产物（本轮最后一次构建 13:20:55 开始，`[build] 发布完成`，**EXIT 0**）：
- `build/native/msvc-x64-rel/mcchajian_bridge.dll`：**2026-12-16 13:21:03**，15,428,096 B，md5 `0dcf21d59ecee5e45130c6eed64b434b`
- `build/native/msvc-x64-rel/mcchajian_host.exe`：**2026-12-16 13:16:39**，5,066,752 B，md5 `64fb43fd2edb43b89e8970fd2c2fd307`
- 构建命令：`powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900`
- 说明：全局构建锁串行；本轮构建期间 `store.cpp`/`chunk_packet.cpp`/`worldgen.*`/`worldplay.cpp` 由 lead/worldgen 修改，**本轮未回退、未触碰**；`blockentity.cpp` 在 13:12:23 后未再改动，`acceptor.cpp` 13:13:12 后未再改动（最终 DLL 13:21:03 已含全部改动）。lead 最终再构建后哈希会变，届时需重跑 `container_round2_probe.py`（尤其 48/48 与回归）。

未改动：`java/rt/**`、`tools/codegen/**`、`worldplay/worldgen/store/redstone/mobs`、`native/src/world/furnace_rules.*`、`furnace_data.*`、`itemdrop.*`。

## 2. 实现摘要

### 2.1 hopper / dispenser·dropper GUI（`acceptor.cpp` + `container_slots.*`）

- **开窗**：`handle_play_block_interaction` 的 `container_other` 分支按方块真实名分流：
  `hopper` → `open_menu_window(..., kOpenWindowHopper)`；`dispenser`/`dropper` → `open_menu_window(..., kOpenWindowDispenser)`；
  其余容器（桶/酿造台/附魔台等）仍只消费右键（GUI 未实现，诚实记录）。
- **菜单/槽序**：
  | 方块 | MenuType id | 标题语言键 | 容器槽 | 窗口总槽 | 玩家槽映射 |
  | --- | --- | --- | --- | --- | --- |
  | hopper | 16 | `container.hopper` | 5（0..4） | 41（5+27+9） | 5..31 主背包（本地 9..35），32..40 快捷栏（本地 0..8） |
  | dispenser | 6（generic_3x3） | `container.dispenser` | 9（0..8，3×3） | 45（9+27+9） | 9..35 主背包，36..44 快捷栏 |
  | dropper | 6（generic_3x3） | `container.dropper` | 9 | 45 | 同上 |
  MenuType 注册 id 来源与 `play_state.h` 注释同源（反编译 `MenuType.java` 注册顺序：`generic_3x3=6`、`hopper=16`）。
- **数据源**：`open_menu_window` 读真实 BE 快照（`mc::containers::read`）；BE 不存在（旧存档/`apply_silent` 绕过 `apply_block`）时先
  `block_changed(none, kind)` 补建空 BE 再读（与 `mc_container_set_slot` 同口径）。`encode_stored_window` 的 `MenuKind`
  改为优先按 `storage.kind` 判定（hopper→hopper、dispenser/dropper→dispenser、furnace 族→furnace、crafting→crafting、其余按 27 槽→chest），
  同时保留 5/9 槽兜底。
- **点击事务**：复用既有 chest/furnace 的 stored-window 事务：
  `append_stored_window`（0x12 全量内容）→ 客户端 0x11 Container Click → `sync_stored_window` →
  `apply_menu_click`（`container_transaction::prepare_click` + Java `containerClick` 原子提交）→
  `mc::containers::commit` 写回 BE（CAS revision，stale 拒绝）→ `mc_redstone_queue_container_change`。
  `sync_stored_window` 的 `committed` 白名单加入 `kOpenWindowHopper`/`kOpenWindowDispenser`。
  `container_slots.cpp` 新增：`valid_top_count` hopper=5 / dispenser=9；`quick_move` hopper/dispenser 容器↔玩家背包互移
  （同 chest：容器槽 quick_move → 玩家热栏→主背包逆序；玩家槽 → 容器 0..top_count）。
  `MenuKind` 决定 `menu_size`（5+36=41 / 9+36=45）与 `menu_address`（top 槽 0..N-1 直接映射 BE 槽；玩家槽 column→本地槽）。
- **关闭/断开**：`handle_play_container_close` 清跟踪（hopper/dispenser 无容器音效，不发 chest 音效）；每击已同步 commit 回 BE，
  关闭/重开/断线不丢槽位改动（探针覆盖 close→reopen 与 host 重启）。
- **tick 协同**：
  - **GUI → tick**：点击提交即写 BE；`tick_containers` 下一拍读同一 BE。
  - **tick → GUI**：连接线程循环每 ≤200ms 对 `stored_window_kind != none` 调 `sync_stored_window(runtime, nullptr)`，
    `block_generation != stored_window_revision` 时读 BE 并重发 0x12（stateId 递增）；探针验证：hopper 受电（`enabled=false`）时开空窗口，
    解除受电后窗口内看到 tick 拉入的物品；GUI 把该物品移到槽 2 后，后续拉取按同物品合并继续写入槽 2（count 增长）。
  - 未改 `play_container_tick` 既有 `slots_changed→比较器 / state_changed→0x08 / block_changed→方块更新` 逻辑。
- **防复制**：所有槽位变更走 `container_slots`/`container_transaction` 单一事务并 CAS 写回；服务端权威 `menu_cursor` 不来自客户端；
  无客户端预测直写路径。探针覆盖 pickup→place、quick_move、swap 的权威内容回包。

### 2.2 酿造台（`blockentity.*` + `world/brewing_rules.*`）

- **BE 模型（按任务约定 3 槽）**：`Kind::brewing_stand`（枚举追加在末尾，既有值不变），`entity_id="minecraft:brewing_stand"`，
  `container_slots=3`：**槽 0 = bottle（药水）**、**槽 1 = ingredient（原料）**、**槽 2 = fuel（烈焰粉）**。
  NBT：`BrewTime`（short，写；读兼容 short/int）、`Fuel`（byte，写；读兼容 byte/int），均 clamp ≥0；
  `Items` 复用既有 `encode_stack/decode_stack/update_entity`（含组件载荷逐字节校验/保留）。
- **tick（`tick_containers` 内，acceptor `play_container_tick` 与 `mc_container_tick` 同一路径驱动）**：
  1. **烈焰粉充能**：`brew_fuel <= 0` 且槽 2 有 `minecraft:blaze_powder` → 消耗 1 个、`Fuel=20`（vanilla 式无条件补满）。
  2. **开始**：`brew_time==0 && 配方有效 && brew_fuel>0` → `--brew_fuel; brew_time=20`（`BREWING_TICKS_PER_BREW`；见边界）。
  3. **计时/完成**：`brew_time>0` 每 tick 递减；到 0 时若配方仍有效 → 转换槽 0（item id + `potion_contents` 载荷）、消耗 1 个原料；
     若中途原料/瓶子被取走（配方失效）→ `brew_time=0` 取消（vanilla 同语义）。
  4. 计时变化/槽位变化经 `apply_edits_locked` → `update_entity` 写 BE NBT 并标脏 chunk；发出 `ContainerTickChange`
     （`slots_changed` 时 acceptor 通知相邻比较器；`play_container_tick` 无额外项，因无酿造 GUI）。
- **配方（`brewing_rules.cpp`，按 1.21.11 真实 potion 名）**：
  - 瓶型：`minecraft:potion` / `splash_potion` / `lingering_potion`（转换配方保留瓶型，火药 `potion→splash_potion`、龙息 `splash→lingering`）。
  - `water` → `nether_wart`=awkward、`redstone`=mundane、`glowstone_dust`=thick、`fermented_spider_eye`=weakness、`gunpowder`=splash water。
  - `awkward` + 原料 → `sugar`=swiftness、`rabbit_foot`=leaping、`glistering_melon_slice`=healing、`spider_eye`=poison、
    `pufferfish`=water_breathing、`magma_cream`=fire_resistance、`golden_carrot`=night_vision、`blaze_powder`=strength、
    `ghast_tear`=regeneration、`turtle_helmet`=turtle_master、`phantom_membrane`=slow_falling、`fermented_spider_eye`=weakness。
  - 红石 → `long_`（night_vision/invisibility/leaping/fire_resistance/swiftness/slowness/turtle_master/water_breathing/poison/regeneration/strength/weakness/slow_falling）；
  - 萤石 → `strong_`（healing/harming/poison/regeneration/strength/swiftness/leaping/slowness/turtle_master）；
  - 发酵蛛眼腐化：night_vision↔invisibility、leaping→slowness、swiftness→slowness、healing↔harming、poison→harming，
    以及 `long_night_vision↔long_invisibility`、`long_swiftness/long_leaping→long_slowness`、`long_poison→harming`、`strong_healing/strong_poison→strong_harming`、`strong_harming→strong_healing`；
  - 无效组合（water+sugar、awkward+redstone 等）不开始酿造（探针覆盖）。
- **药水载荷**：块实体 `Items` 里的磁盘 NBT：`{components:{"minecraft:potion_contents":{potion:"minecraft:<state>"}}}`（1.20.5+ 组件格式）；
  空载荷的 potion 视为 `minecraft:water`（vanilla 默认）；`brewing_potion_from_payload` 只解析 `potion` 字段，其它组件不参与配方。
- **C API（`blockentity.h`）**：
  - `mc_container_set_slot_nbt(store,x,y,z,slot,item,count,payload,payload_len)` / `mc_container_get_slot_nbt(...)`：
    带磁盘 NBT 载荷的槽位读写（`mc_container_set_slot` 既有签名/行为不变）；payload 由 `commit` 内 `encode_stack` 校验。
  - `mc_brewing_state(store,x,y,z,&brew_time,&fuel)`、`mc_brewing_potion(store,x,y,z,slot,out,cap)`：探针读取辅助。
- **懒发现**：`discover_visitor`/`tick_containers` 的 `todo` 选择加入 `brewing_kind`（与 hopper/dispenser 同口径，旧存档/程序化放置补齐空 BE）。

### 2.3 破坏掉落（容器内容物）

- **managed 破块路径**（host 有 JVM/插件时实际生效，`managed_break_enabled=true`，`apply_managed_break`）：
  原实现用 `encode_stored_window` 求 item id 并遇组件载荷直接 `return false` → 含药水的容器破坏会被整次拒绝。
  本轮改为**直接从 `Snapshot` 解析**：`furnace_item_id_by_name(stack.id)`（与网络 item registry id 同表；hopper=727、stone=1 已验证）；
  内容物按 `MC_ITEMDROP_MAX_STACK` 拆分进 `mc_itemdrop_batch`；方块本体 item 仍按 `inventory_network_item_id_of_state`。
  `decision==2`（掉落）时方块本体 + 各内容物同一批 `reserve/publish`；取消/无掉落（decision 0/1）语义不变。
  组件载荷（药水 `potion_contents`）**不随掉落物实体/拾取往返**：按原型 item id 掉落（`potion` 无组件 = water），并记录一条
  `managed break: ... stripped` 日志（诚实边界，见 §5）。
- **非 managed 破块路径**（bridge 无 JVM 事件通道 / `managed_break_enabled=false`）：破块完成路径在写 air 前读容器快照，
  survival 时把内容物 item id 作为 `PendingContainerDrop` 交给破块掉落确认（`break_drop` 观察记录）——确认未取消后
  `queue_container_drops` 入队 itemdrop；插件取消回滚则不发放（不复制）；无事件通道立即路径同样入队。creative 一律不掉落（沿袭既有口径）。

## 3. 探针与实测

新探针：`tools/server-bench/container_round2_probe.py`（临时 fixture 副本；Part A ctypes 不启动 host/JVM；Part B 协议 bot 启
`mcchajian_host.exe`，host1→host2 重启验证持久化；`--out` 默认 `build/container-round2-probe`，`--seconds` 默认 10）。

独立复跑命令（lead 要求）：
```powershell
python -B tools/server-bench/container_round2_probe.py --out build/container-round2-final --seconds 30
```
实测输出（DLL `0dcf21d5…` 13:21:03 / host `64fb43fd…` 13:16:39）：**RESULT PASS (48/48 checks passed)**。

### 3.1 ctypes 部分（23 项，无 host/JVM）

`mc_store_load_region` 载入 fixture 临时副本 → 高空 (y=250) 通过真实 `mc_store_set+commit` 放 `brewing_stand`/`hopper` 建 BE →
`mc_container_tick` 逐 tick、`mc_container_set_slot_nbt/get_slot_nbt` 读写药水载荷、`mc_brewing_state/potion` 断言；
`mc_world_save_all` → `mc_store_destroy` → 重新 `mc_store_create+load_region` 验证 NBT 往返。

```text
[container-r2] brewing.be_created                         PASS  state_rc=0 brew=0 fuel=0
[container-r2] brewing.empty_slots                        PASS  slot0=x0
[container-r2] brewing.fuel_topup_and_start               PASS  brew=20 fuel=19 fuel_slot=0
[container-r2] brewing.timer_holds_at_1gt                 PASS  brew=1 potion=minecraft:water
[container-r2] brewing.water_to_awkward                   PASS  potion=minecraft:awkward ingredient=0 state=(0,19)
[container-r2] brewing.awkward_effects                    PASS  glistering_melon_slice->minecraft:healing ghast_tear->minecraft:regeneration blaze_powder->minecraft:strength sugar->minecraft:swiftness spider_eye->minecraft:poison
[container-r2] brewing.redstone_long                      PASS  minecraft:long_swiftness
[container-r2] brewing.glowstone_strong                   PASS  minecraft:strong_healing
[container-r2] brewing.fermented_healing_to_harming       PASS  minecraft:harming
[container-r2] brewing.fermented_night_to_invis           PASS  minecraft:invisibility
[container-r2] brewing.gunpowder_to_splash                PASS  item=minecraft:splash_potion potion=minecraft:swiftness
[container-r2] brewing.dragon_breath_to_lingering         PASS  item=minecraft:lingering_potion potion=minecraft:swiftness
[container-r2] brewing.water_variants                     PASS  redstone->minecraft:mundane glowstone_dust->minecraft:thick fermented_spider_eye->minecraft:weakness
[container-r2] brewing.invalid_recipe_no_brew             PASS  brew=0 fuel=0 potion=minecraft:water ingredient=1
[container-r2] brewing.awkward_redstone_invalid           PASS  brew=0 potion=minecraft:awkward
[container-r2] brewing.fuel_exhaustion                    PASS  20_brews_ok=True fuel_after=0 stalled=(0,0)
[container-r2] brewing.blaze_powder_recharge             PASS  brew=20 fuel=19
[container-r2] brewing.cancel_mid_brew                    PASS  start=20 after_remove=0 potion=minecraft:water
[container-r2] brewing.save_before_reload                 PASS  brew=20 fuel=19 save_rc=0
[container-r2] brewing.benbt_reload_state                 PASS  state=(20,19) slot0=minecraft:potionx1 slot1=minecraft:nether_wartx1
[container-r2] brewing.resume_after_reload                PASS  t+19 brew=1 potion=minecraft:water -> final=minecraft:awkward state=(0,19)
[container-r2] hopper.slot_persisted_reload               PASS  slot0=minecraft:stonex3
[container-r2] brewing.break_removes_be                   PASS  brewing_state_after_air_rc=-1
```
覆盖：BE 创建/空槽；烈焰粉充能（1 粉 → 20 次，fuel 19 + brewTime 20 起步）；20gt 计时（t+19 仍 water，t+20 变 awkward）；
water→awkward；awkward→healing/regeneration/strength/swiftness/poison；红石/萤石/发酵蛛眼两例/火药/龙息；
water 变体（mundane/thick/weakness）；无效配方不启动（water+sugar、awkward+redstone）；20 次耗尽 → 无粉停摆 → 补粉重充；
原料中途取走取消；**NBT 持久化**（保存时 brew=20/fuel=19/water+nether_wart → 重载后 state 与 payload 保持 → 续 tick 完成 awkward）；
hopper 槽位 NBT 往返（stone x3）；air 写入后 BE 移除（`mc_brewing_state`=-1）。

### 3.2 协议 bot 部分（25 项，host1→host2）

临时世界副本 + op `ProbeA`；`start_host` 独立日志 `host1.log`/`host2.log`。场景：
(0,-59,0) hopper（创造放置）；`/setblock` 在其上方 (0,-58,0) 放 chest、旁边 (1,-59,0) 放 redstone_block 给 hopper 受电；
`/setblock 2 -59 0 dispenser`、`/setblock 4 -59 0 dropper`、`/setblock 3 -59 0 brewing_stand`。

```text
[container-r2] hopper.placed                              PASS  state=11111
[container-r2] hopper.open_window_type16                  PASS  type=16 title='...container.hopper...'
[container-r2] hopper.window_slots_41                     PASS  count=41 hotbar0_slot32=(1, 64) hoppers0-4=[(0,0)x5]
[container-r2] hopper.click_pickup_player_slot            PASS  after_pickup hotbar0=(0, 0)
[container-r2] hopper.click_place_slot0                   PASS  hopper_slot0=(1, 64)
[container-r2] hopper.quick_move_to_player                PASS  hopper_slot0=(0, 0) player_slots=[40]
[container-r2] hopper.place_slot2_mapping                 PASS  hopper_slot2=(1, 64)
[container-r2] hopper.swap_slot2_with_hotbar0             PASS  hotbar0=(1, 64) hopper_slot2=(0, 0)
[container-r2] hopper.swap_empty_slot0_with_hotbar0       PASS  hopper_slot0=(1, 64) hotbar0=(0, 0)
[container-r2] hopper.close_reopen_persists               PASS  type=16 slot0=(1, 64)
[container-r2] hopper.emptied_via_gui                     PASS  slot0=(0, 0) hotbar0=(1, 64)
[container-r2] hopper.chest_above_supplied_powered        PASS  chest_type=2 chest_slot0=(1, 6) (hopper powered -> no pull yet)
[container-r2] hopper.tick_pull_visible_in_gui            PASS  empty_at_open=True window_slot0=(1, 1)
[container-r2] hopper.gui_edit_then_tick_continues        PASS  moved_to_slot2=(1, 1) tick_merged_into_slot2=(1, 2)
[container-r2] host1.exit_zero                            PASS  rc=0
[container-r2] hopper.restart_persists                    PASS  type=16 slot0=(0, 0) slot2=(1, 6)
[container-r2] hopper.survival_break_block_air            PASS  broke=True
[container-r2] hopper.break_drops_contents                PASS  item_entities(type71)=2 (block item + contents)
[container-r2] dispenser.open_window_type6                PASS  type=6 title='...container.dispenser...' count=45 hotbar0_slot36=(898, 3)
[container-r2] dispenser.click_place_slot4                PASS  dispenser_slot4=(898, 3)
[container-r2] dispenser.slot8_mapping                    PASS  dispenser_slot8=(898, 3)
[container-r2] dispenser.close_reopen_persists            PASS  type=6 slot8=(898, 3)
[container-r2] dropper.open_window_type6                  PASS  type=6 title='...container.dropper...' count=45
[container-r2] brewing.break_drops_block_item             PASS  broke=True item_entities(type71)=1
[container-r2] host2.exit_zero                            PASS  rc=0
```
覆盖说明：
- hopper：MenuType 16 / 41 槽、玩家热栏 0 映射到窗口槽 32（5+27+0）、容器槽 0..4；pickup/place（玩家→槽 0）、quick_move
  （槽 0→玩家，反序落热栏 8=窗口槽 40）、槽 2 映射、swap（槽 2↔热栏 0、空槽 0↔热栏 0）；close→reopen 保持；GUI 清空；
  受电 hopper 不拉取（chest 存 6 石）；开空窗口后 `setblock air` 解除受电 → 窗口内出现 tick 拉入的 `(stone,1)`（tick→GUI）；
  GUI 把该石移到槽 2 后，后续拉取合并进槽 2（1→2，后续到 6；GUI→tick 同 BE）；
- host1 退出刷盘 → host2 重启后重开 hopper：槽 2 `(stone,6)` 持久化（`host1` 剩余时间 hopper 继续把 chest 余量合并进槽 2）；
- 生存破坏 hopper：0x08 变 air，Add Entity(0x01, type=71) ×2 = hopper 方块物品 + 内容物石堆（host2 日志 `item entity SPAWN` 显示
  `itemId=727 count=1`（hopper）与 `itemId=1 count=6`（stone），dropped via `drops` 原子批；生存下玩家随后拾取）；
- dispenser：MenuType 6 / 45 槽 / 标题 `container.dispenser`、热栏 0 → 窗口槽 36（9+27+0）、槽 4/槽 8 映射、关开持久化；
  dropper：MenuType 6 / 45 槽 / 标题 `container.dropper`；
- brewing stand：`/setblock` 放置 → 生存破坏 → 0x08 air + Add Entity type 71 ×1（`brewing_stand` 方块物品，managed 破块路径）。

## 4. 回归结果（最终 DLL `0dcf21d5…` 13:21:03 / host `64fb43fd…` 13:16:39）

| 门禁 | 结果 |
| --- | --- |
| `scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900` | **EXIT 0**（13:20:55 起，`发布完成`；bridge 13:21:03 重链；CDS fresh） |
| `tools/server-bench/container_round2_probe.py --out build/container-round2-final --seconds 30` | **48/48 PASS** |
| `tools/server-bench/container_hopper_probe.py` | **24/24 PASS** |
| `tools/server-bench/redstone_round2_probe.py --dll … --region fixture` | **50/50 PASS, 0 FAIL** |
| `tools/server-bench/redstone_round3_probe.py --dll … --region fixture --trapped-region build/redstone-oracle/run-round3/oracle-world/region` | **48/48 PASS, 0 FAIL**（`piston_anim=on`） |
| `tools/server-bench/functional_probe.py --mode op --seconds 24`（`build/func-r2-op`） | **41/41 true，failed=[]，pass=True**，host_exit=0 |
| `tools/server-bench/functional_probe.py --mode nonop --seconds 24`（`build/func-r2-nonop`） | **32/32 true，failed=[]，pass=True**，host_exit=0 |
| `tools/server-bench/mob_probe.py`（`build/mob-probe-r2`） | **13/13 true，failed=[]，pass=True**，host_exit=0 |
| `tools/server-bench/furnace_probe.py --seconds 30`（`build/furnace-probe-r2`） | **10/10 true，failed=[]，pass=True**（含 0x13 进度/0x08 lit/输入燃料/取出产物/重启后续烧） |
| `tools/server-bench/furnace_persistence_probe.py --seconds 10`（`build/furnace-persist-r2`） | **5/5 true，failed=[]，pass=True**（lit/cook 计时与输出跨重启） |
| `tools/server-bench/container_cursor_probe.py --seconds 12`（`build/container-cursor-r2`） | **7/7 true，failed=[]，pass=True**（chest cursor/重启持久化） |
| `tools/server-bench/worldsim_probe.py` | **RESULT PASS: 0 failure(s)**（140 ticks；护栏：worldplay 未回退） |

`functional_probe` 仍覆盖 chest/crafting/furnace GUI 打开与 chest 点击（`gui_chest/gui_crafting_table/gui_furnace/chest_click_responded` 全 true），
`furnace_probe`/`furnace_persistence_probe`/`container_cursor_probe` 验证既有容器/熔炉路径未被本轮改动破坏。
说明：回归输出目录为 `build/*-r2` 临时副本；fixture 原件未写（探针全部用临时副本）。

## 5. 未覆盖 / 诚实边界

1. **酿造台 GUI 未接（本轮边界）**：vanilla `BrewingStandMenu` 是 **5 个容器槽**（0=原料、1..3=药水、4=燃料）+ 36 玩家槽 = 41 窗口槽
   （MenuType 11，ContainerData 0=brewTime、1=fuel）；本轮按任务约定实现 **3 槽 BE 模型**（0 bottle、1 ingredient、2 fuel），
   与 vanilla 客户端菜单槽序不一致，强行接 MenuType 11 会导致点击错位，因此**未接窗口**：右键酿造台仍走 `container_other` 只消费
   （不打开窗口、不放块）。物品进入途径：C API / BE NBT / 后续轮次。若下一轮接 GUI，需二选一：改成 vanilla 5 槽模型（0 原料、1-3 药水、4 燃料）
   或自定义非 vanilla 菜单（客户端不认）。
2. **酿造时序/燃料为任务约定**：`20gt/次`（`BREWING_TICKS_PER_BREW=20`）是 task-193 的显式约定值；vanilla 实际为 400gt。
   烈焰粉充能沿用 vanilla 语义：`fuel<=0` 且槽 2 有烈焰粉即充能到 20（即使当前无有效配方也会先消耗 1 个）；
   开始酿造时扣 1 次 fuel；中途取消（原料被取走）不退还已扣的 1 次 fuel（vanilla 同语义）。每粉 20 次。
3. **3 槽模型简化**：只有 1 个 bottle 槽（不能同批酿 3 瓶）；原料槽一次只认 1 个物品；不模拟 `BrewingStandBlockEntity`
   的多瓶批量转换（vanilla 一次转换 1..3 个药水槽）。燃料槽只接受 `minecraft:blaze_powder`；其它物品放入不会被消耗/不报错（仅当非烈焰粉时不充能）。
4. **配方边界**：已实现 §2.2 所列核心 + 红石/萤石/发酵蛛眼/火药/龙息；未实现/未列入的组合（如 `slowness + fermented spider eye`
   是否为 vanilla 配方存疑，本轮未加；`long_/strong_` 仅对列出的可延长/可强化状态；`mundane/thick` 不再接受其它原料）；
   不做自定义效果药水（`custom_effects` 等组件不参与配方）；`potion_contents` 之外的组件不解析；`potion` 字段缺失时按 `water` 默认。
5. **药水组件不随破块掉落/拾取往返**：`managed break` 与无事件通道掉落都把内容物按**原型 item id** 生成 itemdrop 实体
   （wire 组件补丁无法从磁盘 NBT 在 C++ 侧直接构造；Java `ContainerStackCodec` 白名单也不含 `potion_contents`）。
   因此含药水的酿造台/容器破坏后，药水掉落为无组件 `minecraft:potion`（客户端显示为默认 water）；BE 内 NBT 持久化与 tick 内
   配方转换仍保留完整 `potion_contents`（ctypes 持久化用例验证）。`managed break` 对带组件栈会打印 `stripped` 日志。
6. **creative 破坏容器不掉内容物**：沿袭既有"creative 破块 0 掉落"口径（`action_gamemode == 0` 才登记/掉落）；vanilla creative
   破坏容器通常会掉内容物，本运行时未做，属既有边界，本轮未改。
7. **关闭/断开时 cursor 清空**：`handle_play_container_close` / `close_stored_window` 与断线清理沿用既有行为：服务端 `menu_cursor`
   直接清空（不返还背包/容器）→ **不复制**，但把物品拾到 cursor 后直接关窗会丢该物品；chest/furnace/hopper/dispenser 同此既有行为，
   本轮未改（修复需在关窗/断线时把 cursor 退回背包或容器，涉及 Java 背包原子提交，建议下一轮专门做）。
8. **窗口 UI 与含药水槽位**：hopper/dispenser 打开窗口时 `encode_stored_window` 需把 BE 槽编码成 wire 补丁；Java
   `ContainerStackCodec` 不支持 `potion_contents`，因此**含药水等带组件物品的 hopper/dispenser 打开窗口会失败**（记录日志、
   消费右键、不放块/不丢物品）；本轮探针用普通物品（stone/diamond）验证 GUI。下一轮若要支持，需扩展 Java 组件白名单或
   让窗口编码仅回退原型 item id（需评估客户端显示/点击一致性）。
9. **GUI 与 tick 的并发/状态机**：tick→GUI 依赖连接循环 ≤200ms 的 `sync_stored_window(nullptr)` 重同步（不是从 tick 线程推送；
   有 ≤200ms 延迟）；hoppers 活跃时重同步会递增 stateId，若客户端点击携带的 stateId 恰好落后一帧会被拒绝并回权威内容
   （真实客户端先收 0x12 再点击；探针按响应 state 点击）。GUI→tick 为点击提交即写 BE，无延迟。
10. **非 managed 破块掉落路径未在 host 探针覆盖**：host 启用 JVM 时 `managed_break_enabled=true`，容器破坏走
    `apply_managed_break`（探针实际验证路径：hopper 2 实体 + brewing_stand 方块物品）；无事件通道/`managed_break_enabled=false`
    时的 `PendingContainerDrop`/`queue_container_drops` 路径只做了代码与编译验证，未单独起无 JVM host 验证。
    另：`managed_break` 中 `decision` 语义（0=取消/不破坏、1=破坏无掉落、2=掉落）沿用既有实现；`BlockBreakEvent#setDropItems(false)`
    的抑制在 managed 路径由 Java `decideManagedBreak` 返回 1 体现。
11. **酿造台破坏掉落用例范围**：host 探针验证了空酿造台生存破坏掉 `brewing_stand` 方块物品；含药水酿造台的内容物掉落因无 GUI/入料途径未在 host 端到端验证
    （内容物掉落通用路径由 hopper 两堆内容物验证；酿造台 BE 移除与药水槽 NBT 由 ctypes 验证）。
12. **未做真机客户端视觉验证**：hopper/dispenser 窗口的菜单标题/槽位显示、拖拽、双击、数字键、shift 双击、右键半取等完整
    vanilla 交互仅按协议/事务验证了 pickup（左/右键）、quick_move、swap 的分支；`mode` 仅 0/1/2（其余拒绝）；未测拖拽（mode 5）等。
    未测多玩家同时打开同一 hopper/dispenser（共享 BE CAS 冲突时后者 stale 拒绝，由事务兜底）。
13. **破坏时方块本体掉落映射**：`inventory_network_item_id_of_state` 需 Java 侧存在方块→物品映射；hopper（727）与 brewing_stand
    已验证可掉落；其它容器（dispenser/dropper 等）沿用同一路径未逐一验证。
14. **性能**：`tick_containers` 每 tick 遍历 repository 全部条目并新增 brewing kind 判断（非目标 kind 提前 continue）；
    brewing 每 tick O(1) 槽位/配方判定；未做大世界基准；回归（functional/mob/furnace）无回退迹象。
15. **探针复跑注意**：hoppers 活跃时窗口内容会持续变化（拉取+同物品合并），探针以"开空窗→解除受电→出现物品→GUI 移槽→同物品合并增长"
    的方式规避时序竞态；`--seconds 30` 时两个 host 按 hold-seconds 等待退出（总耗时约 100s），`--seconds 10` 约 55s。
    `container_round2_probe.py` 的 `--skip-ctypes` / `--skip-gui` 可分段运行。

## 6. 复现命令

```powershell
# 构建
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
# 本轮新探针（独立复跑）
python -B tools/server-bench/container_round2_probe.py --out build/container-round2-final --seconds 30
# 回归
python tools/server-bench/container_hopper_probe.py
python tools/server-bench/redstone_round2_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll --region J:/MC-chajian/fixtures/world-20261209/region
python tools/server-bench/redstone_round3_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll --region J:/MC-chajian/fixtures/world-20261209/region --trapped-region build/redstone-oracle/run-round3/oracle-world/region
python -B tools/server-bench/functional_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/func-r2-op --mode op --seconds 24
python -B tools/server-bench/functional_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/func-r2-nonop --mode nonop --seconds 24
python -B tools/server-bench/mob_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/mob-probe-r2
python -B tools/server-bench/furnace_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/furnace-probe-r2 --seconds 30
python -B tools/server-bench/furnace_persistence_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/furnace-persist-r2 --seconds 10
python -B tools/server-bench/container_cursor_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/container-cursor-r2 --seconds 12
python tools/server-bench/worldsim_probe.py
```

## 7. 下一轮建议（按优先级）

1. **酿造台 GUI**：先决定槽模型（vanilla 5 槽 0 原料/1-3 药水/4 燃料 vs 任务 3 槽）；若走 vanilla，则把 BE 扩为 5 槽并接
   MenuType 11（41 槽窗口 + ContainerData brewTime/fuel + `0x13` 推送），同时把每 tick 一并转换 1..3 个药水槽。
2. **药水组件全链路**：扩展 Java `ContainerStackCodec` 支持 `minecraft:potion_contents`（至少失配/显示），或为窗口/掉落
   定义"原型 item id + potion 状态"的受控回退；让 hopper/dispenser GUI 与容器破坏掉落保留药水状态。
3. **关窗/断线 cursor 返还**：在 `close_stored_window`/断线清理把 `menu_cursor` 原子退回背包或原容器（先查空位再退，防复制/防丢失）。
4. **生存破坏内容物掉落完整 E2E**：无 JVM host 启 `managed_break_enabled=false` 路径验证；含药水容器在 managed 路径的
   stripped 日志与物品数量断言；`setDropItems(false)` 取消时内容物不发放的端到端用例。
5. **比较器读数**：hopper/dispenser/brewing 槽位变化已发 `mc_redstone_notify_container_change`；可加比较器输出端到端探针
   （brewing 的 3 槽和与酿造计时不影响比较器，vanilla 只读槽位和）。
6. **其它容器**：barrel（27 槽，可复用 chest 路径）与 shulker box；以及 `container_other` 中剩余方块（附魔台/铁砧/切石机/锻造台）下一轮。
