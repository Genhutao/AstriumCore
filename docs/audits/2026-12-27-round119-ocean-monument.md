# 第 166 轮（round 119）：海底神殿（ocean monument：海洋 15×15 阶梯海晶石神殿；worldgen 118/118）

- 日期：2026-12-27 22:55–23:45 +08:00
- 目标：objective 第 1 项——世界生成补**海洋结构**缺口：海底神殿（ocean monument）。此前海洋仅有海床/水柱/海带？无（本 worldgen 海洋仅地形+水）；本轮新增固定海洋区块 `(-17,-27)`、15×15 阶梯海晶石神殿（海晶石/海晶石砖/暗海晶石/海晶灯 4 新方块），结构 y=54..62 位于水面 63 之下、**不破坏海洋高度图 128 与海床**。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 119/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 118 基线（`ff741ec`） | **round 119（本轮，B4-99）** |
| --- | --- | --- |
| 海底神殿生成 | 无（海洋仅地形/水柱） | **新增**：固定海洋区块 `(-17,-27)`（世界 x -272..-257, z -432..-417）；足迹 x∈[1,15], z∈[1,15]（15×15）全 `ocean/deep_ocean`、h∈[28,50]（本种子 h 40..45）；`by=54` 固定；结构 y=54..62；水面 y=63 保留 → 海洋高度图仍 128；`h+1..by-1` 海晶石填基（不触地表 h）；1 站点 |
| 布局 | — | `by`：边海晶石 / 内海晶石砖 / 中央 3×3 暗海晶石；`by+1..+3` 外墙环（4 角暗海晶石；`by+2` 四边中点海晶灯 `(8,1)(8,15)(1,8)(15,8)`；其余海晶石）+ 室内清空气 + 中央 5×5 密室（墙环 `x6..10,z6..10` 海晶石砖；南门 `(8,by+1..+2,10)` 空气、`by+3` 门楣砖；室内 `x7..9,z7..9` 空气 + 顶灯 `(8,by+3,8)` 海晶灯）；`by+4` 整层 15×15 海晶石；`by+5` 11×11 海晶石砖；`by+6` 7×7 海晶石；`by+7` 3×3 海晶石砖；四角塔 `(1,1)(1,15)(15,1)(15,15)`：`by+5..+6` 暗海晶石、`by+7` 海晶灯；`by+8` 顶灯 `(8,by+8,8)` 海晶灯 |
| 精确计数 | — | 结构 857 块：海晶石 482、海晶石砖 336、暗海晶石 29、海晶灯 10；另加 `h+1..53` 海晶石填基（随海床 h 变化，本种子约 1,000+ 块） |
| 探针 | worldgen 116/116（no-bot 108） | 生成列表 far 加 `(-17,-27)`（55→56 区块）；`monument_here` 检测；海洋水柱检查仅对神殿足迹跳过（由布局逐格校验取代）；新增 `features.ocean_monuments` + `features.ocean_monument_layout`（`by = min(海晶灯 y) - 2`；4 类方块在 `by..by+8` 逐格期望地图精确比对 + 精确计数 + 逐列海床自然/填基/水面 63/上方 64）；**no-bot 110/110、full 118/118 PASS** |
| 回归 | r164 24/24；heavy 13/13 首跑 | **r166 24/24 PASS**（`22:56:42–23:10:41`；worldgen 118、selftest 505、红石 155、screen 19/19 RSS 675）；heavy 独立运行 **12/13 首跑全绿 + fish-of-thieves 单 slug 重试 PASS**（smoker 点击时序瞬态，见 §3.1） |

**诚实结论**：海洋新增一座真实生成的 15×15 阶梯海晶石神殿（海晶石/海晶石砖/暗海晶石/海晶灯真实方块状态，逐格校验；位于水下 54..62、水面 63 保留、海床 h 不被破坏）；但**不是海底神殿玩法**——无守卫者/远古守卫者/海绵/金块/潮涌核心/宝藏室/激光/水呼吸/挖掘疲劳；自定义布局（非 vanilla 逐块），固定单站点，见 §4。

## 1. 选址与生成（`native/src/world/worldgen.cpp`）

