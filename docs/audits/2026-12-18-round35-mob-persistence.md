# 第 35 轮审计：生物持久化（`mobs.dat`）——原版生物 + 运行时模组实体跨重启保留

日期：2026-12-18
基线：`0aee875`（第 34 轮）。
目标：补齐既有审计明确列出的最大生物缺口——`docs/audits/2026-12-15-mobs.md` §5「mob 不持久化到存档
（重启后消失）」与 `mobs.h` 运行时模组实体边界「实体只存在于进程内 mob 表（不写存档，重启后消失）」：
让 `/summon`/自然刷怪产生的原版生物**与运行时模组实体**（fish `pondie`/`devilfish`、artifacts `mimic` 等）
在正常 `/stop` 关服后写入世界存档，重启后恢复进实体池并重新同步给进服玩家。

## 实现（native-only；Java 无改动）

| 组件 | 说明 |
|---|---|
| `native/src/world/mobs.h/.cpp` | 新增 `mc_mobs_save(world_dir)` / `mc_mobs_load(world_dir)`。格式（本机字节序）：`magic "MCMOBS1\n"` + `u32 count` + 每条记录 `u16 name_len + name + i32 net_type + f64 x,y,z,vx,vy,vz + f32 yaw,pitch + f64 health + i32 age_ticks,attack_cooldown + u8 on_ground`；原子写（`.tmp` + rename，失败删目标重试，同 modblocks/biomes 侧车模式）；空表也写文件以清掉旧存档。 |
| 恢复语义 | `mc_mobs_load` 在 `mc_mobs_init` 之后、模组 `Bootstrap.start`（运行时实体类型已注册）之后、首个 tick 之前调用；按 **类型名** 解析（原版短名/完整 `minecraft:` id → `mc_mob_type_find`；模组 `ns:path` → 运行时类型表），未知类型回退 `net_type`；未知/损坏/容量不足/所在区块未装载（`mc_store_has_chunk` 守卫，避免无地形上下文落池后下坠消失）跳过；血量夹在 `[1, max_health]`；重新占实体池槽（`mc_entity_spawn(1u, …)`）并分配新 wire id（`mc_entity_id`），`mc_entity_set_health` 同步战斗侧车；保留坐标/速度/朝向/`on_ground`/`age_ticks`/`attack_cooldown`（`wander_*`/`target_player`/`out_of_range_ticks`/`hurt_ticks` 重置）。 |
| 网络重放 | 复用既有 `mob_net_tick`：恢复的 mob 在 `g_mobs` 快照中；新玩家进服时先收到既有 `g_mob_track` 快照，随后 reconcile 对新 wire id 广播 `Add Entity(0x01)`，移动/受伤/消失照常差分同步——**无需新协议**；wire id 重新分配，故客户端以类型+位置识别。 |
| `native/src/host/main.cpp` | 新增 `mobs_world_dir_for(opt, store)`：世界根目录由 store 源目录（`mc_store_source_dir`）→ `--store-attach` → `--load-world` → `--region-write-dir` 取 region 目录的父目录。启动：`mc_mobs_init` 后立即 `mc_mobs_load`，若恢复 >0 打印 `[mobs] 从存档恢复 N 只生物 <- <world>/mobs.dat`；损坏打印 stderr 并继续空表启动。关服：在 `mc_mobs_shutdown` 释放池槽之前、worldsave 之后写 `mobs.dat`，打印 `[mobs] 已写回 N 只生物 -> <world>/mobs.dat`。 |
| `tools/server-bench/heavy_join_probe.py` | 新增 4b-quattuor（`/stop` 前）：在已装载区块 (2,2)、玩家 64 格内地面 `(38,-59,38)` 召唤 `minecraft:zombie`、`(41,-59,40)` 模组实体 0、`(44,-59,42)` 模组实体 1（zombie/模组类型不会自然刷怪 → 重启后类型无歧义；位置在 64 格内 → 不会远距消失；非 aggro 距离 → 不攻击玩家）；记录每个 `/summon` 的 `Add Entity` net type（`server.entity_persist_summon`）。5b 重启 bot3：轮询 `Add Entity(0x01)` ≤5s，按 **net type 相同 + 位置距出生点 ≤8 格** 匹配（`server.entity_persist`）；未做重启的目标记 N/A。另：hand loop 的放置 Block Update 扫描由固定 `sleep(0.6)` 改为轮询 ≤2.5s（消除 tick 边界/合并 flush 的偶发竞态；fish 第 1 次跑曾因此漏收 0x08，复跑即过）。 |

## 实测证据

### 1. fish-of-thieves：召唤 3 只（zombie + 2 模组实体）→ `/stop` → 重启后恢复并重放 Add Entity

- 重启前（4b-quattuor，`server.entity_persist_summon` PASS）：`/summon minecraft:zombie 38 -59 38` →
  net type **150**；`/summon fishofthieves:pondie 41 -59 40` → net type **158**；
  `/summon fishofthieves:devilfish 44 -59 42` → net type **163**（均收到对应 Add Entity(0x01)）。
