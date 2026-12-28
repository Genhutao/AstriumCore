# 第 177 轮（round 125）：化石（沙漠地下 `(16,2)` 骨块/煤矿 + 下界灵魂沙峡谷地表 `(14,8)` 骨块）——worldgen 126→130

- 日期：2026-12-28 11:39–12:45 +08:00
- 目标：objective 第 1 项——补齐清单 v2 中“化石（沙漠/下界）未实现”缺口：新增 9×9 沙漠地下化石与 7×7 下界灵魂沙峡谷地表化石，均以逐格期望地图 + 精确计数断言；同时确认既有地表/次表层/受保护顶层/下界表层断言不被破坏。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 125/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 124 基线（`a158518`） | **round 125（本轮，B4-105）** |
| --- | --- | --- |
| 沙漠化石（desert fossil） | 无 | **新增**：固定 `(16,2)` 足迹 `x0..8,z4..12`（9×9 全 Desert，h 66..72 → `min_h=66`）；单层 `y=base=min_h-6=60`；**骨块 23**（脊柱 9 + 肋 14）+ **煤矿 2**；全部在 h-4 以下（最低列 h-4=62 > 60），不改地表/次表层，受保护顶层保持实心 |
| 下界化石（nether fossil） | 无 | **新增**：固定 `(14,8)` 足迹 `x2..8,z2..8`（7×7；3×3 群系 cell 全 `soul_sand_valley`；h 47..50，无熔岩海）；**骨块 15** 替换各列地表顶 `y=h`（脊柱 7 + 肋 4 + 两端 4）；`h-1/h-2` 保持 `soul_soil` |
| 探针 | worldgen 126/126（no-bot 118） | +4 项：`features.desert_fossils`、`desert_fossil_layout`、`nether_fossils`、`nether_fossil_layout`；`n_chunks` +`(14,8)`；`allowed_top[soul_sand_valley] += bone_block`；`ncnt` 白名单 +`bone_block`；**no-bot 122/122、full 130/130 PASS** |
| 回归 | r177 32/32；heavy 13/13 | **r179 32/32 PASS**（`11:42:21–12:00:51`；worldgen **130/130**、selftest 505、红石 155、container 66、brewing PASS、screen 19/19 95/95 469 RSS 672）；**heavy r179 12/13 首跑 + big-globe 1 次重试 PASS**（`12:00:51–12:34:15`；fish 243.7s 首跑；big-globe 首跑 `rock3_drop` 瞬态、重试 242.8s PASS） |
| 差距清单 | “化石”列为真缺 | **化石已补**（静态标本地表/地下化石；无 loot/BE/头颅细节）；余下真缺：试炼密室玩法、海底废墟/埋藏宝藏战利品与 BE 等（见 `2026-12-28-round123-gap-inventory-v2.md`，round 126 更新） |

**诚实结论**：新增的是固定站点的静态骨骼化石（沙漠地下 9×9 骨块+2 煤矿；下界地表 7×7 骨块），**无 BlockEntity/无战利品/无化石头颅细节/无刷怪**；非 vanilla 模板、非哈希分布；沙漠化石只在 `(16,2)`、下界化石只在 `(14,8)`。但两处均为真实生成、逐格可验，并与既有全部世界生成断言兼容。

## 1. 沙漠化石（`native/src/world/worldgen.cpp`，`generate_overworld` 末尾、埋藏宝藏之后）

- **选址**：`(16,2)`（已在 `gen_chunks` 视图内）；足迹本地 `x∈[0,8], z∈[4,12]`（9×9）；要求全 `Desert`、`h∈[62,72]`；本种子 h 66..72 → `min_h=66`；`base = min_h - 6 = 60`。`(16,2)` 无金字塔（`(16,3)`）/村庄/水井/试炼密室/远古城市/矿井占位。
- **形态**（单层 `y=60`）：
  - 脊柱：`(x, 8)`，x=0..8 → 9 骨块；
  - 肋：x∈{1,3,5,7} × z∈{6,10} → 8 骨块；x∈{2,4,6} × z∈{7,9} → 6 骨块；
  - 煤矿点缀：`(0,6)`、`(0,10)` → 2 煤矿；
  - 合计 25 格（骨块 **23**、煤矿 **2**）。
