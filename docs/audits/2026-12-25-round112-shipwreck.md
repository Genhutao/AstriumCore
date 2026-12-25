# 第 153 轮（round 112）：船难（shipwreck：9×9 搁浅木船 2 站点；worldgen 107/107）+ 探针抗并发负载加固

- 日期：2026-12-25（23:01–23:55 +08:00）
- 目标：继续 objective 第 1 项（动态世界生成）。round 108 女巫小屋、110 丛林神庙、111 掠夺者前哨后，本轮补第四种群系限定地表结构——**船难（shipwreck）**：仅 `Biome::Beach`（本种子 2 站点 `(19,-3)`/`(17,2)`），9×9 足迹；9×9 船体（船首北 z=7、船尾南 z=15；39 格船壳：橡木底板/云杉边缘/橡木甲板/船首与桅杆云杉原木/橡木栅栏护栏/白羊毛帆 8 格/船尾 3×3 船舱带门）；低洼列砂岩填基；足迹内禁树/植被；不改地表/次表层/保护层/矿层断言。另：首跑一体 runner 时两探针在并发 heavy 负载下瞬态失败（`rel-dimension` `join failed: None`、`screen-heavy` 准备超 120s），本轮加固后复跑。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 112/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 111 基线（`c51fa56`） | **round 112（本轮，B4-92）** |
| --- | --- | --- |
| 船难生成 | 无 | **新增**：仅 `Biome::Beach`；足迹 x∈[7,15], z∈[7,15]（9×9）；区块哈希 1/2（salt 458，y 序 1020）；要求全足迹沙滩、h∈[63,100]、`base_y=max h∈[63,100]`；避开同区块水井/废弃传送门/村庄/金字塔/女巫小屋/丛林神庙/掠夺者前哨；**2 站点**：`(19,-3)`、`(17,2)`，均 `base_y=65`（h 63..65 全 beach 3） |
| 布局 | — | 砂岩填基；船体 H 39 格 = 船首尖 `(11,7)` + `x10..12@z8` + `x9..13@z9..15`；`by` 橡木底板；`by+1` 边缘云杉木板/内部橡木甲板/桅杆；`by+2` 边缘云杉木板（船首原木）/内部空气/桅杆/船尾 3×3 船舱（北门 `(11,12)` 与舱内 `(11,13)` 空气、墙云杉木板）；`by+3` 边缘橡木栅栏护栏 + 船舱墙；`by+4` 船舱顶 + 白羊毛帆 `z=11 x=9,10,12,13` + 桅杆；`by+5` 帆 + 桅杆；`by+6..by+7` 桅杆；**帆精确 8 格**、桅杆高 7 |
| 探针 | worldgen 105/105 | 地形 `ship_here`（中心 beach + 白羊毛）+ 顶层例外；`outpost_here`/outpost 扫描限定中心 savanna（避免把船帆白羊毛误判为帐篷）；新增 `features.shipwrecks` + `features.shipwreck_layout`（逐格 by/by+1..+7/上方）；**no-bot 99/99、full 107/107 PASS** |
| 回归 | 一体 runner 20/20；heavy 13/13 首跑 | 首跑 runner 18/20（并发 heavy 负载下 `rel-dimension`/`screen-heavy` 两瞬态）→ **探针加固**（`connect` 对 `bot.error is None` 重试 + 90s 总时限；`screen_heavy` 准备超时 120→300s）→ 低负载复跑 **20/20 PASS**（§5.2）；heavy **13/13 首跑全清洁**（roguelike diff 25,008、36/36）（§5.1） |

**诚实结论**：船难作为**真实生成的地表静态残骸**落地（橡木/云杉木板、云杉原木、橡木栅栏、白羊毛、砂岩真实方块状态 + 逐格布局校验，2 站点，地表/树/矿/保护层断言全过）；但**不是沉船玩法**——无箱子/战利品/藏宝图/货物/水/海草/溺尸/水下变体；自定义 9×9 布局（非 vanilla 逐块复刻）；详见 §4。另：并发 heavy 下两处 runners 探针瞬态已定位为负载/就绪等待而非世界生成/运行时回归，加固后复跑验证。

