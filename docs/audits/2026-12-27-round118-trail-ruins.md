# 第 164 轮（round 118）：古迹废墟（trail ruins：针叶林 9×9 三塔遗迹 1 站点；worldgen 116/116）

- 日期：2026-12-27 22:07–22:55 +08:00
- 目标：objective 第 1 项——世界生成继续补群系限定结构：**古迹废墟（trail ruins）**，仅针叶林 `Biome::Taiga`；本种子 1 站点 `(22,8)`、`base_y=74`；9×9 三塔残墙 + 十字砾石路 + 赤陶/淡蓝赤陶/黄赤陶/棕赤陶/白赤陶残片 + 橡木栅栏 + 苔石/圆石碎块；可考古主题但**无刷子/可疑沙砾/可疑沙子/考古战利品/陶罐**（诚实边界见 §4）。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 118/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 117 基线（`4801886`） | **round 118（本轮，B4-98）** |
| --- | --- | --- |
| 古迹废墟生成 | 无（taiga 仅雪/云杉/草） | **新增**：仅 `Biome::Taiga`；足迹 x∈[0,8], z∈[0,8]（9×9）；区块哈希 1/2（salt 464、y 序 1050）；全足迹 taiga、h∈[63,100]、`base_y=max h∈[68,80]`；避开同区块水井/传送门/村庄/金字塔/女巫小屋/丛林神庙/掠夺者前哨/船难/雪屋/林地府邸；**1 站点 `(22,8)`、`base_y=74`**（h 70..74 全 taiga；全结构哈希不命中） |
| 布局 | — | 低洼列 `packed_mud` 填基；`by`：默认 `coarse_dirt` + 十字 `gravel` 路（行 z=4 / 列 x=4，17 格）+ 西北/东南 `mud_bricks` 3×3 塔基 + 东北 `packed_mud` 3×3 塔基 + 4 碎块（苔石 2/圆石 2）；西北塔（3 高：泥砖 + 赤陶/白赤陶）；东南塔（4 高：泥砖 + 淡蓝赤陶/黄赤陶/白赤陶）；东北塔（2 高：夯土 + 棕赤陶）；by+1 路侧 4 橡木栅栏；`by+1..+4` 先清空再放（防邻树冠/雪层） |
| 精确计数 | — | **136 块**：`mud_bricks` 52、`packed_mud` 15、`coarse_dirt` 33、`gravel` 17、赤陶系 11（`terracotta` 3、`white_terracotta` 3、`light_blue_terracotta` 2、`brown_terracotta` 2、`yellow_terracotta` 1）、`oak_fence` 4、`mossy_cobblestone` 2、`cobblestone` 2（另加地基 `packed_mud` 随地形） |
| 探针 | worldgen 114/114（no-bot 106） | 生成列表 far 增 `(22,8)`（54→55 区块）；`trail_here` 顶层例外 + `above_ok` 追加 8 块；新增 `features.trail_ruins` + `features.trail_ruins_layout`（`by` 由最小砾石 y 反推；12 类方块**逐格期望地图精确比对** + 精确计数 + 地形/夯土填基/上方仅空气或树叶）；**no-bot 108/108、full 116/116 PASS** |
| 回归 | r162 24/24；heavy 13/13 首跑 | **r164 24/24 PASS**（`22:12:03–22:26:11`；worldgen 116、selftest 505、红石 155、screen 19/19）；**heavy 独立运行 13/13 首跑全绿**（`22:26:20–22:55:00`；roguelike diff 25,007、y −60..116、36/36） |

**诚实结论**：针叶林新增一座真实生成的 9×9 三塔遗址（泥砖/夯土/砂土/砾石/五色赤陶/橡木栅栏/苔石/圆石真实方块状态，逐格校验）；但**不含考古玩法**——无刷子（brush）、可疑沙砾/可疑沙子、考古战利品表、陶罐/蜡烛/营火/床/箱子；三塔与路径为自定义布局，非 vanilla 逐块复刻；仅 taiga + 1/2 哈希 + `base_y∈[68,80]`；详见 §4。

## 1. 选址与生成（`native/src/world/worldgen.cpp`）

- **选址**（结构选择阶段、`Mansion` 之后、`地形` 之前；守卫 12 方块）：
  ```cpp
  const std::uint64_t th = hash3(s, cx, 1050, cz, 464);
  if (!well_chunk && !portal.exists && !village.exists && !pyramid.exists
          && !hut.exists && !temple.exists && !outpost.exists && !ship.exists
          && !igloo.exists && !mansion.exists && (th % 2u) == 0) {
      // 足迹 x0..8,z0..8：全 Biome::Taiga、h∈[63,100]、base_y=max h∈[68,80]
  }
  ```
  - 本种子：新增生成区块 `(22,8)` 的 x0..8,z0..8 全 `taiga`，h 70..74 → `base_y=74`；该区块 well/portal/village/pyramid/stronghold/geode/mineshaft/hut/temple/outpost/ship/igloo/trial/ancient/mansion 哈希均不命中；salt 464 命中 → **1 站点**。扫描 -30..30 区块内全 taiga 9×9 候选仅此一处。
  - 树/植被循环在足迹 x0..8,z0..8 跳过（邻树树冠可外伸；`by+1..+4` 先清空避免残叶/雪层）。
