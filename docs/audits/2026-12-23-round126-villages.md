# 第 126 轮（B4-70）：村庄（木屋 + 圆石地基 + 屋顶 + 火把 + 砾石路）

基线：`d4f10b3`（B4-69；下界巨型菌；worldgen 87/87）。

本轮为 overworld 新增**村庄**：5×5 木屋（木板地板/墙体、原木四角、3 玻璃窗、南门洞、
5×5+3×3 屋顶、室内火把）+ 7×7 圆石地基（低洼列填基、水塘列排干）+ 门前 3×2 砾石路；
worldgen 探针 **87 → 88 项**（`features.villages`，逐块结构校验）。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 Palette
- 新增 `oak_planks`、`cobblestone`、`glass`、`torch`（`oak_log`/`gravel` 已有）。

### 1.2 选址（确定性）
- 每区块 `vh = hash3(s, cx, 920, cz, 432)`：`vh % 4 == 0`，且**非水井区块**
  （`hash3(...,900,430)%9 != 0`）、**非废弃传送门区块**（`hash3(...,910,431)%24 != 0`）；
- 中心 `clx = 6 + (vh>>8)%3`、`clz = 6 + (vh>>12)%3`（6..8；7×7 足迹本地 3..11，路到
  z=2..4）；
- 约束：7×7 足迹全部列 `63 ≤ h ≤ 100`、群系非 ocean/deep_ocean/beach；`base_y =
  足迹内最高 h ∈ [66,100]`；
- 实测 52 个生成区块中 **3 座**：`(18,-3,clx7,clz7,base 69)`、`(15,3,8,8,89)`、
  `(40,0,8,8,92)`。

### 1.3 结构（全部在区块内）
1. **地基**：7×7 每列 `h+1..base_y` 填 `cobblestone`；水塘列从 `h` 起填（覆盖 y=h 的水
   排干）；`h==base_y` 列不填（顶层自然地表，屋/路列由后续覆盖）。
2. **门前砾石路**：`clx-1..clx+1 × clz-3..clz-4`、`y=base_y` 共 6 格 `gravel`。
3. **地板**：5×5 `oak_planks`、`y=base_y`（覆盖地基顶/水塘列顶层）。
4. **墙体** `y=base_y+1..+3`：
   - 四角 `(±2,±2)` → `oak_log`；
   - 边中点 `by+2`：北 `(0,2)`、东 `(2,0)`、西 `(-2,0)` → `glass`（3 窗）；
   - 南墙 `(0,-2)` 的 `dy=1..2` 留**门洞**（空气），`dy=3` 木板过梁；
   - 其余边 → `oak_planks`。
5. **屋顶**：`y=base_y+4` 5×5 `oak_planks` + `y=base_y+5` 3×3 `oak_planks`。
6. **火把**：室内中心 `(clx, base_y+1, clz)` 1 支 `torch`。
- 植被/树在 7×7 足迹内抑制；发射顺序在地形/植被/树/水井/传送门之后（与水井/传送门
  区块互斥）；低洼列圆石填基使屋/路不下悬。

## 2. 探针（`worldgen_probe.py`）

- `above_ok(h+1)` 追加 `oak_planks/cobblestone/oak_log/glass/torch/gravel`；
- `check_generated_terrain`：每区块扫描 `torch`（y 60..103）判定 `village_here`；村庄
  区块顶层允许 `oak_planks/gravel/cobblestone`（屋地板/砾石路/水塘排干列）；
- `scan_features` 树干底校验允许 `oak_planks/cobblestone` 支撑（村庄原木角柱）；
- 新增 `features.villages`：遍历 52 生成区块定位 `torch` → 推导 `(clx,clz,base_y)` 并
  逐块校验：地板 5×5 木板；四角原木 `by+1..+3`；3 窗玻璃（by+2 北/东/西）；门洞
  `(0,-2) by+1..+2` 空气 + `by+3` 木板；屋顶 5×5（by+4）+ 3×3（by+5）；室内 `by+1..+3`
  3×3 除中心火把外全空气；门前 3×2 砾石（by）；全部通过才计一座，要求 ≥1。

### 调参中间失败（保留记录）
- 初版 `%32` / `%16` → 0 座：7×7 全列 `h∈[63,86]` 过严（足迹常含河流 h=61 或山地
  >86），且水塘列直接拒绝（4~10%/列 → 7×7 几乎必含水塘）；中心 5..10 易使足迹落到
  海/河。
- 修正：放宽 `h∈[63,100]`、`base_y∈[66,100]`；水塘列改为排干填圆石；中心收拢 6..8；
  火把探测窗口从 `h..h+9` 扩到 60..103（`base_y` 可远高于低列自身 h）。
- 调试：临时每区块强制村庄（无约束）→ 15 座；去掉强制后 `%8` → 0，`%4` → 3 座。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r126k.log`）
- **80/80 PASS**；`features.villages`: 3 座（`(18,-3,7,7,69)`、`(15,3,8,8,89)`、
  `(40,0,8,8,92)`）；
- `terrain.surface_bedrock_water_columns`: ocean 3409 / land 9903 / `bad=[]`；
  `features.protected_top_layers_solid`: `protected_holes=0 ore_above_surface=0`；
  13 群系/矿/树/水塘/水井/传送门/河流/下界 5 群系/巨型菌/要塞桥/末地 22 区块等既有检查
  全过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r126l`）
- **88/88 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 原样、host clean exit。

### 3.3 维度协议探针回归（`build/dimension-r126`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建（bridge）、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-fy_mk94t`：`large 19 32 0 678`；19/19、95/95、targets 469；RSS 678 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r128/`，`rel-r128-*.log`，21:33–21:42，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（1873 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.6 重型 13 根真实进服（`join-r126-final.log`，21:42–22:12，新 native）
- **13/13 `JOIN_OK`、13/13 `bridge_ok=true`**；最终 13/13 `failed=[]`。
- 合并批次中 11 根一次 `failed=[]`；`streams-reflowing`、`prefab` 仅
  `client.command_tree_received`（streams 连带 `content.command_tree_has_mod_commands`）
  瞬时漏收 Declare Commands(0x10)（已知负载下探针时序噪声，与运行时无关）；两者单根
  重跑均 **`failed=[]`**（`join-r126-streams-retry.log`、`join-r126-prefab-retry.log`）。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（村庄）

- 仅**单栋 5×5 木屋 + 3×2 砾石路**：无多栋/塔楼/教堂/铁匠铺/农场/畜栏/水井/路灯/
  围墙；无村民/铁傀儡/猫/动物（无实体生成）；无床/箱子/工作台/熔炉/书架等室内陈设；
  无门方块（南墙为 2 高空气门洞）；屋顶为 5×5 + 3×3 平板（非楼梯/人字顶）；仅 1 支
  火把；无村庄群系专属变体（橡木屋可在任意陆生群系，含沙漠/恶地/雪原/丛林/热带草原）。
- 选址：每区块 1/4 尝试（排除水井/传送门区块），实际 52 区块样本中 3 座；7×7 足迹
  要求全列 `63≤h≤100`、非 ocean/beach、`base_y∈[66,100]`；低洼列圆石填基（可能形成
  较高石基），水塘列被圆石排干；足迹内树/植被被抑制；不跨区块。
- 其余世界生成边界同 B4-60..B4-69；运行时既有边界（streams `RandomState` 唯一 WARN、
  动态注册表、BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、
  ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r126l
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r126
```
