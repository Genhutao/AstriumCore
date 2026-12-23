# 第 115 轮（B4-59）：世界生成群系 10 → 13（丛林 / 热带草原 / 恶地）+ 陶瓦色带 / 西瓜

基线：`b66eeda`（B4-58；10 群系 + 深板岩 + 8 矿 + 3 树种 + 植被；worldgen 66/66）。

本轮继续扩展 overworld 群系与地表特征：新增 **丛林（jungle）、热带草原（savanna）、
恶地（badlands）**，配套温度/湿度判定、恶地红沙/陶瓦色带、丛林西瓜与群系植被/树种；
worldgen 探针扩至 **67 项检查**（含真实 host+bot 进服）。

## 1. 改动

### 1.1 群系 10 → 13（`native/src/world/worldgen.h` / `worldgen.cpp`）
- `enum class Biome` 追加 `Jungle, Savanna, Badlands`（原有 10 个枚举值/顺序不变；
  `kBiomeCount` 10→13）。
- `biome_from_height`（温度 x/230、湿度 x/140 噪声；海洋/海滩/山地规则不变）：
  - `temperature < -0.16` → taiga / snowy_plains（不变）；
  - `temperature > 0.20 && moisture < -0.26` → **badlands**（极干热）；
  - `temperature > 0.16 && moisture < -0.10` → **desert**（干热）；
  - `temperature > 0.20 && moisture > 0.20` → **jungle**（暖湿）；
  - `temperature > -0.02 && moisture > 0.32` → **swamp**（温湿）；
  - `temperature > 0.06 && -0.10 ≤ moisture ≤ 0.06` → **savanna**（暖中湿）；
  - 其余 `moisture > -0.05` → forest，否则 plains。
  - 种子 (0,0) 仍为 forest（`seed.leveldat_height_matches` 通过）。
- `biome_key` 新键：`minecraft:jungle` / `minecraft:savanna` / `minecraft:badlands`；
  实测 wire id：jungle=28、savanna=42、badlands=0（由真实 `worldgen/biome` 注册表解析）。

### 1.2 恶地（badlands）地表
- 新增 `BlockPalette`：`red_sand`、7 色陶瓦（`terracotta`、`orange_terracotta`、
  `yellow_terracotta`、`white_terracotta`、`brown_terracotta`、`light_gray_terracotta`、
  `red_terracotta`）。
- 表层 h 与 h-1..h-3 = `red_sand`；h-4..h-15 = 3 格一层的陶瓦色带（7 色按列哈希偏移
  `off ∈ [0,6]` 循环）；h-16 以下 stone/deepslate/矿/洞穴逻辑不变。
- 无树/草/花；`dead_bush` 4.5%（h+1）。

### 1.3 丛林 / 热带草原
- **jungle**：h 草方块 + h-1..h-3 泥土；树 6.0%（橡 45% / 白桦 30% / 云杉 25%，按现有
  树形）；短草 26%；花 2.0%（蓝花/虞美人/矢车菊）；**西瓜** 1.2%（`melon` 直接长在
  h+1 草面，不再叠草）。
- **savanna**：h 草方块 + 泥土；树 0.8%（橡 70% / 白桦 30%）；短草 20%；花 1.2%
  （蒲公英/虞美人）。
- 原 desert/cold/swamp/plains/forest/hills 植被与树种逻辑保持。

### 1.4 探针（`worldgen_probe.py`）
- `NEW_BIOME_KEYS` 追加 jungle/savanna/badlands；bridge 初始化后回填真实 wire id 到
  `BIOME_NAMES` / `SURFACE_FOR_BIOME`（badlands→`red_sand`，jungle/savanna→`grass_block`）
  / `RED_SAND_SUBSURFACE`；`expected_keys` 校验 13 键与注册表一致；
  `unknown_key_rejected` 改用 `minecraft:ice_spikes`。
