# 第 116 轮（B4-60）：世界生成地表水塘、海洋黏土、南瓜

基线：`580b0b8`（B4-59；13 群系 + 恶地陶瓦 + 丛林西瓜；worldgen 67/67）。

本轮为 overworld 增加三类地表/海底特征：**陆生群系浅水塘**、**海洋黏土斑块**、
**南瓜**；worldgen 探针扩至 **68 项检查**（含真实 host+bot 进服）。

## 1. 改动（`native/src/world/worldgen.cpp` / `worldgen_probe.py`）

### 1.1 地表水塘（1 格浅水）
- `generate_chunk` 预计算 `bool ponds[16][16]`：仅陆生群系、`66 ≤ h < 88`：
  - swamp 10%、jungle 5%、plains/forest/savanna 4%（按列 3D 哈希）；
  - ocean/deep/beach/hills/cold/desert/badlands 不生成水塘。
- 地形：水塘列顶层 y=h 由表层方块替换为 `water[level=0]`；h-1..h-3 仍为泥土/沙；
  h+1 保持空气（高度图仍为 h，即 h+65，不变）。
- 水塘列不生成树（`tree` 扫描跳过 ponds）、不生成短草/花/西瓜/南瓜；相邻树冠可悬于
  水塘上方（原版自然现象）。水体后续由既有 native 流体语义演化。

### 1.2 海洋黏土
- 海洋列（非砾石斑块）按列哈希 10% 生成 `clay`：顶层 h 与次表层 h-1..h-3 为黏土
  （其余海洋列仍沙/砾石）；`BlockPalette` 新增 `clay`。

### 1.3 南瓜
- `BlockPalette` 新增 `pumpkin`；plains/forest/savanna/jungle 非水塘列 0.3% 概率在
  h+1 生成 `pumpkin`（替代该列短草/花；先于短草判定）。

### 1.4 探针（`worldgen_probe.py`）
- 新增 `POND_BIOMES = {plains, forest}` + bridge 后回填 swamp/savanna/jungle 的 wire id：
  陆生群系顶层允许 `water`（仅 POND_BIOMES）；`SURFACE_FOR_BIOME` 的 ocean/deep 允许
  `clay`；`land-above(h+1)` 允许 `pumpkin`；`NEW_BIOME_FEATURES` 增加 `pumpkin`。
- `scan_features`：统计 `ponds`（陆生群系顶层 water）与 `clay`（顶层 clay）；
  南瓜沿用植被扫描计数。
- 新增检查 `features.ponds_clay_pumpkins`：`ponds>0 && clay>0 && pumpkin>0`。
- 海洋底层断言 `ocean-floor` 允许集合扩展为 `sand/gravel/clay`。

## 2. 实测

### 2.1 调参中间失败（保留记录）
- 第 1 次 no-bot（`worldgen-r116a.log`）：`ocean-floor(268,62,-45)=clay` 未在断言允许集合
  中，`len(bad)>12` 提前跳出地形循环 → `biomes.all_six_present`/`expanded_present`
  仅见部分列（假失败）。将 `ocean-floor` 允许 `clay` 后重跑恢复。

### 2.2 无 bot 直接段（`worldgen-r116b.log`）
- **60/60 PASS**；`features.ponds_clay_pumpkins`: `ponds=68`、`clay=77`、`pumpkin=5`；
  `features.new_biome_features`: cactus 53 / dead_bush 29 / snow 380 / blue_orchid 4 /
  melon 4 / pumpkin 5；
- 13 群系计数与 B4-59 同量级（badlands 180 / jungle 256 / savanna 1654 / desert 2321 /
  forest 1057 / plains 580 / swamp 182 / taiga 312 / snowy 132 / hills 731 / ocean 2811 /
  deep 512 / beach 2584）；
- `terrain.surface_bedrock_water_columns`: `ocean_cols=3323 land_cols=9989 bad=[]`；
- 地形/矿/树/深板岩/岩浆/恶地陶瓦/丛林西瓜/种子断言全部通过。

### 2.3 完整 worldgen（含真实 host + bot 进服，`worldgen-r116c`）
- **68/68 PASS，0 FAIL**：
  - bot 49 chunks（33 生成 + 16 存档）；`nonair_min=32553`；
  - 生成块群系 `beach,forest,ocean,windswept_hills`；
  - `bot.generated_heightmaps_plausible` PASS（含 water 顶层/黏土海底/水塘列）；
  - saved 16 块 flat 原样；host clean exit。
- 说明：水塘列顶层为水但高度图值仍为 h+65（WORLD_SURFACE 以非空气顶层计），
  wire 高度图与 store 一致性检查通过。

### 2.4 构建与自测
- native 增量重建（bridge，已部署 `build/lite-host/heavy-r5/final/`）；
  Java 无改动，`MixinSelfTest` 沿用 153/0。

### 2.5 全量屏幕（`screen-6ha92i9m/large/screen.log`，新 native）
- `large 19 32 0 665`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **665 MiB**；事件 WARN
  **1 条（未变）**：streams `ServerChunkCache#randomState()`。

### 2.6 REL 9 项顺序回归（`build/rel-r118/`，`rel-r118-*.log`，13:43–13:51，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（3366 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 2.7 重型 13 根真实进服（`join-r116-final.log`，13:52–14:20，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 3. 残余边界（世界生成）

- **水塘**：仅 1 格深、平坦表层替换（无湖岸沙/黏土环、无深度渐变/湖底地形、无荷叶/鱼/
  海草）；生成后流体按 native 规则自由流动（可能向邻格扩散/下落，非预填稳定水面）。
- **黏土**：仅海洋顶层 h-3..h 的 10% 斑块（非河岸/沼泽黏土）；无砾石/沙/黏土混合噪声层。
- **南瓜**：单块直接生成（无瓜藤/茎/多块簇）；概率 0.3%。
- 其余同 B4-59：13 群系、无结构/村庄/矿井/要塞、矿哈希散布、树形简化、非 vanilla 逐
  seed、生成区块仅内存；下界/末地本轮未改。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r116c
```
