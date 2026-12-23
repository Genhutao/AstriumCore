# 第 121 轮（B4-65）：地下洞穴水囊 + 沙漠水井

基线：`8b8b554`（B4-64；下界要塞桥；worldgen 81/81）。

本轮为 overworld 增加两类真实地物：**地下洞穴水囊**（y∈[-30,-10] 洞穴空间 5% 水格）
与**沙漠水井**（沙漠群系区块中心 5×5 砂岩井 + 井水）；worldgen 探针 **81 → 83 项**
（`features.cave_water_pockets`、`features.desert_wells`），新增地形/井体边界校验。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 洞穴水囊
- 既有洞穴分支（`y∈[-56,h-8] && is_cave`）：
  - `y≤-40` 且 `hash3(...,82)<0.040` → `lava[level=0]`（B4-56，不变）；
  - **新增** `y∈[-30,-10]` 且 `hash3(...,83)<0.050` → `water[level=0]`；
  - 其余为空气（不回调）。
- 与深层熔岩囊分属不同 y 段；水/熔岩都会在后续原生流体语义下演化（见残余边界）。

### 1.2 沙漠水井
- 在 `generate_chunk` 末尾（树/植被/水塘之后、`return 0` 前）：
  - 取区块中心列 `(base_x+8, base_z+8)` 的 `h`/群系；
  - 条件：`biome == Desert`、`66 ≤ h ≤ 84`、`hash3(s, cx, 900, cz, 430) % 9 == 0`；
  - 结构（本地 `clx=clz=8`，全部在区块内）：
    - 中心列 `h` 与 `h+1` 为 `water`；
    - `5×5` 台面 `y=h+1` 为 `sandstone`（中心格为水）；
    - `5×5` 井顶 `y=h+5` 为 `sandstone`；
    - 四角 `(±2,±2)` 柱 `y=h+2..h+4` 为 `sandstone`；
  - 后发覆盖：井范围覆盖同列仙人掌/枯灌木（沙漠无树/草/塘）。
- `desert_wells` 在 52 个生成区块中实测 1 座：区块 `(-20,-20)`，中心 h=82（世界
  (-312, 82..87, -312)）。

## 2. 探针（`worldgen_probe.py`）

- `scan_features` 洞穴扫描：`water` 计 `cave_water`；新增
  `features.cave_water_pockets`（`cave_water > 0`）。
- `check_generated_terrain`：
  - 每区块先探测是否存在水井（中心 `h+5` 砂岩且 `h+1` 水）；`in_well = |lx-8|≤2 且
    |lz-8|≤2`；
  - 顶层断言在 `in_well` 内允许 `water/sandstone/sand`（水井中心/井台；因相邻列自身
    h 可能等于井面高度 h+1，井后发覆盖会改写其顶层）；其余列仍严格按 `SURFACE_FOR_BIOME`；
  - `land-above(h+1)` 允许集合追加 `water`、`sandstone`（井台/井水/井顶）。
- 新增 `features.desert_wells`：遍历全部 52 生成区块中心列，命中“中心 h & h+1 水、
  h+5 砂岩、角 (+2,+2) h+1 砂岩”即记一座，要求 ≥1；报告井位置与 h。
- 中间失败保留：首版地形断言未识别井体，井中心（water）与若干相邻列（h 等于井面高度
  h+1 → 顶层被井台砂岩覆盖）报 `surface(...)=water/sandstone`；改为按区块探测井体 +
  5×5 范围允许后通过。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r121c.log`）
- **75/75 PASS**；`features.cave_water_pockets`: `cave_water=47`；
  `features.desert_wells`: `wells=[(-20, -20, 82)]`；
  `terrain.surface_bedrock_water_columns`: `ocean_cols=3323 land_cols=9989 bad=[]`；
  13 群系、矿/树/水塘/黏土/南瓜/深板岩/岩浆/下界 5 群系/末地 22 区块等既有检查全过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r121d`）
- **83/83 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 16 块原样、host clean exit；overworld 73 项 +
  下界/末地 10 项全绿。

### 3.3 维度协议探针回归（`build/dimension-r121`，`dimension-r121.log`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建（bridge）、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-zolevgfs`：`large 19 32 0 672`；19/19、95/95、targets 469；RSS 672 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r123/`，`rel-r123-*.log`，17:38–17:46，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（1735 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.6 重型 13 根真实进服（`join-r121-final.log`，17:47–18:14，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界

- **洞穴水囊**：仅洞穴空间 y∈[-30,-10] 的孤立 5% 水格；无含水层（aquifer）/水位面/
  连通水体/泉水（spring）/**瀑布**；水体生成后由原生流体语义自由流动（可能扩散/下落，
  非预填稳定水面）；深层熔岩囊同前（y∈[-56,-40] 4%）。
- **沙漠水井**：仅沙漠（不含恶地）；固定 5×5 井（井台/四角柱/井顶 + 中心 2 格水）；
  对齐区块中心 (8,8)，非种子随机位置/朝向；每区块 1/9 概率（需中心列沙漠且 66≤h≤84）；
  无战利品/井底结构/坏地水井。
- 13 群系/矿/树/水塘/黏土/南瓜边界同 B4-60；下界 5 群系/要塞桥同 B4-62/B4-64；末地
  外岛/固定末地城/y=258 占位同 B4-63；运行时既有边界（streams `RandomState` 唯一
  WARN、动态注册表、BlockState 一般查询、WorldData 天气/规则、Component codec、
  DataFixers、ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r121d
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r121
```
