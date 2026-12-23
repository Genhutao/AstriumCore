# 第 131 轮（B4-75）：村庄农田与路灯（9×9 足迹 + 2×7 农田 + 门前两盏灯）

基线：`1fc7911`（B4-74；地表湖泊；worldgen 92/92）。

本轮把村庄从 7×7 扩展为 **9×9 足迹**：在木屋与门前砾石路之外新增 **2×7 农田**
（1 格水源 + 13 格湿润耕地 + 成熟小麦）和 **路侧 2 盏落地火把**；worldgen 探针保持
92 项全过（`features.villages` 扩展为逐块校验农田/路灯/多火把候选；无 bot 84/84、
含 bot 92/92）。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 Palette
- `farmland`：`state_with("farmland", moisture=7)`（湿润耕地）；
- `wheat`：`state_with("wheat", age=7)`（成熟小麦）；
- 水源沿用既有 `p.water`（level=0）。

### 1.2 选址
- 足迹 9×9：中心仍 6..8，`clx±4 / clz±4` → 本地 2..12；
- 约束：81 列全部 `h∈[63,100]`、非 ocean/deep_ocean/beach，`base_y=max h∈[66,100]`；
  仍排除水井/传送门尝试区块；区块哈希 1/4 尝试（同前）；
- 实测 3 座：`(18,-3,7,7,69)`、`(15,3,8,8,90)`（base_y 89→90，因足迹扩到 9×9）、
  `(40,0,8,8,92)`。

### 1.3 结构（全部本区块内；在既有木屋/路基础上追加）
1. **地基**：9×9 低洼列填圆石到 `base_y`（水塘列从 h 起排干）；植被抑制半径 ±3 → **±4**；
2. **木屋**（不变）：5×5 木板地板、3 高墙体、原木四角、3 玻璃窗、南门洞、5×5+3×3 屋顶、
   室内中心火把；
3. **门前砾石路**（不变）：`clx-1..+1 × clz-3..-4`、`y=base_y`；
4. **农田**：`x=clx+3..clx+4`、`z=clz-3..clz+3`（2×7）：
   - `(clx+3, base_y, clz)` → **`water`**（水源，四周为耕地不流动）；
   - 其余 13 格 `base_y` → `farmland`（moisture=7），`base_y+1` → `wheat`（age=7）；
5. **路灯**：`(clx-2, base_y+1, clz-3)` 与 `(clx+2, base_y+1, clz-3)` 各 1 支 `torch`
   （门前路两侧落地灯）；
- 种子/生长：`worldplay` 既有 `is_random_tickable`/`is_crop`/`crop_supported` 已覆盖
  wheat+ farmland（随机刻作物生长/失去耕地弹出），本结构直接产出可收获的成熟小麦
  与湿润耕地。

## 2. 探针（`worldgen_probe.py`）

- `above_ok(h+1)` 追加 `wheat`、`farmland`；
- `check_generated_terrain`：`village_here` 区块顶层允许追加 `wheat`/`farmland`/`water`
  （农田列顶层 = 小麦/水面/耕地）；
- `features.villages` 重写：
  - 收集区块内**全部** `torch`（y 60..103）作为候选屋中心（新增 2 盏路灯；旧逻辑只取
    首个火把会误把路灯当屋中心），逐个校验，通过即计数并跳出；
  - 既有木屋/门洞/窗/屋顶/室内/砾石路校验不变；新增：
    - 农田 2×7：`(clx+3, by, clz)==water`；其余 13 格 `by==farmland`、`by+1==wheat`；
    - 路灯：`(clx±2, by+1, clz-3)==torch`；
  - 结果：3 座全部通过（含农田/路灯）。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r131a.log`）
- **84/84 PASS**；`features.villages`: 3 座（见上）；
- `terrain.surface_bedrock_water_columns`: ocean 3666 / land 9646 / `bad=[]`；
  `features.protected_top_layers_solid`: `protected_holes=0 ore_above_surface=0`；
- 河流 86、湖泊 257 列/4 区块、矿井 6、金字塔 1、紫水晶洞 2、金合欢 16/66、
  光照检查全过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r131b`）
- **92/92 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 原样、host clean exit。

### 3.3 维度协议探针回归（`build/dimension-r131`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建（bridge）、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-cgkr4u4x`：`large 19 32 0 677`；19/19、95/95、targets 469；RSS 677 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r133/`，`rel-r133-*.log`，01:50–01:59，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（2044 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.6 重型 13 根真实进服（`join-r131-final.log`，01:50–02:28，新 native）
- **13/13 `JOIN_OK`、13/13 `bridge_ok=true`**；最终 13/13 `failed=[]`。
- 合并批次 12 根一次 `failed=[]`；`big-globe` 仅 `client.command_tree_received`
  （Declare Commands 0x10 负载下漏收）瞬时失败，单根重跑 **`failed=[]`**
  （`join-r131-bigglobe-retry.log`）。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（村庄农田/路灯）

- 农田仅 **2×7 单一小麦**（直接种成熟 `age=7`；无胡萝卜/马铃薯/甜菜根、无播种→生长
  阶段演示、无堆肥桶/干草/谷仓/畜栏/动物）；仅 1 格水源；无耕地踩踏/干燥变化演示；
- 路灯为 2 支落地 `torch`（非灯笼/栅栏灯柱）；木屋/道路/屋顶与 B4-70 相同（无门方块、
  平板屋顶、单火把室内）；无多栋/教堂/铁匠铺/村民；
- 9×9 足迹使原有 3 座村庄中 `(15,3)` 的 base_y 由 89 变 90；低洼列圆石填基、水塘列
  排干；足迹内树/植被抑制；仅陆生群系、无群系专属变体；不跨区块；
- 其余世界生成边界同 B4-60..B4-74；运行时既有边界（streams `RandomState` 唯一 WARN、
  动态注册表、BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、
  ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r131b
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r131
```