- **位置**：固定海洋区块 `(-17,-27)`（世界 x -272..-257, z -432..-417）；足迹本地 `x∈[1,15], z∈[1,15]`（15×15）；条件：足迹 225 列全 `Biome::Ocean`/`DeepOcean`、`h∈[28,50]`（本种子 40..45；`h` 为海床，水柱 `h+1..63`）；该区块全部结构哈希（well/portal/village/pyramid/stronghold/geode/mineshaft/hut/temple/outpost/ship/igloo/trial/ancient/mansion/trail）均不命中（扩搜 ±60 区块得到的 6 个「全 15×15 海洋、h≤50、无结构命中」候选之一，取距出生点较近者）。固定单站点（非哈希），单区块内。
- **新 palette（4）**：`prismarine`、`prismarine_bricks`、`dark_prismarine`、`sea_lantern`（均默认 state；守卫 4 方块 + 7 既有？实际守卫 4 新块）。
- **基准**：`by=54` 固定；结构最高 y=62（顶灯），水面 y=63 原样保留（海洋地形填水 `h+1..63`，我们只写 h+1..62）；`h+1..by-1=53` 全 `prismarine` 填基（不触地表 `h`，海床沙/砾/黏土保持）。
- **结构（`emit_at` 限 x1..15,z1..15；`ring` = x∈{1,15} 或 z∈{1,15}；`corner` = 两向都在 {1,15}；`mid` = `(8,1)(8,15)(1,8)(15,8)`）**：
  1. **填基**：每列 `h+1..53` 海晶石。
  2. **`by`（54）**：环 `prismarine`；内 `prismarine_bricks`；中央 3×3 `(7..9,7..9)` `dark_prismarine`。
  3. **`by+1..by+3`（55..57）**：足迹内 `x2..14,z2..14` 清空气；外环：4 角 `dark_prismarine`、`by+2` 四边中点 `sea_lantern`、其余 `prismarine`；中央密室墙环 `x6..10,z6..10` 边界 `prismarine_bricks`（南门 `z=10,x=8` 的 `by+1..by+2` 空气、`by+3` 门楣砖）；密室内部 `x7..9,z7..9` 保持空气；`by+3` 顶灯 `(8,57,8)` `sea_lantern`。
  4. **`by+4`（58）**：整层 15×15 `prismarine`。
  5. **`by+5`（59）**：`x3..13,z3..13` `prismarine_bricks` + 4 角 `dark_prismarine`。
  6. **`by+6`（60）**：`x5..11,z5..11` `prismarine` + 4 角 `dark_prismarine`。
  7. **`by+7`（61）**：`x7..9,z7..9` `prismarine_bricks` + 4 角 `sea_lantern`。
  8. **`by+8`（62）**：顶灯 `(8,62,8)` `sea_lantern`。
- **水域**：足迹内 `h+1..53` 被海晶石替换；54..62 被结构/空气/原有水占据（未覆盖处保留原地形水，例如阶梯外侧 y=59..62 的水）；`y=63` 全足迹保留水；`y=64` 空气。高度图顶仍为 63 的水 → 128。
- **计数**：`prismarine` 482（by 环 56 + 外墙 152 + 屋顶 225 + by+6 49）、`prismarine_bricks` 336（by 内 160 + 密室墙 46 + by+5 121 + by+7 9）、`dark_prismarine` 29（by 中央 9 + 外墙角 12 + 角塔 by+5/6 8）、`sea_lantern` 10（外墙 4 + 密室 1 + 角塔 by+7 4 + 顶 1）；合计 **857**（填基海晶石另计：Σ(53-h)，本种子 h 40..45 → 每列 8..13 块）。

## 2. 探针（`tools/server-bench/worldgen_probe.py`，+2 项 + 1 生成区块）

- `generated_chunk_list().far` 追加 `(-17,-27)`（55→56 区块）。该区块仅新增海底神殿；bot 视野不含（远离出生点）。
- 地形：`monument_here`（x1..15,z1..15,y50..62 的 `sea_lantern`）；海洋水柱检查 `for y in h+1..63: water` 对神殿足迹跳过（该足迹由布局断言逐格校验）；`ocean-floor`（`top at h` ∈ sand/gravel/clay）与 `above-water(64)` 保持；`ocean_cols` 计数不变。
- **`features.ocean_monuments` / `features.ocean_monument_layout`**：
  - 扫描 `gen_chunks` 的 `sea_lantern`（x1..15,z1..15,y50..62）识别站点；`by = min(海晶灯 y) - 2`；要求 `by==54`。
  - 按与生成相同规则构建 4 类方块在 `by..by+8` 的**期望地图**并精确比对实际（多/少/错位均报错）；精确计数 `prismarine 482 / prismarine_bricks 336 / dark_prismarine 29 / sea_lantern 10`。
  - 逐列：biome ∈ ocean/deep_ocean；`28≤h≤50`；`h` 处地表 ∈ sand/gravel/clay（自然海床未破坏）；`h+1..53` 全 `prismarine`；`y=63` == water；`y=64` == air。
- 实测：`features.ocean_monuments PASS {'sites': [(-17, -27, 54)], 'count': 1, 'bad': []}`；`features.ocean_monument_layout PASS {'sites': 1, 'chunk': [-17, -27], 'footprint': [15, 15], 'base_y': 54, 'top_lantern_y': 62, 'water_y': 63, 'prismarine': 482, 'prismarine_bricks': 336, 'dark_prismarine': 29, 'sea_lantern': 10, 'bad': []}`。
- worldgen：**no-bot 110/110（108+2）、full 118/118（116+2）PASS**；海洋水柱/高度图（`chunk.wire_heightmap_surface_matches_store`、`bot.generated_heightmaps_plausible` 等）、既有结构（trail ruins/bastion/mansion/end ship/…）全部保持通过。

