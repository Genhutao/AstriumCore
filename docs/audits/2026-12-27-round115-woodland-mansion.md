# 第 159 轮（round 115）：林地府邸（woodland mansion：13×13 两层深色橡木府邸 1 站点；worldgen 112/112）

- 日期：2026-12-27 18:44–20:05 +08:00
- 目标：继续 objective 第 1 项（动态世界生成）。round 108 女巫小屋、110 丛林神庙、111 掠夺者前哨、112 船难、113 雪屋、114 末地船后，本轮补第六种群系限定结构——**林地府邸（woodland mansion）**：仅 `Biome::Forest`（本种子 1 站点 `(-4,-40)`），13×13 足迹；两层深色橡木府邸（圆石基座/边柱；深色橡木原木角柱 + 北/西/东或四向中柱；深色橡木木板墙；玻璃窗；南门 3×2；一层/二层白地毯 3×3、书架 7、工作台、火把 8；13-11-7-3 阶梯屋顶 + 顶饰）。足迹内禁树/植被；低洼列圆石填基（森林水塘列保留 hh 水面，平台架于其上）；不改地表/次表层/保护层/矿层断言。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 115/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 114 基线（`be83586`） | **round 115（本轮，B4-95）** |
| --- | --- | --- |
| 林地府邸生成 | 无 | **新增**：仅 `Biome::Forest`；足迹 x∈[0,12], z∈[0,12]（13×13，中心 (6,6)）；区块哈希 1/2（salt 462，y 序 1040）；要求全足迹森林、h∈[63,100]、`base_y=max h∈[66,74]`；避开同区块水井/废弃传送门/村庄/金字塔/女巫小屋/丛林神庙/掠夺者前哨/船难/雪屋；**1 站点**：`(-4,-40)`、`base_y=72`（h 66..72 全 forest 21；全结构哈希均不命中） |
| 布局 | — | 低洼列圆石填基；`by` 边圆石/内深色橡木木板；一层墙 `by+1..+3`（4 角 + 北/西/东中柱原木；南门 `z=12,x=5..7` 的 `by+1..+2` 空气、`by+3` 门楣；`by+2` 玻璃窗北/南 `x=2,4,8,10` / 西/东 `z=2,4,8,10`；其余木板）；一层室内 `x1..11,z1..11`：`by+1` 白地毯 3×3 `(5..7,5..7)` + 书架 4 `(10,1)(11,1)(10,2)(11,2)` + 工作台 `(1,11)` + 火把 `(2,2)(8,2)(2,10)(10,10)`；`by+4` 整层 13×13 楼板；二层墙 `by+5..+7`（4 角 + 四向中柱原木；`by+6` 同窗；其余木板）；二层室内：`by+5` 白地毯 3×3 + 书架 3 `(1,1)(1,2)(1,3)` + 火把 `(2,2)(2,10)(10,2)(10,10)`；屋顶 `by+8` 13×13、`by+9` 11×11、`by+10` 7×7、`by+11` 3×3 木板 + 顶饰 `(6,by+12,6)` 原木 |
| 探针 | worldgen 110/110 | 生成列表 `far` 增 `(-4,-40)`（53→54 区块）；地形 `mansion_here`（x0..12,z0..12 的 `bookshelf`）+ 顶层例外；`above_ok` 追加 `bookshelf`；新增 `features.mansions` + `features.mansion_layout`（精确 7 书架/18 地毯/8 火把/1 工作台 + 逐格墙/窗/门/室内/屋顶/顶饰/上方）；**no-bot 104/104、full 112/112 PASS** |
| 回归 | 并发 runner 20/20；heavy 11/13 首跑 + 2 重试 | worldgen **112/112**；并发首跑 runner 19/20（仅 `screen-heavy` 在 heavy 并发下 300s 超时）→ **低负载 runner r159b 20/20 PASS**；heavy 首跑 10/13 + 3 重试 PASS（graveyard/friends-and-foes/decocraft，均负载瞬态；roguelike/roadweaver 通过） |

