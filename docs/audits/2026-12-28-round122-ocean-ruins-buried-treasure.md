# 第 173 轮（round 122）：海底废墟（ocean ruins，海滩 7×7）+ 埋藏宝藏（buried treasure，沙下 4 格箱）——worldgen 120→124

- 日期：2026-12-28 01:43–02:40 +08:00
- 目标：objective 第 1 项——继续补海洋/海滩结构缺口：本轮新增**海底废墟**（海滩 7×7 石砖/砂岩残迹，固定 `(17,3)`）与**埋藏宝藏**（海滩 `(18,-1)` 沙下 4 格箱，固定 `(8,8)`），与此前船难（2 站点）、海底神殿（`(-17,-27)`）共同覆盖海洋/海滩结构族；两条目均诚实标注玩法边界（无战利品/无 BlockEntity/静态）。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 122/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 121 基线（`46284fd`） | **round 122（本轮，B4-102）** |
| --- | --- | --- |
| 海底废墟（ocean ruins） | 无（海滩仅船难 `(19,-3)/(17,2)`） | **新增**：固定海滩区块 `(17,3)`、足迹本地 `x∈[9,15], z∈[0,6]`（7×7）；全 `Biome::Beach`、h∈[62,72]（本种子 h 65..65 → `by=65`）；无填基；**59 块**：`mossy_stone_bricks` 24、`stone_bricks` 16、`sand` 4、`sandstone` 4、`chiseled_sandstone` 4、`cut_sandstone` 4、`cracked_stone_bricks` 2、`chiseled_stone_bricks` 1 |
| 埋藏宝藏（buried treasure） | 无 | **新增**：固定海滩区块 `(18,-1)` 本地 `(8,8)`（世界 `(296,-8)`），h=64；`y=h-4=60` 放 `chest`（默认 `facing=north,type=single,waterlogged=false`）；`h-3..h` 保留自然沙层（地表/次表层断言不变）；**无 BlockEntity / 无战利品表 / 无可开启交互**（静态标记箱） |
| 探针 | worldgen 120/120（no-bot 112） | 新增 `oceanruin_here` 顶层例外 + `above_ok` +5；新增 4 项断言：`features.ocean_ruins`、`features.ocean_ruin_layout`（8 类方块逐格期望地图 + 精确计数）、`features.buried_treasures`、`features.buried_treasure_layout`（chest 位置/深度/上方 4 层沙/空气/唯一性）；**no-bot 116/116、full 124/124 PASS** |
| 回归 | r171 31/31；heavy 13/13 首跑 | **r173 31/31 PASS**（`01:48:19–02:05:02`；worldgen **124/124**、selftest 505、红石 155、screen 19/19 RSS 674）；**heavy 独立运行 13/13 首跑全绿**（`02:05:09–02:35:48`；fish 293.0s 一次通过） |

**诚实结论**：新增的是一处真实生成的海滩石砖/砂岩残迹与一只埋在沙下 4 格的静态箱子；**不是完整玩法**——海底废墟无箱子/战利品/海带/珊瑚/溺尸，埋藏宝藏无 BlockEntity/战利品/藏宝图/海洋之心、无法打开产出物品；两处均为固定单站点、自定义布局（非 vanilla 逐块/非哈希分布）。详见 §4。

## 1. 海底废墟（`native/src/world/worldgen.cpp`，`generate_overworld` 末尾）

