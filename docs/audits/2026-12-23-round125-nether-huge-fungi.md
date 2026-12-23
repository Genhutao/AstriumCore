# 第 125 轮（B4-69）：下界巨型菌（绯红 / 诡异）

基线：`e8a8ffa`（B4-68；金合欢树；worldgen 86/86）。

下界绯红/诡异森林此前只有菌岩地表 + 小菌/根。本轮新增**巨型绯红/诡异菌**（菌柄 +
5×5/3×3 疣块菌盖 + 4 个菌光体），每种每区块至多 1 株，确定性选位；worldgen 探针
**86 → 87 项**（`dimensions.nether_huge_fungi`）。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 Palette
- `crimson_stem`、`warped_stem`、`warped_wart_block`、`shroomlight`；
- 绯红菌盖使用 **`nether_wart_block`**（原版无 `crimson_wart_block` 方块——首版误用该名
  导致 palette 为 0、整段跳过；已修正并保留记录）。

### 1.2 选位（每区块每种至多 1 株）
- 遍历区块 4×4 cell；cell 中心列 `(gx*4+2, gz*4+2)` 的 `nether_biome_at` 等于目标
  （CrimsonForest / WarpedForest）即候选；
- 候选 cell 内本地列 `lx/lz ∈ [2,13]`（菌盖半径 2，越界由 emit 裁剪），取
  `hash3(s, wx, 950+kind, wz, 440)` 最大者为中心列——每区块只要有该群系 cell 就有 1 株；
- 地面高度按与地形相同的 `ground_h` 公式重算（`31 + floor_n*26 + floor_d*6`，clamp
  22..70）。

### 1.3 结构（全部坐标裁剪到本区块 lx/lz∈[0,15]、y∈[1,126]）
- 菌柄：`y=h+1..h+th`，`th = 4 + best_hash%3`（4~6），`crimson_stem`/`warped_stem`；
- 菌盖底层 `base_y=h+th`：5×5（去四角）；中心为菌柄，其余为 `nether_wart_block`/
  `warped_wart_block`；四边中点（`±2,0`/`0,±2`）放 **`shroomlight`**；
- 菌盖上层 `base_y+1..+2`：3×3（中心菌柄，其余疣块）；
- 发射顺序：地形/植被/萤石 → **巨型菌** → 要塞桥（桥面/桥墩覆盖重叠处）；与大菌
  重叠的小菌/根保留。

## 2. 探针（`worldgen_probe.py`）

- `huge_fungi` 集合（`crimson_stem/warped_stem/nether_wart_block/warped_wart_block/
  shroomlight`）在 `top_by_biome` 顶层扫描中跳过 → 顶层仍按地表（菌岩/熔岩/桥）校验；
  `allowed_top` 不变；
- `ncnt` 允许集合追加 5 个方块名（`other=0` 仍严格）；
- 新增 `dimensions.nether_huge_fungi`：`crimson_stem>0 && nether_wart_block>0 &&
  warped_stem>0 && warped_wart_block>0 && shroomlight>0`。
- 中间失败：首轮 `nether_huge_fungi` 全 0；经 ctypes 查注册表发现
  `crimson_wart_block` 不存在（-1），绯红疣块实为 `nether_wart_block`；改映射后通过。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r125b.log`）
- **79/79 PASS**；`dimensions.nether_huge_fungi`：
  `crimson_stem=60`、`nether_wart_block=256`、`warped_stem=48`、`warped_wart_block=212`、
  `shroomlight=59`；
- 下界 25 区块 / 6400 列：基岩 0/127 全对、`other=0`；netherrack **318837**、lava
  **14586**（较上轮 14679 少 93 格——巨型菌菌盖在低洼熔岩海边缘列覆盖了熔岩，见残余
  边界）、quartz 1854、nether_gold 1894、ancient_debris 598、magma 1109、glowstone 518、
  soul_sand 1103、soul_soil 2210、blackstone 4904、fungi 26、roots 54；
- 5 群系 cells `[2,7,34,49,59]`；`top_by_biome` 为地表（warped_nylium 467 等，菌体被
  跳过）；`bad_top={}`；桥 `deck=965/fence=386/pier=3000/bad=0/outside_range=0`；
  确定性通过；
- 末地 22 区块（end_stone 33944/obsidian 1762/purpur 382/end_rod 17/chorus 137/46）与
  overworld 全部保持通过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r125c`）
- **87/87 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 原样、host clean exit。

### 3.3 维度协议探针回归（`build/dimension-r125`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建（bridge）、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-fe1hbw7m`：`large 19 32 0 676`；19/19、95/95、targets 469；RSS 676 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r127/`，`rel-r127-*.log`，20:46–20:55，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（1778 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.6 重型 13 根真实进服（`join-r125-final.log`，20:55–21:23，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（下界巨型菌）

- 树形简化：单直菌柄（4~6 高）+ 2 层菌盖（r2 去角 / r1）+ 四边中点 4 个菌光体；无
  原版分叉/菌盖垂挂/更大多层伞盖；无垂泪藤/缠怨藤/菌光体随机分布/下界疣田；
- 每种每区块至多 1 株（选位 = 匹配群系 cell 内哈希最大列），非原版森林密度/散布；
- 巨型菌在低洼熔岩海边缘的菌盖会覆盖熔岩（本轮 lava 14679→14586）；与要塞桥重叠时
  桥后发覆盖；大菌下方小菌/根保留；
- 其余下界边界同 B4-62/B4-64（5 群系、无堡垒/猪灵/生物/火/灵魂火）；末地同 B4-63；
  overworld 同 B4-60..B4-68；运行时既有边界（streams `RandomState` 唯一 WARN、
  动态注册表、BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、
  ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r125c
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r125
```
