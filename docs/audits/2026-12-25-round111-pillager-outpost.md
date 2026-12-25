# 第 151 轮（round 111）：掠夺者前哨（pillager outpost：7×7 瞭望塔 + 4×4 白羊毛帐篷；worldgen 105/105）

- 日期：2026-12-25（13:46–14:35 +08:00）
- 目标：继续 objective 第 1 项（动态世界生成）。round 108 沼泽女巫小屋、round 110 丛林神庙后，本轮补第三种地表结构——**掠夺者前哨（pillager outpost）**：仅 `Biome::Savanna`（本种子；其它群系可扩展），10×11 足迹；7×7 瞭望塔（深色橡木原木角柱/木板墙/圆石底/四向铁栏窗/南门 2×2/木板楼板/屋顶+原木角饰）+ 4×4 白羊毛帐篷（橡木栅栏柱/工作台）；低洼列圆石填基到 base_y-1，足迹内不长树/植被、不改地表/次表层/保护层/矿层断言。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 111/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 110 基线（`b64c8c3`） | **round 111（本轮，B4-91）** |
| --- | --- | --- |
| 掠夺者前哨生成 | 无 | **新增**：仅 `Biome::Savanna`；足迹 x∈[1,10]、z∈[1,11]（10×11）；区块哈希 1/2（salt 457，y 序 1010）；要求全足迹热带草原、h∈[63,100]、`base_y=max h∈[66,100]`；避开同区块水井/传送门/村庄/金字塔/女巫小屋/丛林神庙；**1 站点**：chunk `(19,2)`、`base_y=80`（足迹 h 70..80 全 savanna 42；该区块深部另有试炼密室与远古城市，y 段不相交） |
| 布局 | — | 塔 x4..10,z1..7、帐篷 x1..4,z8..11；基座 `by` 塔台圆石/帐篷地板木板；塔墙 `by+1..by+6`（4 角深色橡木原木；`by+1` 非角圆石；南门 z=7 x=6..7 的 `by+1..by+2` 空气；`by+4` 四向铁栏窗 `(7,1)/(7,7)/(4,4)/(10,4)`；其余木板）；塔内 x5..9,z2..6（`by+3` 木板楼板、其余空气）；屋顶 `by+7` 7×7 木板 + `by+8` 四角原木；帐篷四角橡木栅栏 `by+1..by+2` + `(2,by+1,9)` 工作台 + `by+3` 4×4 白羊毛顶 + 其余空气 |
| 探针 | worldgen 103/103 | 地形检查新增 `outpost_here`（扫 y 60..110 的 `white_wool`）+ 顶层/above 例外；新增 `features.outposts` + `features.outpost_layout`（白羊毛精确 16 格、全 savanna、塔/窗/门/楼板/屋顶/角饰、帐篷柱/工作台/空气、上方仅 air/叶）；**no-bot 97/97、full 105/105 PASS** |
| 回归 | 一体 runner 20/20；heavy 13/13 首跑 | **worldgen 105/105；一体 runner 20/20 PASS（worldgen 105、managed-early 9、container 66、screen 19/19、95/95、469、RSS 670，与 heavy 并发）；heavy 13/13 首跑全清洁（roguelike diff 25,008、36/36）** |

**诚实结论**：掠夺者前哨作为**真实生成的地表静态结构**落地（深色橡木原木/木板/白羊毛/圆石/橡木栅栏/铁栏/工作台真实方块状态 + 逐块布局校验，1 站点，地表/树/矿/保护层断言全过）；但**不是前哨/袭击玩法**——无掠夺者/卫道士/唤魔者/劫掠兽/羊驼/灾厄旗帜/箱子战利品/袭击机制/笼中怪；自定义 10×11 布局（非 vanilla 逐块复刻）；详见 §4。

## 1. 选址（`native/src/world/worldgen.cpp`）