- **深度/不变量**：`base=60 < h-4`（最低列 h=66 → h-4=62；h-3=63）；地表顶 `h` 保持 `sand`、次表层 `red_sand` 不变；受保护顶层 `[h-7,h]`：h=66 时为 `[59,66]`，y=60 为骨块/煤（实心），其余天然实心；`scan_features` 的 `ore_above_surface`（h-2..h+1）不含 y=60（60 < 64）→ 不破坏；骨块/煤全实心不产生空气洞。
- **新 palette（1）**：`bone_block`（默认 `axis=y`；`coal_ore` 复用）。守卫 `p.bone_block != 0 && p.coal_ore != 0`；`base>=1 && base<=250`。
- 静态；无 loot/BE/头颅/刷怪；固定单站点。

## 2. 下界化石（`generate_nether_chunk`，巨型菌之后、要塞桥之前）

- **选址**：固定 `(14,8)`（世界 x=224..239、z=128..143；避开要塞桥 x∈[-96,96] 与堡垒 `(5,5)`）；足迹本地 `x∈[2,8], z∈[2,8]`（7×7）；3×3 群系 cell 全 `soul_sand_valley`；地面高度（地形公式）**47..50**（无熔岩海：h≥32）；已加入探针 `n_chunks`（`n_chunks = n_chunks[:14] + [(14,8)]`，不挤占原有候选）。
- **形态**（骨块替换各列地表顶 `y=h`）：
  - 脊柱：`(x,5)` x=2..8 → 7 骨块；
  - 肋：`(3,4)(3,6)(5,4)(5,6)` → 4 骨块；
  - 两端：`(2,4)(2,6)(8,4)(8,6)` → 4 骨块；
  - 合计 **15 骨块**。各列 y 取该列地面高度 `ground_h`（与地形/大型菌同一公式），故化石随地面起伏；`h-1`、`h-2` 保持 `soul_soil`。
- **新 palette**：`bone_block`（复用同一 palette 成员）。
- 守卫：`cx==14 && cz==8 && p.bone_block != 0`；足迹每列 `nether_biome_at((wx&~3)+2,(wz&~3)+2)==NetherBiome::SoulSandValley` 且 `32<=h<=90`，否则不生成（不影响原下界）。
- 探针适配：`allowed_top[soul_sand_valley] += 'bone_block'`；`ncnt` 允许名单 +`'bone_block'`（否则计为 `other:`）。静态；无 loot/BE/头颅；固定单站点。

## 3. 探针（`tools/server-bench/worldgen_probe.py`，+4 项）

- `features.desert_fossils`：扫描 `gen_chunks` 的 `bone_block`（y 45..80）；断言唯一 chunk `(16,2)`、footprint 全 Desert、h 62..72、`base==min_h-6==60`、每列 `base <= h-4`、`top at h == sand`；y=base 处 `bone_block`+`coal_ore` 实际集合 == 期望 25 格地图；chunk 内骨块总数 23 且全在期望位。
- `features.desert_fossil_layout`：`{'chunk':[16,2], 'footprint':[9,9], 'base_y':60, 'bone_blocks':23, 'coal_ore':2, 'surface_h':[66,72]}`。
- `features.nether_fossils`：扫描全部 `n_chunks` 的 `bone_block`（y 20..95）；断言总数 15、全部位于 `(14,8)`；足迹 x2..8,z2..8 逐列推导自然顶层（骨块列取骨块 y；其它列取首个非空气表层 y，跳过菌/根/菌光体/巨型菌）：期望 15 格为 `bone_block` 且 `y∈[44,60]`、其下 `h-1/h-2` 为 `soul_soil`；其余足迹列顶层为 `soul_sand`/`soul_soil`；足迹 3×3 群系 cell 全为 `soul_sand_valley`；足迹内无期望外骨块。
- `features.nether_fossil_layout`：`{'chunk':[14,8], 'footprint':[7,7], 'bone_blocks':15, 'spine':7, 'ribs':8, 'surface_h': {(2,5):48,(5,5):49,(8,5):48}}`。
- 实测：`desert_fossils PASS {'sites': [(16, 2, 60, 66, 72)], 'count': 1, 'bones_total': 23, 'bad': []}`；`nether_fossils PASS {'sites': [(14, 8)], 'count': 1, 'bone_blocks': 15, 'bad': []}`；四个新项全 PASS。
- worldgen：**no-bot 122/122（118+4）、full 130/130（126+4）PASS**；既有 igloo basement/igloo、protected_top_layers（`protected_holes=0`）、buried treasure、ocean ruins/monument、下界 5 群系/要塞桥/堡垒/巨型菌、末地与确定性断言全部保持。

## 4. 边界（诚实）

