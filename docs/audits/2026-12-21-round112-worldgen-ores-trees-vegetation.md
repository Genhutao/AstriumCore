# 第 112 轮（B4-55）：动态世界生成扩展——8 矿种、三树种（橡/白桦/云杉）、双格短草与花

基线：`3af95f3`（B4-54）。目标 1 的"动态世界生成"此前为 P0：6 群系 + 噪声高度 + 洞穴 +
煤/铁/铜三种矿 + 单一橡树，无地表植被；见 `2026-12-16-worldgen-p0.md` §边界。

本轮扩展 **overworld 程序化生成**（`native/src/world/worldgen.cpp`），保持既有高度/群系/
基岩/水/洞穴/原有矿种分布不变，新增矿种、树种与地表植被；同步更新
`tools/server-bench/worldgen_probe.py` 断言并以 native DLL + 真实 host/bot 进服实测。

## 1. 改动

### 1.1 矿种：3 → 8（`stone_or_ore` / `BlockPalette`）
- 新增 `gold_ore`、`redstone_ore`、`diamond_ore`、`lapis_ore`、`emerald_ore` 状态；
  在既有 coal/iron/copper 阈值之后按累计概率落矿（**不改变**原有三种矿的阈值与高度）：
  - `gold_ore`：y<32，r<0.0150（≈0.30%）；
  - `redstone_ore`：y<16，r<0.0185（≈0.35%）；
  - `diamond_ore`：y<16，r<0.0205（≈0.20%）；
  - `lapis_ore`：-32≤y<32，r<0.0220（≈0.15%）；
  - `emerald_ore`：**仅 windswept_hills**，32≤y<120，r<0.0228（≈0.08%）；
  - `stone_or_ore` 增加 `Biome` 参数（调用点传当前列群系）。

### 1.2 树种：1 → 3（橡树 / 白桦 / 云杉）
- `BlockPalette` 新增 `birch_log/birch_leaves/spruce_log/spruce_leaves`（原木 `axis=y`、
  树叶 `distance=1,persistent=false,waterlogged=false` 同样例）。
- 每棵树按群系 + 3D 哈希选种（保持橡树为多数）：
  - forest：22% 白桦、16% 云杉；hills：30% 云杉、12% 白桦；plains：15% 白桦、7% 云杉。
- 树干高度：橡 4–6、白桦 5–7、云杉 6–9；白桦用阔叶树冠（与橡树同形、白桦叶）；
  云杉用 4 层锥形冠（顶向下半径 1/2/2/1、去角）；树干先放、树叶后放并避开所有树干
  （`is_trunk_cell`）；树列仍限定本地 x,z∈[2,13]，树冠半径 2 不出区块（跨区块不重不漏）。

### 1.3 地表植被：双格短草 + 花
- `BlockPalette` 新增 `short_grass`（`half=lower`）、`short_upper`（`half=upper`）、
  `dandelion`、`poppy`、`cornflower`。
- 在草地地表（非 ocean/deep_ocean/beach 且 h≥66）于 `h+1` 生成：
  - 短草：plains 14% / forest 8% / hills 10%；同时放 `h+2` 的 upper 半格（不超 319）；
  - 花：plains 1.4% / 其它 1.0%，按哈希选 dandelion/poppy/cornflower；短草与花同列互斥；
  - 植被在树之前生成，树干/树叶后放会自然覆盖冲突格；树冠不会悬空覆盖出区块。

### 1.4 探针更新（`tools/server-bench/worldgen_probe.py`）
- `land-above(h+1)` 允许集合扩展：三树种原木/树叶 + short_grass + 三种花。
- `scan_features`：8 种矿、3 树种 log/leaves、4 种植被全量计数；`ore_above_surface` 覆盖
  全部矿种；树干仍要求立于草地。
- 新增检查：
  - `features.expanded_ores_present`：gold/redstone/diamond/lapis 各 >50；
  - `features.birch_spruce_trees_present`：birch/spruce 原木+树叶均 >0；
  - `features.vegetation_present`：short_grass>20 且花总数>0。

### 1.5 native 重建与部署
- 当前 native 源码含 12/19 之后的 B3-4（模组配方导出）/B3-5（模组实体属性）改动，旧
  `build/native/msvc-x64-rel` host 与当前 bridge 已不一致；本轮执行
  `scripts/build-native.ps1 -Preset msvc-x64-rel -Clean -SkipCds` **同时重建 host+bridge**
  （19:45–19:46，103 目标），并部署到 `build/lite-host/heavy-r5/final/`（旧文件备份为
  `*.bak-r111`），使 screen/REL/heavy 与 worldgen 探针使用同一 native 构建。
- 复跑注意：`worldgen_probe.py --out` 传**绝对路径**；若传相对路径，bot 段宿主
  `cwd=out` 会令 `--store-attach` 相对路径二次拼接而不加载 level.dat（探针默认 out 为
  绝对路径，不受影响；本轮 `worldgen-r112d` 用绝对 out）。

## 2. 实测

