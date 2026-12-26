# 第 157 轮（round 114）：末地船（end ship，外岛 `(7,6)`；worldgen 110/110）+ 并发命令时序修复（CommandBridge 晚到宽限 / transfer join-settle / 无 shadow 日志噪声）

- 日期：2026-12-26 22:00–23:00 +08:00
- 目标：继续 objective 第 1 项（世界生成）与第 3 项（协议/无客户端实测）。本轮在末地外岛新增 **末地船（end ship）**：外岛区块 `(7,6)` 固定坐标的搁浅/停泊末地船（端石平台 y58..62 + 115 格紫珀船体 + 末地石砖饰带/舱顶 + 紫珀桅杆 8 高 + 3 处末地烛 + 12 格白羊毛帆 + 5×3 船尾舱带门），全部使用末地既有/新增方块；并修复 `end-portal` 在并发负载下的失败根因——`RealShadowRuntime.serverLevelFor` 在无 shadow 的纯插件/探针 host 中每次运行打印 180 段堆栈，与 `log_net_hot` 并发写 stdout 发生行交错、破坏探针眼睛日志断言；同时加固 `worldgen_probe`/`end_portal_probe` 的 bot 就绪重试。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 114/128（goal 保持 active）；上一轮 B4-93（`df5213e`）已于本轮开始前完成 r153 heavy/审计/提交。

## 0. 结论（先看）

| 项 | round 113 基线（`df5213e`） | **round 114（本轮，B4-94）** |
| --- | --- | --- |
| 末地船 | 无（外岛仅末地石/紫颂/末地城紫珀塔） | **新增**：`generate_end_chunk` 在 `(7,6)` 固定生成；端石平台 `y58..62`（9×15）；紫珀船体 **115 格**（船首 `z1` 尖 + `x7..9@z2` + `x6..10@z3` + `x4..12@z4..14` + `x5..11@z15`）；`by=63`/`by+1` 紫珀底板+甲板；`by+2` 边缘紫珀/内部空气/桅杆/船尾舱 `x6..10,z12..14`（门 `(8,12)`、舱内 `x7..9,z13` 空气）；`by+3` 边缘末地石砖带/内部空气/桅杆/舱墙；`by+4` 舱顶 5×3 末地石砖 + 桅杆 + 船首/船尾末地烛；`by+5..+8` 桅杆（`by+1..+8` 共 8 高）；`by+6..+7` 白羊毛帆 `z=8 x=5,6,7,9,10,11`（12 格）；`by+9` 桅杆顶末地烛；`by+10..+12` 空气 |
| 末地探针 | 101? 无 `end_ship`；`e_other` 仅允许 end_stone/obsidian/chorus/purpur/end_rod | 允许集扩 `end_stone_bricks`/`white_wool`；新增 `features.end_ship`（`base_y=63`、平台、逐格 by..by+9、上方、矩形外无船块）；**no-bot 102/102、full 110/110 PASS** |
| end-portal 并发失败根因 | 未知（r157 首跑 `ten_eyes_set`/`eyes_consumed_survival` FAIL） | 定位：`serverLevelFor(overworld)` 在无 shadow host 中 180×/run 打印堆栈，与 `log_net_hot` 交错破坏一条 `END PORTAL FRAME eye set` 行（`survival(consumed 1)` 被截断）；修复 `RealShadowRuntime` 缺 shadow 类时静默（`eventWorldLevel` 仍返 null）；`end_portal_probe`/`worldgen_probe` 增 `bot.error is None` 重试；**单跑 17/17，`serverLevelFor` 日志 180→0，眼睛日志完整** |
| heavy 首跑 2 项失败（r157） | heavy r153 13/13 | **roguelike** `bbox:y`（y_max 126、diff 26,165）：`CommandBridge` 1s 首等+1s 晚到宽限对正在执行的长命令（`/roguelike dungeon here` ~2s）返回 null→native“未执行”→探针重试→**双执行**；修 `COMMAND_LATE_GRACE_MS` 1s→**6s**；单 slug 重试 **PASS**（y −60..116、diff 25,019、bbox 全过）。**roadweaver** `server.transfer_command`：bot2 到 PLAY 后宿主 N4 init/`play_slot_index` 尚未建立，`/transfer` 命中窗口 → “Player is not connected”；修探针 `wait_play_settled`（0x10+0x0B）+ “not connected”安全重试；单 slug 重试 **PASS**（transfer 5 项全过、settled=True、attempts=1） |
| 回归 | 并发 runner 20/20；heavy 13/13 | worldgen **110/110**；并发首跑 runner 19/20（仅 end-portal 日志交错）→ 修复后 **end-portal 17/17**（`serverLevelFor` 0 次）、**roguelike/roadweaver 重试 PASS**、低负载 runner **r157b 20/20 PASS**；heavy 11/13 首跑 + 2 重试 PASS（见 §5） |

