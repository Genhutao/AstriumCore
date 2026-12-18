# 第 46 轮（B2）审计：多维度（主世界 / 下界 / 末地）+ 下界传送门 + `/execute in`

日期：2026-12-18
基线：`9a1fdd0`（B1c 生存/药水/效果）。B2 把"单 store + 强制 overworld"升级为三个真实维度：
独立 store/region 目录/世界生成/区块编码/网络包/存档/玩家数据，加入下界传送门点燃与往返，
以及 `/execute in <dimension> run tp`。

## 1. 维度存储与路由
- **三个 store**（`mc_store_dimension_store(0/1/2)`）：
  - 0 overworld：`--store-attach` 指定 region 目录，24 段（世界 y -64..319，同既有）；
  - 1 the_nether：`<world>/DIM-1/region`；2 the_end：`<world>/DIM1/region`；区域目录不存在时
    自动创建（worldgen 直接生成；写回时创建目录）。
- **线程局部当前 store**：`mc_store_current()` = 连接线程 TLS store（按玩家维度设置）→ 回退全局
  overworld。进服/切维度时连接线程设置 TLS；所有原本走 `mc_store_current()` 的块读写、容器、
  方块实体、事件/脏标记自动落到该玩家维度。tick 线程默认 overworld；生存结算按 `slot->dimension`
  显式选用各维度 store 读方块；传送门搭建时临时切 TLS 到目标 store。
- **区块布局**：overworld 保持 24 段 / y -64..319 / 26 位光照掩码；nether/end 为 **16 段
  （世界 y 0..255，位于 store 段 4..19）/ 18 位光照掩码 / 无天空光**（sky mask=0、empty-sky 全 18 位、
  block 不提供 → empty-block 全 18 位；客户端按维度 ambient_light 渲染）。`chunk_packet.cpp` 维度化：
  `compute_heightmaps(base,count)`（值 = `(si-base)*16+ly+1`）、biome 默认 nether_wastes(34)/the_end(56)、
  段循环、光照掩码；overworld 路径逐字节不变。空区块编码 `mc_net_encode_chunk_data_dim`。
  真实群系 wire id 来自 tags 表（`biome_wire_id_for_key`）。
- **存档**：脏区块集合键改为 `(dim, cx, cz)`；`mc_world_dirty_mark_block` 按当前 store 维度登记；
  `play_store_write_block` 经 TLS 记到正确维度；shutdown 逐维度 flush（`[worldsave] region 写回 dim=N`）；
  回滚监视 `PendingBlockRollback` 记录写入维度，sweep 按维度读回权威 state（否则切维度后同坐标读到
  air 会误判"插件取消"而回滚真实编辑）。
- **方块更新广播**：`BlockUpdatePending` 带维度；flush 按 `(维度, section)` 分组、读该维度权威 store
  的实时 state、只发给同维度玩家（0x08/0x52 均如此）；传送门点燃/回滚纠正显式带维度。

## 2. 世界生成（nether / end）
`native/src/world/worldgen.*` 新增 `Dim`、`generate_chunk_dim`、`chunk_biome_cells_dim`、`resolve_config(..., dimension)`：
- **下界**：y=0 与 y=127 基岩；下界岩地面（fBm 噪声 22..70）；y≤31 岩浆海；表层灵魂沙 / 沙砾 /
  黑石 / 下界岩斑块 + 灵魂土；下界石英矿、岩浆块、天花板下萤石簇（y≈96..120 天花板上方为下界岩，
  y>ceil 到 127 为下界岩顶）。群系 nether_wastes。无堡垒/下界要塞/菌林等结构。
- **末地**：以 (0,0) 为心半径 78 的末地石主岛（顶面 ~57..69，底 ~28..55），4 根黑曜石柱
  （±22,±22，半径 2，y 58..80/82）。群系 the_end。无末地城/末影龙/返回传送门。
- **配置**：overworld 保持原策略（flat fixture 不生成）；nether/end 默认生成（即使 overworld 是 flat），
  seed 取 level.dat（缺失回退默认/`MCCHAJIAN_WORLDGEN_SEED`），`MCCHAJIAN_WORLDGEN=0` 可全关。

## 3. 玩家维度流程
- **Join Game / Respawn**（`join_game.*` / `play_state.*`）：dimension type 注册表 id
  （core/full 顺序：overworld=0 / the_end=2 / the_nether=3）与维度名由 `PlaySession.dimension` /
  `PlayRespawnInfo.dimension` 决定；`/execute if dimension` 默认查在线玩家真实维度（native
  `mc_play_player_dimension`），显式 `in` 用上下文维度。
- **进服**：playerdata `Dimension` 决定进服维度（0/1/2；未知/未挂载 store 回退 overworld），
  Join Game 后从该维度 store 发 49 区块（view_distance=2）与 0x46 位置；playerdata 退服写回
  `Dimension`（新增 `mc_playerdata_session_set_dimension`）。
