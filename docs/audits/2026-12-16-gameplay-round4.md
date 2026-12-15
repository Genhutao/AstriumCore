# 玩法补齐第四轮（2026-12-16）：容器扩展（漏斗/发射器/投掷器）、命令 58→60、重型进服探针

承接 `2026-12-16-gameplay-round3.md`。本轮落地用户点名的"容器扩展"第一批、命令第四轮（execute 扩展/
playsound/ride）、以及"已 init 重型模组真实进服"探针与实测。

## 1. 容器扩展第一轮：漏斗 hopper + 发射器/投掷器 dispenser/dropper（task-190，`2026-12-16-containers-round1.md`）

- **hopper**（`Kind::hopper`，5 槽）：8 gt 冷却；vanilla 顺序 **push→pull**（空漏斗只拉、满目标不推、
  满漏斗仅推成功后才拉）；上方容器（furnace 只拉 output 槽 2）或上方物品实体（`mc_itemdrop` 侧车，
  2+ 堆叠拆 1 原位重建）；朝向前方容器推 1（furnace 只进 input 槽 0）；空槽/同类合并/最大堆叠启发式
  （工具 1 / 蛋 16 / 默认 64）；目标=自身防护；红石充能（`neighbor_signal`）→ `enabled=false` 停止并可
  恢复；`TransferCooldown` NBT 持久化。
- **dispenser / dropper**（9 槽）：`powered = neighbor_signal(pos) || neighbor_signal(pos.above())`；
  上升沿 `triggered=true` + 4 gt 后发射一次，持续充能不重复，断电复位且可重触发；dropper 朝前容器插入 1，
  否则朝朝向丢 1（`mc_itemdrop_spawn`）；dispenser 方块物品 → 目标空气/可替换则延迟 `write_now` 放置
  默认态，否则/非方块 → 丢出；`Triggered` NBT 镜像。
- **acceptor 接线**：`play_container_tick`（`tick_world` 中 `play_furnace_tick` 之后）：槽位变更→
  `mc_redstone_notify_container_change`；状态变更→0x08；放置方块→blockupdates + 红石通知 + 0x08；
  懒发现已分配段 BE；新增 C API `mc_container_tick` / `mc_container_get_slot` / `mc_container_set_slot`。
- 实测（world2）：`container_hopper_probe.py` **24/24 PASS**（chain t1/t8/t9/t17/t25 8gt 节拍、idle 0 变更、
  满目标、不可堆叠、63→64+下槽、上拉+侧推、充能停止/恢复、物品实体拆 1、dropper 4gt/掉落/triggered 边沿/
  进箱/单次/二次触发、dispenser 放置/复位/占位回退/非方块丢出、slot helper 往返）；回归
  `redstone_round2` 50/50、`redstone_round3` 48/48、`functional op` 41/41、`mob` 13/13；默认 native
  构建 EXIT 0（DLL 02:19:02，host 02:16:33）。
- **诚实边界**：① hopper/dispenser **GUI 未接线**（玩家右键不开窗；物品只能靠漏斗/投掷器/C API/NBT
  进入）；② dispenser 仅默认丢出 + 可放置方块（桶/打火石/骨粉/TNT/弹射物/装备等特殊行为未做）；
  ③ 槽位过滤简化（furnace 侧面 fuel 槽未做）、无双箱合并；④ max stack 名称启发式；物品实体拆分不保留
  age/NBT/flags；⑤ 红石充能为邻域状态近似；⑥ 未做重启持久化往返/真机客户端抓包/比较器读 hopper 端到端；
  ⑦ 容器破坏掉落内容物未做。

## 2. 命令第四轮：58 → 60（task-192，`2026-12-16-commands-round4.md`）

- **`/execute` 扩展**：`if/unless block|blocks|score|entity|biome|dimension`、`rotated <yaw> <pitch>|as`、
  `facing <pos>|entity [feet|eyes]`、`anchored feet|eyes`、`positioned as`、`^ ^ ^` 局部坐标、逐 context
  过滤；真实 `CommandRegistry` 递归/权限/计分板/biome 数据。
- **`/playsound`**（新）：Java 侧按 774 实测布局编码 `sound_effect(0x73)`（holder id+1、source ordinal、
  ×8 定点坐标、volume、pitch、seed），经 `NativeBridge.sendPlayPacket` 发真实连接；探针解包验证
  ProbeA/ProbeB 收到 holder=330/source=4/pos(80,800,80)/vol 0.8/pitch 1.2；仅内置 10 个 native 已验证
  sound id，未知声音明确 Unknown sound。
- **`/ride`**（新）：mount/dismount 真实乘客状态；`vehicle.addPassenger(target)`（McPlayer 覆写刷新
  EXT_PASSENGER 侧车→0x69）+ `target.leaveVehicle()`；探针验证 ProbeB 收到 0x69 与 dismount 清空；
  仅在线玩家载体。
- 实测（cmd2）：`CommandExecutionSelfTest` **245/245 PASS**；`command_probe` **422/422 PASS**（380 基线 +
  42 新）；`verify-gap` PASS；lead 独立复跑自测 218→(本轮 245) 见 cmd2 日志。
