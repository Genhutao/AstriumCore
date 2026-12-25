# 第 149 轮（round 110）：丛林神庙（jungle temple：9×9 三级阶梯石庙 + 双祭台 + 2×2 门洞；worldgen 103/103）

- 日期：2026-12-25（13:03–14:00 +08:00）
- 目标：继续 objective 第 1 项（动态世界生成）。round 108 补沼泽女巫小屋后，本轮补另一种群系限定地表结构——**丛林神庙（jungle temple）**：仅 `Biome::Jungle`，9×9 足迹三级阶梯石庙（基座 9×9 + 7×7 下殿 + 5×5 上殿 + 顶饰）；苔石/圆石/石砖/雕纹石砖混砌；北墙 2×2 门洞、下殿/上殿两座雕纹祭台；低洼列圆石填基到 base_y-1（不悬空/不埋没），足迹内不长树/植被、不改地表/次表层/保护层/矿层断言。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 110/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 109 基线（`9c59575`） | **round 110（本轮，B4-90）** |
| --- | --- | --- |
| 丛林神庙生成 | 无 | **新增**：仅 `Biome::Jungle`；足迹 x,z∈[4,12]（9×9，中心 (8,8)）；区块哈希 1/2（salt 453，y 序 1000；`hash3 % 2 == 0`）；要求全足迹丛林、h∈[63,100]、`base_y=max h∈[66,100]`；避开同区块水井/传送门/村庄/金字塔/女巫小屋；**1 站点**：chunk `(-12,0)`、`base_y=81`（足迹 h 77..81 全 jungle 28；唯一 jungle 生成区块） |
| 布局 | — | 基座 `by` 9×9（4 角雕纹 / 边苔石 / 内层石砖-圆石棋格）；下殿墙 x/z∈[5,11]、`by+1..by+3`（角雕纹；北墙 z=5 的 x=7..8 为 2×2 门洞，`by+3` 门楣；其余苔石/石砖/圆石按哈希混砌）；室内 x,z∈[6,10] 空气 + `(8,by+1,8)` 雕纹祭台；露台 `by+4` 7×7（角雕纹/边苔石/内石砖）；上殿墙 x/z∈[6,10]、`by+5..by+6`（角雕纹；苔石/圆石）+ 室内 `(8,by+5,8)` 雕纹祭台；顶 `by+7` 5×5（边苔石/内石砖）+ 顶饰 `(8,by+8,8)` 雕纹 |
| 探针 | worldgen 101/101 | 地形检查新增 `temple_here`（扫 y 60..105 的 `chiseled_stone_bricks`）+ 顶层/above 例外；新增 `features.jungle_temples` + `features.jungle_temple_layout`（精确 31 格雕纹集合 + 逐块布局）；**no-bot 95/95、full 103/103 PASS** |
| 回归 | 一体 runner 20/20；heavy 13/13 首跑 | **worldgen 103/103；一体 runner 20/20 PASS（A 9 含 managed-early 9、B 9 REL、worldgen 103、screen 19/19、95/95、469、RSS 667）；heavy 13/13 首跑全清洁（roguelike diff 25,006、36/36）** |

**诚实结论**：丛林神庙作为**真实生成的地表静态结构**落地（苔石/圆石/石砖/雕纹石砖真实方块状态、三级阶梯/门洞/双祭台/顶饰逐块校验，1 站点，地表/树/矿/保护层断言全过）；但**不是神庙玩法**——无陷阱（发射器/绊线/箭）、无藤蔓、无箱子/战利品、无解密/机关、无神庙守卫/鹦鹉/豹猫实体、无苔石蔓延/风化；自定义 9×9 三级布局（非 vanilla 逐块复刻）；详见 §4。

## 1. 方块集合（1.21.11 均在 blocks.json/注册表，已核对）

| 方块 | 默认/使用状态 | 说明 |
| --- | --- | --- |
| `mossy_cobblestone` | default 3167（新增 palette 1 字段） | 基座边、露台/顶边、下殿墙混砌、上殿墙混砌 |
| `stone_bricks` | 复用 round 103 既有字段（default 7553） | 基座内棋格、露台/顶内层、下殿墙混砌 |
| `chiseled_stone_bricks` | 复用 round 103 既有字段（default 7556） | 4 基座角 + 12 下殿角 + 1 下殿祭台 + 4 露台角 + 8 上殿角 + 1 上殿祭台 + 1 顶饰 = **31 格** |
| `cobblestone` | 复用既有（default 14） | 地基填基、下殿墙混砌、基座内棋格、上殿墙混砌 |

