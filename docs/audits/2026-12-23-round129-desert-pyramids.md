# 第 129 轮（B4-73）：沙漠金字塔（阶梯主体 + 橙色陶瓦角饰 + 地下密室 4 金块）

基线：`b1647aa`（B4-72；紫水晶洞；worldgen 90/90）。

本轮新增**沙漠金字塔**：9×9 足迹、9→7→5→3 阶梯砂岩主体、7×7/5×5 四角橙色陶瓦、
砂岩地基、地下 5×5 密室（四角 4 金块 + 砂岩地板）；worldgen 探针 **90 → 91 项**
（`features.desert_pyramids`，逐块结构校验）。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 Palette
- `orange_terracotta` 已在 palette（恶地条带用）；首版新增重复字段导致 C2086 重定义编译
  失败 → 删除重复定义，复用既有字段与初始化；`sandstone`/`gold_block` 已有。

### 1.2 选址（确定性，避开其它地表结构）
- 每区块 `ph = hash3(s, cx, 950, cz, 438)`；`ph % 4 == 0`；
- 排除：水井区块（`%9==0`）、废弃传送门区块（`%24==0`）、村庄尝试区块
  （`hash3(...,920,432)%4==0`）；
- 中心固定本地 `(8,8)`，9×9 足迹本地 4..12；要求全足迹 `Biome::Desert`、`h∈[63,86]`、
  `base_y = max h ∈ [66,84]`；
- 实测 52 个生成区块中 1 座：`chunk (16,3) 中心 (8,8) base_y=79`。

### 1.3 结构（全部本区块内）
1. **地基**：9×9 低洼列（`h < base_y`）从 `h+1` 填 `sandstone` 到 `base_y-1`；
2. **阶梯**：`l=0..3`，半径 `4-l`（9×9 / 7×7 / 5×5 / 3×3），`y=base_y+l`；
   `sandstone`，`l∈{1,2}` 的四角 `(±rad, ±rad)` 为 `orange_terracotta`；
3. **地下密室**：取密室 5×5 足迹内**最低地形高度** `min_h`；
   - `y = min_h-10 .. min_h-8` 5×5 carve 空气（`0xFFFF`）；
   - `y = min_h-9` 四角 `(±2,±2)` 放 4 个 `gold_block`；
   - `y = min_h-11` 5×5 `sandstone` 地板；
   - 密封（无通道）；对足迹内任一列 `h ≥ min_h`，密室最高 `min_h-8 ≤ h-8`，位于保护层
     `[h-7,h]` 与次表层 `[h-3,h-1]` 之下；
4. 9×9 足迹内抑制地表植被（仙人掌/枯灌木）；与村庄/水井/传送门区块互斥。

### 1.4 调参中间失败
- 初版密室固定在 `base_y-10..base_y-8`：金字塔 9×9 内低洼列（如 h=71/72、base_y=79）
  的密室落入其 `[h-7,h]` 与 `[h-3,h-1]` → 探针报
  `subsurface(...)=air want sand` 与 `protected_holes=25`；改为以 `min_h` 锚定后
  `protected_holes=0`、`subsurface` 全过（`terrain bad=[]`）。

## 2. 探针（`worldgen_probe.py`）

- `above_ok(h+1)` 追加 `orange_terracotta`；
- `check_generated_terrain`：扫描 `orange_terracotta`（y 60..95）判定 `pyramid_here`，
  该区块顶层允许 `sandstone`/`orange_terracotta`（金字塔底层/角饰顶面）；
- 新增 `features.desert_pyramids`：在 52 生成区块扫描 `y∈[55,76]` 的 `gold_block`，
  识别间距 4 的 2×2 四角金块阵列 → 推得中心 `(clx,clz)` 与金块层 `gy`；`base_y` 取
  9×9 足迹最高 h；校验：
  - 阶梯 `l=0..3` 精确方块（`orange_terracotta` 角饰 / 其余 `sandstone`）；
  - 密室 `gy-1..gy+1` 5×5：`gy` 层四角 `gold_block`，其余 `air`；地板 `gy-2` 5×5 `sandstone`；
  - 低洼列 `h+1` 为 `sandstone`/`orange_terracotta`；
  - 全部通过才计一座，要求 ≥1。
- 结果：`pyramids=[(16,3,clx8,clz8,by79)] count=1`；`terrain bad=[]`、
  `protected_holes=0`、`caves 24/24`、`mineshafts 6`、`geodes 2` 均保持。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r129c.log`）
- **83/83 PASS**；`features.desert_pyramids`: `count=1`（见上）；
- `terrain.surface_bedrock_water_columns`: ocean 3409 / land 9903 / `bad=[]`；
  `features.protected_top_layers_solid`: `protected_holes=0 ore_above_surface=0`；
- 13 群系/矿/树/水塘/水井/传送门/村庄/河流/下界 5 群系/巨型菌/要塞桥/末地 22 区块/
  矿井/紫水晶洞等既有检查全过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r129d`）
- **91/91 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 原样、host clean exit。

### 3.3 维度协议探针回归（`build/dimension-r129`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建（bridge）、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-mhwig3rk`：`large 19 32 0 677`；19/19、95/95、targets 469；RSS 677 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r131/`，`rel-r131-*.log`，00:04–00:13，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（1725 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.6 重型 13 根真实进服（`join-r129-final.log`，00:13–00:42，新 native）
- **13/13 `JOIN_OK`、13/13 `bridge_ok=true`**；最终 13/13 `failed=[]`。
- 合并批次中 11 根一次 `failed=[]`；两处瞬时噪声（与运行时/世界生成无关）：
  - `streams-reflowing`：`client.command_tree_received` + `content.command_tree_has_mod_commands`
    （Declare Commands 0x10 负载下漏收）；单根重跑 1 次仍偶发，重跑 2 次
    **`failed=[]`**（`/streams reflow cancel` 走 `registered_other`，met 1/1；
    `join-r129-streams-retry2.log`）；
  - `the-graveyard-fabric`：`server.mob_entity_loot`（掉落物出现窗口内未捕获
    `item_entity_dropped=False`，其余 10 子项全 true）；单根重跑 **`failed=[]`**，
    11 项全 true（`item_entity_dropped=True`、`drops_from_table=True`），
    `/chronicle reset` 与 `/horde trigger` 均 usable、met 2/2、custom 5
    （`join-r129-graveyard-retry.log`）。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 10 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（沙漠金字塔）

- 主体简化为 4 层阶梯（9/7/5/3，无顶 1×1、无四角塔楼/垛口、无正门/入口通道、无 TNT
  陷阱/箱子/木乃伊）；橙色陶瓦仅 l=1/2 四角；纯 `sandstone` 基色（无錾制/平滑砂岩纹理）。
- 地下密室 5×5×3 密封、仅 4 金块 + 砂岩地板（无箱子/战利品/陷阱/入口；无法从外部进入）；
  以 `min_h-10..-8` 锚定，可能切到该深度天然洞穴/矿石（carve/替换）。
- 仅沙漠群系、中心固定 (8,8)、9×9 足迹、h 63..86、base_y 66..84；每区块 1/4 尝试并
  排除水井/传送门/村庄尝试区块；不跨区块。
- 其余世界生成边界同 B4-60..B4-72；运行时既有边界（streams `RandomState` 唯一 WARN、
  动态注册表、BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、
  ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r129d
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r129
```
