# 第 119 轮（B4-63）：末地外岛、末地城与远末地空区块合法化

基线：`9215a15`（B4-62；下界 5 群系；worldgen 78/78）。

本轮继续末地世界生成：新增**末地外岛**（外层区块随机紫颂岛）与**末地城**（固定 (6,6)
区块的紫珀塔楼 + 末地烛），并修复真实缺陷——**远末地纯空气区块生成失败**
（`worldgen produced empty chunk`）。worldgen 探针 **78 → 80 项**，覆盖 22 个末地区块。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 末地外岛
- `struct EndOuterIsland { exists, ilx, ilz, rad, base_top, city }`；
  `end_outer_island(s, cx, cz)`：
  - 仅区块中心距原点 `>= 96` 的外层区块（ccx²+ccz² ≥ 96²）可能生成，避免与主岛
    （r<78）重叠；
  - 末地城固定 `(6,6)`（区块中心世界 (104,104)，r≈147.2）；
  - 其余外层区块 `unit01(hash3(s, cx, 700, cz, 420)) < 0.45` 生成外岛；
  - 岛中心本地坐标 `ilx/ilz ∈ [5,10]`，半径 4~5，`base_top ∈ [56,63]`（城市 62）；
  - 岛体**完全落在本区块内**（不跨区块）：`d2 ≤ rad²`，顶面 `top = base_top - d2/12`，
    底 `top - 5`（城市 -7），全部 `end_stone`。
- 外岛紫颂：非城内中心柱基（|dx|≤3 且 |dz|≤3 跳过）的岛列 10% 概率生成 2~4 节
  `chorus_plant` + 顶部 `chorus_flower`。

### 1.2 末地城（区块 (6,6)，基面 y=62）
- 5×5 紫珀塔楼（`dy=0..23`，`y=62+dy`）：
  - 地板 `dy=1,6,12,18`（5×5 紫珀）；屋顶 `dy=21`（5×5）；顶帽 `dy=22`（3×3）；
  - 墙体 `dy=2..20` 外圈紫珀；窗：`dy=4/10/16` 四面边中点放 `end_rod`；
  - 顶灯 `dy=23` 中心 `end_rod`；
  - 四角尖塔：`(±2,±2)` 在 `dy=22` 紫珀、`dy=23` `end_rod`。
- 新 `BlockPalette`：`purpur_block`、`end_rod`。

### 1.3 修复：远末地纯空气区块生成失败（真实缺陷）
- 复现：末地远区块（如 (7,6)、(8,8)、(0,8)）无主岛/柱/外岛 → `generate_end_chunk` 不
  emit 任何方块 → `generate_worldgen_chunk` 见 `emit.chunk == nullptr` 返回
  `"worldgen produced empty chunk"` → `mc_store_load_chunk` 返回 1/2（探测 `loads`
  多块 rc=2）。
- 修复：每个末地区块末尾 emit 一个基岩生成标记 `(lx=0, y=258, lz=0)`。y=258 在末地
  0..255 可玩高度之外（且末地线缆 16 段只编码 y 0..255，不发送该方块），仅使 store
  拥有“已生成但纯空气”的合法 chunk，避免远区块加载失败；主岛/柱/外岛/城市内容不受影响。
- 边界：非原版标记方块（仅远末地空区块；主岛区无）；若后续支持末地 y>255 或 24 段线缆
  需替换为显式空区块标记语义。

## 2. 探针（`tools/server-bench/worldgen_probe.py`）

- `e_chunks` 由 9 扩到 **22**：新增外岛/城市区块 `(6,6),(7,6),(-7,6),(6,-7),(-7,-7),
  (8,8),(-8,8),(8,-8),(-8,-8),(0,8),(8,0),(-8,0),(0,-8)`。
- 末地扫描允许集合增加 `purpur_block`、`end_rod`（`other=0` 仍严格）。
- 新增 `dimensions.end_outer_islands`：外层区块（e_chunks[9:] 中中心距 ≥96、13 个）中
  `end_stone>8` 的区块 ≥2（含 (6,6) 城岛 + 至少 1 个随机外岛）；城市区块自身含陆地；
  `end_stone>5000`（实测 33944）。
- 新增 `dimensions.end_city`：城市区块 (6,6) 内 `purpur_block>150`、`end_rod≥8`，且
  全采样区 `purpur_block>150`、`end_rod≥8`（实测 382/17）。
- 中间失败保留：① 外岛概率初设 0.22 → 13 个采样外层块仅 1 个有陆地；调 0.45；
  ② `(7,6)/(8,8)/…` rc=2 → 空区块标记修复后 22 块全 rc=0；
  ③ `outer_chunks_with_land` 初版把城市块计入又未排除，判据改为“外层块含城市 ≥2 且
  城市块自身有陆地”。

## 3. 实测

### 3.1 完整 worldgen（`build/worldgen-r119c`，`worldgen-r119c.log`）
- **80/80 PASS，0 FAIL**：
  - 末地 22 区块全部加载成功；`end_stone=33944`、`obsidian=1762`（四柱 y=70 全对）、
    `purpur_block=382`、`end_rod=17`、`chorus_plant=137`、`chorus_flower=46`；`other=0`；
  - 外岛：13 个外层采样块中 2 个含陆地（城市 (6,6) + 随机外岛）；城市块陆地存在；
  - 城市：城内 purpur 382 / end_rod 17；末地 biome cells `{56}`；
  - 下界 5 群系（14 块 3584 列、lava 7223、菌/根、逐列表面一致）与 overworld 68 项
    全部保持通过；bot 进服 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
    生成群系 varied、heightmaps 合理、saved 原样、host clean exit。

### 3.2 维度协议探针回归（`build/dimension-r119`，`dimension-r119.log`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.3 构建/自测/屏幕
- native 增量重建、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-ehtenk8i`：`large 19 32 0 663`；19/19、95/95、targets 469；RSS 663 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.4 REL 9 项顺序回归（`build/rel-r121/`，`rel-r121-*.log`，16:13–16:21，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（3636 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.5 重型 13 根真实进服（`join-r119-final.log`，16:23–16:50，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（末地）

- **外岛**：仅随机小岛（半径 4~5、5~8 厚、end_stone + 稀疏紫颂）；不跨区块；无末地
  折跃门/末地城传送；无末影人/潜影贝/末影龙。
- **末地城**：固定单个 5×5 紫珀塔（4 层 + 顶帽 + 四角尖塔 + 窗/顶末地烛），固定在区块
  (6,6)（不随种子移动，非原版多塔/船/坩埚/潜影贝）；无战利品箱/潜影贝/鞘翅/龙头。
- **纯空气远区块**：基岩标记在 y=258（末地可玩高度 0..255 之外；末地 16 段线缆不发送）；
  属已生成空区块的存储占位（非原版方块语义）。
- **主岛/柱/紫颂**：沿用 B4-61 简化（紫颂直线 2~4 节 + 顶花；无紫颂果/花掉落扩展）。
- 传送/存档/方块路由沿用 B2 语义；生成区块仅内存、不主动写回；下界边界同 B4-62；
  overworld 边界同 B4-60；运行时既有边界（streams `RandomState` 唯一 WARN、动态注册表、
  BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、ChunkHolder、
  ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r119c
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r119
```