### 2.1 worldgen 直接段（`--no-bot`，`build/tmp/lead17/worldgen-r112a.log`）
- **54/54 PASS**；关键计数（14 个特征区块扫描）：
  - 矿：coal 2212 / iron 1397 / copper 888 / **gold 1359 / redstone 943 / diamond 519 /
    lapis 623 / emerald 185**（emerald 仅 hills 且 32≤y<120）；
  - 树：橡 logs 35 / leaves 352（7/14 区块），**白桦 logs 5 / leaves 54**，
    **云杉 logs 17 / leaves 93**；
  - 植被：**short_grass 385、dandelion 5、poppy 5、cornflower 3**；
  - 地形 52 区块：ocean 3323 列 / land 9989 列 `bad=[]`；群系六种齐全
    （beach 2584 / deep_ocean 512 / forest 2977 / ocean 2811 / plains 3697 / hills 731）；
  - `features.protected_top_layers_solid`: `protected_holes=0 ore_above_surface=0`。

### 2.2 完整 worldgen（含真实 host + bot 进服，`build/worldgen-r112d`，`worldgen-r112d.log`）
- **62/62 PASS，0 FAIL**：
  - `bot.world_staged`（seed=2357701890557313181，spawn=(0,-59,0)）；
  - `bot.join_and_chunks`: chunks=49；`generated=33 saved=16`；
  - `bot.generated_wire_biomes_varied`: **beach, forest, ocean, windswept_hills**（生成块）；
  - `bot.generated_chunk_biomes_match_worldgen`: `nonair_min=32550`（含新矿/树种/植被）；
  - `bot.generated_heightmaps_plausible` PASS；`bot.saved_fixture_chunks_unchanged` PASS
    （saved 16 块仍为 flat 原样，biomes=[plains]）；`fixture.files_untouched` PASS；
  - `bot.host_clean_exit` exit=0 crash=[]。

### 2.3 构建与自测
- Java 构建成功；`MixinSelfTest` **PASS 153 / FAIL 0**。
- native `-Clean` 重建成功（host+bridge 发布 8 产物）。

### 2.4 全量屏幕（`screen-jrkkabiv/large/screen.log`，新 native host/bridge）
- `large 19 32 0 672`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **672 MiB**；事件 WARN
  **1 条（未变）**：streams `ServerChunkCache#randomState()`。

### 2.5 REL 9 项顺序回归（`build/rel-r113/`，`rel-r113-*.log`，19:50–19:58，新 native）
- 全部 9 项一次顺序通过（exit=0，无重试）：`CommandExecutionSelfTest` **504/504（4264 ms）**、
  crafting 15/15、container **66/66**、command **466/466**、functional op **45/45** /
  nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 2.6 重型 13 根真实进服（`join-r112-final.log`，19:59–20:27，新 native host/bridge）
- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过。
- `the-graveyard-fabric`：`commands_expectations met=2/2, expects_usable=true`；
  `/chronicle reset` 与 `/horde trigger` 均 `usable`；`server_mob_entity_loot` 全子项 true；
  custom 5 × `graveyard:chronicle`；roadweaver 3 × `roadweaver:map_access_sync`；其余 11 根 `[]`。
- 事件 WARN **1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退。说明：heavy 使用 flat fixture，不触发生成；本轮新 native host/bridge 与
  旧行为一致（无回归）。

## 3. 残余边界（世界生成）

- **群系仍 6 种**：无 desert/taiga/snowy/jungle/swamp/badlands 等其余群系；群系仍只按
  高度+湿度噪声划分，无 3D 群系/气候参数。
- **矿为哈希散布**：非 vanilla 矿脉/blobby 生成；无 deepslate 变体（全深度 stone）；
  emerald 仅 hills 且按简单概率；矿种不含 quartz（下界已有）、ancient debris 等。
- **树种形状简化**：白桦仅换叶/干、树冠同橡树；云杉为 4 层锥形；无树枝/大橡树/丛林树/
  树苗/蜂巢；无沼泽藤蔓等。
- **植被简化**：短草/三种花；无 tall_grass 双格高草（除 short_grass 的 upper 半格）、
  蕨/蘑菇/甘蔗/仙人掌/南瓜/作物；花不按群系细分。
- **无结构/地物**：无村庄、神庙、矿井、要塞、矿车箱、湖泊/岩浆湖/地下含水层；洞穴仍为
  双 3D 噪声窄带隧道；海洋为静态水源。
- **非 vanilla 逐 seed 复刻**：高度/群系/矿/树/植被为自研确定性算法；同 seed 不与 Mojang
  生成一致；下界/末地生成本轮未改（既有 2026-12-16 扩展）。
- 生成区块仅内存，不主动标脏写回（P0 边界不变）。

## 4. 复现

```bash
# native 重建（含 host+bridge）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 \
  -Preset msvc-x64-rel -Clean -SkipCds
# 直接段快速校验
python -B -X utf8 tools/server-bench/worldgen_probe.py --no-bot --out build/worldgen-r112
# 完整（含 bot 进服；--out 用绝对路径）
python -B -X utf8 tools/server-bench/worldgen_probe.py \
  --out J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier/build/worldgen-r112d
```
