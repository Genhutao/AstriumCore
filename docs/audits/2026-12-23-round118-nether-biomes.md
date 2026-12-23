# 第 118 轮（B4-62）：下界 5 群系（灵魂沙谷 / 绯红森林 / 诡异森林 / 玄武岩三角洲）

基线：`6d85864`（B4-61；下界熔岩海/金矿/古残骸、末地紫颂、维度群系线缆修复；probe 77/77）。

本轮把下界从单一 `nether_wastes` 扩展为 **5 群系**：`nether_wastes`、`soul_sand_valley`、
`crimson_forest`、`warped_forest`、`basalt_deltas`，配套群系专属地表（灵魂沙/灵魂土、
绯红/诡异菌岩、玄武岩/黑石）、菌类/根植被，以及与 0x2C biome cells 量化一致的按列群系
填充；worldgen 探针 **77 → 78 项**（下界检查改为 5 群系多区块逐列表面校验）。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 群系划分
- `NetherBiome`：`Wastes / SoulSandValley / CrimsonForest / WarpedForest / BasaltDeltas`。
- `nether_biome_at(s, wx, wz)`：
  - 大尺度 `n = fbm2(x/96, z/96, 2, 320)`、中尺度 `d = fbm2(x/34, z/34, 2, 321)`；
  - `n > 0.28` → soul_sand_valley；`n < -0.28` → basalt_deltas；
  - `d > 0.18` → crimson_forest；`d < -0.18` → warped_forest；其余 wastes。
- 群系 key 映射真实注册表线缆 id：nether_wastes **34**、soul_sand_valley **49**、
  crimson_forest **7**、warped_forest **59**、basalt_deltas **2**（`biome_wire_id_any_key`）。
- **量化一致**：地形表面按 4×4 cell 中心 `(wx&~3)+2, (wz&~3)+2` 取群系，与
  `fill_nether_biome_cells` 的 biome cells 同源；0x2C `biome` cells（每 4×4 cell）与
  列表面不再在边界撕裂。

### 1.2 群系地表与植被
- 新增 `BlockPalette`：`crimson_nylium`、`warped_nylium`、`basalt`、`crimson_fungus`、
  `warped_fungus`、`crimson_roots`、`warped_roots`。
- 地表：
  - **wastes**：原逻辑（灵魂沙/灵魂土、沙砾、黑石/下界岩斑块）；
  - **soul_sand_valley**：整列顶层 `soul_sand` + h-1..h-2 `soul_soil`；
  - **crimson_forest**：顶层 `crimson_nylium` + 下界岩；
  - **warped_forest**：顶层 `warped_nylium` + 下界岩；
  - **basalt_deltas**：顶层 `basalt` + 下黑石/下界岩。
- 植被（h+1 洞穴空间内，h+1 < ceiling_y）：
  - crimson_forest：`crimson_fungus` 1.2%、`crimson_roots` 4.0%；
  - warped_forest：`warped_fungus` 1.2%、`warped_roots` 4.0%。
- 熔岩海（y≤31 低地列填充 `lava`）、萤石簇、石英/下界金/古残骸/岩浆块/基岩地板天花板
  逻辑保持。

### 1.3 群系 cells
- `chunk_biome_cells_dim`：Nether 改调 `fill_nether_biome_cells`，每 4×4 cell 取中心列
  `nether_biome_at` 映射 5 群系真实线缆 id，24 段每段同值（与 overworld cells 布局一致）；
  末地仍均匀 `the_end=56`。

## 2. 探针（`worldgen_probe.py`）

- `Bridge` 注册 `mc_worldgen_chunk_biomes_dim`。
- 下界检查重写：
  - 先在 `(-10..10, 步长 2)` 区块网格用 `mc_worldgen_chunk_biomes_dim` 扫描，要求 5 个
    真实群系 id 全部出现；为每个群系取最多 3 个候选区块（连同固定 `(0,0),(1,0),(-1,2),
    (5,5)`，上限 14 块）生成并逐列校验；
  - 每列从 chunk cells 取 cell 群系 id；顶层实体方块（扫描 y=95..1，跳过菌/根/萤石；
    天花板最低 96）记入 `top_by_biome`；顶层必须属于该群系允许集合：wastes
    `{netherrack, soul_sand, gravel, blackstone, lava}`、soul_sand_valley
    `{soul_sand, soul_soil, lava}`、crimson `{crimson_nylium, lava}`、warped
    `{warped_nylium, lava}`、basalt_deltas `{basalt, blackstone, lava}`（熔岩海覆盖低地列，
    lava 合法）；且每个群系至少出现一种非 lava 表面；`bad_top` 必须为空；
  - `dimensions.nether_biome_cells`：5 个 key 全部解析、网格 cells == 5 群系集合、
    chunk(0,0) 线缆 cells 子集合法；
  - `dimensions.nether_biome_surfaces`：5 群系列数 >0、无非法顶层、每群系非熔岩表面 >0；
    报告 `columns_by_biome`/`top_by_biome`；
  - `dimensions.nether_ores_and_features` 追加 fungi/roots >0 断言；
  - `dimensions.nether_terrain_and_bedrock` 保持 `other==0`（新增方块名均纳入允许集）。
