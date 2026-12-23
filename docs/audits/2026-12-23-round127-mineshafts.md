# 第 127 轮（B4-71）：地下废弃矿井（3×3×16 走廊 + 铁轨 + 木板 + 栅栏 + 火把）

基线：`19edd17`（B4-70；村庄；worldgen 88/88）。

本轮为 overworld 新增**地下废弃矿井**：区块内 3×3×16 走廊（carve 挖空 + 木板地面 +
中心铁轨 + 2 对橡木栅栏支柱 + 3 支火把），沿 x 或 z 轴贯穿本区块；为支持“先地形后挖空”
新增内部 **carve 哨兵 0xFFFF**；worldgen 探针 **88 → 89 项**（`features.mineshafts`）。

## 1. 改动

### 1.1 carve 哨兵（`native/src/bridge/store.cpp`）
- `worldgen_emit`：`state == 0xFFFF` 为内部 carve 哨兵（合法方块 state 均 < 0xFFFF）：
  - 段已存在 → `sec[idx] = 0`（把先前地形发射的方块清为空气）；
  - 段不存在（全空气）→ 直接返回；`state == 0` 仍忽略（发射空）。
- 仅 worldgen 内部使用；不改变对外 ABI/协议；carve 发生在 terrain 发射之后。

### 1.2 矿井（`native/src/world/worldgen.cpp`）
- Palette 新增 `rail`、`oak_fence`（`oak_planks`/`torch` 已有）。
- 选址：`hash3(s, cx, 930, cz, 434) % 8 == 0`；方向 `along_x = ((h>>3)&1)==0`；
  `y0 = 33 + (h>>8)%10`（33..42）；横向 `off = 4 + (h>>16)%6`（4..9，3 宽）；
  **仅陆地走廊**：3×16 全部列 `h ≥ 63`（否则跳过，避免在海洋/河流下方挖穿海床/河床）。
- 结构（全部本区块内）：
  1. 挖空 `y0..y0+2`、3 宽 × 16 长（`sink.emit(..., 0xFFFF)`）；
  2. 木板地面 `y0-1` 3 宽 × 16 长 `oak_planks`；
  3. 中心线 `y0` 16 格 `rail`；
  4. 轴向 `a=4, 10` 两侧（s=0,2）`y0+1..+2` 四根 `oak_fence` 支柱（共 8 格）；
  5. 轴向 `a=2, 8, 14` 侧列（s=0）`y0+1` 各 1 `torch`（共 3 支）。
- 发射顺序：terrain（含矿/洞穴）之后、地表植被/树之前；与地表结构（水井/传送门/村庄）
  不同高度层，互不冲突（村庄/传送门只替换地表及以上）。
- 与既有 caves 的关系：矿井 carve 的 air 会计入探针 `caves_exist`（cave_chunks 增加，
  仍 PASS）；矿石扫描忽略木板/铁轨/栅栏/火把；`protected top`/`land-above` 不受影响。

## 2. 探针（`worldgen_probe.py`）

- 新增 `features.mineshafts`：遍历 52 生成区块，扫描 `y∈[32,46]` 的 `rail`：
  - 要求某 y0 恰有 16 格铁轨且沿 x（x 连续 0..15、z 唯一）或 z（z 连续 0..15、x 唯一）；
  - 逐格校验 3×3×16：`dy=0,s=1` 为 `rail`；`a∈{4,10}, s∈{0,2}, dy∈{1,2}` 为
    `oak_fence`；`a∈{2,8,14}, s=0, dy=1` 为 `torch`；其余 `y0..y0+2` 为 `air`；
    `y0-1` 3 宽为 `oak_planks`；
  - 另校验 `a=4/10` 两侧栅栏与 `a=2/8/14` 火把；全部通过计一座，要求 ≥1。
- 中间失败保留：
  1. 首轮无陆地限制：深海洋区（h≈40）被 carve 挖穿海床 → `surface(...)=air`、
     `water(...)`、`ocean-floor(...)=air` 报错；加 3×16 全列 `h≥63` 约束后恢复；
  2. 校验初版把走廊中心 `y0` 期望为 air（实际为 rail）、且未把栅栏/火把位置纳入期望 →
     全部矿块判失败；修正期望后 PASS；
  3. 调试扫描确认 6 座矿井：`(19,-3,41,'x',5)`、`(18,-2,33,'z',8)`、`(15,3,42,'z',4)`、
     `(0,15,37,'z',8)`、`(40,40,33,'z',10)`、`(-40,0,35,'z',10)`。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r127c.log`）
- **81/81 PASS**；`features.mineshafts`: `count=6`（见上）；
- `terrain.surface_bedrock_water_columns`: ocean 3409 / land 9903 / `bad=[]`；
  `features.caves_exist`: `chunks_with_caves=24/24`；`features.protected_top_layers_solid`:
  `protected_holes=0 ore_above_surface=0`；
- 13 群系/矿/树/水塘/水井/传送门/村庄/河流/下界 5 群系/巨型菌/要塞桥/末地 22 区块等
  既有检查全过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r127d`）
- **89/89 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 原样、host clean exit。

### 3.3 维度协议探针回归（`build/dimension-r127`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建（bridge + host 因 store.cpp 改动重建）、已部署
  `build/lite-host/heavy-r5/final/`；Java 无改动，`MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-7a849a0k`：`large 19 32 0 670`；19/19、95/95、targets 469；RSS 670 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r129/`，`rel-r129-*.log`，22:25–22:34，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（1788 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.6 重型 13 根真实进服（`join-r127-final.log`，22:34–23:03，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过（本轮
  无 `command_tree` 瞬时漏收，无需单根重试）。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（废弃矿井）

- 仅**单条 3×3×16 直线走廊**（每区块至多 1 条、1/8 区块；本区块内，不跨区块）：无分叉/
  十字交叉/房间/楼梯/矿车/箱子/刷怪笼/蜘蛛网/洞穴蜘蛛；无木梁拱架（仅 2 对栅栏支柱）；
  火把 3 支；无矿车铁轨弯道/坡道。
- 铁轨为 `rail` 默认状态（`shape=north_south`；沿 x 走向的走廊未设 `shape=east_west`，
  朝向状态不随走廊方向切换）；木板/栅栏/火把为默认状态。
- 仅在陆地 `h≥63` 的走廊（3×16 列全 ≥63）；y0∈[33,42]；与既有洞穴/熔岩重叠处 carve 直接
  清空（可能切断洞穴/挖掉矿石）；不生成于海洋/河流下方；与地表村庄/传送门/水井不同层，
  可同区块共存。
- 其余世界生成边界同 B4-60..B4-70；运行时既有边界（streams `RandomState` 唯一 WARN、
  动态注册表、BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、
  ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r127d
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r127
```