- **选址**：固定区块 `(17,3)`（已在 `gen_chunks` 生成视图内；无需新增 far 区块）；足迹本地 `x∈[9,15], z∈[0,6]`（7×7）；要求全 `Biome::Beach`、每列 `h∈[62,72]`；本种子该足迹 49 列全 beach、h=65 → `by=max h=65`。该区块与船难 `(19,-3)/(17,2)`、古迹 `(22,8)` 等无重叠。
- **新 palette（3）**：`chiseled_sandstone`、`cut_sandstone`、`chest`（`mossy_stone_bricks`/`cracked_stone_bricks` 已存在，复用；`sandstone/stone_bricks/chiseled_stone_bricks/sand/gravel` 复用）。守卫 9 方块（mossy/cracked/chiseled_sandstone/cut_sandstone/sandstone/stone_bricks/chiseled_stone_bricks/sand/gravel）。
- **布局**（`u=lx-9, v=lz`；按 `by=max h`，低洼列 `h+1..by-1` 填 `gravel`；本站点 h=by 无填基）：
  - `by` 层（默认 `sand`）：
    - 中央 5×5 平台 `u1..5, v1..5`：边环 `mossy_stone_bricks`（16）、内 3×3 `stone_bricks`（8）、中心 `(3,3)` `chiseled_stone_bricks`（1）；
    - 四角 `(0,0)(0,6)(6,0)(6,6)` `stone_bricks`；四边中点 `(0,3)(6,3)(3,0)(3,6)` `mossy_stone_bricks`；
    - 砂岩残块 `(1,0)(5,0)(1,6)(5,6)` `sandstone`；雕纹砂岩 `(2,0)(4,0)(2,6)(4,6)` `chiseled_sandstone`；切制砂岩 `(0,1)(0,5)(6,1)(6,5)` `cut_sandstone`；
    - 其余 `(0,2)(0,4)(6,2)(6,4)` 沙（4）。
  - `by+1`（66）：四角 `mossy_stone_bricks`（4）+ 四边中点 `stone_bricks`（4）。
  - `by+2`（67）：`(0,0)` 与 `(6,6)` `cracked_stone_bricks`（2，残破不对称）。
  - 合计 **59 块**：`mossy_stone_bricks` 24、`stone_bricks` 16、`sand` 4、`sandstone` 4、`chiseled_sandstone` 4、`cut_sandstone` 4、`cracked_stone_bricks` 2、`chiseled_stone_bricks` 1（另有砾石填基随低洼列，本站点 0）。
- **地形**：足迹植被/树排除（`cx==17 && cz==3 && lx∈[9,15] && lz∈[0,6]`）；`top at h` 例外（by 层 7 种块）；`above_ok` 追加 `sand, mossy_stone_bricks, cracked_stone_bricks, chiseled_sandstone, cut_sandstone`；次表层 `h-1..h-3` 自然沙不变（by 层只改 h 及以上/填基在 h+1..by-1，本站点无填基）。

## 2. 埋藏宝藏（`generate_overworld` 末尾，位于海底废墟之后）

- **位置**：固定区块 `(18,-1)`（在 `gen_chunks` 生成视图内），本地 `(8,8)`（世界 `(296,-8)`）；要求 `biome==Beach`、`h∈[62,70]`；本种子 h=64。
- **生成**：`y=h-4=60` 放 `chest`（palette 默认 state；`facing=north, type=single, waterlogged=false`）；`h-3..h`（61..64）为自然沙层（未改动）；不触地表/次表层断言（h-1..h-3 保持沙）。
- **探针**：扫描 `gen_chunks` 的 `chest`（y 55..90；`chest` 此前无任何结构使用，唯一识别）；断言站点 `(18,-1)`、唯一箱、位置 `(8,8)`、`y==h-4`、biome beach、`y=h-3..h` 为 `sand`、`h+1` 为 `air`、`y=60` 为 `chest`；记录 `chest_y=60, surface_h=64, cover_sand=4, loot_or_be=False`。

## 3. 探针（`tools/server-bench/worldgen_probe.py`，+4 项）

- 地形：`oceanruin_here` 检测（`x9..15,z0..6,y60..75` 的 `mossy_stone_bricks`）；`top_name` 例外（足迹内 `sand/mossy_stone_bricks/stone_bricks/chiseled_stone_bricks/sandstone/chiseled_sandstone/cut_sandstone`）；`above_ok` +5（见 §1）。
- `features.ocean_ruins`：扫描 `gen_chunks` 足迹内 `mossy_stone_bricks` 识别站点；`by = min(mossy y)`（本种子 65）；校验 `62≤by≤72`、全 beach、`62≤h≤72`、`hh≤by`、`max_hh==by`、`hh<by` 外自然沙顶+砾石填基、`by+3..by+6` 仅 air/树叶；`by..by+2` 对 8 类方块构建期望地图并**逐格比对** + 精确计数（`OR_COUNTS`，总 59）。
- `features.ocean_ruin_layout`：`{'chunk':[17,3], 'footprint':[7,7], 'mossy_stone_bricks':24, 'stone_bricks':16, 'chiseled_stone_bricks':1, 'cracked_stone_bricks':2, 'sandstone':4, 'chiseled_sandstone':4, 'cut_sandstone':4, 'sand':4}`。
- `features.buried_treasures` + `features.buried_treasure_layout`：见 §2。
- 实测：`ocean_ruins PASS {'sites': [(17, 3, 65)], 'count': 1, 'bad': []}`；`ocean_ruin_layout PASS ...`；`buried_treasures PASS {'sites': [(18, -1, 60, 64)], 'count': 1, 'bad': []}`；`buried_treasure_layout PASS {...}`。
- worldgen：**no-bot 116/116（112+4）、full 124/124（120+4）PASS**；既有结构/地形/下界/末地/高度图/确定性断言全部保持（含 `determinism.new_structures_regenerate`、`nether_deterministic`、`end_deterministic`）。