- 调参中间失败均保留：初始阈值 n=±0.14/d=±0.12 使灵魂沙/菌岩几乎全被玄武岩/森林覆盖 →
  放宽到 n=±0.28、d=±0.18；顶层扫描从 126 起误把天花板黑石当顶层 → 改从 95 起；
  表面按逐列算群系与 cell cells 边界不一致（wastes 出现 14 格菌岩）→ 表面改用 cell 中心；
  灵魂沙谷随机候选块一列全被熔岩海覆盖 → 每群系 3 候选区块采样；熔岩海覆盖列顶层 lava
  合法并额外要求每群系非熔岩表面。最终全绿。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r118f.log`）
- **70/70 PASS**；下界 14 区块 3584 列：
  - 基岩地板/天花板 100% 对；`other=0`；netherrack 173891、lava 7223、quartz 1003、
    nether_gold 1022、ancient_debris 342、magma 589、glowstone 306、soul_sand 294、
    soul_soil 588、blackstone 2621、fungi 21、roots 38；
  - 群系 id：wastes 34 / soul_sand_valley 49 / crimson_forest 7 / warped_forest 59 /
    basalt_deltas 2；网格 5 群系齐全；
  - 逐列表面一致（`bad_top={}`）：
    basalt_deltas `{lava 291, basalt 941}`、wastes `{blackstone 109, soul_sand 85,
    netherrack 151, lava 504, gravel 31}`、crimson `{crimson_nylium 593, lava 463}`、
    warped `{warped_nylium 170, lava 86}`、soul_sand_valley `{lava 130, soul_sand 30}`。
- 末地检查（主岛/柱/紫颂/cells）与 overworld 全部保持通过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r118g`）
- **78/78 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 原样、host clean exit；overworld 68 项 +
  下界/末地 10 项全绿。

### 3.3 维度协议探针回归（`build/dimension-r118`，`dimension-r118.log`）
- **14/14 PASS**（portal 点燃、overworld→nether→end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-24hpkkuj`：`large 19 32 0 671`；19/19、95/95、targets 469；RSS 671 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r120/`，`rel-r120-*.log`，15:25–15:34，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（3464 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.6 重型 13 根真实进服（`join-r118-final.log`，15:36–16:02，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（下界/末地）

- **下界群系为简化版**：无巨型绯红/诡异菌（huge fungi，含菌光体/下界疣块/垂泪藤/缠怨藤/
  菌柄/菌盖）；绯红/诡异森林只有菌岩 + 小菌/根；无猪灵/猪灵蛮兵/疣猪兽/炽足兽/恶魂等
  生物；无堡垒遗迹/猪灵堡垒/废弃传送门/下界要塞；无下界苗/下界花/火/灵魂火。
- **灵魂沙谷**：整列灵魂沙/灵魂土 + 化石无；**玄武岩三角洲**：玄武岩/黑石（无玄武岩柱
  地形细节/熔岩细流/白灰）；**群系噪声**为 2 层大尺度 fbm，无 vanilla 多维参数。
- 下界地形/熔岩海/天花板高度为简化模型；基岩层仅 y=0/127；萤石为天花板下 1~3 格簇。
- **末地**：主岛 + 4 黑曜石柱 + 紫颂（直线 2~4 节 + 顶花）；无外岛/末地城/末地船/折跃门/
  龙；无紫颂花/紫颂果掉落逻辑扩展。
- 维度传送/存档/方块路由沿用 B2 语义；生成区块仅内存、不主动写回未触碰区块。
- overworld 边界同 B4-60；运行时既有边界（streams `RandomState` 唯一 WARN、动态注册表、
  BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、ChunkHolder、
  ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r118g
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r118
```