## 1. 选址（`native/src/world/worldgen.cpp`）

```cpp
const std::uint64_t sh = hash3(s, cx, 1020, cz, 458);
if (!well_chunk && !portal.exists && !village.exists && !pyramid.exists
        && !hut.exists && !temple.exists && !outpost.exists && (sh % 2u) == 0) {
    // 足迹 x∈[7,15], z∈[7,15]：全 Biome::Beach、h∈[63,100]、base_y=max h∈[63,100]
    if (ok && base_y >= 63 && base_y <= 100) { ship.exists = true; ship.base_y = base_y; }
}
```
- 选址在结构选择阶段（地形发射前、`Outpost` 之后）；与其它地表结构互斥（用 `portal.exists` 而非 `portal_chunk`：`(17,2)` portal 哈希命中但中心为沙滩 → `portal.exists=false`，不阻挡船难）。
- 本种子：`(17,2)` 中心 beach、x7..15/z7..15 全 beach（h 63..65 → `base_y=65`），portal/village/pyramid/hut/temple/outpost 均未成立 → 命中；`(19,-3)` 中心 beach、x7..15/z7..15 全 beach（h 63..65 → `base_y=65`），village/temple/outpost 哈希命中但三者均未在该沙滩区块成立（`exists=false`）→ 也命中。→ **2 站点** `(19,-3)`、`(17,2)`。
- 发射顺序：base → 紫水晶洞 → 矿井 → 要塞 → 试炼密室 → 远古城市 → 地表植被/树 → 水井/传送门/村庄/金字塔 → 女巫小屋 → 丛林神庙 → 掠夺者前哨 → **船难** → `return 0`。
- 树木/植被循环新增 `ship.exists && 7≤lx≤15 && 7≤lz≤15 → continue`；邻树树冠可外伸（探针允许 air/树叶，禁止原木）。
- 地形：足迹低洼列 `h+1..base_y-1` 填砂岩；`base_y` 起铺底板/船体/船尾；不挖地表以下、不动保护层 `[h-7,h]`/次表层 `h-1..h-3`；`base_y=max h` 保证无列高于船底。

## 2. 方块集合（全部复用既有 palette 字段，本轮 **0 新字段**）

| 方块 | 既有来源 | 用途 |
| --- | --- | --- |
| `oak_planks` | 村庄（既有） | 船体底板 `by`、甲板 `by+1` 内部、船舱顶 `by+4` |
| `spruce_planks` | 女巫小屋（既有） | 船体边缘 `by+1..by+2`、船舱墙 `by+2..by+3` |
| `spruce_log` | 女巫小屋（既有，`axis=y`） | 桅杆 `(11,by+1..by+7,11)` 高 7、船首 `(11,by+2,7)` |
| `oak_fence` | 矿井（既有） | 船体边缘护栏 `by+3` |
| `white_wool` | 掠夺者前哨（round 111 新增） | 帆 `z=11, x=9,10,12,13, y=by+4..by+5`（8 格） |
| `sandstone` | 水井/金字塔（既有） | 低洼列地基填基 `h+1..by-1` |

- 必需守卫 6 方块（`oak_planks+spruce_planks+spruce_log+oak_fence+white_wool+sandstone`）任一缺失 → 跳过选址（不伪造）。

## 3. 布局（`ship` 发射）

