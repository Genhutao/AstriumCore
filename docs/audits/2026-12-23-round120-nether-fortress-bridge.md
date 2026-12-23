# 第 120 轮（B4-64）：下界要塞桥（跨区块确定性拼接）

基线：`b580ab9`（B4-63；末地外岛/末地城 + 远末地空区块修复；worldgen 80/80）。

本轮为下界新增**要塞桥**：沿 x 轴的 5 宽下界砖桥面 + 两侧下界砖栅栏 + 9 根桥墩，跨区块
按世界坐标确定性拼接；worldgen 探针 **80 → 81 项**（新增 `dimensions.nether_fortress_bridge`，
覆盖 25 个下界区块 / 6400 列，并核查范围外无泄漏）。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 方块与桥体
- `BlockPalette` 新增 `nether_bricks`、`nether_brick_fence`（`default_state_of`）。
- `generate_nether_chunk` 在所有逐列地形/植被/萤石之后，按世界坐标发射桥体：
  - **桥面**：`y=64`、`x∈[-96,96]`、`z=6..10`（5 宽）全部 `nether_bricks`；
  - **栅栏**：`y=65`、`z=6` 与 `z=10` 两侧各 193 格 `nether_brick_fence`；
  - **桥墩**：`x=-96,-72,...,96`（9 根），每根 `dx∈[-1,1]`（列坐标钳制在 `x∈[-96,96]`）、
    `z=6..10`、`y=40..63` 下界砖柱（共 25 列 × 5 × 24 = 3000 格）；
  - 每区块只 emit 落在本区块内（lx,lz∈[0,15]）的桥格；同一世界坐标在相邻区块计算
    相同 → 任意加载顺序/邻区都连续；
  - 桥在逐列生成之后 emit → 与地形重叠处桥面覆盖地形；桥下地形保留。
- 无结构方块实体/刷怪笼/生物/战利品（见残余边界）。

### 1.2 探针（`worldgen_probe.py`）
- `allowed_top`：5 个下界群系的顶层允许集合追加 `bridge_top = {nether_bricks,
  nether_brick_fence}`（桥面/栅栏覆盖任意群系地表）；`bad_top` 仍必须为空。
- `n_chunks` 前置 13 个桥区块 `(-6..6, 0)`（覆盖 x=-96..96）与既有 14 个候选/固定区块
  去重合并；扫描名字允许集合加入 `nether_bricks`/`nether_brick_fence`（`other` 仍要求 0）。
- 新增 `dimensions.nether_fortress_bridge`：
  - 13 桥区块内逐列：`y=64,z=6..10` 必须全为下界砖（`deck == 193×5 = 965`）；
    `y=65,z=6/10` 必须全为栅栏（`fence == 193×2 = 386`）；
    `y=40..63,z=6..10` 下界砖计数 `pier == 25×5×24 = 3000`；任一缺失记 `bad`；
  - 范围外区块 `(7,0),(-7,0),(0,7),(0,-7),(7,7)` 额外加载，`y=40..66` 不得出现
    下界砖/栅栏（`outside_range == 0`）。
- 中间失败保留：首版桥墩 `dx=-1..1` 未钳制 → x=-97 列落到区块 (-7,0)，桥区块内只数到
  3000 而按 9×3 列预期 3240，且范围外泄漏 120 格；修复为桥墩列严格限制 `x∈[-96,96]`
  （两端各 2 列 → 25 列），预期改为 3000，`outside_range=0`。

## 2. 实测

### 2.1 完整 worldgen（`build/worldgen-r120b`，`worldgen-r120b.log`）
- **81/81 PASS，0 FAIL**；下界 25 区块 / 6400 列：
  - 桥：`deck=965`、`fence=386`、`pier=3000`、`bad=0`、`outside_range=0`（span x[-96,96]，
    z[6,10]）；
  - 基岩地板/天花板 100% 对、`other=0`；netherrack **318837**、lava **14679**、quartz
    1854、nether_gold 1894、ancient_debris 598、magma 1109、glowstone 518、soul_sand
    1103、soul_soil 2210、blackstone 4904、fungi 26、roots 54；
  - 5 群系 cells `[2,7,34,49,59]` 与逐列表面一致（wastes 顶层含 bridge 108/60；其余
    群系 bridge 覆盖；`bad_top` 空）；
  - 确定性（新 store chunk(0,0) digest 相同）、末地 22 区块检查（end_stone 33944 /
    obsidian 1762 / purpur 382 / end_rod 17 / chorus 137/46 / 外岛 2 / 城市）保持通过；
  - bot 进服 49 chunks（33 生成 + 16 存档）、`nonair_min=32553`、生成群系 varied、
    heightmaps 合理、saved 原样、host clean exit。

### 2.2 维度协议探针回归（`build/dimension-r120`，`dimension-r120.log`）
- **14/14 PASS**（portal 点燃、overworld↔nether↔end 传送与 49 区块批、下界放石路由
  DIM-1、`/execute if dimension`、拒绝非 tp、返回复用门、下界写回、重进仍在 nether）。

### 2.3 构建/自测/屏幕
- native 增量重建（bridge）、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-37u3c8nz`：`large 19 32 0 684`；19/19、95/95、targets 469；RSS 684 MiB；
  事件 WARN **1 条**（streams `randomState()`）。

### 2.4 REL 9 项顺序回归（`build/rel-r122/`，`rel-r122-*.log`，16:55–17:04，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（1792 ms）**、crafting 15/15、
  container **66/66**、command **466/466**、functional op **45/45** / nonop **36/36**、
  harvest 44/44、mob 14/14、dimension 14/14。

### 2.5 重型 13 根真实进服（`join-r120-final.log`，17:05–17:32，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 3. 残余边界（下界要塞）

- 仅**桥体**：直线 5 宽下界砖桥（193 长、9 桥墩）+ 两侧栅栏；无要塞房间/走廊/塔楼/楼梯/
  平台、无刷怪笼（烈焰人）、无下界疣/灵魂沙花园、无战利品箱、无堡垒生物；非 vanilla
  结构生成（固定坐标方向，不随种子旋转/布局）。
- 桥固定 `y=64`（桥墩 `y=40..63`）跨越全部 5 个下界群系；与地形重叠处桥面直接覆盖地形，
  桥下无净空/照明；无碰撞/寻路/结构边界语义扩展。
- 下界群系为 B4-62 简化版（无巨型菌/生物/堡垒/废弃传送门/火）；末地同 B4-63（单座固定
  末地城 + 外岛；y=258 基岩占位）；overworld 同 B4-60；运行时既有边界（streams
  `RandomState` 唯一 WARN、动态注册表、BlockState 一般查询、WorldData 天气/规则、
  Component codec、DataFixers、ChunkHolder、ARM64 等）不变。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r120b
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r120
```