- palette 仅新增 1 字段 `mossy_cobblestone`；`stone_bricks`/`chiseled_stone_bricks`/`cobblestone` 复用既有字段（首轮编译因重复声明 stone_bricks/chiseled_stone_bricks 报 C2086 → 去重）。必需守卫：`mossy_cobblestone+cobblestone+stone_bricks+chiseled_stone_bricks` 任一缺失 → 跳过选址（不伪造）。
- 无 `jungle_planks`/`jungle_log`/`vine`/`mossy_stone_bricks`/`cracked_stone_bricks`（避免多状态/藤蔓/额外方块；混砌只 3 种 + 雕纹）。

## 2. 选址与生成（`native/src/world/worldgen.cpp`）

```cpp
const std::uint64_t th = hash3(s, cx, 1000, cz, 453);
if (!well_chunk && !portal_chunk && !village.exists && !pyramid.exists && !hut.exists
        && (th % 2u) == 0) {
    // 足迹 x,z∈[4,12]：全 Biome::Jungle、h∈[63,100]、base_y=max h∈[66,100]
    if (ok && base_y >= 66 && base_y <= 100) { temple.exists = true; temple.base_y = base_y; }
}
```
- 选址在结构选择阶段（地形发射前）与 `Hut` 同段；`well_chunk`/`portal_chunk` 同公式；与村庄/金字塔/女巫小屋互斥。
- 本种子生成集：仅 `(-12,0)` 为 jungle 群系（其余 51 个生成区块无 jungle）；该区块 well%9=2、portal%24=13、village%4=1、pyramid%4=2、hut%2=1（且 hut 仅 swamp）→ 仅神庙；足迹 x,z∈[4,12] 全 jungle(28)，h 77..81 → `base_y=81`。
- 发射顺序：base → 紫水晶洞 → 矿井 → 要塞 → 试炼密室 → 远古城市 → 地表植被/树 → 水井/传送门/村庄/金字塔 → 女巫小屋 → **丛林神庙** → `return 0`。
- 树木/植被循环新增 `temple.exists && 4≤lx≤12 && 4≤lz≤12 → continue`（同村庄/金字塔/小屋模式）：足迹内不长树干/草花；邻树树冠可从足迹外伸到屋顶上方（探针允许 air/树叶，禁止原木）。
- 地形：低洼列 `h+1..base_y-1` 填圆石；`base_y` 起铺基座/墙/露台/顶；不挖地表以下、不动保护层 `[h-7,h]`/次表层 `h-1..h-3`；`base_y=max h` 保证无列高于结构底线（不埋没）。

## 3. 布局（`temple` 发射）

| 层 | 范围 | 内容 |
| --- | --- | --- |
| 地基 | 足迹列 h+1..by-1 | 圆石 |
| 基座 `by` | 9×9 x,z∈[4,12] | 4 角雕纹；边苔石；内层 `(lx+lz)%2==0 ? stone_bricks : cobblestone` |
| 下殿墙 `by+1..by+3` | 环 x/z∈[5,11] | 4 角雕纹；北墙 z=5 x=7..8 的 `by+1..by+2` 空气（2×2 门洞），`by+3` 门楣；其余按哈希混砌（salt 531：<35 苔石 / <55 石砖 / 圆石） |
| 下殿室内 `by+1..by+3` | x,z∈[6,10] | 空气 + `(8,by+1,8)` 雕纹祭台 |
| 露台 `by+4` | 7×7 x,z∈[5,11] | 4 角雕纹；边苔石；内石砖 |
| 上殿墙 `by+5..by+6` | 环 x/z∈[6,10] | 4 角雕纹；其余哈希（salt 532：<40 苔石 / 圆石） |
| 上殿室内 `by+5..by+6` | x,z∈[7,9] | 空气 + `(8,by+5,8)` 雕纹祭台 |
| 顶 `by+7` | 5×5 x,z∈[6,10] | 边苔石；内石砖 |
| 顶饰 `by+8` | (8, by+8, 8) | 雕纹石砖 |

- `by=81` → 结构 y 81..89（顶饰），远高于地表（h 77..81）；无悬空/无埋没；门洞朝北（z=5→z=4 外为基座边缘/地形）。

## 4. 探针（`tools/server-bench/worldgen_probe.py`，+2 项）