1. **静态**：沙漠/下界化石仅 `bone_block`（沙漠另加 2 个 `coal_ore` 点缀）；无化石头颅/肋骨细化、无 loot、无 BlockEntity、无刷怪/化石刷怪（vanilla 无）；煤矿仅 2 处点缀而非矿脉。
2. **固定站点/自研布局**：沙漠 `(16,2)`（y=60 单层）、下界 `(14,8)`（沿地表单层）；非 vanilla 模板/非哈希分布；各仅 1 处。
3. **下界化石位于地表**：骨块替换 `soul_sand` 顶层（`h`），与 vanilla 下界化石“半埋于灵魂沙峡谷地表”大致对应；`soul_soil` 下层保留；探针白名单新增 `bone_block`（仅 soul_sand_valley）；`nether_biome_surfaces` 仍要求 soul_sand/soil 等其他表层存在（保持）。
4. **旧边界不变**：试炼密室玩法、海底废墟/埋藏宝藏战利品与 BE、雪屋地下室静态（无 BE/loot）等仍按清单 v2；无真实客户端/ARM64 验证。

## 5. 回归

- **worldgen**：no-bot 122/122、full 130/130 PASS（`worldgen-r177/`）。
- **runner r179（低负载，32 项）**：见 §5.2；**heavy `--all`（独立运行）**：见 §5.1。

### 5.1 重型 `--all`（round 125）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`12:00:51–12:34:15`，exit 0；独立运行、无并发；归档 `r179-evidence/join-r179-final.log`、`retry-r179-bigglobe.log`、各 slug result）。

- **首跑 12/13 清洁（`failed=[]`）**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、roguelikedungeons（`MOD WORLD CONTENT VERIFIED`、**diff 25,010、y −60..116、changed 12、36/36、113.2s**）、fish-of-thieves（**243.7s 一次通过**；`restart.attempts=1、joined=true、exit_code=0`；`feed_attempts=1`）。
- **`big-globe` 首跑失败 1 项、单 slug 重试 PASS（242.8s，`failed=[]`）**：
  - 首跑（305.3s）：`failed=['server.mod_block_states_tool_loot']`；子检查 `rock3_drop_item_rock=false`、`rock3_drop_count3=false`：拆 `bigglobe:rock` 后 `break_rock3_adds=[]`/`break_rock3_meta=[]`（掉落采集为空），但 `rock3_broken=true`、后续草/剪刀/楼梯/原木/门/`mirror_39_variants_735_extra` 等其余 17 子检查全过、host exit 0、日志无错。
  - 重试：`rock3_drop` 正常（`adds=[{id:27,type:71,x:3.5,y:-56.54,z:0.5}]`、`meta=[{id:27,count:3,item_id:1589}]`，`rock3_drop_count3=true`），`failed=[]`、242.8s。
  - 判定：慢主机下破坏→掉落同步/采集窗口的瞬态（r177 同检查曾通过、重试即过），非本轮回归；已如实保留首跑失败与重试证据。
- 结论：heavy 合计 **13/13 通过**（12 首跑 + big-globe 重试 1 次）；本轮（化石）无玩法/运行时回归。

### 5.2 runner r179（低负载，32 项）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r179 --log build/tmp/lead17/rel-r179`（`11:42:21–12:00:51`，exit 0，**32/32 PASS，0 FAIL / 0 SKIP**）：

- **A 21**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石 155）、cprobe-worldsim PASS、cprobe-fluids2 12/12、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **505/505**、rel-crafting 15、rel-container **66/66**、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **130/130**（新增 `features.desert_fossils` `(16,2,60,66,72)` / `desert_fossil_layout`（23 骨块 + 2 煤）、`features.nether_fossils` `(14,8)` / `nether_fossil_layout`（15 骨块）；既有 igloo 地下室/igloo/protected_top_layers/buried_treasures/海底废墟/神殿/下界/末地/确定性全过）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 669）。
- 证据：`build/tmp/lead17/r179-evidence/`（`runrel-full-r179.log`、`rel-r179/`、`rel-r179-results/`、`worldgen-r177/`）。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `a158518` B4-104）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（+`bone_block` palette；沙漠化石 `(16,2)`；下界化石 `(14,8)`）、`tools/server-bench/worldgen_probe.py`（+4 项断言、`n_chunks` +`(14,8)`、`allowed_top`/`ncnt` +`bone_block`）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 命令子语法缺口（`/data block`、`/fillbiome` tags、`/gamerule` 扩展、`/place feature`）；② 红石（事件/analog 源/moving_piston 碰撞光照/铜灯氧化）；③ 容器长尾/边界；④ 更新差距清单 v3（化石/雪屋地下室已闭合；诚实列出余下真缺、阻塞与验证边界）；⑤ 临近 round 128 做最终全量回归（runner+heavy）与结项报告（objective 未全量达成，保持 goal active）。
