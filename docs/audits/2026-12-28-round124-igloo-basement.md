# 第 175 轮（round 124）：雪屋地下室（igloo basement）——静态 7×7 石室 + 酿造台/炼药锅/箱子/梯子竖井；worldgen 124→126

- 日期：2026-12-28 03:20–04:20 +08:00
- 目标：objective 第 1 项——补齐清单 v2 中明确列出的“雪屋地下室未实现”缺口：在既有雪屋 `(31,-8)` 下方生成可沿梯子进入的地下石室（含酿造台/炼药锅/箱子/梯子），补齐 `features.igloo_basements`/`igloo_basement_layout` 断言；同时处理与埋藏宝藏 `chest` 扫描的唯一性冲突。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 124/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 123 基线（`fa777ed`） | **round 124（本轮，B4-104）** |
| --- | --- | --- |
| 雪屋地下室 | 无（`features.igloos` 仅雪屋本体；`igloo_layout` 注释“静态，无床/陷阱/雪屋地下室/村民/僵尸”） | **新增**：雪屋 `(31,-8)` 下方 7×7 石室（floor y=60、室内 61..64、ceiling y=65）；`brewing_stand (6,61,6)`、`cauldron (5,61,8)`、`chest (9,61,8)`；梯子竖井 `(8,6)` y=61..77（从雪屋浮冰地板直通室内）；墙环苔石/圆石棋盘 + 圆石地板/天花板 |
| 探针 | worldgen 124/124（no-bot 116） | +2 项：`features.igloo_basements`、`features.igloo_basement_layout`（58 个房间格 + 12 竖井格逐格期望地图、精确计数 圆石 145/苔石 48/空气 93/梯子 17/陈设 3、深度保护断言、区块唯一性）；**no-bot 118/118、full 126/126 PASS** |
| 兼容性 | — | 既有 `features.igloos`/`features.igloo_layout` 仅对竖井 `(8,6)` 地板/顶层放行 `ladder`，其余逐格保持；`features.protected_top_layers_solid` **protected_holes=0**（石室下移后低列 `[h-7,h]` 全实心）；`buried_treasures` 扫描限制为本地 `(8,8)` 为 beach 的区块，排除雪屋 `(31,-8)` 的箱子后仍精确命中 `(18,-1)` |
| 回归 | r176 32/32；heavy r173 13/13 | **r177 32/32 PASS**（`03:26:06–03:43:46`；worldgen **126/126**、selftest 505、红石 155、container 66、brewing PASS、screen 19/19 95/95 469 RSS 665）；**heavy r177 13/13 首跑全绿**（`03:44:06–04:14:20`；fish 253.8s 一次通过） |

**诚实结论**：新增的是**可进入的静态地下室**（梯子从雪屋地板 `(8,6)` 下行到石室；无 BlockEntity/战利品/实体）；`brewing_stand`/`cauldron`/`chest` 为静态方块（箱子无 loot/无 BE、酿造台无 BE 不能填瓶、炼药锅静态）；固定站点 `(31,-8)`、自研 7×7×4 布局（非 vanilla 模板/非哈希分布/无村民/僵尸/蜘蛛网/地狱疣等）。

## 1. 选址与深度约束

- 雪屋站点：`(31,-8)`，足迹本地 `x∈[4,10], z∈[4,10]`（7×7，全 `SnowyPlains`），`h` 范围 **72..77**，`by=max h=77`。低列 `h=72`（`(4,10)`）→ `h-3=69`、`h-7=65`。
- 石室垂直布局（`by-17`=60 起）：**floor y=60**（7×7 圆石）、**室内 61..64**、**ceiling y=65**（7×7 圆石）、竖井至 `by=77`。
  - 受保护顶层：`scan_features` 要求 `[h-7, h]` 全实心；最低列 `h=72` → `[65,72]`：ceiling 65 为圆石（实心），室内 61..64 < 65 → **protected_holes=0**。
  - 次表层：`h-1..h-3` 在最低列 = 71,70,69；石室最高 65 < 69 → 不改自然次表层。
  - `h-4` 及以下无地表断言：竖井在 `(8,6)`（`h=76`）设 ladder y=61..77；对 `(8,6)` 列：`h-3..h-1`=73..75、`h`=76、`h+1`=77 均被梯子替换 → 仅需该列的 top/subsurface 例外与 `above_ok` 追加 `ladder`；y=66..72 在 `h-4` 以下不触发断言。