- 地形检查新增 `temple_here`：区块内 x,z∈[4,12] 的 y 60..105 出现 `chiseled_stone_bricks` 即判定（要塞雕纹在 y<0 不计；金字塔无雕纹）；`top_name` 例外（足迹内且为 `mossy_cobblestone`/`cobblestone`/`stone_bricks`/`chiseled_stone_bricks`）；`above_ok` 追加 `mossy_cobblestone`/`stone_bricks`/`chiseled_stone_bricks`。
- 新增 `features.jungle_temples`：扫描 `gen_chunks` 的 `chiseled_stone_bricks`（y 60..105）；按足迹收集；`by = min(chiseled_y)`；校验 `by∈[66,100]`、全足迹 jungle、`h≤by`、低洼列原地表 `grass_block`/`water` + `h+1..by-1` 圆石。
- 新增 `features.jungle_temple_layout`：
  - **精确 31 格雕纹集合**（集合相等：基座 4 角 + 下殿 4 角×3 层 + 下殿祭台 + 露台 4 角 + 上殿 4 角×2 层 + 上殿祭台 + 顶饰；无多余雕纹）；
  - 基座 9×9（角雕纹/边苔石/内棋格）；下殿墙角/门洞/门楣/混砌族 + 室内空气/祭台；露台 7×7；上殿墙角/混砌/室内/祭台；顶 5×5；顶饰；屋顶上方 `by+9..by+12` 仅 air/树叶（无原木/其它）。
- 实测：`features.jungle_temples PASS {'jungle_temples': [(-12, 0, 81)], 'count': 1, 'bad': []}`；`features.jungle_temple_layout PASS {'sites': 1, 'size': [9, 9], 'tiers': 3, 'chiseled_cells': 31, 'altars': 2, 'door': [7, 8], 'bad': []}`。
- 联调：首轮编译 `stone_bricks`/`chiseled_stone_bricks` 与 stronghold palette 重名（C2086）→ 复用去重；探针 `chiseled_cells` 报告字段初写 33（实际期望集合 31）→ 修正；修正后重跑 worldgen full 103/103（§5）。
- worldgen：**no-bot 95/95（93+2）、full 103/103（101+2）PASS**；既有洞穴/矿/树/结构（含女巫小屋/远古城市/试炼密室/要塞/金字塔/村庄/水井/传送门/下界/末地）断言全部保持。

## 5. 回归与重型 `--all`

- **worldgen**：no-bot **95/95**、full **103/103** PASS（`r150-evidence/worldgen-*.log`）。
- **一体 runner `--with-worldgen --with-screen`**：见 §5.2（与 heavy 并发首跑 `build/rel-r150` → **20/20 PASS**，worldgen 103、managed-early 9、container 66、screen 19/19；`chiseled_cells` 报告字段修正后复跑 `build/rel-r150b` 刷新）。
- **heavy `--all`**：见 §5.1。

### 5.1 重型 `--all`（round 110）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`13:06:37–13:35:13`，exit 0；与首跑一体 runner 并发，归档 `r150-evidence/join-r150-final.log` + roguelike 结果）。

- **13/13 首跑全清洁（`failed=[]`，0 瞬态、0 重试）**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、big-globe、fish-of-thieves。
- `roguelikedungeons`：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`；**`diff_total=25,006`、changed_chunks=12、36/36 断言**。
- 结论：丛林神庙世界生成改动无回归；本轮 heavy 与 runner 并发仍 13/13 首跑（探针加固/命令树轮询/managed placement 加固均保持）；heavy 不生成/校验丛林神庙（边界）。

### 5.2 一体 runner / screen（round 110 最终）

- 首跑（与 heavy 并发，`build/rel-r150`，`13:06:49–13:16:59`，exit 0）：**20/20 PASS**（A 9 含 managed-early 9 + B 9 REL + worldgen 103/103 + screen 19/19；其中 worldgen 探针 detail 的 `chiseled_cells` 报告字段仍为旧值 33——不影响断言）。
- 修正 `chiseled_cells` → 31 后复跑（`build/rel-r150b --log build/tmp/lead17/rel-r150b`，`13:35:32–13:45:41`，exit 0）：**20/20 PASS（0 FAIL / 0 SKIP）**——
  - A 9：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9；
  - B 9：rel-command-selftest 504、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14；
  - C：worldgen **103/103**（`features.jungle_temples` / `jungle_temple_layout`：`(-12,0,81)`、`chiseled_cells: 31`）、screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**。
- 证据：`r150-evidence/rel-r150-results`（首跑）、`r150-evidence/rel-r150b-results`（最终）、`worldgen-r150/result.json`。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `9c59575` B4-89）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（palette 1 新字段 + 神庙选址/树排除/三级生成）、`tools/server-bench/worldgen_probe.py`（`temple_here` 例外 + jungle temple 2 项断言）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续缺失结构（船难/海底神殿/掠夺者前哨/雪屋/林地府邸/堡垒遗迹/海底废墟/埋藏宝藏/试炼密室玩法）；② 神庙玩法（陷阱/藤蔓/箱子/机关）或世界生成旧边界；③ 探针/回归：`managed-early` 已入 A 段、r148 类失败若再现按 `managed placement FAILED stage=...` 定位、`run_rel` 默认文档化；④ round 95 清理。
