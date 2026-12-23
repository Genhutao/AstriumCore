# 第 122 轮（B4-66）：废弃传送门（Ruined Portal）

基线：`4d6c7da`（B4-65；洞穴水囊 + 沙漠水井；worldgen 83/83）。

本轮为 overworld 新增**废弃传送门**结构：5×5 下界岩基座（四角哭黑曜石、两侧金块）、
黑曜石 5×5 中空框（内 3×3 空气）、破败下界岩装饰；worldgen 探针 **83 → 84 项**
（`features.ruined_portals`），并扩展地形/植被/树的足迹处理。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 选址（确定性）
- 每区块哈希 `ph = hash3(s, cx, 910, cz, 431)`：`ph % 24 == 0` 且**非水井区块**
  （`hash3(s,cx,900,cz,430) % 9 != 0`）；
- 中心本地 `clx = 4 + (ph>>8)%5`、`clz = 4 + (ph>>12)%5`（4..8）；
- 足迹 5×5 要求全部在本地 `[2,12]`、非水塘、群系非 ocean/deep_ocean/beach；
- `base_y = max(足迹内 h)`，要求 `66 ≤ base_y ≤ 92`（台地/浮空兼容；足迹低洼处
  会被基座/柱填平至 base_y）。
- 新增 palette：`crying_obsidian`、`gold_block`。

### 1.2 结构（全部在区块内）
- **基座** `y=base_y`：5×5 下界岩；四角 `(±2,±2)` 哭黑曜石；`(±2,0)` 金块；
  共 19 下界岩 + 4 哭黑曜石 + 2 金块；
- **黑曜石框**（z=clz 平面）：`y=base_y+1` 与 `y=base_y+5` 各 5 格；`y=base_y+2..+4`
  两侧 `x=clx±2` 各 2 格 → 共 14 黑曜石；内部 3×3 保持空气（不 emit）；
- **破败装饰**：`(clx-2, base_y+1, clz-2)` 与 `(clx+2, base_y+1, clz+2)` 各 1 块下界岩
  （位于基座四角上方，均在 5×5 内）。
- 抑制：足迹 5×5 内不生成树、短草/花/仙人掌/枯灌木/西瓜/南瓜；基座覆盖足迹内
  自然地表（`base_y` 为足迹最高 h，低洼列被填至 base_y；`base_y` 列本身自然顶层被
  下界岩/哭黑曜石/金块替换）。

## 2. 探针（`worldgen_probe.py`）

- 新增 `PORTAL_BLOCKS = (netherrack, obsidian, crying_obsidian, gold_block)`。
- `check_generated_terrain`：每区块探测是否含传送门方块（在 `[h, h+6]` 扫描）；含则
  顶层允许 `PORTAL_BLOCKS`（基座/角/金块/破败装饰所在列；足迹内低列被填至 base_y）；
  `land-above(h+1)` 允许集合追加 4 种传送门方块；`in_well` 逻辑保持。
- 新增 `features.ruined_portals`：遍历全部 52 生成区块，定位黑曜石集合（≥12 块）：
  - 取最低黑曜石层 `ymin`，要求同一 z 且 x 连续 5 格（框底边）→ 推出 `clx/clz/base_y`；
  - 校验：中空 3×3（`base_y+2..+4`，`clx-1..+1`）全空气；两侧柱 `clx±2` 为黑曜石；
    顶边 `base_y+5` 5 格黑曜石；
  - 基座 5×5：四角哭黑曜石、`(±2,0)` 金块、其余 19 下界岩；
  - 破败装饰两块下界岩位于 `(clx-2,base_y+1,clz-2)` 与 `(clx+2,base_y+1,clz+2)`；
  - 要求命中 ≥1 座，报告 `(cx,cz,clx,clz,base_y)`。
- 中间失败：首轮地形断言未识别传送门 → 基座列顶层 `netherrack/crying_obsidian/
  gold_block/obsidian` 被报 `surface(...)`；加入区块级传送门探测与足迹允许后通过。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r122a.log`）
- **76/76 PASS**；`features.ruined_portals`: `portals=[(0, 15, 5, 6, 70)]`（区块 (0,15)，
  本地中心 `(5,6)`，`base_y=70`）；
- `terrain.surface_bedrock_water_columns`: ocean 3323 / land 9989 / `bad=[]`；
  `features.desert_wells`（`(-20,-20,82)`）、`features.cave_water_pockets`（47）等
  既有 52 项 + 下界/末地 10 项全过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r122b`）
- **84/84 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 16 块原样、host clean exit。

### 3.3 维度协议探针回归（`build/dimension-r122`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建（bridge）、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-veh9ep4o`：`large 19 32 0 683`；19/19、95/95、targets 469；RSS 683 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r124/`，`rel-r124-*.log`，18:19–18:28，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（1739 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.6 重型 13 根真实进服（`join-r122-final.log`，18:29–18:56，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（废弃传送门）

- 仅固定 5×5 基座 + 单平面 5×5 框 + 2 块破败下界岩；无下界岩/黑石/岩浆块/金块
  散落堆、无箱子（金块/金锭/打火石/火焰弹/附魔金苹果战利品）、无熔岩池/岩浆块、
  无藤蔓/雪层覆盖、无哭泣黑曜石自然生成；不含实际 `nether_portal` 方块（框未点燃）。
- 选址对齐区块内 4..8、1/24 区块（排除了水井区块）；仅陆地（非 ocean/deep/beach），
  `base_y∈[66,92]`；固定坐标/朝向（z 平面），非原版多朝向/台地/浮空变体/随机旋转；
  `base_y` 足迹台地以最高 h 填平，低洼列被填实。
- 足迹内仅抑制树/草/花/仙人掌/枯灌木/西瓜/南瓜；不处理已生成其余植被/水塘（选址已
  排除水塘列，但邻列水塘边缘不排除——若水塘紧邻足迹可能露边）。
- overworld 其余边界同 B4-65；下界/末地同 B4-62/B4-63/B4-64；运行时既有边界
  （streams `RandomState` 唯一 WARN、动态注册表、BlockState 一般查询、WorldData
  天气/规则、Component codec、DataFixers、ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r122b
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r122
```
