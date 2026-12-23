# 第 114 轮（B4-58）：世界生成群系 6 → 10（沙漠 / 针叶林 / 雪原 / 沼泽）

基线：`a15aa33`（B4-57；深板岩层 + 深层岩浆；worldgen 64/64）。

此前 overworld 仅 6 群系（ocean/deep_ocean/beach/plains/forest/windswept_hills）。本轮新增
**沙漠（desert）、针叶林（taiga）、雪原（snowy_plains）、沼泽（swamp）** 4 个群系，配套
温度噪声划分、群系专属地表/矿带/树种/植被，并将 worldgen 探针扩至 **66 项检查**（含真实
host+bot 进服）。

## 1. 改动

### 1.1 群系划分（`native/src/world/worldgen.h` / `worldgen.cpp`）
- `enum class Biome` 追加 `Desert, Taiga, SnowyPlains, Swamp`（原 6 个枚举值/顺序不变；
  `kBiomeCount` 6→10）。
- `biome_from_height`（高度/海洋/海滩/山地规则不变）：
  - `h<63` → ocean/deep_ocean；`h≤65` → beach；`h≥88` → windswept_hills（保持原优先级）；
  - 新增温度噪声 `fbm2(seed, x/230, z/230, 2, 7)` 与既有湿度噪声（x/140,z/140）：
    - `temperature < -0.16` → `moisture > 0` ? **taiga** : **snowy_plains**；
    - `temperature > 0.16 && moisture < -0.10` → **desert**；
    - `temperature > -0.02 && moisture > 0.32` → **swamp**；
    - 其余 `moisture > -0.05` ? forest : plains。
  - 种子 (0,0) 保持 forest（`seed.leveldat_height_matches` 仍通过）。
- `biome_key` 新键：`minecraft:desert` / `minecraft:taiga` / `minecraft:snowy_plains` /
  `minecraft:swamp`；wire id 由既有 `biome_wire_ids()` 从真实 `worldgen/biome` 注册表解析
  （实测 desert=14、taiga=55、snowy_plains=46、swamp=54）。

### 1.2 群系地表与矿带
- **desert**：表层 h 与 h-1..h-3 全为 `sand`；h-8..h-4 为 `sandstone` 带（其下 stone/
  deepslate/矿）；无草/花/树。
- **taiga / snowy_plains**：h 草方块、h-1..h-3 泥土（与 forest/plains 同）；h+1 放
  `snow[layers=1]`（88% 概率）；无短草/花。
- **swamp**：h 草方块、h-1..h-3 泥土（无水体/藤蔓——简化边界见 §3）。
- 其余群系/洞穴/矿/深板岩/岩浆逻辑不变。

### 1.3 群系植被与树种
- 新增 `BlockPalette` 状态：`sandstone`、`cactus`、`dead_bush`、`snow`（`layers=1`）、
  `blue_orchid`。
- **desert**：`cactus` 3.0%（1~2 高，沙上）、`dead_bush` 2.5%；无短草/花/树。
- **taiga**：树 3.8%（云杉 62% / 白桦 12% / 橡 26%）；**snowy_plains**：0.8%（云杉 65% /
  橡 35%）；**swamp**：4.5%（橡 70% / 白桦 20% / 云杉 10%），短草 18%，花 3.4%（蓝花
  `blue_orchid` 为主 2/3）。
- 原 plains/forest/hills 的树/短草/花概率与形状不变；树列/树冠仍限制在区块内。

### 1.4 探针（`worldgen_probe.py`）
- `NEW_BIOME_KEYS`（4 群系）在 bridge 初始化后按 `mc_worldgen_biome_by_key` 回填真实
  wire id 到 `BIOME_NAMES` / `SURFACE_FOR_BIOME`（desert→sand，其余→grass_block）/
  `SAND_SUBSURFACE`；`expected_keys` 校验 10 个键与注册表 id 一致；
  `unknown_key_rejected` 改用 `minecraft:badlands`。