- 守卫：`min_h >= by-5`（本种子 `72=77-5` 恰好满足；保证 ceiling=by-12=min_h-7 且 `h-4` 不越界），`by-17 >= 1`。守卫不满足则不生成地下室（不影响原雪屋）。

## 2. 布局（`native/src/world/worldgen.cpp`，紧接雪屋之后、府邸之前）

- 新 palette（2）：`brewing_stand`、`ladder`（`cauldron`/`cobblestone`/`mossy_cobblestone`/`chest` 复用）。
- 生成顺序（后写覆盖，稿内注释同步）：
  1. **floor y=60**：`x4..10,z4..10` 全 `cobblestone`（49）。
  2. **墙环 61..64**：`x∈{4,10}` 或 `z∈{4,10}`：角 `(4,4)(4,10)(10,4)(10,10)` 与 `(lx+lz)%2==0` → `mossy_cobblestone`（每层 12），其余 → `cobblestone`（每层 12）；室内 `x5..9,z5..9` → 空气。
  3. **ceiling y=65**：7×7 `cobblestone`（49；竖井列稍后覆盖）。
  4. **陈设 y=61**：`brewing_stand (6,61,6)`、`cauldron (5,61,8)`、`chest (9,61,8)`。
  5. **梯子竖井 `(8,6)`**：`ladder` 于 y=61..77 连续（17）：61..64 室内、65 穿 ceiling、66..72 天然层、73..75 自然 `h-3..h-1`、76 原 `grass_block` 顶、77 原雪屋 `packed_ice` 地板。
- 合计（石室+竖井共 306 格）：`cobblestone` **145**（49+48+48）、`mossy_cobblestone` **48**、`air` **93**（100-4-3）、`ladder` **17**、`brewing_stand`/`cauldron`/`chest` 各 **1**。
- 矿车/铁轨无；`chest` 默认状态（`facing=north,type=single,waterlogged=false`）；`brewing_stand` 默认状态（`has_bottle_0..2=false`）；`cauldron` 默认状态（`level=1`）；`ladder` 默认（`facing=north,waterlogged=false`）。无 `BlockEntity`/无战利品/无实体。

## 3. 探针（`tools/server-bench/worldgen_probe.py`，+2 项）

- 地形例外：
  - `top at h`：`igloo_here && lx==8 && lz==6 && top_name=='ladder'` 放行；
  - `subsurface`：`igloo_here && (lx,lz)==(8,6) && nm=='ladder'` 放行（h-1..h-3）；
  - `above_ok` 追加 `'ladder'`。
- 既有 `features.igloo_layout` 微调：floor 在 `(8,6)` 允许 `ladder`（原 `packed_ice`）；`hh<by` 的 top 在 `(8,6)` 允许 `ladder`（原 `grass_block`）；其余 48 格地板、墙体、室内、穹顶逐格断言保持。
- `features.buried_treasures`：扫描前跳过本地 `(8,8)` 非 `beach` 的区块（雪屋 `(31,-8)` 现在有箱子）；`(18,-1)` 仍唯一命中。
- 新 `features.igloo_basements`：在 `gen_chunks` 的 `x4..10,z4..10,y58..69` 扫 `brewing_stand` 定位；要求唯一、chunk `(31,-8)`、stand `(6,61,6)`、`fy=60/by=77`；逐格比对 306 格期望地图；精确计数（145/48/93/17/1/1/1）；竖井 `(8,6)` y=61..77 全 `ladder`、y=78 为 `air`；每列 `hh-3 > ceiling 65` 且 `hh-7 >= 65`；区块内 `chest`=1、`ladder`=17、`brewing_stand`=1、`cauldron`=1。
- 新 `features.igloo_basement_layout`：`{'chunk':[31,-8], 'footprint':[7,7], 'floor_y':60, 'ceiling_y':65, 'cobblestone':145, 'mossy_cobblestone':48, 'air':93, 'ladder':17, 'brewing_stand':1, 'cauldron':1, 'chest':1, 'shaft':[8,6]}`。
- 实测：`features.igloo_basements PASS {'sites': [(31, -8, 60, 77)], 'count': 1, 'bad': []}`；`features.igloo_basement_layout PASS ...`；`features.igloos`/`igloo_layout`/`protected_top_layers_solid`（`protected_holes=0`）/`buried_treasures` 全 PASS。
- worldgen：**no-bot 118/118（116+2）、full 126/126（124+2）PASS**。