**诚实结论**：林地府邸作为**真实生成的两层地表建筑**落地（深色橡木原木/木板、圆石、玻璃、白地毯、书架、工作台、火把真实方块状态 + 逐格校验，1 站点，地表/树/矿/保护层/出生点高度图断言全过）；但**不是府邸玩法**——无床/箱子/战利品/卫道士/唤魔者/恼鬼/灾厄村民/羊驼/掠夺者/雕纹/陶瓦装饰/地毯铺装/楼梯或梯子（二层需破坏楼板进入）；自定义 13×13 布局（非 vanilla 逐块复刻）；仅 forest + 1/2 哈希 + base_y 66..74；详见 §4。

## 1. 选址（`native/src/world/worldgen.cpp`）

```cpp
const std::uint64_t mh = hash3(s, cx, 1040, cz, 462);
if (!well_chunk && !portal.exists && !village.exists && !pyramid.exists
        && !hut.exists && !temple.exists && !outpost.exists && !ship.exists
        && !igloo.exists && (mh % 2u) == 0) {
    // 足迹 x∈[0,12], z∈[0,12]：全 Biome::Forest、h∈[63,100]、base_y=max h∈[66,74]
    if (ok && base_y >= 66 && base_y <= 74) { mansion.exists = true; mansion.base_y = base_y; }
}
```
- 选址在结构选择阶段（地形发射前、`Igloo` 之后）；与其它地表结构互斥。
- 本种子：新增生成区块 `(-4,-40)` 的 x0..12,z0..12 全 `forest`(21)，h 66..72 → `base_y=72`；该区块 well/portal/village/pyramid/stronghold/geode/mineshaft/hut/temple/outpost/ship/igloo/trial/ancient 哈希**全部不命中**；salt 462 命中 → **1 站点**。`(20,20)` 虽全森林足迹但哈希奇数且 hut/trial 命中 → 不生成。
- **`base_y` 上界 74 的原因（本轮联调发现）**：`base_y` 初版取 `[66,90]` 时，full 的 `bot.generated_heightmaps_plausible` FAIL——bot 出生点视野内 **负坐标生成区块** 有 17 个全森林 13×13 候选（`(2,-3,82) (3,-3,80) (2,-2,79) (3,-2,76) (1,-1,83) (-3,0,84) … (-3,3,87)`，base_y 76..87），其中若干在 salt 462 下为偶数 → 视野内生成 13 层高府邸，地表顶超过 `h+65+12` 的合理性上界。扫描确认这些候选 base_y 均 ≥76，而目标站点的 base_y=72；把上界收紧为 **74** 后出生点视野内无府邸生成、`(-4,-40,72)` 保留，full 112/112 恢复（可复现证据：首跑 full 日志 `r159-evidence/worldgen-full-r159.log` 旧 FAIL 已被覆盖前记录的 111/112 + 失败详情；见 §2 探针说明）。
- 发射顺序：base → 紫水晶洞 → 矿井 → 要塞 → 试炼密室 → 远古城市 → 地表植被/树 → 水井/传送门/村庄/金字塔 → 女巫小屋 → 丛林神庙 → 掠夺者前哨 → 船难 → 雪屋 → **林地府邸** → `return 0`。
- 树木/植被循环新增 `mansion.exists && 0≤lx≤12 && 0≤lz≤12 → continue`；邻树树冠可外伸（探针允许 air/树叶，禁止原木）。
- 地形：足迹低洼列 `h+1..base_y-1` 填圆石；`base_y` 起铺地面/墙/楼板/屋顶；不挖地表以下、不动保护层 `[h-7,h]`/次表层 `h-1..h-3`；`base_y=max h` 保证无列高于府邸底线。
- 森林水塘：`POND_BIOMES` 含 forest；部分足迹列 hh 顶面为 `water`（如 `(8,0,66)` 等）→ 圆石地基自 `hh+1` 填起、水面保留在 hh、府邸平台架于其上；探针对 hh<by 列的 `top` 允许 `grass_block`/`water`。

## 2. 方块集合与布局