- **维度切换**（连接线程 `perform_dimension_switch`，由 tick 传送门或 Java `/execute in` 请求触发）：
  1) Respawn(0x50, 新维度 type/name) + Sync Position(0x46, teleportId+1) + Set Health/XP + Abilities +
     world spawn（单帧）；
  2) 状态：`runtime/session/slot.dimension`、`session.start_*`、`runtime.position`、PlaySlot 位置、
     Java 位置回同步、`broadcast_play_position`（同维度过滤）、`dimension_epoch++`（tick 重置摔落/
     传送门/环境状态，避免跨维度坐标差误算成摔落）；
  3) 新维度 store 全视距区块（Set Center Chunk + Chunk Batch Start + 49×0x2C + Finished）；
  4) 跨维度实体：`track_fanout` 按维度过滤 + 向双方补发 Remove Entities(0x4B)。
- **传送门**：
  - 点燃：`flint_and_steel` 点击 obsidian → 在点击处附近穷举 X/Z 轴 2×3 空框（obsidian 框：
    底/顶各 4 obsidian、两侧各 3 obsidian；内空 2×3）→ 写 `nether_portal[axis]`（`play_store_write_block`
    → 事件/脏标记/广播；6 块同 section 聚合为 0x52）+ Block Changed Ack；不扣耐久（未建模）。
  - 旅行：生存/冒险玩家脚或头在 `nether_portal` 中累计 80 tick（4 s；传送门冷却 200 tick）→
    overworld(x,z)→nether(x/8,z/8)，nether→overworld(×8)；目标维度 ±16 格 x/z、y±24 内已有
    nether_portal 则复用；否则按目标地表搭建（下界：从 y_hint+8 向上爬出地形再找最高实心面；
    主世界：从 max(-50,y+8) 向下找地表；找不到用黑曜石平台）→ obsidian 框 + portal。
- **`/execute in <dimension>`**（Java `ExecuteCommand`）：解析 `in overworld|the_nether|the_end`
  设置上下文维度；`run tp/teleport <target> <x> <y> <z>` → `NativeBridge.dimensionTeleport` →
  native `mc_play_request_dimension_tp` 写目标连接 pending → 连接线程切换（`in overworld run tp`
  也走 native 切换，避免 Java 单世界 /tp 只改坐标）；非 overworld 的其它 `run` 明确报错
  "only supports 'run tp ...'"；`in overworld` 的其它命令仍走 Java overworld。

## 4. 实测
`tools/server-bench/dimension_probe.py`：**14/14 PASS**（fixture world 副本，20 tps，两段宿主：
首段游玩 + 关停写回，第二段重启用持久化世界重连）：
- `portal_ignited_from_obsidian_frame`：`/fill` obsidian 框 + 打火石点击 → 日志
  `PORTAL IGNITED ... 2x3 portal blocks=6`，`/execute if block 5 -59 5 minecraft:nether_portal`
  为真，6 块更新以 0x52 下发。
- `portal_overworld_to_nether_respawn` / `nether_sync_position_scaled_and_placed`：站入传送门
  80 tick → Respawn `(type=3, minecraft:the_nether)`，Sync Position `(0.5, 44.0, 0.5)`（目标传送门
  落点，y 由真实下界地形决定），日志 `DIMENSION SWITCH: minecraft:overworld -> minecraft:the_nether`。
- `nether_full_chunk_batch_worldgen`：49 区块（视距 2），单块 11293..13361 B、总 641,836 B —— 真实
  下界地形（非空区块）。
- `nether_place_block_routed_to_dim1_store`：下界内手持石头点击框顶 → 日志
  `place=(0,48,0) ... new_state=1 (STONE) ... store_write=applied`，0x08 更新
  `((0,48,0), state=1)`（按下界 store 实时 state 广播，无回滚）。
- `execute_if_dimension_real_player_dim`：下界中 `/execute if dimension the_nether` 为真；
  `if dimension the_end` 返回 `Condition failed`。
- `execute_in_non_tp_rejected_explicitly`：`/execute in the_nether run setblock ...` 回执
  "only supports 'run tp <target> <x> <y> <z>'"。
- `execute_in_end_respawn_and_chunks`：`/execute in the_end run tp ProbeA 0.5 72 0.5` → Respawn
  `(type=2, minecraft:the_end)`，Sync Position `(0.5,72,0.5)`，49 区块（总 335,279 B，末地岛地形），
  日志 `DIMENSION SWITCH: minecraft:the_nether -> minecraft:the_end`。
- `execute_in_overworld_return`：`/execute in overworld run tp ProbeA 3.5 -59 6.5` → Respawn
  `(type=0, minecraft:overworld)`，Sync Position 精确，49 主世界区块，无跨维度误算摔落（修复后）。