**诚实结论**：末地船作为**真实生成的末地外岛静态船体**落地（端石/紫珀/末地石砖/末地烛/白羊毛真实方块状态 + 逐格校验，固定 1 艘），但**不是末地船玩法**——无龙头、潜影贝/潜影盒、箱子/战利品、酿造台、鞘翅/装备、末地烛灯阵/船帆功能；自定义 9×15 布局 + 白羊毛帆（非 vanilla 逐块复刻）；固定 `(7,6)` 与 `y=63`、自带端石平台覆盖该处外岛/紫颂；详见 §4。另：`end-portal` 并发失败为宿主日志噪声导致的行交错（非末地门行为回归），修复后复验。

## 1. 末地船（`native/src/world/worldgen.cpp`）

- 新 palette 字段：`end_stone_bricks`（default 14594，新增）；`purpur_block`/`end_rod`/`end_stone`/`white_wool` 复用既有。守卫：`purpur_block+end_rod+end_stone+end_stone_bricks+white_wool` 任一缺失 → 不发射船（末地生成不失败）。
- 位置：`generate_end_chunk` 中 `cx == 7 && cz == 6`（`e_chunks` 已含 `(7,6)`，外岛区块、距原点 ≥96；与末地城 `(6,6)` 相邻但不重叠）；在外岛/紫颂发射之后、黑曜石柱之前。
- 固定 `by = 63`：
  - 端石平台：`y=58..62` 全矩形 `x4..12, z1..15`（9×15=135/层，675 块）；`y=63..72` 先清空（覆盖该处外岛端石/紫颂）。
  - 船体 H（115 格）：`z1: x=8`；`z2: x7..9`；`z3: x6..10`；`z4..14: x4..12`；`z15: x5..11`；`ring` = H 中至少一个四邻不在 H 的格。
  - `by`、`by+1`：H 全紫珀（底板/甲板）。
  - `by+2`：H 边缘紫珀 / 内部空气；桅杆 `(8,8)` 紫珀；船尾舱 C=`x6..10,z12..14`：北门 `(8,12)` 空气、舱内 `x7..9,z13` 空气、其余 C 格紫珀。
  - `by+3`：H 边缘**末地石砖**带 / 内部空气；桅杆紫珀；C 墙：舱内 `x7..9,z13` 空气、其余（含门楣 `(8,12)`、后墙 `(8,14)`）紫珀。
  - `by+4`：C 顶 5×3 末地石砖；桅杆紫珀；船首 `(8,1)`、船尾 `(8,15)` 末地烛。
  - `by+5..by+8`：桅杆紫珀（`by+1..by+8` 共 8 高）。
  - `by+6..by+7`：帆 `z=8, x=5,6,7,9,10,11` 白羊毛（6×2=**12 格**）；桅杆紫珀。
  - `by+9`：桅杆顶末地烛 `(8,8)`；`by+10..by+12` 空气。
- 实测计数：紫珀 296；末地石砖 51；白羊毛 12；末地烛 3；端石 34619（含平台）；`outer_chunks_with_land=3`（平台使 `(7,6)` 计入）；chrous 137/46；`end_city` 城 382 紫珀/17 烛、总计 678 紫珀/20 烛。

## 2. 末地探针（`tools/server-bench/worldgen_probe.py`）

- `e_other` 允许集扩展：`end_stone_bricks`、`white_wool`（第 157 轮末地船方块；其余 `end_stone`/`obsidian`/`chorus_plant`/`chorus_flower`/`purpur_block`/`end_rod` 不变）；`e_other == 0` 仍要求末地样本区块无其它方块。
- 新增 `features.end_ship`（`e_chunks` 不变，`(7,6)` 已在列表）：
  - 扫 `(7,6)` 整区块 y 50..89：`purpur_block`/`end_rod`/`white_wool`/`end_stone_bricks` 只允许在矩形 `x4..12, z1..15`（矩形外出现即 bad）；`base_y = min(purpur_y)` 必须为 63；
  - 平台 `by-5..by-1` 全 `end_stone`；
  - `by..by+9` 逐格：H/ring/C/门/舱内/桅杆/帆/末地烛/端石砖/紫珀/空气 全部精确匹配；`by+10..by+12` 空气；
  - PASS 详情：`{'chunk':[7,6], 'base_y':63, 'hull_cells':115, 'pad_y':[58,62], 'sail':12, 'end_rods':3, 'end_stone_bricks':51, 'purpur_blocks':296, 'bad':[]}`。