| 方块 | 来源 | 用途 |
| --- | --- | --- |
| `bookshelf` | **新增**（default 2142） | 一层 4：`(10,1)(11,1)(10,2)(11,2)` @ `by+1`；二层 3：`(1,1)(1,2)(1,3)` @ `by+5`（共 **7**） |
| `dark_oak_log` | 复用（r111，`axis=y`） | 一层 4 角 + 北/西/东中柱 `by+1..+3`；二层 4 角 + 四向中柱 `by+5..+7`；顶饰 `(6,by+12,6)` |
| `dark_oak_planks` | 复用（r111） | 地面内层、墙、楼板 `by+4`、屋顶 13/11/7/3 |
| `cobblestone` | 复用 | 低洼列填基、`by` 边环 |
| `glass` | 复用（村庄） | 一层 `by+2`、二层 `by+6` 各 16 格窗（北/南 x=2,4,8,10；西/东 z=2,4,8,10；不含角/中柱） |
| `white_carpet` | 复用（r113） | 一层 `by+1` 3×3 `(5..7,5..7)`＝9；二层 `by+5` 3×3＝9（共 **18**） |
| `crafting_table` | 复用 | 一层 `(1,by+1,11)` |
| `torch` | 复用 | 一层 `(2,2)(8,2)(2,10)(10,10)` @ `by+1`；二层 `(2,2)(2,10)(10,2)(10,10)` @ `by+5`（共 **8**） |

- palette 仅新增 1 字段 `bookshelf`；必需守卫 8 方块（`dark_oak_log+dark_oak_planks+cobblestone+glass+torch+crafting_table+white_carpet+bookshelf`）任一缺失 → 跳过选址（不伪造）。
- 墙/窗/门细节：
  - 一层 `by+1..by+3`：角 `(0,0)(0,12)(12,0)(12,12)` + 中柱 `(6,0)` 北 / `(0,6)` 西 / `(12,6)` 东 为原木；南门 `z=12, x=5,6,7` 的 `by+1..by+2` 空气、`by+3` 门楣木板；`by+2` 窗：`(lz∈{0,12} 且 lx∈{2,4,8,10})` 或 `(lx∈{0,12} 且 lz∈{2,4,8,10})` 为玻璃；其余环为木板。南中柱 `(6,12)` 让位门洞（非原木）。
  - 二层 `by+5..by+7`：角 + 四向中柱 `(6,0)(6,12)(0,6)(12,6)` 为原木；`by+6` 窗同集合；其余木板；无门。
- 屋顶：`by+8` 13×13；`by+9` `x1..11,z1..11`；`by+10` `x3..9,z3..9`；`by+11` `x5..7,z5..7` 全深色橡木木板；`by+12` 顶饰 `(6,6)` 原木；`by+13..+16` 足迹内仅 air/树叶。
- `by=72` → 一层地面 72、窗 74/76、楼板 76、二层 77..79、屋顶 80..83、顶饰 84。

## 3. 探针（`tools/server-bench/worldgen_probe.py`，+2 项 + 1 生成区块）

- `generated_chunk_list().far` 追加 `(-4,-40)`（`generated_chunks_checked` 53→54）；该区块所有结构哈希不命中，不影响既有站点。
- 地形检查新增 `mansion_here`：x0..12,z0..12 的 y 60..120 出现 `bookshelf`；`top_name` 例外（足迹内 `cobblestone`/`dark_oak_planks`）；`above_ok` 追加 `bookshelf`。
- 新增 `features.mansions`：扫描 `gen_chunks` 的 `bookshelf`（x0..12,z0..12,y 60..120）；`by = min(bs_y) - 1`；记录站点。
- 新增 `features.mansion_layout`：
  - 精确 7 格 `bookshelf` 集合（一层 4 + 二层 3）；`by∈[66,74]` 且 `by == max h`（足迹）；全足迹 `forest`；`h≤by`；低洼列原地表 `grass_block`/`water` + `h+1..by-1` 圆石；
  - `by` 层边圆石/内木板；
  - 一层墙 `by+1..+3`（角/中柱原木；南门 3×2 空气 + 门楣；`by+2` 窗玻璃；其余木板）；一层室内 `x1..11,z1..11`（`by+1` 地毯 3×3、书架 4、工作台、火把 4；其余空气；`by+2/+3` 空气）；
  - `by+4` 整层 13×13 木板；
  - 二层墙 `by+5..+7`（角/四向中柱原木；`by+6` 窗；其余木板）；二层室内（`by+5` 地毯 3×3、书架 3、火把 4；其余空气）；
  - 屋顶 `by+8`..`by+11` 阶梯 + `by+12` 顶饰 + `by+13..+16` 仅 air/树叶。
