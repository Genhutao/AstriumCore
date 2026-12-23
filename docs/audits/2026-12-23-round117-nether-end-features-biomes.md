# 第 117 轮（B4-61）：下界/末地世界生成真实化 + 维度群系线缆修复

基线：`ba6a2f5`（B4-60；overworld 13 群系/水塘/黏土/南瓜；worldgen 68/68）。

本轮转向 **下界/末地**（目标 1 多维度）：核查发现两处真实缺陷并修复，同时扩展下界矿物、
末地紫颂植株，新增探针原生维度段（直接 store 从零生成，不经 bot），worldgen 探针
**68 → 77 项检查**，并回归既有 `dimension_probe.py` **14/14**。

## 1. 发现的真实缺陷与修复

### 1.1 下界/末地 0x2C 群系 cells 全部回退成 id 0（恶地）
- `dim_biome_wire` 原调用 `biome_wire_id_for_key("minecraft:nether_wastes")`/
  `"minecraft:the_end"`；该函数只遍历 overworld 群系枚举（13 项），永远找不到
  `nether_wastes`/`the_end` → 回退 `0`。实测 0x2C 解码得到 biome id **0**（badlands），
  而非真实 `nether_wastes=34` / `the_end=56`。
- 修复：改用 `biome_wire_id_any_key`（按真实 `minecraft:worldgen/biome` 注册表条项
  返回线缆下标）；实测下界线缆 cells 全 **34**、末地全 **56**（`mc_worldgen_biome_wire_id`
  独立核对一致）。

### 1.2 下界熔岩海实际从未生成（lava=0）
- 旧下界地面 `h = 44 + floor_n*17 + floor_d*5`；对 4 个区块 1024 列实测 h ∈ [35,47]，
  从不 ≤31 → 主循环 `y<=31` 的熔岩分支永不触发（旧探针从未统计 lava）。
- 调整地面基线/幅度：`h = floor(31 + floor_n*26 + floor_d*6 + 0.5)`，clamp [22,70]；
  实测出现 h≤30 的低地列，`y<=31` 填充 `lava[level=0]` 形成**真实熔岩海**（采样 4 区块
  共 **520** 格熔岩；下界岩 53067 格；基岩地板/天花板 1024 列全对）。
- 副作用核查：`dimension_probe` 下界传送落点 sync y 由 36→**31**（探针断言 3≤y≤120 仍
  通过；落点为安全平台/熔岩海高度，传送协议 14/14 全过）。

### 1.3 下界矿物/末地紫颂补齐
- 下界新矿物（`BlockPalette`: `ancient_debris`/`nether_gold_ore`/`nether_quartz_ore`）：
  - `nether_quartz_ore` 1.0%（原逻辑，探针按真实注册名 `nether_quartz_ore` 统计）；
  - `nether_gold_ore` 1.0%（累计 1.0%..2.6%，y≤64）；
  - `ancient_debris` 0.4%（累计 2.6%..3.0%，y≤28，单格）；
  - 其余：magma_block 0.6%（y≤34）、glowstone 垂挂簇、soul_sand/soul_soil/blackstone/
    gravel 斑块保持。
- 末地紫颂（`chorus_plant`/`chorus_flower`）：主岛 r<40 列 1.0% 概率生成 2~4 节
  `chorus_plant` + 顶部 `chorus_flower`（y≤126）；实测 9 区块共 60 节 / 19 花。
- 既有末地主岛（r<78，end_stone 31678）、4 根黑曜石柱（±22,±22，顶部 y=80/82，obsidian
  1762）保持不变。

## 2. 探针（`tools/server-bench/worldgen_probe.py`）

- `Bridge` 增补 `mc_worldgen_biome_wire_id`、`mc_store_set_dimension`；
  `parse_chunk_payload(..., section_count=24)`：overworld 24 段；下界/末地按 B2 维度布局
  16 段（store 段 4..19，y 0..255）解析。
- 新增 `run_dimension_checks`（在 overworld 段之后、bot 之前，直接 store 从零生成）：
  - 临时世界副本仅改 level.dat→noise，创建空 `DIM-1/region`、`DIM1/region`；
  - `mc_store_set_dimension(1)` / `(2)` + `mc_store_load_region` 空目录 + `load_chunk`
    生成 4 个下界区块 / 9 个末地区块；**不依赖预先存档/机器人**；
  - 9 项检查：`dimensions.nether_loaded_and_generated`、
    `nether_terrain_and_bedrock`（基岩 0/127、lava>100、无异物）、
    `nether_ores_and_features`（quartz/gold/ancient_debris/magma/glowstone/soul_sand>0）、
    `nether_biome_cells`（==34）、`nether_deterministic`（新 store 同区块 digest 相同）、
    `end_loaded_and_islands`（end_stone>5000、无异物）、
    `end_obsidian_pillars`（obsidian>1000、四柱 y=70 为黑曜石）、
    `end_chorus_plants`（chorus_plant/flower>0）、`end_biome_cells`（==56）。