| 区域 | 范围 | 内容 |
| --- | --- | --- |
| 地基 | 足迹 h+1..by-1 | 砂岩 |
| 船体 H（39 格） | 船首尖 `(11,7)`；`x10..12,z8`；`x9..13,z9..15` | — |
| 底板 `by` | H 39 格 | 橡木木板 |
| `by+1` | H：边缘云杉木板 / 内部橡木甲板；`(11,11)` 桅杆原木 | 甲板层 |
| `by+2` | 边缘云杉木板（船首 `(11,7)` 原木）/ 内部空气 / 桅杆；船尾 C `x10..12,z12..14`：北门 `(11,12)` 空气、舱内 `(11,13)` 空气、其余云杉木板 | 舱墙/门 |
| `by+3` | 边缘橡木栅栏护栏 / 内部空气 / 桅杆；C 墙云杉木板（`(11,13)` 空气） | 护栏/舱墙 |
| `by+4` | C 顶 3×3 橡木木板；帆 `x=9,10,12,13 @ z=11` 白羊毛；`(11,11)` 桅杆 | 舱顶/下帆 |
| `by+5` | 帆同 4 格；`(11,11)` 桅杆 | 上帆 |
| `by+6..by+7` | `(11,11)` 桅杆 | 桅杆顶 |
| 帆精确集合 | `(x, by+4..by+5, 11)`，x∈{9,10,12,13} | **8 格** |

- `by=65` → 船底 65、甲板 66、船舱/护栏 67..68、船顶/下帆 69、上帆 70、桅杆顶 72；上方 `by+8..by+11`（73..76）足迹内仅 air/树叶。
- 注：仅 1 处 `(11,11)` 桅杆柱（穿透甲板/帆至 by+7）；船体无楼梯/梯子（甲板 `by+1` 与 `by` 底板之间封闭；船舱门在甲板层 `(11,by+2,12)`）；船壳内部 `by+1` 甲板封闭不可入舱底（边界）。

## 4. 探针（`tools/server-bench/worldgen_probe.py`，+2 项 + 防误判）

- 地形检查新增 `ship_here`：区块中心 `beach` 且 x7..15,z7..15 的 y 60..110 出现 `white_wool`；`top_name` 例外（足迹内 `oak_planks`/`spruce_planks`/`spruce_log`/`white_wool`）；`above_ok` 已含所需方块（oak_planks/spruce_planks/spruce_log/oak_fence/white_wool/sandstone）无需新增。
- 修正 `outpost_here` 与 outpost 扫描：限定区块中心 `savanna`（船帆白羊毛位于 x7..15,z7..15；旧扫描 x1..10,z1..11 会把 `(19,-3)`/`(17,2)` 的船帆误判为前哨帐篷 → `features.outposts` 误 FAIL；修正后 outposts 仅 `(19,2)`）。
- 新增 `features.shipwrecks`：中心 beach 的 `gen_chunks` 中扫白羊毛（y 60..110）；`by = min(wool_y)-4`；记录站点。
- 新增 `features.shipwreck_layout`：
  - 白羊毛集合**精确等于**帆 8 格（`by+4..+5 @ z=11, x=9,10,12,13`）；
  - `by∈[63,100]` 且 `by == max h`（足迹）；全足迹 `beach`；`h≤by`；低洼列原地表 `sand` + `h+1..by-1` 砂岩；
  - `by` 层：H 格橡木木板；非 H（`hh==by`→`sand`，`hh<by`→air）；
  - `by+1..by+7` 逐格：H 边缘/内部、船首原木、桅杆 7 高、护栏、船舱墙/门/舱内、舱顶、帆 8 格；
  - 上方 `by+8..by+11` 足迹内仅 air/树叶。
- 实测：`features.shipwrecks PASS {'shipwrecks': [(19, -3, 65), (17, 2, 65)], 'count': 2, 'bad': []}`；`features.shipwreck_layout PASS {'sites': 2, 'footprint': [9, 9], 'hull': 39, 'sail': 8, 'mast_h': 7, 'cabin': [3, 3], 'door': [11, 12], 'bad': []}`。
- 联调：`(19,-3)` 帆被 outpost 扫描误判 → outpost 限定中心 savanna 后通过；探针 `ys[by+4]` 漏默认值致 KeyError → 补 `else: ys[by+4]='oak_planks' if in_cabin else 'air'`。
- worldgen：**no-bot 99/99（97+2）、full 107/107（105+2）PASS**。

## 5. 回归与重型 `--all`