- 仍为 `UnimplementedCommand`（已更新数据源原因）：`stopsound`（缺 Stop Sound 包真源）、`recipe`
  （无 undiscover/0x49、Progression.Session 私有）、`setworldspawn`（无 level.dat 写通路）、`data`
  （无 Java BE NBT 视图）、`forceload`（无 chunk ticket）、`fillbiome`（setBiome UOE）、`tick`
  （无 tick rate/freeze 写接口）、`spectate`（无 Set Camera 包）、`transfer`（transfer UOE）、`particle`
  （无编码器/发送接口）、`setidletimeout`/`publish`/`attribute`/`schedule`/`function`/`return`/
  `datapack`/`timings`/`loot`/`place`/`debug`/`jfr`/`perf`。

## 3. 重型进服探针（task-191，`2026-12-16-heavy-join.md`）

- 新增 `tools/server-bench/heavy_join_probe.py`：带 `--mods` 启动宿主 → 离线登录/配置/PLAY 进服 →
  断言根 init、Join Game/registry 包、进服成功 → 用 `/setblock`/`/give`/`/summon`/mod 命令验证内容可见性；
  每根 `result.json/host.log/wire.json`，支持 `--all` 批量与 `build/heavy-join/_snapshots/`。
- **实测（与 final6 同快照：tree round5p、rt 02:40）**：**7/7 进服成功；6/7 根 init**：
  - 必测 3 根 `the-graveyard-fabric`、`streams-reflowing`、`prefab`：init ✅、进服 ✅（Login→Config core pack→
    23 动态注册表/371 条→Join Game→SyncPosition→chunks 28–49；`/setblock`+0x08、`/give`、`/summon`+0x01、
    `/stop` exit 0、无崩溃；内存峰值 197–247 MiB/1 GiB Job）。
  - 附加：`decocraft` ✅、`roadweaver` ✅（内嵌 architectury 缺 class_1132 但根 init）、
    `roguelikedungeons` ✅（常识 config 复跑需 commons-io，probe 已加真实 Paper 库）、
    `friends-and-foes` 进服 ✅ 但根 FAILED：`Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`
    （上游 fabric-registry-sync-v0 `VarInt#getByteSize` UOE；class_7923/@Accessor 级联已解除）。
  - **模组内容 0 进入运行时**（诚实）：模组方块/物品/实体/命令全部 `Unknown`；0x07 仅 minecraft 371 条、
    0x0D 613 minecraft 令牌/0 mod、0x10 命令树无 mod 令牌；每根固定 7 个 fabric-* 模块 FAILED
    （registry-sync-v0、object-builder-api-v1 等）。
- **根因与下一轮**：C++ 方块 1166/29671 state、物品 1505、mob 157、命令 83 均为**编译期原版静态表**，
  `0x07`/`0x0D` 由 native 生成、无 Java→C++ 注册桥；`CommandRegistrationCallback` 从未派发；
  heavy-content（task-183）已交付运行时桥 WIP（`build/tmp/heavy-content-wip/` + `2026-12-15-heavy-content-round2.md`），
  但本轮因时间窗未合入；合入后可直接用 `heavy_join_probe.py --all` 验证 `/mod-content`、
  `/roguelike config reload`→`Configurations reloaded`、mod id 回执等。

## 4. 仍未完成的主要玩法缺口（下一轮起）

1. **容器扩展其余**：hopper/dispenser GUI 窗口（HOPPER menu 16 / GENERIC_3x3 menu 6）与槽位映射；
   酿造台（酿造进度/药水配方/烈焰粉）、附魔台、铁砧、切石机、锻造台及对应菜单/事务；桶/打火石/骨粉/
   TNT 等 dispenser 行为；双箱/比较器读 hopper 端到端。
2. **动态世界生成**：噪声地形/群系/结构/矿脉/植被/刷怪区生成；**多维度**（下界/末地/传送门/维度类型）。
3. **重型真实注册/进服可用**：合入 heavy-content 运行时桥 + `ModContentBridge`；C++ 动态注册模组方块/
   物品/实体/命令（或明确"Java 注册、世界层仅原版"边界）；Fabric registry-sync `VarInt#getByteSize`/
   tracked_data_handler、mod 命令派发、mod 实体/方块世界层落地。
4. **命令剩余 26 个**：stopsound/recipe/setworldspawn/particle/forceload/fillbiome/data/tick/spectate/
   transfer/attribute/schedule/function/return/loot/place 等（需先补对应数据源/包）。
5. **红石/事件**：Bukkit 红石/物理事件、活塞事件、绊线 mob/掉落物触发、剪刀 disarm、探测铁轨/堆肥桶/
   炼药锅/标靶/避雷针 analog、比较器缓存持久化。
6. **mob/世界模拟深化**：寻路、远程/投射物、刷怪上限/分类/光照、持久化、掉落物合并/拾取；流体时序/
   lava 干涸/水岩浆反应；光照 `sky_bright` 近似；草 fade。