## 3. 回归与重型 `--all`

- **worldgen**：no-bot **110/110**、full **118/118** PASS（`r166-evidence/`）。
- **runner r166（低负载）**：见 §3.2；**heavy `--all`（独立运行）**：见 §3.1。

### 3.1 重型 `--all`（round 119）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`23:10:50–23:40:04`，exit 0；独立运行、无并发；归档 `r166-evidence/join-r166-final.log`、fish 首跑失败/重试日志与结果）。

- **首跑 12/13 清洁（`failed=[]`）**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、roguelikedungeons（`MOD WORLD CONTENT VERIFIED`、diff 25,003、y −60..116、36/36、107.6s）、big-globe。
- **1 项失败 + 重试**：`fish-of-thieves`（238.6s）首跑仅 `server.mod_recipes` FAIL——`server_mod_recipes.checks`：`learned_smelt_ids=True`、`smoker_opened=True`、`smoker_fed_input_fuel=False`、`smoker_output_cooked=False`、`smoker_taken_cooked=False`；`after_feed` 显示鱼/煤仍在玩家槽 30/31（未被移入烟熏炉 0/1 槽）、`output=None`：慢主机下窗口点击（pickup/place）在固定 `settle` 内未生效/状态未同步的**点击时序瞬态**（与本轮海底神殿无关；与 r159 `friends-and-foes` 的 `mod_recipes` 同类）。**单 slug 重试 `fish-of-thieves`：PASS、`failed=[]`、231s**（`smelt.checks` 全 True）。
- 结论：heavy 合计 **13/13 通过**（12 首跑 + 1 重试）；连续四轮（r161/r162/r164/r166）heavy 无功能回归；`fish` 的 `mod_recipes` 烟熏炉点击同步仍有偶发（独立运行也出现 1 次），建议下轮把 `mr_click` 改为“等待目标槽位达到预期/重试点击”以消除该瞬态；本轮如实记录重试，不掩盖首跑失败。

### 3.2 runner r166（低负载）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r166 --log build/tmp/lead17/rel-r166`（`22:56:42–23:10:41`，exit 0，**24/24 PASS，0 FAIL / 0 SKIP**）：

- **A 13**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石合计 155）。
- **B 9**：rel-command-selftest **505/505 PASS**、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **118/118**（`features.ocean_monuments` `(-17,-27,54)`、`ocean_monument_layout` 15×15/54..62/水 63/482-336-29-10；既有 `trail_ruins`、`bastions`、`mansions`、`end_ship`、下界/末地/高度图全过）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 675）。
- 证据：`build/tmp/lead17/r166-evidence/`（`runrel-full-r166.log`、`rel-r166/*.log`、`rel-r166-results/`、`worldgen-r166/`）。

## 4. 边界（诚实）

1. **静态神殿，非海底神殿玩法**：无守卫者/远古守卫者（无实体/激光/挖掘疲劳）；无海绵/湿海绵/金块/潮涌核心/宝藏室/箱子/战利品；无水流/气泡柱/推挤；无海洋遗迹/沉船/埋藏宝藏（仍是缺口）；无挖掘/水呼吸机制。
2. **选址**：固定单站点 `(-17,-27)`（非哈希分布）；全 15×15 海洋 + h∈[28,50]；`by=54` 固定（非随海床）；结构仅 y54..62、全在水下（水面 63）；不跨区块；自定义 15×15 布局（非 vanilla 逐块复刻）。
3. **探针覆盖**：store 级 4 类方块逐格期望地图 + 精确计数 + 逐列海床/填基/水柱/上方校验；`(-17,-27)` 不在 bot 7×7 视野 → 协议层不直接解码；`monument_here` 检测与海洋水柱例外仅作用于该 15×15 足迹。
4. **旧边界不变**：13 群系；其余缺失结构（海底废墟/埋藏宝藏/雪屋地下室/试炼密室玩法等）；红石缺口（round 116 §4）；`CommandBridge` >7s、transfer 槽窗口、managed placement r148、round 95 清理；`FabricApiClassLoader.java` 未暂存。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `ff741ec` B4-98）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（海底神殿 palette+填基/神殿生成）、`tools/server-bench/worldgen_probe.py`（far +`(-17,-27)`、`monument_here`/水柱例外、+2 项断言）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 世界生成：海底废墟/埋藏宝藏（beach/ocean 浅层）或雪屋地下室/试炼密室玩法；② `dimensions.*_deterministic` 扩到 `(5,5)` 堡垒 / `(22,8)` 古迹 / `(-17,-27)` 神殿重生成一致性；③ 红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；④ `CommandBridge` >7s、transfer 槽窗口、managed placement r148、round 95 清理；⑤ 接近 round 128 时统一差距/阻塞清单审计。