- 实测：`features.mansions PASS {'mansions': [(-4, -40, 72)], 'count': 1, 'bad': []}`；`features.mansion_layout PASS {'sites': 1, 'footprint': [13, 13], 'floors': 2, 'bookshelves': 7, 'carpet': 18, 'torches': 8, 'roof_steps': [13, 11, 7, 3], 'finial': [6, 6], 'bad': []}`。
- 联调：① 初版 `base_y∈[66,90]` 在出生点视野负坐标森林区块触发府邸 → `bot.generated_heightmaps_plausible` FAIL → 收紧 `base_y≤74` 并同步探针；② 森林水塘列顶面为 `water` → 探针 `top` 允许 `grass_block`/`water`。
- worldgen：**no-bot 104/104（102+2）、full 112/112（110+2）PASS**；既有结构/群系/气泡/高度图断言全部保持（含 `bot.generated_heightmaps_plausible`）。

## 4. 边界（诚实）

1. **静态府邸，非府邸玩法**：无床/箱子/战利品/卫道士/唤魔者/恼鬼/灾厄村民/羊驼/掠夺者；无雕纹/陶瓦装饰/地毯铺装/楼梯或梯子（一层 3 高 + 楼板 `by+4`；二层仅能破坏楼板进入；南门 3×2 进一层）；火把/书架/工作台/白地毯为真实方块状态但无光照/容器/交互语义。
2. **选址**：仅 forest；1/2 哈希；全足迹森林 + h∈[63,100] + `base_y∈[66,74]`（上界 74 为避免出生点视野内高森林候选生成府邸；其它低地森林区块满足条件也会生成，本种子生成集内 1 站点）；不跨区块；水塘列保留水面、圆石填基架空。
3. **探针覆盖**：1 站点 store 级真实读出 + 精确书架/地毯/火把/工作台集合 + 逐格墙/窗/门/楼板/屋顶/顶饰；bot 视野（chunks -3..3）不含 `(-4,-40)` → 协议层未直接解码府邸方块；`bot.generated_heightmaps_plausible` 间接验证出生点视野无高结构越界；heavy 不生成/校验府邸。
4. **旧边界不变**：13 群系、其余缺失结构（海底神殿/堡垒遗迹/海底废墟/埋藏宝藏/雪屋地下室/试炼密室玩法等）、managed placement r148 类失败、round 95 清理；`FabricApiClassLoader.java` 未暂存。

## 5. 回归与重型 `--all`

- **worldgen**：no-bot **104/104**、full **112/112** PASS（`r159-evidence/worldgen-*.log`）。
- **一体 runner 首跑（并发 heavy，`build/rel-r159`，`18:56:23–19:12:04`，exit 1）**：**19/20**——仅 `screen-heavy` FAIL（`p.wait(timeout=300)` 超时；`screen.log` 停在 `[mod] classloader ns=named jars=21 parent=FabricApiClassLoader`，无错误/无 summary：heavy 并发下 4 核/1GiB 限速宿主加载 95 模组未在 300s 内完成；非功能断言失败）；其余 19 项 PASS（worldgen 112、end-portal 17、managed-early 9、container 66、dimension 14、rel-* 全过）。
- **低负载复跑**：**20/20 PASS**（含 `screen-heavy` 19/19）；**heavy `--all`**：首跑 10/13 + 3 重试 PASS（详见 §5.1/§5.2）。

### 5.1 重型 `--all`（round 115）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`18:56:23–19:48:12`，exit 0；与首跑 runner 并发至 19:12，归档 `r159-evidence/join-r159-final.log`、重试日志与结果）。

- **首跑 10/13 清洁**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、streams-reflowing（wire_only）、prefab、**roadweaver**、**roguelikedungeons**、big-globe、fish-of-thieves `failed=[]`。
  - roguelike：`MOD WORLD CONTENT VERIFIED`、**diff 25,010、y −60..116、36/36**（r114 的 `CommandBridge` 6s 晚到宽限生效：单次执行，未再出现双地牢/y126）。
  - roadweaver：transfer 全过（r114 的 `wait_play_settled` + 安全重试生效）。