```cpp
const std::uint64_t oh = hash3(s, cx, 1010, cz, 457);
if (!well_chunk && !portal_chunk && !village.exists && !pyramid.exists
        && !hut.exists && !temple.exists && (oh % 2u) == 0) {
    // 足迹 x∈[1,10], z∈[1,11]：全 Biome::Savanna、h∈[63,100]、base_y=max h∈[66,100]
    if (ok && base_y >= 66 && base_y <= 100) { outpost.exists = true; outpost.base_y = base_y; }
}
```
- 选址在结构选择阶段（地形发射前、`Temple` 之后）；`well_chunk`/`portal_chunk` 同公式；与村庄/金字塔/女巫小屋/丛林神庙互斥。
- 本种子生成集：
  - 平原区块 2 个均被占用：`(0,40)` → `village.exists=true`；`(-12,-12)` → 水井/金字塔/丛林神庙命中；
  - 热带草原区块 6 个：`(18,-3)` 村庄+神庙、`(19,3)` 神庙、`(15,-3)/(19,1)/(15,15)` 足迹混群系（beach/forest/ocean）→ 仅 `(19,2)` 全 savanna 且无其它结构；
  - `(19,2)`：足迹 x1..10,z1..11 全 savanna(42)，h 70..80 → `base_y=80`；salt 457 命中 → **1 站点**；同区块深部试炼密室（y -24..-9）与远古城市（y -52..-41）按 y 段不相交。
- 发射顺序：base → 紫水晶洞 → 矿井 → 要塞 → 试炼密室 → 远古城市 → 地表植被/树 → 水井/传送门/村庄/金字塔 → 女巫小屋 → 丛林神庙 → **掠夺者前哨** → `return 0`。
- 树木/植被循环新增 `outpost.exists && 1≤lx≤10 && 1≤lz≤11 → continue`；邻树树冠可从足迹外伸（探针允许 air/树叶，禁止原木）。
- 地形：足迹内低洼列 `h+1..base_y-1` 填圆石；`base_y` 起铺塔台/帐篷地板/墙/顶；不挖地表以下、不动保护层 `[h-7,h]`/次表层 `h-1..h-3`；`base_y=max h` 保证无列高于结构底线。

## 2. 方块集合（1.21.11 均在 blocks.json/注册表，已核对）

| 方块 | 默认/使用状态 | 说明 |
| --- | --- | --- |
| `dark_oak_log` | `axis=y`（`state_with`；新增） | 塔四角柱 `by+1..by+6` + 屋顶四角 `by+8` |
| `dark_oak_planks` | default 21（新增） | 帐篷地板、塔墙非底、楼板 `by+3`、屋顶 `by+7` |
| `white_wool` | default 2093（新增） | 帐篷顶 `by+3` 4×4 = 16 格 |
| `oak_fence` | 复用既有（默认态；mineshaft 既有字段） | 帐篷四角柱 `by+1..by+2` ×4 |
| `iron_bars` | 复用既有（默认态；stronghold 既有字段） | 四向窗 `by+4`：`(7,1)/(7,7)/(4,4)/(10,4)` |
| `cobblestone` | 复用既有（default 14） | 地基填基、塔台 `by`、塔墙 `by+1` |
| `crafting_table` | 复用既有（default 5109） | 帐篷内 `(2, by+1, 9)` |

- palette 新增 3 字段（`dark_oak_log`/`dark_oak_planks`/`white_wool`）；其余复用既有；必需守卫 7 方块（`dark_oak_log+dark_oak_planks+white_wool+oak_fence+iron_bars+cobblestone+crafting_table`）任一缺失 → 跳过选址（不伪造）。

## 3. 布局（`outpost` 发射）

| 区域 | 范围 | 内容 |
| --- | --- | --- |
| 地基 | 足迹 h+1..by-1 | 圆石 |
| 塔台 `by` | x4..10,z1..7 | 圆石 |
| 帐篷地板 `by` | x1..4,z8..11 | 深色橡木木板 |
| 塔墙 `by+1..by+6` | 环 x/z∈{4,10}, z∈[1,7] | 4 角原木；`by+1` 非角圆石；南门 z=7 x=6..7 的 `by+1..by+2` 空气；`by+4` 窗铁栏；其余木板 |
| 塔内 `by+1..by+6` | x5..9, z2..6 | `by+3` 木板楼板（下层房间 `by+1..2`、上层 `by+4..6`），其余空气；南门 `by+1..2` 通向下层 |
| 塔顶 `by+7` / `by+8` | x4..10,z1..7 | 木板顶；`by+8` 四角原木 |
| 帐篷 `by+1..by+3` | x1..4,z8..11 | 四角橡木栅栏 `by+1..by+2`；`(2,by+1,9)` 工作台；`by+3` 白羊毛顶；其余空气（开放侧） |