## 4. 回归与重型 `--all`

- **worldgen**：no-bot **116/116**、full **124/124** PASS（`r173-evidence/`）。
- **runner r173（低负载，31 项）**：见 §4.2；**heavy `--all`（独立运行）**：见 §4.1。

### 4.1 重型 `--all`（round 122）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`02:05:09–02:35:48`，exit 0；独立运行、无并发；归档 `r173-evidence/join-r173-final.log` 与各 slug result）。

- **13/13 首跑全绿（`failed=[]`）**：
  - 10 个命令/世界内容模组：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、prefab、friends-and-foes、decocraft、big-globe、fish-of-thieves（`root init; at least one world command succeeded`）；
  - streams-reflowing、roadweaver：`MOD WIRE DATA ONLY`（wire_only）；
  - roguelikedungeons：`MOD WORLD CONTENT VERIFIED`、**diff 25,014、y −60..116、changed 12、36/36、111.3s**。
- `fish-of-thieves`：**293.0s 一次通过**（`restart.attempts=1、joined=true、exit_code=0`；`feed_attempts=1`；`failed=[]`）；round 121 加固后连续 2 轮 heavy 首跑通过。
- 结论：本轮（仅新增世界生成内容 + 探针断言）无回归；heavy 13/13 首跑全绿。

### 4.2 runner r173（低负载，31 项）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r173 --log build/tmp/lead17/rel-r173`（`01:48:19–02:05:02`，exit 0，**31/31 PASS，0 FAIL / 0 SKIP**）：

- **A 20**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石 155）、cprobe-worldsim PASS、cprobe-fluids2 12/12、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **505/505**、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **124/124**（新增 `features.ocean_ruins` `(17,3,65)`/`ocean_ruin_layout` 59 块、`features.buried_treasures` `(18,-1,60,64)`/`buried_treasure_layout`；既有结构/下界/末地/确定性/高度图全过）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 674）。
- 证据：`build/tmp/lead17/r173-evidence/`（`runrel-full-r173.log`、`rel-r173/*.log`、`rel-r173-results/`、`worldgen-r173/`）。

## 5. 边界（诚实）

1. **海底废墟非完整玩法**：无箱子/战利品/海带/珊瑚/海泡菜/溺尸；无水下埋藏层；无 `ocean_ruins` vanilla 的 warm/cold 变体与 4 种布局；残迹与沙地交错是自定义 7×7 布局；固定单站点 `(17,3)`（非哈希分布、不跨区块）。
2. **埋藏宝藏仅静态箱**：`chest` 无 BlockEntity、无战利品表、无藏宝图/海洋之心、不可开启产出；固定位置 `(8,8)`、固定深度 `h-4`（4 层沙覆盖）；仅单站点 `(18,-1)`；`chest` 默认状态（未按海岸朝向旋转）。
3. **探针覆盖**：两者均在 store 级逐格/逐列校验（`(17,3)/(18,-1)` 位于生成视图但不在 bot 7×7 出生点视野，协议层不直接解码）；`chest` 识别依赖当前无其它结构用 `chest` 的前提。
4. **旧边界不变**：13 群系；其余缺失结构（雪屋地下室、试炼密室玩法、化石等）；红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；命令子语法未全量；`CommandBridge` >7s、transfer 槽窗口、managed placement r148、round 95 清理；`FabricApiClassLoader.java` 未暂存。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `46284fd` B4-101）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（+3 palette：chiseled_sandstone/cut_sandstone/chest；海底废墟/埋藏宝藏生成）、`tools/server-bench/worldgen_probe.py`（+4 项断言、`oceanruin_here` 例外、above_ok +5）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 世界生成继续补缺（雪屋地下室/化石/试炼密室玩法）；② 红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；③ 命令子语法/运行时覆盖审计；④ 接近 round 128 时统一差距/阻塞清单审计（各子系统已实现/缺口/阻塞证据）。