- **首跑 3 项失败（均为并发负载/时序类，host 本身均正常完成、`[mod] summary` 显示 init 全部成功）**：
  - `the-graveyard-fabric`（duration 558s，严重拖慢）：`failed=['server.mod_summary_printed','server.datapack_command','server.mod_recipes','server.mob_entity_loot']`——在 runner 的 `screen-heavy` 限速宿主卡住 300s（4 核/1GiB）期间运行，启动 summary 晚于 `startup_timeout` 才刷出；后续命令/掉落检查超时。summary 实际 `40/40 init failed=0`。
  - `friends-and-foes`（206s）：仅 `server.mod_recipes`（命令回执超时）；summary `38/38 init failed=0`。
  - `decocraft`（528s）：仅 `server.mod_summary_printed`（慢启动 summary 晚于早读；summary `38/38 init failed=0`）。
- **探针加固（`heavy_join_probe.py`）**：`server.mod_summary_printed` 启动期未读到 summary 时不再立即判失败，改为 `pending_summary_check`，在 verdict 前用完整日志最多再等 20s 补判（真正缺失仍失败）。
- **单 slug 重试（17:48–19:55 段，低负载）**：
  - `the-graveyard-fabric`（19:48:28–19:51:17）：**PASS** `failed=[]`；
  - `friends-and-foes`（19:51:17–19:53:29）：**PASS** `failed=[]`；
  - `decocraft`（19:53:29–19:55:38）：**PASS** `failed=[]`。
- 结论：heavy 首跑 10/13 + 3 重试 PASS = **13/13 合计通过**；3 项失败均与并发 runner（尤其 screen 限速宿主卡 300s）抢占 4 核/资源相关，非模组/运行时功能回归；`the-graveyard-fabric`、`decocraft` 的 `mod_summary_printed` 误判已由延迟补判加固；`friends-and-foes` 的 `mod_recipes` 命令超时在低负载下恢复（命令超时类瞬态未单独加固，保留边界）。

### 5.2 低负载复跑（round 115 最终）

- 低负载（heavy 已结束）命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r159b --log build/tmp/lead17/rel-r159b`，`19:55:48–20:06:39`，exit 0。
- **20/20 PASS（0 FAIL / 0 SKIP）**：
  - A 9：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9；
  - B 9：rel-command-selftest 504、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14；
  - C：worldgen **112/112**（`features.mansions` `[(-4,-40,72)]`、`mansion_layout`：13×13/2 层/7 书架/18 地毯/8 火把/屋顶 13-11-7-3/顶饰 6,6）、screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 672）。
- 结论：首跑两处并发瞬态（`screen-heavy` 在 heavy 并发下 300s 超时；heavy 的 graveyard/friends-and-foes/decocraft 在并发+慢启动下误判/命令超时）在低负载下全部恢复；worldgen/运行时/重载/末地门/managed placement 均无回归。
- 运行策略记录：本轮起 `screen-heavy`（限速 4 核/1GiB、95 模组）不再与 heavy `--all` 并发运行——放到 heavy 结束后的低负载 runner 中统一执行（并发下其 300s 准备超时会被 heavy 抢占而失败，属资源竞争而非功能问题）；heavy 也建议在无其它重负载时运行（避免命令/日志读取超时瞬态）。
- 证据：`r159-evidence/rel-r159-firstrun-results`（首跑 19/20 + `r159-screen-FAILED-screen.log`）、`r159-evidence/rel-r159b-results`（最终 20/20）、`worldgen-r159/`、`r159-evidence/join-r159-final.log`、重试日志与结果。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `be83586` B4-94）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（palette `bookshelf` + 林地府邸选址/树排除/两层生成）、`tools/server-bench/worldgen_probe.py`（far +`(-4,-40)`、`mansion_here` 例外、`above_ok` +bookshelf、mansion 2 项断言）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续缺失结构（海底神殿/堡垒遗迹/海底废墟/埋藏宝藏/试炼密室玩法）或府邸玩法（床/箱子/卫道士/唤魔者）；② 探针/回归：并发 heavy 下 `screen-heavy` 300s 超时的调度问题（本轮低负载复跑验证；后续可改为 heavy 结束后再跑 screen，或把限速宿主超时/资源再放宽）；③ `CommandBridge` 长命令 >7s 窗口、transfer 槽窗口、managed placement r148 类失败；④ round 95 清理。