- 既有末地断言保持：`end_loaded_and_islands`（`e_other==0`、end_stone>5000）、`end_obsidian_pillars`、`end_outer_islands`（现 3 个外岛区块含陆地）、`end_city`（城 382 紫珀/17 烛、总 678/20）、`end_chorus_plants`、`end_biome_cells` 全 PASS。
- `worldgen_probe.run_bot_join` 加固：bot 就绪 4s 超时且 `bot.error is None` 也按瞬态关闭重连（同 round 112 `connect`）；首跑 full 曾出现一次 `bot failed to reach PLAY: None`（config 阶段），加固后 full 110/110。

## 3. end-portal 并发失败根因与修复

- 现象（r157 首跑，与 heavy 并发，`build/rel-r157/end-portal/host.log`）：`ten_eyes_set`/`eyes_consumed_survival` FAIL；10 条 `END PORTAL FRAME eye set:` 中第 7 条（`(250,-34,-39)`）被插入了 `[world] serverLevelFor(overworld) failed: java.lang.IllegalStateException: real-shadow: shadow class net/minecraft/class_3218 is not available ...`，`survival(consumed 1)` 被截断；`portal_opened`、传送往返、`client_block_updates` 等仍 PASS。
- 根因：`RealShadowRuntime.serverLevelFor` 在无 shadow 类的纯插件/探针 host 中抛错前 `println + printStackTrace`；`eventWorldLevel` 本就为该场景 `catch → return null`（注释明确“纯插件宿主不需要事件参数”），但 `serverLevelFor` 的堆栈每 tick/事件重复打印（历史每次 end-portal 跑 **180 次**），与 `log_net_hot` 异步写 stdout 并发时可能字节交错；本次负载下恰好破坏一条日志行。
- 修复（`java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java`）：`serverLevelFor` 的 catch 中，当异常消息含 `real-shadow: shadow class`（即缺 shadow 层）时**不打印**（仍抛出原包装异常，`eventWorldLevel` 仍返回 null，行为不变）；其它真实失败仍完整打印。结果：正常 run 的 `serverLevelFor` 日志由 180 段堆栈 → 0 段（无 shadow 宿主静默回退）；消除 stdout 交错源。
- 探针侧：`end_portal_probe` 的 bot 就绪循环增加 `bot.error is None` 重试（同 r112/r114）；`worldgen_probe.run_bot_join` 同上。
- 构建注意：Java 构建在 heavy 并发期间失败（`Move-Item java/rt/build/classes` 被运行中的 heavy host 占用 classpath 目录 → Access denied）；`classes` 保持旧版未损坏，heavy 正常完成；**Java 重建需在无 heavy host 运行时进行**（本轮 heavy 结束后重建 + 复跑）。

### 3.1 roguelike `/roguelike dungeon here` 双执行（`CommandBridge` 晚到宽限）

- 现象（r157 heavy）：`roguelikedungeons` 首跑 `content.world_content_verified` FAIL（`bad=['bbox:y']`）；`y_max=126`（历次 116）、diff 26,165（历次 ~25,006）、高层石砖楼梯 98 vs 41；host 日志：第一次 `/roguelike dungeon here` 记 `NOT EXECUTED ... (channel_ns=2,026,193,600 ≈ 2.03s)`，第二次 `EXECUTED ... e2e_ns=1,149,569,900`。
- 根因：`CommandBridge.submit` 首等 `COMMAND_TIMEOUT_MS=1000ms`；命令已被 tick 线程取走并正在执行时再等 `COMMAND_LATE_GRACE_MS=1000ms`，仍未完成即返回 null；native 记“未执行”（`Java executeFromNetwork 返回 null ... 命令未执行`）并回执“未执行”——但命令已/仍在执行；探针 `run_cmd` 见该标记后重试 → 同一/两座地牢生成两遍（第二座布局不同 → 更多方块、y 到 126、bbox:y 超 [-62,120]）。负载下长命令 ~1.2–2.5s，超过 1s+1s 窗口。
- 修复（`java/rt/src/com/mcchajian/rt/command/CommandBridge.java`）：`COMMAND_LATE_GRACE_MS` 1000 → **6000ms**；已被取走的命令等其完成并返回真实回执（首等 1s 不变；未取走/过期队列项仍按“未执行”丢弃，`processPending` 的 `expired()` 检查不变）。
- 验证：单 slug 重试 `roguelikedungeons` **PASS**（152.8s）：`world_content_verified=True`、`y_min=-60, y_max=116`、`diff_total=25,019`、`changed_chunks=12`、`bbox x/y/z 全 True`、`failed_checks=[]` → 单次生成；`content_state=world_content`。
- 边界：仍存在理论窗口（命令执行 > 首等+6s 时可能返回 null 而命令稍后完成；未做命令幂等/取消语义）；本轮覆盖实测 ~2–3s 长命令。