## 4. 边界（诚实）

1. **静态地下室**：`chest` 无 BlockEntity/无战利品表；`brewing_stand` 无 BlockEntity（不能放瓶/酿造）；`cauldron` 静态；无僵尸/村民/蜘蛛网/地狱疣/炼药锅水等 vanilla 内容；`ladder` 为默认朝向（未按墙面旋转）。
2. 固定站点 `(31,-8)`、自研 7×7×4 布局；非 vanilla 模板、非哈希分布；仅此一处；石室位于 `h-3` 以下且低列受保护顶层全实心。
3. 梯子竖井在 `(8,6)` 覆盖自然 `h-3..h` 与雪屋浮冰地板（探针以显式例外断言之）；玩家可沿梯子从雪屋地板下行到石室（y=78 室内空气 → 77 ladder → … → 61..64 室内）；未在真实客户端验证观感。
4. 旧边界不变：化石/海底废墟战利品/试炼玩法等仍缺（见 `2026-12-28-round123-gap-inventory-v2.md`）；埋藏宝藏仍为静态箱；无真实客户端/ARM64 验证。

## 5. 回归

- **worldgen**：no-bot 118/118、full 126/126 PASS（`worldgen-r175/`）。
- **runner r177（低负载，32 项）**：见 §5.2；**heavy `--all`（独立运行）**：见 §5.1。

### 5.1 重型 `--all`（round 124）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`03:44:06–04:14:20`，exit 0；独立运行、无并发；归档 `r177-evidence/join-r177-final.log` 与各 slug result）。

- **13/13 首跑全绿（`failed=[]`）**：
  - 10 个命令/世界内容模组：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、prefab、friends-and-foes、decocraft、big-globe、fish-of-thieves；
  - streams-reflowing、roadweaver：`MOD WIRE DATA ONLY`（wire_only）；
  - roguelikedungeons：`MOD WORLD CONTENT VERIFIED`、**diff 25,007、y −60..116、changed 12、36/36、110.1s**。
- `fish-of-thieves`：**253.8s 一次通过**（`restart.attempts=1、joined=true、exit_code=0`；`feed_attempts=1`；`failed=[]`）；r121 加固后连续 3 轮 heavy 首跑通过（r171/r173/r177）。
- 结论：本轮（新增雪屋地下室世界生成 + 探针断言）无回归；heavy 13/13 首跑全绿。

### 5.2 runner r177（低负载，32 项）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r177 --log build/tmp/lead17/rel-r177`（`03:26:06–03:43:46`，exit 0，**32/32 PASS，0 FAIL / 0 SKIP**）：

- **A 21**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石 155）、cprobe-worldsim PASS、cprobe-fluids2 12/12、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **505/505**、rel-crafting 15、rel-container **66/66**、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **126/126**（新增 `features.igloo_basements` `(31,-8,60,77)`/`igloo_basement_layout`；既有 igloo/igloo_layout/protected_top_layers（protected_holes=0）/buried_treasures/ocean_ruins/ocean_monument/确定性全部保持）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 665）。
- 证据：`build/tmp/lead17/r177-evidence/`（`runrel-full-r177.log`、`rel-r177/`、`rel-r177-results/`、`worldgen-r175/`）。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `fa777ed` B4-103）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（+2 palette：brewing_stand/ladder；雪屋地下室 + 梯子竖井）、`tools/server-bench/worldgen_probe.py`（+2 项断言、top/subsurface/above 例外、igloo floor/top 兼容、buried-treasure 海滩筛选）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 世界生成继续补缺（化石：沙漠地下 + 下界灵魂沙峡谷）；② 红石（事件/analog 源/moving_piston 碰撞光照/铜灯氧化）；③ 命令（`/data block`、`/fillbiome` tags、`/gamerule` 扩展、`/place feature`）；④ 容器长尾/边界；⑤ 重型长尾与 ARM64/真实客户端环境验证；⑥ 临近 round 128 做最终回归、更新差距清单与结项报告（objective 未全量达成，保持 goal active）。