- `by=80` → 塔顶 `by+7=87`、角饰 `by+8=88`；相邻足迹外树冠可外伸到 `by+9..+12`（探针仅允许 air/树叶）。
- 注：上层房间（`by+4..by+6`）无楼梯/梯子，需破坏楼板进入（边界）。

## 4. 探针（`tools/server-bench/worldgen_probe.py`，+2 项）

- 地形检查新增 `outpost_here`：区块内 x1..10,z1..11 的 y 60..110 出现 `white_wool` 即判定；`top_name` 例外（足迹内 `cobblestone`/`dark_oak_planks`/`dark_oak_log`/`white_wool`）；`above_ok` 追加 `dark_oak_log`/`dark_oak_planks`/`white_wool`/`oak_fence`/`iron_bars`（`cobblestone`/`crafting_table` 既有）。
- 新增 `features.outposts`：扫描 `gen_chunks` 的 `white_wool`（y 60..110）；`by = min(wool_y)-3`；记录站点。
- 新增 `features.outpost_layout`：
  - 白羊毛集合**精确等于**帐篷顶 4×4（x1..4,z8..11 @ `by+3`，16 格）；
  - `by∈[66,100]` 且 `by == max h`（足迹）；全足迹 `savanna`；`h≤by`；低洼列原地表 `grass_block`/`water` + `h+1..by-1` 圆石；
  - `by` 层：塔台圆石 / 帐篷地板木板 / 其余（`hh==by`→`grass_block`，`hh<by`→air）；
  - 塔墙/门/窗/角柱/室内楼板/屋顶/角饰逐格；帐篷栅栏柱/工作台/空气；上方 `by+8`（除塔顶/帐篷顶/角饰）与 `by+9..+12` 仅 air/树叶（无原木/其它）。
- 实测：`features.outposts PASS {'outposts': [(19, 2, 80)], 'count': 1, 'bad': []}`；`features.outpost_layout PASS {'sites': 1, 'footprint': [10, 11], 'tower': [7, 7], 'tent': [4, 4], 'windows': 4, 'wool': 16, 'bad': []}`。
- 联调：初版按 plains 群系选址，`(0,40)` 因 `village.exists` 被排除、`(-12,-12)` 因水井/金字塔/神庙被排除 → 无站点；改选 **savanna** 并求 salt 457 命中 `(19,2)`（唯一全 savanna 且无其它结构）→ 通过；既有断言全部保持。
- worldgen：**no-bot 97/97（95+2）、full 105/105（103+2）PASS**。

## 5. 回归与重型 `--all`

- **worldgen**：no-bot **97/97**、full **105/105** PASS（`r151-evidence/worldgen-*.log`）。
- **一体 runner `--with-worldgen --with-screen`**：**20/20 PASS（0 FAIL / 0 SKIP）**（`build/rel-r151`，`13:52:19–14:02:34`，exit 0，与 heavy 并发）——
  - A 9：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9；
  - B 9：rel-command-selftest 504、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14；
  - C：worldgen **105/105**、screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 670）。
- **heavy `--all`**：见 §5.1。

### 5.1 重型 `--all`（round 111）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`13:52:09–14:20:50`，exit 0；与一体 runner 并发，归档 `r151-evidence/join-r151-final.log` + roguelike 结果）。

- **13/13 首跑全清洁（`failed=[]`，0 瞬态、0 重试）**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、big-globe、fish-of-thieves。
- `roguelikedungeons`：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`；**`diff_total=25,008`、changed_chunks=12、36/36 断言**。
- 结论：掠夺者前哨世界生成改动无回归；连续两轮 heavy 与 runner 并发仍 13/13 首跑（round 109/110/111 探针与 host 加固稳定）；heavy 不生成/校验前哨（边界）。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `b64c8c3` B4-90）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（palette 3 新字段 + 前哨选址/树排除/塔+帐篷生成）、`tools/server-bench/worldgen_probe.py`（`outpost_here` 例外 + outpost 2 项断言）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续缺失结构（船难/海底神殿/雪屋/林地府邸/堡垒遗迹/海底废墟/埋藏宝藏）；② 前哨玩法（掠夺者/袭击/旗帜/箱子）或世界生成旧边界；③ 探针/回归持续：r148 类失败若再现按 `managed placement FAILED stage=...` 定位；④ round 95 清理。