- **新 palette（4）**：`mud_bricks`（7558）、`packed_mud`（7557）、`coarse_dirt`（11）、`light_blue_terracotta`（11245）；复用 `gravel`、`terracotta`、`white_terracotta`、`yellow_terracotta`、`brown_terracotta`、`mossy_cobblestone`、`cobblestone`、`oak_fence`。
- **结构**（`by=max h=74`；`put(lx,dy,lz,st)` = 相对 `by`）：
  1. **地基**：足迹内 `hh<by` 的列 `hh+1..by-1` 填 `packed_mud`（不挖地表以下；hh=by 列无填基）。
  2. **`by` 层**：默认 `coarse_dirt`；`z==4 || x==4` → `gravel`（17 格十字路）；`x≤2 && z≤2` → `mud_bricks`（西北塔基）；`x≥6 && z≥6` → `mud_bricks`（东南塔基）；`x≥6 && z≤2` → `packed_mud`（东北塔基）；碎块 `(3,3)(2,6)` 苔石、`(5,3)(5,6)` 圆石。
  3. **`by+1..+4` 清空**后放残墙：
     - 西北塔（3 高）：`by+1` 环 8 格（泥砖；`(2,1)` 泥砖；`(1,2)(2,2)` 赤陶；中心 `(1,1)` 空）；`by+2` 北排 `(0,0)(1,0)(2,0)` + 西排 `(0,1)(0,2)` 泥砖 + `(2,2)` 白赤陶；`by+3` `(0,0)` 泥砖、`(1,0)` 白赤陶、`(0,1)` 赤陶。
     - 东南塔（4 高）：`by+1` 环 8（泥砖 + `(7,6)` 淡蓝赤陶）；`by+2` 环 8（泥砖 + `(8,8)` 黄赤陶）；`by+3` 南/东 L 5 泥砖 `(6,8)(7,8)(8,8)(8,7)(8,6)`；`by+4` `(8,8)` 泥砖、`(8,7)` 淡蓝赤陶、`(7,8)` 白赤陶。
     - 东北塔（2 高）：`by+1` 北排 `(6,0)(7,0)(8,0)` + 西排 `(6,1)(6,2)` 夯土；`by+2` `(6,0)(7,0)` 泥砖 + `(6,1)` 棕赤陶；`by+3` `(6,0)` 夯土、`(7,0)` 棕赤陶。
     - 栅栏：`by+1` `(2,3)(2,5)(6,3)(6,5)` `oak_fence`（路两侧）。
- **地块/高度**：`by=74`（h 70..74）；塔/墙最高 `by+4=78`（东南塔 `(8,8)`）；上方 `by+5..` 仅空气/邻树叶；远高于出生点视野（chunk (22,8) 距出生点 22/8 区块），不影响 bot 高度图。

## 2. 探针（`tools/server-bench/worldgen_probe.py`，+2 项 + 1 生成区块）

- `generated_chunk_list().far` 追加 `(22,8)`（54→55 区块）；该区块仅新增古迹废墟，不影响既有站点/下界/末地。
- 地形：`trail_here`（x0..8,z0..8,y60..95 的 `mud_bricks`）；顶层例外（足迹内 `coarse_dirt/gravel/mud_bricks/packed_mud/mossy_cobblestone/cobblestone`）；`above_ok` 追加 `coarse_dirt, mud_bricks, packed_mud, terracotta, white_terracotta, yellow_terracotta, brown_terracotta, light_blue_terracotta`（`gravel/cobblestone/mossy_cobblestone/oak_fence` 已在）。
- **`features.trail_ruins` / `features.trail_ruins_layout`**：
  - 扫描 `gen_chunks` 的 `mud_bricks`（x0..8,z0..8,y60..95）识别站点；`by = 足迹内最小 gravel y`；要求 `68≤by≤80`。
  - 按与生成相同的规则构建 12 类方块在 `by..by+4` 的**期望地图**（`exp`）并精确比对实际地图（多/少/错位均报错）；精确计数 `TRAIL_COUNTS`（mud_bricks 52 / packed_mud 15 / coarse_dirt 33 / gravel 17 / terracotta 3 / white 3 / light_blue 2 / brown 2 / yellow 1 / oak_fence 4 / mossy 2 / cobble 2，总 136）。
  - 地形：足迹全 `taiga`、`hh≤by`、`max_hh==by`；`hh<by` 处 `h` 顶为自然 `grass_block`/`snow`、`h+1..by-1` 全 `packed_mud`；`by+5..by+8` 足迹仅空气/树叶。
