# 第 128 轮（B4-72）：地下紫水晶洞（球壳 + 中空腔）

基线：`ea8b5d8`（B4-71；废弃矿井；worldgen 89/89）。

本轮新增**地下紫水晶洞**：半径 5 球壳（外层平滑玄武岩 → 方解石 → 紫水晶块 → 紫水晶母岩）
包中空腔；复用第 127 轮的 carve 哨兵 `0xFFFF` 清空腔体；worldgen 探针 **89 → 90 项**
（`features.amethyst_geodes`，逐格壳层校验）。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 Palette
- 新增 `budding_amethyst`、`amethyst_block`、`calcite`、`smooth_basalt`。

### 1.2 选址
- 每区块 `gh = hash3(s, cx, 940, cz, 436)`；`gh % 16 == 0`；
- 球心本地 `glx = 5 + (gh>>8)%6`、`glz = 5 + (gh>>12)%6`（5..10）、
  `gy0 = 2 + (gh>>16)%17`（2..18）；半径 5 球完整落在本区块内（5±5 ∈ 0..15、
  y ∈ -3..23，均合法高度）。

### 1.3 壳层（`d2 = dx²+dy²+dz²`，半径 5）
| d2 | 方块 |
|---|---|
| > 25 | 不写（球外，保持地形/洞穴） |
| 16 < d2 ≤ 25 | `smooth_basalt`（外层） |
| 12 < d2 ≤ 16 | `calcite` |
| 8 < d2 ≤ 12 | `amethyst_block` |
| 5 < d2 ≤ 8 | `budding_amethyst`（内层母岩） |
| d2 ≤ 5 | carve 空气（中空腔） |

- 发射顺序：terrain（含矿/洞穴）之后、矿井/地表植被之前；可覆盖 y -3..23 的石/深板岩/
  矿/洞穴；与矿井（y 33..42）、地表结构（村庄/传送门/水井，≥66）不重叠。
- 使用同一 carve 哨兵（`0xFFFF` → `sec[idx]=0`），不新增 ABI/协议字段。

## 2. 探针（`worldgen_probe.py`）

- 新增 `features.amethyst_geodes`：遍历 52 生成区块扫描 `budding_amethyst`（y -5..25）；
  母岩壳层关于球心对称，取均值即球心（须为整数）；逐格校验半径 5 内全部 `d2 ≤ 25`
  格子的期望方块（air/母岩/紫水晶块/方解石/平滑玄武岩精确匹配）；全部通过才计一座，
  要求 ≥1。
- 结果：2 座 — `(18,-3, clx9, clz10, y12)`、`(15,1, clx5, clz10, y13)`；
  `features.caves_exist` 仍 24/24（洞腔 air 计入）；`features.mineshafts` 仍 6 座
  （y 33..42 与晶洞不重叠）；地形/海洋/地表/保护层检查全部 `bad=[]`。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r128a.log`）
- **82/82 PASS**；`features.amethyst_geodes`: `count=2`（见上）；
- `terrain.surface_bedrock_water_columns`: ocean 3409 / land 9903 / `bad=[]`；
  `features.caves_exist`: `chunks_with_caves=24/24`；`features.mineshafts`: 6 座；
  `features.protected_top_layers_solid`: `protected_holes=0 ore_above_surface=0`；
- 13 群系/矿/树/水塘/水井/传送门/村庄/河流/下界 5 群系/巨型菌/要塞桥/末地 22 区块等
  既有检查全过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r128b`）
- **90/90 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 原样、host clean exit。

### 3.3 维度协议探针回归（`build/dimension-r128`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建（bridge）、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-lh07kevc`：`large 19 32 0 666`；19/19、95/95、targets 469；RSS 666 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r130/`，`rel-r130-*.log`，23:15–23:24，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（2110 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.6 重型 13 根真实进服（`join-r128-final.log`，23:24–23:52，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（紫水晶洞）

- 固定半径 5 球壳、单层壳序（平滑玄武岩/方解石/紫水晶块/母岩）；无原版可变大小/裂开
  晶洞、无 `amethyst_cluster`/`small_amethyst_bud`/`medium_amethyst_bud`/`large_amethyst_bud`
  （朝向状态未建模）；无母岩再生/晶簇生长 tick；无晶洞专属音效/粒子。
- 每区块至多 1 座（1/16 区块），中心本地 5..10、y0 2..18；可覆盖 y -3..23 的石/深板岩/
  矿/洞穴（清空/替换）；不生成于地表/矿井层；不跨区块。
- 其余世界生成边界同 B4-60..B4-71；运行时既有边界（streams `RandomState` 唯一 WARN、
  动态注册表、BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、
  ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r128b
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r128
```