### 3.2 roadweaver `/transfer` 命中“PLAY 槽尚未建立”窗口

- 现象（r157 heavy）：`roadweaver` 首跑 `server.transfer_command` FAIL；回复 `Could not transfer HeavyProbe2 to 127.0.0.1:54400: Player is not connected (Transfer packet was not written to any PLAY connection)`；`bot2_joined=true`、`bot2_closed=false`、`rejoin_ok=true`。
- 根因：`/transfer` 按目标玩家 `networkEntityId`（2）调用 `sendPlayPacket` → native `play_send_encoded_packet(2)` → `play_slot_by_entity(2)`；而 PLAY 槽在 **N4 init**（首屏区块发送完/initial sequence 后）才 `play_slots_add` → 写入 `play_slot_index`。bot2 协议层收到 Sync Position 即 `state=play`，探针 0.5s 后发 `/transfer`，负载下 N4 init 尚未完成 → 索引无 2 → 发送 0 连接 → “Player is not connected”。host 日志证实：conn=5 的 `Chunk Data(49 chunks)`/`Declare Commands`/`initial sequence done` 均在 `/transfer` 命令（conn=4）之后。
- 修复（探针 `tools/server-bench/heavy_join_probe.py`）：
  - 新增 `wait_play_settled(bot)`：等待收到 `Declare Commands(0x10)` + `Chunk Batch Finished(0x0B)` 再 +0.25s（对应宿主 N4 init 完成）；
  - `/transfer` 前调用 `bot2_settled = wait_play_settled(b2)`；回复含 `is not connected`（= 未写出 Transfer 包，安全）时每 0.6s 重试，最多 5 次并记录 `transfer_attempts`；
  - 重连/`/spectate` 的 HeavyProbe2 加入后也 `wait_play_settled`。
- 验证：单 slug 重试 `roadweaver` **PASS**（113.1s）：transfer 检查 `{reply_ok, transfer_0x7f_payload, disconnect_0x20, bot2_closed, rejoin_ok}` 全 True；`bot2_settled=True`、`transfer_attempts=1`、reply=`Transferred HeavyProbe2 to 127.0.0.1:53890`；`failed_checks=[]`（wire_only 保持）。
- 边界：宿主侧“PLAY 槽晚于首屏建立”的窗口仍在（其它按 entity_id 对刚进服玩家的发包同样可能落空）；本轮在探针侧等待收尾 + 安全重试；未改 native 槽注册时机。

## 4. 边界（诚实）

1. **静态末地船，非末地船玩法**：无龙头、潜影贝/潜影盒、箱子/战利品、酿造台、鞘翅/装备、末地烛灯阵/船帆功能；白羊毛帆为自定义（vanilla 无帆）；固定 `(7,6)`、固定 `y=63`、自带端石平台（覆盖该处外岛端石/紫颂），非随机生成/非 vanilla 逐块复刻。
2. **末地生成**：外岛逻辑/末地城/黑曜石柱/紫颂/群系 cell 不变；`e_other` 允许集因末地船扩 2 种方块；`outer_chunks_with_land` 因平台从原值 → 3（探针阈值 ≥2 仍过）。
3. **end-portal 失败性质**：仅日志行交错（宿主 stdout 并发写），非末地门/维度行为回归；修复去掉了噪声（无 shadow 宿主静默回退），但日志交错的根本可能（多线程 stdout 无锁）未做全局串行化；探针断言仍按行解析——本轮修复后复跑验证；若其它并发写再交错需另加日志锁或断言容错。
4. **既有边界不变**：13 群系、其余缺失结构（海底神殿/林地府邸/堡垒遗迹/海底废墟/埋藏宝藏/雪屋地下室/试炼密室玩法等）、managed placement r148 类失败、round 95 清理；`FabricApiClassLoader.java` 未暂存。

## 5. 回归与重型 `--all`