- 地形子层断言：badlands 的 h-1..h-3 期望 `red_sand`（其余沙群系 sand、其余 dirt）。
- `land-above(h+1)` 允许新增 `melon`；`NEW_BIOME_FEATURES` 增加 `melon`；
  `TERRACOTTA_NAMES` 在矿/石扫描段计数；新增
  `features.badlands_jungle_features`：`terracotta > 100` 且 `melon > 0`。
- `MAIN_BIOMES` 调整为 `{beach, forest, ocean, windswept_hills}`：plains 现受气候影响，
  局部 5×7 生成区（(15..19,-3..3)）不再保证含 plains；plains 仍由
  `biomes.all_six_present` 全局验证。
- 特征扫描继续按每个新群系最多 2 个生成区块补充采样（7 个新群系）。

## 2. 实测

### 2.1 调参与中间失败（保留记录）
- 第 1 次 no-bot（`worldgen-r115a.log`）：新群系全部出现（badlands 180 / jungle 256 /
  savanna 1654）、`seed (0,0)=forest` 保持、`features.new_biome_features` PASS；仅
  `chunk.wire_biomes_cover_main_set` 失败——局部生成区 `ids=beach,desert,forest,ocean,
  savanna,windswept_hills` 无 plains（被 savanna/desert 取代）。据此调整 `MAIN_BIOMES`，
  并将会西瓜概率 0.6%→1.2%（melon 2→4 个）。
- 第 2 次完整（`worldgen-r115b.log`）：**67/67 PASS，0 FAIL**。

### 2.2 完整 worldgen（含真实 host + bot 进服，`build/worldgen-r115b`）
- 52 个生成区块群系计数（13 群系齐全）：
  `badlands 180 / beach 2584 / deep_ocean 512 / desert 2321 / forest 1057 / jungle 256 /
  ocean 2811 / plains 580 / savanna 1654 / snowy_plains 132 / swamp 182 / taiga 312 /
  windswept_hills 731`；
- 新生群系特征：`cactus 53 / dead_bush 29 / snow 380 / blue_orchid 4 / melon 4`；
  恶地陶瓦 `terracotta=1307`；
- wire id 映射：`jungle=28, savanna=42, badlands=0`（10 个旧/新映射全部与注册表一致）；
- bot：49 chunks（33 生成 + 16 存档）；生成块 `nonair_min=32553`；生成块群系
  `beach,forest,ocean,windswept_hills`；heightmap 合理；saved 16 块 flat 原样；host
  clean exit。

### 2.3 构建与自测
- native 增量重建成功（host+bridge，已部署 `build/lite-host/heavy-r5/final/`）；
  Java 无改动，`MixinSelfTest` 沿用 153/0。

### 2.4 全量屏幕（`screen-84u26ufo/large/screen.log`，新 native）
- `large 19 32 0 671`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **671 MiB**；事件 WARN
  **1 条（未变）**：streams `ServerChunkCache#randomState()`。

### 2.5 REL 9 项顺序回归（`build/rel-r117/`，`rel-r117-*.log`，13:01–13:10，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（3338 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 2.6 重型 13 根真实进服（`join-r115-final.log`，13:10–13:39，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 3. 残余边界（世界生成）

- **群系 13 种（仍非完整原版）**：无 ice_spikes/meadow/grove/cherry_grove/mushroom_fields/
  wooded_badlands/eroded_badlands/bamboo_jungle/sparse_jungle 等其余群系；无 3D 气候/群系混合。
- **恶地**：仅红沙 + 7 色陶瓦色带（原版 16 色 + 多层岩层）；无金矿额外生成、无恶地废弃矿井、
  无仙人掌（仅枯灌木）。
- **丛林**：无竹子/藤蔓/可可豆/丛林神庙/豹猫/鹦鹉/大型丛林树；树形沿用橡/白桦/云杉；
  西瓜稀疏（1.2% 草列）。
- **热带草原**：无金合欢树（用橡/白桦代替）、无合欢叶/树形；无村庄。
- **其余**：结构/村庄/矿井/要塞/岩浆湖/含水层仍无；矿哈希散布；树形简化；非 vanilla 逐
  seed；生成区块仅内存不主动写回；下界/末地本轮未改。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r115b
```