- `overworld_untouched_by_nether_edit`：主世界同坐标仍非石头（`/execute unless block 0 45 0 stone`
  成立）—— 下界编辑未污染主世界。
- `portal_return_reuses_nether_portal`：回主世界后再次站入原传送门 → 复用已有下界传送门
  `(0.5, 44.0, 0.5)`，Respawn nether，49 区块。
- `nether_save_written_on_shutdown`：关停写回 `dim=1`，`DIM-1/region/r.0.0.mca`、`r.-1.0.mca` 生成。
- `playerdata_dimension_saved`：退服存档含 `minecraft:the_nether`。
- `rejoin_in_nether_join_game`：重启后 Join Game `dimension=(type=3, minecraft:the_nether)`，
  日志 `dim=minecraft:the_nether (type=3)`（直接在下界进服，49 区块来自 DIM-1 存档/生成）。

## 5. 回归（rel / heavy-r26）
- `dimension_probe` 14/14；`command_probe`（CommandStateProbe 插件）**466/466**（含
  `execute.if dimension` / `execute` 全套）；`functional_probe` op 41/41、nonop 32/32；`mob_probe` 13/13；
  `container_round2_probe` 66/66；`survival_probe` 16/16；`enchanting_probe` 16/16；`anvil_probe` 10/10；
  `CommandExecutionSelfTest` 503/503、`CommandSelfTest` 35/35；`AnvilRulesSelfTest` 12/12。
- 严格屏幕 heavy-r26：`loaded=95 initialized=95 failed=0`、`strict root-init=19/19`、峰值 581 MiB。
- `functional_probe.pack_block_pos` 修正负数坐标 i64 打包（原实现对负 x 溢出 `struct.error`；
  B2 探针暴露并修复）。

## 6. 边界与未覆盖（如实）
- **Java 世界仍是单世界（overworld）**：插件/Java API 的 `World`/`Block`/容器/命令只看到主世界；
  非 overworld 仅支持 `/execute in ... run tp`（方块/实体命令明确拒绝）；下界/末地内 `/setblock`
  等 Java 命令仍作用于 overworld；模组/插件跨维度 API 未实现（B4/B5）。
- **非玩家子系统仅主世界 tick**：mobs 刷怪/AI/近战、红石、熔炉/漏斗/酿造等容器 tick、掉落物实体、
  光照引擎仍只跑 overworld store（下界/末地可网络读写方块、开静态容器？—— 容器方块实体按 store
  隔离，但熔炉烹饪/漏斗传输/酿造进度不在下界 tick；`play_furnace_tick`/`play_container_tick` 只扫
  overworld）。下界/末地无生物、无光照传播（区块光照为无天空/暗块光，仅维度 ambient 光）。
- **末地**：仅 `/execute in` 到达/离开；无末地传送门、末影龙、返回传送门、末地城、黑曜石柱顶水晶；
  主岛/柱体为自研确定性地形（非 Mojang 逐 seed 复刻）；下界无堡垒/要塞/岩浆怪等。
- **传送门**：无点燃/传送音效；flint_and_steel 不扣耐久；不检查传送门方块实体/碰撞箱（按脚/头
  所在方块判定）；下界/末地建筑内出现的 nether_portal 也可触发（仅 0/1 维）；末地不支持传送门
  旅行；传送门需玩家主动进入（不模拟实体/生物穿越）；火焰点燃（打火石点空气/可燃方块）未实现。
- **跨维度可见性**：`track_fanout` 已按维度过滤并在切换时补发 Remove Entities；但"同维度新观察者
  动态 Add Entity / 切换后重新加入同维度玩家"依赖既有进服/追踪基线，多人跨维度可见性未实测。
  Player Info 列表仍全局。
- **区块更新/事件**：Ingition 广播按维度过滤，但 0x52/0x08 聚合队列中同一 flush 内跨维度会分批发送；
  光照更新（0x2F）仍全局广播（overworld 专用）；EV_BLOCK 事件对下界编辑派发给 Java 时 Java 读的
  是 overworld 视图（事件坐标正确，但 Bukkit `Block` 会指向主世界同坐标）—— 已知边界。
- **存档**：只写脏区块；下界/末地世界生成区块未修改则不落盘（重进重新生成，种子确定故一致）；
  `mobs.dat`/`biomes.dat`/`chunk completion` 等侧车仍只按 overworld；`DIM-1/DIM1` 的 level.dat/
  data 目录不单独维护（共用世界根 level.dat）。
- **高度**：下界/末地 0..255（下界实际生成 0..127）；overworld -64..319；nether/end 区块编码 16 段；
  玩家 y 允许范围仍 -4096..4096（协议 Sync Position 不限，越界地形外由虚空/掉落处理）。