- **worldgen**：no-bot **102/102**、full **110/110** PASS（`r157-evidence/worldgen-*.log`）。
- **一体 runner 首跑（并发 heavy，`build/rel-r157`，`22:08:38–22:19:33`，exit 1）**：**19/20**——仅 `end-portal` FAIL（日志交错，见 §3）；`worldgen 110`、`managed-early 9`、`rel-container 66`、`rel-dimension 14`、`screen-heavy 19/19` 全 PASS。
- **修复后单跑**：end-portal **17/17 PASS**（`serverLevelFor` 0 次、眼睛日志 10 行完整）；roguelike 重试 **PASS**（diff 25,019、y −60..116、bbox 全过）；roadweaver 重试 **PASS**（transfer 全过）。
- **最终一体 runner**：见 §5.2；**heavy `--all`**：见 §5.1。

### 5.1 重型 `--all`（round 114）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`22:08:28–22:43:19`，exit 0；与首跑 runner 并发至 22:19；归档 `r157-evidence/join-r157-final.log`、失败结果与 host 日志、重试日志）。

- **首跑 11/13 清洁**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、big-globe、fish-of-thieves 首跑 `failed=[]`。
- **2 项失败 + 单 slug 重试**：
  - `roguelikedungeons`：首跑 `MOD COMMAND ONLY`、`failed=['content.world_content_verified']`（`bad=['bbox:y']`、y −60..126、diff 26,165、changed_chunks 12）→ 根因/修复见 §3.1 → **重试 PASS**：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、diff **25,019**、y −60..116、changed_chunks 12、36/36 断言、152.8s。
  - `roadweaver`：首跑 `failed=['server.transfer_command']`（“Player is not connected”，bot2 join 槽窗口）→ 根因/修复见 §3.2 → **重试 PASS**：transfer 5 项全过、`failed=[]`、wire_only、113.1s。
- 结论：末地船世界生成（仅末地维度）与 heavy（主世界）无回归；两项失败均为**并发/时序/长命令**问题：一项是宿主命令桥“已执行但回执超时”语义（已修宽限），一项是探针在 bot2 PLAY 槽建立前发 `/transfer`（已加 join-settle + 安全重试）。修复后单 slug 均 PASS；13/13 合计通过（11 首跑 + 2 重试）。

### 5.2 修复后复跑（round 114 最终）

- **单跑**：
  - `end-portal`（`build/end-portal-r158`，23:00:15–23:01:01）：**17/17 PASS**；`serverLevelFor` 日志 **0**（修复前 180）；10 条 `END PORTAL FRAME eye set` 全部完整无交错（`survival(consumed 1)`、`remaining=15..6`）。
  - `roguelikedungeons` 单 slug 重试（22:55:25–22:57:59，152.8s）：**PASS**，`MOD WORLD CONTENT VERIFIED`、diff 25,019、y −60..116、changed 12、bbox 全过、failed=[]（单次生成）。
  - `roadweaver` 单 slug 重试（22:58:11–23:00:05，113.1s）：**PASS**，transfer 5 项全过、`bot2_settled=True`、`transfer_attempts=1`、failed=[]。
- **一体 runner `--with-worldgen --with-screen` 低负载复跑**（`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r157b --log build/tmp/lead17/rel-r157b`，`23:01:09–23:13:15`，exit 0）：**20/20 PASS（0 FAIL / 0 SKIP）**——
  - A 9：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、**end-portal 17/17**、managed-early 9；
  - B 9：rel-command-selftest 504、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14；
  - C：worldgen **110/110**（`features.end_ship`：base_y 63、船体 115、平台 58..62、帆 12、末地烛 3、端石砖 51、紫珀 296；`end_city` 382/17，总 678/20）、screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 665）。
- 证据：`r157-evidence/rel-r157-firstrun-results`（首跑 19/20）、`r157-evidence/rel-r157b-results`（最终 20/20）、`end-portal-r158/`、`worldgen-r157/`、重试日志、`join-r157-final.log`。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `df5213e` B4-93）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（palette `end_stone_bricks` + 末地船生成）、`tools/server-bench/worldgen_probe.py`（end 允许集 + `features.end_ship` + bot 就绪重试）、`java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java`（缺 shadow 类静默回退）、`tools/server-bench/end_portal_probe.py`（bot 就绪重试）、`java/rt/src/com/mcchajian/rt/command/CommandBridge.java`（晚到宽限 1s→6s）、`tools/server-bench/heavy_join_probe.py`（`wait_play_settled` + transfer 安全重试 + spectate settle）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续缺失结构（海底神殿/林地府邸/堡垒遗迹/海底废墟/埋藏宝藏/试炼密室玩法）或世界生成旧边界；② 末地船玩法（龙头/箱子/潜影盒/酿造台）或末地城/船扩展；③ 探针/日志：多线程 stdout 写入串行化（若再现交错）；持续并发 heavy+runner 稳定性；④ round 95 清理。
