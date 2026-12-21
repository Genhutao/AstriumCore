# 第 113 轮（B4-56）：世界生成深层——深板岩层、深板岩矿、深层洞穴岩浆囊

基线：`81b3394`（B4-55；8 矿种、橡/白桦/云杉、双格短草与花；worldgen 62/62）。

上一轮 worldgen 仍在全深度使用 stone，且地下无熔岩。本轮补齐 **y<0 深板岩层**（含对应
深板岩矿）与 **深层洞穴岩浆囊**，保持地表/高度/群系/洞穴/原有矿种阈值不变；探针扩至
**64 项检查**并用真实 host+bot 进服复测。

## 1. 改动（`native/src/world/worldgen.cpp`）

### 1.1 深板岩层（y<0）
- `BlockPalette` 新增：`deepslate`、`deepslate_coal_ore`、`deepslate_iron_ore`、
  `deepslate_copper_ore`、`deepslate_gold_ore`、`deepslate_redstone_ore`、
  `deepslate_diamond_ore`、`deepslate_lapis_ore`（`default_state_of`；emerald 仅 hills
  且 y≥32，不产生深板岩变体）。
- `stone_or_ore`：
  - y<0 的非矿基岩 = `deepslate`（`deepslate` 缺失时回退 `stone`）；
  - 所有矿种按 y<0 切换到对应 `deepslate_*_ore`（缺失回退普通矿）；
  - 矿种高度/累计概率阈值与 B4-55 **完全一致**（coal/iron/copper 保持 P0 阈值；gold/
    redstone/diamond/lapis/emerald 保持 B4-55 阈值）。
- 矿计数相应分为地上普通矿与深层深板岩矿（探针分别统计）。

### 1.2 深层洞穴岩浆囊
- 洞穴分支（y∈[-56, h-8] 且 `is_cave`）中，若 y≤-40 且
  `unit01(hash3(seed, wx, y, wz, 82)) < 0.040`，则该格为 `lava[level=0]`（真实熔岩源；
  否则空气）。岩浆只出现在深层洞穴内，不替换地表/保护层/基岩；流体会按既有 native
  流体/火语义继续演化。

### 1.3 探针（`worldgen_probe.py`）
- `ORE_NAMES` 扩展为 8 普通矿 + 7 深板岩矿；新增 `DEEPSLATE_ORE_NAMES`。
- `scan_features`：矿扫描同时统计 `deepslate` 与各深板岩矿；洞穴扫描统计 `lava`
  （不再只数 air）；`ore_above_surface` 覆盖深板岩矿。
- 新增检查：
  - `features.deepslate_present`：`deepslate > 500` 且深板岩矿总数 > 20；
  - `features.lava_pockets_present`：`lava > 0`。
- 既有 62 项检查（含 `features.ores_present` 地上煤/铁/铜、扩展矿、树种、植被、
  保护层、bot 进服/高度图/存档不变）全部保留。

## 2. 实测

### 2.1 完整 worldgen（`worldgen_probe.py`，绝对 `--out build/worldgen-r113b`）
- **64/64 PASS，0 FAIL**：
  - `features.deepslate_present`: `deepslate=197524`；
    `deepslate_coal_ore=1064`、`deepslate_iron_ore=718`、`deepslate_copper_ore=157`、
    `deepslate_gold_ore=1031`、`deepslate_redstone_ore=728`、
    `deepslate_diamond_ore=402`、`deepslate_lapis_ore=164`；
  - `features.lava_pockets_present`: `lava=21`（14 个特征区块的深层洞穴内）；
  - `features.ores_present`: coal 1148 / iron 679 / copper 731（地上部分仍充足）；
  - `features.expanded_ores_present`: gold 328 / redstone 215 / diamond 117 / lapis 459 /
    emerald 185；
  - `features.protected_top_layers_solid`: `protected_holes=0 ore_above_surface=0`；
  - 地形/群系/树/植被检查全通过；
  - bot：`generated=33 saved=16`；生成块群系 varied（beach/forest/ocean/windswept_hills）；
    `nonair_min=32553`；saved 16 块 flat 原样 `mismatch=[]`；`host_clean_exit` exit=0。
- 说明：`lava` 概率从 1.2% 试调为 4.0%（1.2% 时 14 区块仅 4 格，4.0% 时 21 格，深层可见
  岩浆囊但仍稀疏）。

### 2.2 构建与自测
- native 增量重建（bridge 0.9s）；Java 无改动，`MixinSelfTest` 沿用 153/0。

### 2.3 全量屏幕（`screen-9ohy7olk/large/screen.log`，新 native）
- `large 19 32 0 673`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **673 MiB**；事件 WARN
  **1 条（未变）**：streams `ServerChunkCache#randomState()`。

### 2.4 REL 9 项顺序回归（`build/rel-r114/`，`rel-r114-*.log`，20:31–20:39，新 native）
- 全部 9 项一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（2348 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 2.5 重型 13 根真实进服
- 首次全量批次 `join-r113-final.log`（20:40–21:08）：12/13 `failed=[]`；`the-graveyard-fabric`
  `bridge_ok=False`，仅 `content.command_expectations_met` 失败——`/horde trigger` 在随机
  horde 组合抽到 `AnimatedCorruptedIllager` 时 `Entity.entityData`（`field_6011`）为 null
  → NPE（B4-54/55 单根未抽到该组合）。该问题属实体 finalizeSpawn 运行时依赖，与 worldgen
  无关；在 B4-57（round113b）补齐 entityData/装备槽后修复，最终全量批次见
  `2026-12-21-round113b-graveyard-horde-entity-data-equipment.md` §2.2（`join-r113b-final.log`）。

## 3. 残余边界（世界生成）

- 群系仍 6 种（无 desert/taiga/snowy/jungle/swamp/badlands 等）；群系仅按高度+湿度噪声。
- 矿为哈希散布（非矿脉/blob）；深板岩矿与普通矿同概率直接替换；无 tuff/安山岩/花岗岩/
  闪长岩/砾岩等岩层；无粗矿块/深层铜矿变体之外的 1.21 新矿（如 raw ore blocks 生成）。
- 深层岩浆仅洞穴内稀疏囊状；无大岩浆湖/岩浆海/地下含水层/含水洞穴；水仍为静态水源。
- 树/植被/结构边界同 B4-55：树种形状简化、无结构/村庄/矿井/要塞、非 vanilla 逐 seed。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -SkipCds -LockTimeoutSec 300
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r113b
```