- 实测：`features.trail_ruins PASS {'sites': [(22, 8, 74)], 'count': 1, 'bad': []}`；`features.trail_ruins_layout PASS`（9×9/3 塔/路 17/栅栏 4/泥砖 52/夯土 15/砂土 33/赤陶 3/白 3/淡蓝 2/棕 2/黄 1/`bad=[]`）。
- worldgen：**no-bot 108/108（106+2）、full 116/116（114+2）PASS**；既有结构/群系/下界/末地/高度图/要塞桥/堡垒/府邸/末地船全过。

## 3. 回归与重型 `--all`

- **worldgen**：no-bot **108/108**、full **116/116** PASS（`r164-evidence/`）。
- **runner r164（低负载）**：见 §5.2；**heavy `--all`（独立运行）**：见 §5.1。

### 3.1 重型 `--all`（round 118）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`22:26:20–22:55:00`，exit 0；独立运行、无并发；归档 `r164-evidence/join-r164-final.log`）。

- **13/13 首跑全绿（`failed=[]`）**：
  - 10 个命令/世界内容模组：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、prefab、friends-and-foes、decocraft、big-globe、fish-of-thieves → `root init; at least one world command succeeded`；
  - streams-reflowing、roadweaver → `MOD WIRE DATA ONLY`（wire_only）；
  - roguelikedungeons → `MOD WORLD CONTENT VERIFIED (saved-world region diff)`、**diff 25,007、y −60..116、changed 12、36/36**（105.8s，单次地牢）。
- 连续第三轮（r161/r162/r164）独立运行 13/13 首跑全绿；本轮新增古迹废墟仅 taiga 群系（`(22,8)`，距出生点 22/8 区块），主世界 heavy 不受影响；`rel-command-selftest` 505 与红石 155 断言保持通过。
- 结论：本轮无回归；heavy 稳定 ~29 分钟，runner 低负载 ~14 分钟。

### 3.2 runner r164（低负载）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r164 --log build/tmp/lead17/rel-r164`（`22:12:03–22:26:11`，exit 0，**24/24 PASS，0 FAIL / 0 SKIP**）：

- **A 13**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石合计 155）。
- **B 9**：rel-command-selftest **505/505 PASS**（含 86 全真实执行器断言）、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **116/116**（`features.trail_ruins` `(22,8,74)`、`trail_ruins_layout` 9×9/3 塔/泥砖 52/夯土 15/砂土 33/砾石 17/赤陶系 11/栅栏 4；既有 `bastions`、`mansions`、`end_ship`、下界/末地/高度图全过）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 675）。
- 证据：`build/tmp/lead17/r164-evidence/`（`runrel-full-r164.log`、`rel-r164/*.log`、`rel-r164-results/`、`worldgen-r164/`）。

## 4. 边界（诚实）

1. **静态遗址，非考古玩法**：无刷子（brush）/可疑沙砾/可疑沙子/考古战利品表/陶罐/蜡烛/营火/床/箱子；无 `trail_ruins` 的 4 个 vanilla 塔楼变体与地下埋藏层；无挖掘/塌方/重力。
2. **选址**：仅 taiga；1/2 哈希；全足迹 taiga + h∈[63,100] + `base_y∈[68,80]`；1 站点 `(22,8)`；不跨区块；自定义布局（三塔高度 3/4/2 与路径/碎块位置为设计值，非 vanilla 逐块）。
3. **探针覆盖**：store 级逐格期望地图 + 精确计数 + 地形/填基 + 上方空气/树叶；`(22,8)` 不在 bot 7×7 出生点视野 → 协议层不直接解码;`features` 的 12 类方块中 `terracotta` 等亦被其他结构使用，但站点识别唯一依赖 `mud_bricks`+x0..8,z0..8。
4. **旧边界不变**：13 群系；其余缺失结构（海底神殿/海底废墟/埋藏宝藏/雪屋地下室/试炼密室玩法等）；红石缺口见 round 116 §4；`CommandBridge` >7s、transfer 槽窗口、managed placement r148、round 95 清理；`FabricApiClassLoader.java` 未暂存。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `4801886` B4-97）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（古迹废墟 palette+选址+生成）、`tools/server-bench/worldgen_probe.py`（far +`(22,8)`、例外/above_ok、+2 项断言）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 世界生成：海底废墟/埋藏宝藏（beach 浅层）或雪屋地下室/试炼密室玩法；② `dimensions.nether_deterministic` 覆盖 `(5,5)` 堡垒与 `(22,8)` 古迹重生成一致性；③ 红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；④ `CommandBridge` >7s、transfer 槽窗口、managed placement r148、round 95 清理；⑤ 接近 round 128 时统一差距/阻塞清单审计。
