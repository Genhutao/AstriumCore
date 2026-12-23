# 第 124 轮（B4-68）：热带草原金合欢树（平顶 + 斜枝）

基线：`c9027b1`（B4-67；河流；worldgen 85/85）。

此前热带草原（savanna）树用橡树/白桦代替，无金合欢。本轮新增 **acacia_log /
acacia_leaves** 树种：热带草原 65% 金合欢（平顶冠 + 2 条斜枝）、35% 橡树；worldgen
探针 **85 → 86 项**（`features.acacia_trees_present`）。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 Palette
- 新增 `acacia_log`（default_state_of）与 `acacia_leaves`（`distance=1, persistent=false,
  waterlogged=false`，与 oak/birch/spruce leaves 同款 `state_with`）。

### 1.2 热带草原树种
- `tree_chance(Savanna)`：0.008 → **0.012**；
- 树种选择：`kind = kr < 0.65 ? 3(acacia) : 0(oak)`（原为 oak 70% / birch 30%）；
- 金合欢树干高：`4 + hash%2`（4~5）；
- 其余群系树种概率/形状不变（forest/hills/taiga/snowy/swamp/jungle/plains）。

### 1.3 金合欢结构
- **斜枝**：每株 2 条，起点 y = `base + trunk_h - 2` 与 `base + trunk_h - 1`；
  方向 `d1 = hash % 8`（8 方向含对角），`d2 = (d1 + 2 + (hash>>8)%3) % 8`；
  每条 2 段：`(lx + dir.x*st, by + st, lz + dir.y*st)`（`st=1,2`），全部 `acacia_log`
  并登记进 `trunks` 占用表（避免叶覆盖枝干）；越界（本地 0..15 / y>kMaxY）跳过。
- **平顶冠**：`top+1` 半径 2 去角（5×5 去四角 = 21 格）+ `top+2` 半径 1 去角（3×3 去
  四角 = 5 格），全 `acacia_leaves`；
- **枝端叶簇**：对本树（|c.x-lx|≤2 且 |c.z-lz|≤2）位于 `y∈[top-1, top]` 的树干/斜枝格，
  在其上方 `c.y+1` 放十字叶簇（`±1,0`/`0,±1`，去重由 emit 覆盖同格）；
- 叶发射走既有 `emit_leaf`（跳过 `trunks` 占用格、裁剪到区块内）；树干底仍须在
  h 表层（savanna 草方块）——树列 h≥66 且非水塘/传送门足迹。

## 2. 探针（`worldgen_probe.py`）

- `LOG_NAMES` 追加 `acacia_log`、`LEAF_NAMES` 追加 `acacia_leaves`；
  `above_ok(h+1)` 追加 `acacia_log`、`acacia_leaves`。
- 树干底草方块校验改为仅当 `y == h + 1`：金合欢斜枝可出现在邻列 `y>h+1`（该列自身
  `h` 处可能正好是枝干），不能按“任意 log 所在列顶层必须草方块”判定。
- 新增 `features.acacia_trees_present`：`acacia_log>0 && acacia_leaves>0 && oak_log>0`；
  报告 acacia/oak 原木与树叶计数。
- 调参中间失败保留：首轮 `land-above(...)=acacia_log`（`above_ok` 缺金合欢）；
  `protected_holes=1`（斜枝落在邻列且邻列 h 处恰为枝干 log → 旧 trunk-base 规则误报）；
  修正后无 bot 78/78。

## 3. 实测

### 3.1 无 bot 直接段（`worldgen-r124b.log`）
- **78/78 PASS**；`features.acacia_trees_present`: `acacia_log=16`、`acacia_leaves=66`、
  `oak_log=64`、`oak_leaves=598`；既有树种 `birch_log=23/leaves 208`、
  `spruce_log=75/leaves 427`；
- `terrain.surface_bedrock_water_columns`: ocean 3409 / land 9903 / `bad=[]`；
  `features.protected_top_layers_solid`: `protected_holes=0 ore_above_surface=0`；
  13 群系/矿/水塘/水井/传送门/河流/下界 5 群系/末地 22 区块等既有检查全过。

### 3.2 完整 worldgen（含真实 host + bot 进服，`worldgen-r124c`）
- **86/86 PASS，0 FAIL**：bot 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、
  生成群系 varied、heightmaps 合理、saved 原样、host clean exit。

### 3.3 维度协议探针回归（`build/dimension-r124`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 3.4 构建/自测/屏幕
- native 增量重建（bridge）、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-r_p_4sro`：`large 19 32 0 692`；19/19、95/95、targets 469；RSS 692 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 3.5 REL 9 项顺序回归（`build/rel-r126/`，`rel-r126-*.log`，19:54–20:03，新 native）
- 9 项中 8 项一次通过：`CommandExecutionSelfTest` **504/504（1996 ms）**、crafting 15/15、
  container **66/66**、command **466/466**、functional op **45/45** / nonop **36/36**、
  harvest 44/44、mob 14/14。
- `dimension` 首次运行 13/14：仅 `dim.portal_ignited_from_obsidian_frame` 的
  `ignited_log`/`portal_ok` 时序断言失败（block_update 含 0x08/0x52），但后续
  overworld→nether 传送、49 区块批、下界放石、末地传送、返回复用门等全部通过（说明
  传送门实际已点燃并生效）；单根重跑 `build/dimension-r126b.log` **14/14 PASS**
  （`ignited_log=True portal_ok=True`）。记为探针时序瞬时噪声（flint 点击后 1.0s 窗口）。

### 3.6 重型 13 根真实进服（`join-r124-final.log`，20:03–20:32，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（金合欢树）

- 树形简化：斜枝为 2 段直线（每段外伸 1 + 上抬 1），无原版弯折枝干的多段/分叉细节；
  所有原木为默认轴向状态（未按枝向设置 `axis=x/y/z`）；平顶 2 层（r2 去角 + r1 去角）
  + 枝端十字叶簇，非原版完整金合欢冠；叶为默认 `distance=1/persistent=false`。
- 金合欢仅热带草原（65%），树干高 4~5；无金合欢树苗/树叶掉落/杜鹃等联动；不改变
  其他群系树种。
- 其余世界生成边界同 B4-60..B4-67（13 群系、矿哈希、简化树形、河流/水塘/水井/传送门、
  下界 5 群系+要塞桥、末地外岛+固定末地城+y=258 占位）；运行时既有边界（streams
  `RandomState` 唯一 WARN、动态注册表、BlockState 一般查询、WorldData 天气/规则、
  Component codec、DataFixers、ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r124c
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r124
```