- `biomes.expanded_present`：4 新群系在生成区块中均出现；`biomes.all_six_present` 保留。
- `land-above(h+1)` 允许新增 `cactus/dead_bush/snow/blue_orchid`；`scan_features` 计数
  `NEW_BIOME_FEATURES`；特征扫描额外纳入每个新群系最多 2 个生成区块（保证新群系特征被
  实际采样）；新增 `features.new_biome_features`：`cactus+dead_bush>0`、`snow>0`、
  `blue_orchid>0`。
- 既有 58 项（地形/矿/树/深板岩/岩浆/种子/存档/flat 等）全部保留。

## 2. 实测

### 2.1 无 bot 直接段（`worldgen-r114b.log`）
- **58/58 PASS**；52 个生成区块群系计数：
  `beach 2584 / deep_ocean 512 / desert 2501 / forest 2125 / ocean 2811 / plains 1166 /
  snowy_plains 132 / swamp 438 / taiga 312 / windswept_hills 731`（10 群系齐全）；
- 新群系特征：`cactus=35`、`dead_bush=16`、`snow=380`、`blue_orchid=12`；
- wire id 映射：`desert=14, taiga=55, snowy_plains=46, swamp=54`；
- `seed.leveldat_height_matches`: `height(0,0)=86 biome=21 (forest)` 保持；
- 既有矿/树/深板岩/岩浆/地形检查全过。

### 2.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r114c`，`worldgen-r114c.log`）
- **66/66 PASS，0 FAIL**：
  - `bot.join_and_chunks`: chunks=49（33 生成 + 16 存档）；
  - `bot.generated_wire_biomes_varied`: beach, forest, ocean, windswept_hills；
  - `bot.generated_chunk_biomes_match_worldgen`: `nonair_min=32553`；
  - heightmap 合理、saved 16 块 flat 原样、host clean exit。

### 2.3 构建与自测
- native 增量重建成功（host+bridge）；Java 无改动，`MixinSelfTest` 沿用 153/0。

### 2.4 全量屏幕（`screen-l8b65qtn/large/screen.log`，新 native）
- `large 19 32 0 670`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **670 MiB**；事件 WARN
  **1 条（未变）**：streams `ServerChunkCache#randomState()`。

### 2.5 REL 9 项顺序回归（`build/rel-r116/`，`rel-r116-*.log`，22:09–22:17，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（3001 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 2.6 重型 13 根真实进服
- 首次全量批次 `join-r114-final.log`（22:18 起）在完成前 10 根时因会话中断而停止：
  `cc-tweaked`、`artifacts`、`farmers-delight-refabricated`、`magic-vibe-decorations`、
  `the-graveyard-fabric`、`streams-reflowing`、`prefab`、`friends-and-foes`、`decocraft`
  均 `JOIN_OK` 且 `failed=[]`（`the-graveyard-fabric` 两命令仍 `usable`、custom 5）。
- 剩余 4 根（`roadweaver`、`roguelikedungeons`、`big-globe`、`fish-of-thieves`）在同一
  构建上单独续跑（`join-r114b-{road,rogue,big,fish}.log`）：全部 `JOIN_OK`、`failed=[]`。
- 合并最终：**13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**；
  `the-graveyard-fabric` `met=2/2`（`/chronicle reset` + `/horde trigger` 均 `usable`）、
  custom 5、mob loot 全 true；roadweaver 3 × `map_access_sync`；其余 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable 文本回退。

## 3. 残余边界（世界生成）

- **群系 10 种（仍非完整原版）**：无 badlands/jungle/savanna/ice_spikes/meadow/grove/
  cherry_grove 等其余群系；无 3D 群系混合/气候参数（温度/湿度仅 2D 噪声）。
- **沼泽**：仅草/泥土 + 高草/蓝花/树，无水体池/藤蔓/睡莲/泥巴/红树；**沙漠**：无村庄/
  神庙/水井/仙人掌果；**针叶林**：无灰化土/蕨/大型云杉/狼/狐狸；**雪原**：仅雪层+云杉，
  无冰刺/雪屋/北极熊；雪层为单层 `snow[layers=1]`。
- **群系地表/树/矿**：树种形状简化（云杉 4 层锥形）；矿仍哈希散布；深板岩无 tuff/安山岩；
  无结构/村庄/矿井/要塞/岩浆湖/含水层；非 vanilla 逐 seed。
- 生成区块仅内存，不主动标脏写回。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r114c
```