- 调参中间失败保留：`encode` 返回 `(rc, bytes)` 误当 bytes；石英注册名
  `nether_quartz_ore` vs `quartz_ore`；维度 16 段载荷按 24 段解析（biome bits 255）；
  下界地面两次未低到 31（lava=0）→ 基线 39→33→31 后 lava=520。

## 3. 实测

### 3.1 完整 worldgen 探针（`build/worldgen-r117e`，`worldgen-r117e.log`）
- **77/77 PASS，0 FAIL**：
  - 既有 overworld 68 项全绿（13 群系/矿/树/水塘/黏土/南瓜/bot 进服等，bot 49 chunks、
    `nonair_min=32553`）；
  - 下界：netherrack **53067**、lava **520**、quartz **315**、nether_gold **307**、
    ancient_debris **108**、magma **172**、glowstone **89**、soul_sand 65、soul_soil 130、
    blackstone 197；基岩地板/天花板 1024 列全对；线缆 biome cells **{34}**；确定性通过；
  - 末地：end_stone **31678**、obsidian **1762**（四柱 y=70 黑曜石全对）、chorus_plant
    **60**、chorus_flower **19**；线缆 biome cells **{56}**。

### 3.2 既有维度协议探针回归（`build/dimension-r117`，`dimension-r117.log`）
- **14/14 PASS**：黑曜石框点燃 nether_portal（Block Update 0x08）；传送 overworld→
  the_nether（type 3、sync=(2,0.5,31.0,0.5)）；下界 49 区块批（9255..13372 B，
  sum 558248）；下界放石路由 DIM-1 store；`/execute if dimension` 真实玩家维度；
  `/execute in <nether> run setblock` 明确拒绝；`/execute in the_end run tp` → the_end
  （type 2、49 区块 sum 353838）；回 overworld 且主世界该坐标未受影响；返回复用下界
  传送门；下界存档写回 DIM-1 region、playerdata Dimension=the_nether；重启重进仍在
  the_nether。

### 3.3 构建/屏幕/REL/重型
- native 增量重建、已部署 `build/lite-host/heavy-r5/final/`；Java 无改动，
  `MixinSelfTest` 沿用 153/0。
- 屏幕 `screen-cqg258ch`：`large 19 32 0 672`；19/19、95/95、targets 469；RSS 672 MiB；
  事件 WARN **1 条**（streams `randomState()`）。
- REL `rel-r119` 与重型 `join-r117-final.log` 见 §3.4/§3.5。

### 3.4 REL 9 项顺序回归（`build/rel-r119/`，`rel-r119-*.log`，14:38–14:46，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（3527 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 3.5 重型 13 根真实进服（`join-r117-final.log`，14:49–15:15，新 native）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`。
- roadweaver 3 × `roadweaver:map_access_sync`（零 WARN）；其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。

## 4. 残余边界（下界/末地）

- **下界**：仅单一 `nether_wastes` 群系（无线缆下界荒地/灵魂沙谷/绯红/诡异森林/玄武岩
  三角洲）；无堡垒/猪灵堡垒/废弃传送门；熔岩海仅 y≤31 平面填充（非海平面噪声湖）；
  无下界火/灵魂火/下界苗/菌类/垂泪藤；地面基线 31±26 为简化；萤石为天花板下 1~3 格
  簇；古残骸为单格 0.4% 哈希（非矿脉）。
- **末地**：仅主岛（r<78）+4 黑曜石柱；无外岛/末地城/末地船/折跃门/龙；紫颂为直线
  2~4 节 + 顶花（无分叉/攀爬/紫珀）；无末地石粉/紫颂花掉落逻辑（掉落表未扩展）。
- 维度方块/实体交互、传送、存档仍按既有 B2 语义；下界/末地世界生成仍仅内存、不主动
  写回未触碰区块。
- overworld 世界生成边界同 B4-60；运行时既有边界（streams RandomState 唯一 WARN、
  动态注册表、BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、
  ChunkHolder、ARM64 等）不变。

## 5. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r117e
python -B -X utf8 tools/server-bench/dimension_probe.py \
  --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/dimension-r117
```