- 关服（首会话）：`[mobs] 已写回 9 只生物 -> <world>/mobs.dat`（`MCMOBS1\n`，count + 记录；含自然刷怪生物）。
- 重启（5b，`server.entity_persist` PASS）：`host2.log` 打印 `[mobs] loaded 9 mob(s)` / `[mobs] 从存档恢复 9 只生物`
  ——**写回 9 只、恢复 9 只**（含游荡进 lazy 区块的自然生物；见 §4）；重连 bot3 收到 8 个 Add Entity(0x01)
  （`add_types=[26,30,100,150,158,163]`），按 **net type + 出生点 ≤8 格**匹配全部命中：
  zombie 150 @(38,-59,38) → hit x=34.82；pondie 158 @(41,-59,40) → hit x=39.66；
  devilfish 163 @(44,-59,42) → hit x=46.92（AI 游荡/追踪后仍在出生点附近）；重启会话关服再写回 8 只
  （`mobs.dat` 732 字节，count=8；1 只在重启会话期间消失/被移除）。
- 附带：此前 content 测试在高空 (22,100,18) 召唤的 `fishofthieves:devilfish` 落地后存活，一并被保存/恢复。

### 2. big-globe（最终 heavy-r16，重启目标）：`minecraft:zombie` @(38,-59,38) → 重启后 Add Entity 命中 (39.97,-59,39.22)
附近（net type 150）；`[mobs] 已写回 7 只` → `host2.log` `从存档恢复 7 只`（7/7；含自然生物），`add_types=[30,100,111,150]`
（6 个 Add Entity），`server.entity_persist` 与 `server.mod_block_hand_placement` 均 PASS；重启会话关服再写回 6 只。

### 3. artifacts（最终 heavy-r16）：`/summon minecraft:zombie`（net 150）与 `artifacts:mimic`（net **157**）均 `Summoned new`
+ Add Entity 命中（`server.entity_persist_summon` PASS）；该目标无手持方块 → 不触发重启段，`server.entity_persist`
记 N/A（`restart_persist.attempted=false`）。

### 4. 自然生物与 lazy 区块（fish 诊断运行 `MCCHAJIAN_MOBS_DIAG=1`）

- 首次运行发现：关服写回 9 只，重启只恢复 6 只——3 只自然生物（cow/pig/chicken）游荡进 **lazy chunk**
  （坐标 (-2.9,-59,-15.0)/(60.4,-59,-23.6)/(5.3,-59,-9.5)，负区块不在启动预装 4×4 网格内，运行期因客户端
  tracked chunk 按需装载故生物可站立），启动时 `mc_store_has_chunk` 为假被守卫跳过（诊断日志
  `load skip name=cow pos=(-2.9,-59.0,-15.0) reason=chunk-not-loaded(-1,-1)` 等 3 条）。
- 修正：`mc_mobs_load` 对未装载区块先 `mc_store_load_chunk` 按需从 region 装载（失败再走世界生成，
  仍不可用才跳过）→ 重建后 `mobs.dat` 9 条记录 **全部恢复 9/9**（`loaded 9 mob(s)` / `从存档恢复 9 只生物`），
  `add_types` 含自然生物 26/30/100；`host2.log` 打印恢复数量与（诊断模式）逐条 `load skip … reason=chunk-unavailable`。
- 由此证明**自然刷怪生物**（cow/pig/sheep/chicken）与召唤/模组生物同样持久化并在重启后以 Add Entity 重放。

### 5. 探针偶发 `placed={}` 根因与修正（非宿主丢包）

- 第 34 轮 hand loop 用固定 `time.sleep(0.6)` 且只扫描 `Block Update(0x08)`；真实 Update 在 tick 边界由
  `play_block_updates_flush` 聚合：同 tick 同 section ≥2 个变更 → `Section Blocks Update(0x52)`，单个 → 0x08。
  fish36 复测中**破块**更新即以 `0x52` 到达（`broken.pid=82`），证明此前偶发 `placed={}` 是探针只认 0x08 的
  局限（宿主日志始终有 `store_write=applied`、`Block Update(0x8)` 广播计数与 `/execute if block` 命中）。
- 修正：探针新增 `decode_block_updates` 同时解码 0x08 与 0x52（含负 section 坐标、`state<<12|local`），
  放置/破块窗口统一使用并轮询 ≤2.5s；`place_updates`/`pid` 记入证据。此后 fish 连续通过。

## 回归（最终二进制：heavy-r16 / native rel11；全部实测）

- 三目标 join（heavy-r16）：`fish-of-thieves`（171.4s；hand placement 0x52/0x08、entity_persist 9/9、recipe/place/data
  持久化全部 PASS）、`big-globe`（109.1s；7/7 恢复 + zombie 重放 + hand placement PASS）、`artifacts`（94.1s；
  entity_persist_summon PASS，无重启段）均 `JOIN_OK`；仅剩 2 项静态注册表边界失败。
- 全量严格屏幕（heavy-r14；r16 相对 r14 仅改 `mc_mobs_load` 的 lazy 区块按需装载，屏幕不进行世界存档恢复）：
  `initialized=95 failed=0`、`strict root-init=19/19`、exit=0。
- 标准 native rel（最终 rel11）探针：`worldgen` **59/59**、红石 **44/44**、流体 **12/12**、`mob_probe` **pass**、
  `functional_probe` op **41/41** / nonop **32/32**、`container_round2` **57/57**。
- 自测（Java 无改动）：`CommandExecutionSelfTest` **489/489**、`CommandSelfTest` 35/35、`TabTrim` 12/12、
  `PermissionSelfTest` 54/54。