- **worldgen**：no-bot **99/99**、full **107/107** PASS（`r152-evidence/worldgen-*.log`）。
- **一体 runner 首跑（与 heavy 并发，`build/rel-r152`，`23:10:25–23:23:17`，exit 1）**：**18/20**——`rel-dimension` FAIL（`RuntimeError: join failed: None`：bot 3s 就绪等待超时且 `bot.error=None`，`connect` 视作致命直接抛错）；`screen-heavy` FAIL（limited-host 1024MiB/4 核准备 `p.wait(timeout=120)` 超时）；其余 18 项 PASS（含 worldgen 107/107、managed-early 9、container 66、end-portal 17）。
- **探针加固（本轮入库）**：
  - `container_round2_probe.connect`：`bot.error is None`（就绪超时无错误）按瞬态重试（关闭后 0.3s 重连），加总时限 90s；保留 `'正在启动'` 重试；其它错误仍立即抛。
  - `screen_heavy.py`：limited-host 准备超时 `120 → 300s`（判定标准不变）。
- **low-load 复跑**：见 §5.2。
- **heavy `--all`**：见 §5.1。

### 5.1 重型 `--all`（round 112）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`23:10:15–23:45:25`，exit 0；与首跑 runner 并发至 23:23，归档 `r152-evidence/join-r152-final.log` + roguelike 结果）。

- **13/13 首跑全清洁（`failed=[]`，0 瞬态、0 重试）**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、big-globe、fish-of-thieves。
- `roguelikedungeons`：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`；**`diff_total=25,008`、changed_chunks=12、36/36 断言**。
- 结论：船难世界生成改动无回归；heavy 自身在与 runner 并发下仍 13/13 首跑；round 112 的两个 runner 瞬态来自 `dimension_probe` 的 join 等待与 `screen_heavy` 的限速 host 准备超时（探针侧，已加固），heavy 侧无瞬态。heavy 不生成/校验船难（边界）。

### 5.2 一体 runner 低负载复跑（round 112 最终）

- 低负载（heavy 已结束）命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r152b --log build/tmp/lead17/rel-r152b`，`23:45:46–23:56:15`，exit 0。
- **20/20 PASS（0 FAIL / 0 SKIP）**：
  - A 9：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9；
  - B 9：rel-command-selftest 504、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、**rel-dimension 14（含下界/末地/自定义维度）**；
  - C：worldgen **107/107**（`features.shipwrecks`：`[(19,-3,65),(17,2,65)]`、`shipwreck_layout`：9×9/39 船体/8 帆/7 桅杆/3×3 船舱）、screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 666）。
- 结论：首跑两瞬态（`rel-dimension` join 超时、`screen-heavy` 准备超时）均为并发 heavy 下的探针等待问题；`connect`/`screen_heavy` 加固后低负载全量 20/20 通过，世界生成/运行时/重载无回归。并发压力下这两处探针是否不再瞬态，留待后续并发 heavy 轮次观察（`connect` 90s 重试 + screen 300s 超时已入库）。
- 证据：`r152-evidence/rel-r152-firstrun-results`（首跑 18/20 日志）、`r152-evidence/rel-r152b-results`（最终 20/20）、`worldgen-r152/result.json`。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `c51fa56` B4-91）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（船难选址/树排除/船体+帆+船舱生成；0 新 palette 字段）、`tools/server-bench/worldgen_probe.py`（`ship_here` 例外、outpost 限定 savanna、shipwreck 2 项）、`tools/server-bench/container_round2_probe.py`（connect 重试/90s）、`tools/server-bench/screen_heavy.py`（准备超时 300s）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续缺失结构（海底神殿/雪屋/林地府邸/堡垒遗迹/海底废墟/埋藏宝藏/试炼密室玩法）；② 船难玩法（箱子/藏宝图/货物）或世界生成旧边界；③ 探针/回归：`connect`/`screen` 加固后观察并发 heavy 稳定性；r148 类失败若再现按 `managed placement FAILED stage=...` 定位；④ round 95 清理。
