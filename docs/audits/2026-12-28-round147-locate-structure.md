# round 147：`/locate structure`（13 类主世界结构纯世界生成选址 + 真实 host/bot 与生成标记一致性）

- 日期：2026-12-29 20:15–21:25 +08:00
- 目标：命令缺口 `/locate structure` 明确报不支持（`LocateCommand` 边界：`no structure generation/index data source`）。本轮实现真实 `/locate structure <structure>`：native 纯世界生成选址规划器（条件镜像 `generate_chunk` 的结构选址）+ JNI + Java 命令 + 三层探针验证（C ABI 锚点/半径/维度、**真实生成区块的结构标记一致性**、真实 host/bot 命令与 `/execute store result`）。
- 基线（`6225564` B4-126）：`/locate structure ...` → `Locating structures is not supported: this runtime has no structure generation/index data source (only /locate biome is implemented).`；`LocateCommand` tab 仅 `biome`。
- 分支/提交：`protocol-393-play-verifier`（父 `6225564` B4-126）；只推该分支；`FabricApiClassLoader.java` 不暂存。
- 轮次：goal round 147。

## 0. 结论（先看）

| 项 | 基线（B4-126） | **本轮（B4-127）** |
| --- | --- | --- |
| `/locate structure` | 明确报不支持 | **可用**：13 类 overworld 结构（10 类 hash/足迹地表 + 3 类固定站点）；搜索半径 1024 格；回复 `The nearest minecraft:<id> is at [x, ~, z] (D blocks away)`（vanilla 结构格式，y=`~`）；`/execute store result ... run locate structure ...` 存**取整水平距离** |
| 数据源 | 无 | native `mc_worldgen_locate_structure`（`worldgen.cpp`）：按 `generate_chunk` 的 hash salt/模数、群系/高度、足迹、`ponds`、互斥顺序复现选址；环形区块扫描、锚点水平距离、`(d2,x,z)` 确定性取最小 |
| Java | 仅 `biome` | `LocateCommand`：`structure` 子命令、13 类 id 映射、`#village`/`#minecraft:village` 别名、known-but-not-indexed/Unknown/tag/无 native 明确报错、tab 补全（动作+13 个命名空间 id） |
| 维度/flat 语义 | — | 以**玩家真实维度**（`NativeBridge.playerDimension`）判定：非 overworld → `only minecraft:overworld structures are indexed`；flat 世界（worldgen 关闭）→ `worldgen disabled for flat world`；均如实报未找到与原因，不编造坐标 |
| 自测 | 626/626 | **633/633**（+7：unknown/unindexed/tag/#village 别名/无世界 4 条 + tab 动作/13 id/前缀 3 条；替换旧“structure unsupported”断言） |
| `worldgen_probe` | 160/160 | **226/226**（+66：纯 C ABI 锚点/半径边界/半径 128 站点集/nether+end 不索引/远端负例/非法参数 20；**13 类返回锚点生成区块的结构标记一致性 13**；真实 host+bot 13 类回复与格式 26、确定性/`#village`/unindexed/unknown/tag/usage/execute-store 7） |
| `command_probe` | 810/810 | **816/816**（+7 新 −1 旧：flat 世界 13 类如实未找到 + 6 类错误/别名/权限） |
| `dimension_probe` | 20/20 | **21/21**（+1：nether 中 `/locate structure` 报 overworld-only） |
| 回归 | r234 33/33；heavy r235 13/13 | **r236 33/33 PASS**（`20:36:22–20:55:20`；worldgen **226/226**、command **816/816**、selftest **633/633**、dimension **21/21**、end-portal 17/17、harvest 61/61、container 71/71、mob 16/16、screen 19/19）；**heavy r237 13/13 首跑全绿**（`20:55:39–21:25:46`，`failed=[]`，无重试；graveyard `drops=[1549]`、fish 253.8s）；原生 `worldgen.cpp`/`jvm_host.cpp` 20:34 重建部署 |

**诚实边界**：
1. **支持范围**：仅 **13 类 overworld 结构**——`village_plains`、`desert_pyramid`、`swamp_hut`、`jungle_temple`、`pillager_outpost`、`shipwreck_beached`、`igloo`、`woodland_mansion`、`trail_ruins`、`ruined_portal`、`ocean_monument`、`ocean_ruin_cold`、`buried_treasure`。地下（stronghold/trial_chambers/ancient_city/mineshaft/geode）、下界（fortress/bastion/nether_fossil）、末地（end_city/end_ship）及未建模变体（village_desert/savanna/snowy/taiga、ocean_ruin_warm、shipwreck、ruined_portal_* 变体）**不索引**：已知 id 返回 `Structure minecraft:<id> is known but not indexed by this runtime (supported: ...)`；未知 id 返回 `Unknown structure: <raw>`；不编造坐标。
2. **仅世界生成选址**：不扫描已载入存档区块（复制/外部存档中与生成种子不一致的结构不会被定位）；固定站点（海底神殿/海底废墟/埋藏宝藏）按生成条件验证后返回，不检查存档方块。flat 世界与切维度如实报原因。
3. **锚点约定**：村庄=中心 `(clx,clz)`；金字塔/神庙 `(8,8)`；女巫小屋 `(4,8)`；前哨=足迹中心 `(5,6)`；船难 `(11,11)`；雪屋 `(7,7)`；府邸 `(6,6)`；古迹废墟 `(4,4)`；废弃传送门 `(clx,clz)`；海底神殿 `(8,8)`；海底废墟 `(12,3)`；埋藏宝藏箱位 `(8,8)`。**非 vanilla 精确结构启动点**；不暴露垂直坐标（消息中 `y=~`），距离为发送者到锚点的**取整水平 hypot**；`/execute store result` 值 = 该取整距离。
4. **选址规划器为生成条件镜像**：`locate_structure_impl` 复制 `generate_chunk` 的条件（含 hash salt/模数、足迹、`ponds`、互斥顺序）；`worldgen.cpp` 注释明确要求改生成条件时同步；`worldgen_probe` 的 13 类生成标记一致性用例守卫 fixture 种子上的漂移（真实生成区块必须含对应结构标记）。
5. **`#` tag**：仅 `#village` / `#minecraft:village` 映射到 `village_plains`（本运行时唯一村庄类型）；其它 tag 明确 `Structure tags are not supported by this runtime`。
6. **维度来源**：Java 取执行者玩家实体 `NativeBridge.playerDimension(entityId)`（`/execute` 等经玩家上下文）；无玩家/控制台默认 overworld(0)；`/execute in` 未支持（既有边界）。JNI 侧以显式维度参数为准（首版误用“当前 store 维度”，在存档为 flat overworld、玩家在 nether 的 dimension_probe host2 上把 nether 误报成 `worldgen disabled for flat world` → 改为玩家真实维度并先判 `!indexedDim` 修正）。
7. **测试种子**：fixture 种子 `2357701890557313181`；locate 返回的站点（如村庄 `(7,-9)`、传送门 `(36,-28)`）位于既有 worldgen_probe 扫描子集之外——已用“生成返回区块并检查结构标记”逐项证实为真实结构；既有 biome locate 的 30 项断言不受影响。
8. **bot 运行时长**：`worldgen_probe --bot-hold` 默认 8→24s（13 类结构命令 + `/execute store` 超过原 8s hold，实测触发 `ConnectionAbortedError 10053`）；runner 的 `worldgen` 超时 600s 仍充裕。

## 1. 实现

### 1.1 native `worldgen.cpp` / `worldgen.h`
- `StructTerrain`：按区块懒计算 `height`/`biome` 缓存与 `ponds`（与生成同一 `height_from_seed`/`biome_from_height`/`hash3`/`unit01` 公式）。
- `plan_surface_structures(t, cx, cz, o)`：按 `generate_chunk()` 顺序镜像 10 类地表结构——废弃传送门（`hash(910)%24` + 5×5、ponds/海洋/沙滩/高度 66..92）、村庄（`hash(920)%4`、`!well&&!portal_chunk`、9×9、clx/clz 6..8）、沙漠金字塔（`hash(950)%4`、`!village_attempt`、9×9 全 Desert h 63..86 base 66..84）、女巫小屋（`hash(980)%2`、x1..7,z5..11 全 Swamp）、丛林神庙（`hash(1000)%2`、4..12 全 Jungle）、掠夺者前哨（`hash(1010)%2`、x1..10,z1..11 全 Savanna）、船难（`hash(1020)%2`、7..15 全 Beach）、雪屋（`hash(1030)%2`、4..10 全 SnowyPlains）、林地府邸（`hash(1040)%2`、0..12 全 Forest base 66..74）、古迹废墟（`hash(1050)%2`、0..8 全 Taiga base 68..80）；互斥顺序与生成逐项一致（含 `!portal.exists` vs `!portal_chunk` 差异）。
- `surface_anchor`：kind → 锚点（见边界 3）；固定站点 `ocean_monument_ok`（(-17,-27) 15×15 Ocean/DeepOcean h 28..50）、`ocean_ruin_ok`（(17,3) x9..15,z0..6 Beach h 62..72）、`buried_treasure_ok`（(18,-1) (8,8) Beach h 62..70 且 h-4≥1）。
- `locate_structure_impl(seed, dim, kind, origin_x, origin_z, radius, out_x, out_z)`：dim!=0 → false；固定站点直接验证+锚点距离；其余环形区块扫描（`r*16-15` 下界剪枝）、块内锚点距离、`(d2,x,z)` 确定性；radius 以锚点水平距离计。
- C ABI `mc_worldgen_locate_structure`：参数校验（dim 0..2、kind 0..12、radius 1..8192、坐标范围），返回 0/1/-1。

### 1.2 JNI `jvm_host.cpp` / `NativeBridge`
- `mc_jni_worldLocateStructure(kind, origin_x, origin_z, radius, dimension)` → `[found, x, z, flags]`（flags bit0=worldgen 启用、bit1=overworld 被索引）；`worldgen_seed`/`wg_enabled` 取 `wd->store`；维度用 Java 传入的玩家真实维度（0..2 兜底 0）；非 overworld 或 flat 时 found=0 并带 flags，不调用扫描、不编造。
- 注册 `worldLocateStructure (IIIII)[I`；`NativeBridge.worldLocateStructure(int kind, int originX, int originZ, int radius, int dimension)`。

### 1.3 Java `LocateCommand`
- `structure`/`structures` 分支 → `executeStructure`：支持 13 类 + `#village`/`#minecraft:village`；`KNOWN_UNINDEXED` 21 项明确 `known but not indexed`；未知 → `Unknown structure`；其它 tag → `Structure tags are not supported...`；无世界/无位置/无 native 分别如实报错。
- 成功回复：`The nearest minecraft:<id> is at [x, ~, z] (D blocks away)`；`CommandResults.report(distInt)`（`/execute store result` 得到距离）。
- 失败回复：`Could not find structure minecraft:<id> within 1024 blocks of [x, y, z] (searched worldgen; <reason>).`，reason ∈ `only minecraft:overworld structures are indexed` / `worldgen disabled for flat world` / `no structure site in radius`。
- 维度：`NativeBridge.playerDimension(player.getEntityId())`（异常/非玩家 → 0）。
- tab：`/locate ` → `[biome, structure]`；`/locate structure ` → 13 个 `minecraft:<id>`；biome 分支保持原样。
- javadoc/usage/description 更新。

### 1.4 探针与测试
- `CommandExecutionSelfTest` 626→**633**（+7）。
- `worldgen_probe.py` 160→**226**（+66）：
  - pure C ABI：13 类锚点（`locate_struct_cabi.<name>_anchor`，期望见 §0/边界 3）、确定性重复、村庄 radius 8/12、女巫小屋 radius 90/100、radius 128 站点集 `{0,2,4,9}`、nether/end 全不索引、远端 `(1000000,1000000)` radius 1 全未找到、非法参数；
  - **生成标记一致性**：对 locate 返回的每个锚点生成其区块（`stage_world(region_files=set(), patch_noise=True)`），断言真实结构标记在预期足迹内：村庄 torch、金字塔 orange_terracotta、女巫 cauldron、神庙 chiseled_stone_bricks、前哨/船难 white_wool、雪屋 snow_block、府邸 bookshelf、废墟 mud_bricks、传送门 netherrack/crying_obsidian、神殿 sea_lantern、海底废墟 mossy_stone_bricks、埋藏宝藏 chest；13/13 PASS；
  - 真实 host+bot（`run_locate_checks`）：13 类 `/locate structure minecraft:<id>` 回复与 native 锚点/取整距离一致（`[x, ~, z]`、无 `searched` 后缀）、重复确定性、`#minecraft:village` 同坐标、`stronghold` known-unindexed、`notastructure` unknown、`#mineshaft` tag 不支持、缺参 usage、`/execute store result score ProbeA locstruct run locate structure minecraft:desert_pyramid` → 分数 188（金字塔 `(184,-40)` 距 (0,0) 取整）。
  - `--bot-hold` 默认 8→24s。
- `command_probe.py` 810→**816**：替换旧 `locate.structure unsupported` 为 flat 世界 13 类未找到原因 + unknown/unindexed/tag/`#village` 别名/缺参 usage + `nonop.locate.structure` 权限。
- `dimension_probe.py` 20→**21**：nether 中 `/locate structure minecraft:village_plains` → `only minecraft:overworld structures are indexed`。

## 2. 验证

### 2.1 独立验证（20:20–20:36）
- 构建：Java + native 各一次通过（native 首次无编译/链接错误）；20:34 维度修正后重建并部署 `build/lite-host/heavy-r5/final/`。
- `CommandExecutionSelfTest`：**633/633 PASS**（20:36，1932ms）。
- `command_probe.py`：**816/816 PASS**（flat 世界，`{"pass": true, "checks": 816, "failed": [], "host_exit": 0}`）。
- `worldgen_probe.py`：**226/226 PASS**（20:31，0 failure）。
- `dimension_probe.py`：**21/21 PASS**（20:36，nether 报 overworld-only）。
- 手动生成一致性：对 13 类 locate 锚点生成区块验证标记全部 OK（已固化进 worldgen_probe 的 `locate_struct_cabi.*_generated_marker`）。

### 2.2 调试记录
1. 首次手动核对误以为锚点不符：`worldgen_probe` 既有的结构站点列表只扫描 `generated_chunk_list()` 子集（view+far），而 locate 在未扫描区块（如村庄 `(7,-9)`、传送门 `(36,-28)`）找到真实结构；生成返回区块并检查标记后全部吻合。
2. `worldgen_probe` 首版 regex 分组索引错位（`group(4/5)` 应为 `group(3/4)`）→ 修正。
3. 远端负例 `(100000,100000)` radius 64 实测确有村庄 → 改 `(1000000,1000000)` radius 1（13 类全部 rc=1）。
4. bot `/execute store ... run locate ...` 首版带前导 `/` 导致 `exe=''` → 去掉前导 `/`；随后分数断言格式为 `Score for ProbeA on 'locstruct' is 188`（非 `has 188`）→ 修正。
5. bot 13 类命令 + execute store 超过原 `--bot-hold 8`（host 正常退出→`ConnectionAbortedError 10053`）→ 默认 hold 24s。
6. `dimension_probe` nether 首跑 20/21：host2 玩家在 nether 但 overworld store 为 flat → 旧 JNI 取 store 维度+flat 误报；改为 Java 传玩家真实维度、先判 `!indexedDim` → 21/21。

## 3. 改动文件

- `native/src/world/worldgen.cpp`、`worldgen.h`（`mc_worldgen_locate_structure` + 规划器）
- `native/src/host/jvm_host.cpp`（JNI `worldLocateStructure` + 表项）
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`（`worldLocateStructure`）
- `java/rt/src/com/mcchajian/rt/command/builtin/LocateCommand.java`（structure 子命令/映射/维度/结果）
- `java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（+7）
- `tools/server-bench/worldgen_probe.py`（+66、`--bot-hold` 24）
- `tools/server-bench/command_probe.py`（+7/−1）
- `tools/server-bench/dimension_probe.py`（+1）
- 本审计、最终报告；不暂存 `FabricApiClassLoader.java`。
- 原生改动：host.exe + bridge.dll 20:34 重建部署（大小见提交时 ST；`build/lite-host/heavy-r5/final/` 已更新）。

## 4. 回归

- **runner r236**（33 项）：见 §5.1。
- **heavy `--all` r237**（独立运行 13 slug）：见 §5.2。
- 关注回归点：`rel-worldgen`（现 226 项，含 13 类生成标记一致性 + bot 命令）、`rel-command`（816）、`rel-command-selftest`（633）、`rel-dimension`（21）、其余同 r234/r235。

## 5. 回归结果

### 5.1 runner r236（低负载，33 项：A 22 + B 9 + C 2）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r236 --log build/tmp/lead17/rel-r236`（`20:36:22–20:55:20`，exit 0，**33/33 PASS，0 FAIL / 0 SKIP**；最终二进制 20:34 重建并部署）：

- **A 22**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal **17/17**、managed-early 9/9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26/26、cprobe-worldsim PASS、cprobe-fluids2 12/12、cprobe-worldtime 24/24、rel-worldspawn PASS、rel-anvil 10/10、rel-enchanting 16/16、rel-brewing PASS、rel-stonecutter PASS、rel-smithing PASS。
- **B 9**：rel-command-selftest **633/633**、rel-crafting 15、rel-container **71/71**、rel-command **816/816**（flat world locate structure 7 项）、rel-func-op **45/45**、rel-func-nonop **36/36**、rel-harvest **61/61**、rel-mob 16/16、rel-dimension **21/21**（新增 nether overworld-only）。
- **C 2**：worldgen **226/226**（含 13 类锚点、13 类生成标记一致性、13 类 host/bot 回复、`#village`、`/execute store` 距离=188、unindexed/unknown/tag）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 680**。
- 证据：`build/tmp/lead17/r236-evidence/`（`runrel-full-r236.log`、`rel-r236/` 日志、`r236-results/`、`worldgen-standalone/`、`worldgen-r236-test.log`、`cmd-r236-test.log`、`dim-r236-test.log`）。

### 5.2 heavy `--all` r237（独立运行）

命令：`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（B4-127 原生 `worldgen`/`jvm_host` + Java `LocateCommand`；最终 host.exe/bridge.dll 20:34 重建并部署 `build/lite-host/heavy-r5/final/`；`20:55:39–21:25:46`，独立运行无并发，exit 0）；证据：`build/tmp/lead17/r237-evidence/join-r237-final.log` 与 `slugs/<slug>.json`。

- **13/13 首跑全绿**（`failed=[]`，无重试）：artifacts 124.7s、big-globe 238.4s（`forest_ok/pyramid_ok` true）、cc-tweaked 111.2s、decocraft 128.2s（`forest_ok/pyramid_ok` true）、farmers-delight 110.1s、fish-of-thieves 253.8s（`forest_ok/pyramid_ok` true）、friends-and-foes 124.8s、magic-vibe 108.5s、prefab 109.6s、roadweaver 111.6s（wire_only）、roguelikedungeons 111.7s、streams-reflowing 110.5s（wire_only）、the-graveyard-fabric 162.8s（`dropped_item_ids=[1549]`，`loot_retry=None`）；均 `root_init=true join=true`。
- 既有重型行为零回归：全部 `server.data_command`（含 `(4,100,4)` chest `Items` 写回）、`server.loot_command`、`server.fillbiome_command`、`server.place_command`、`server.fillbiome_persist` 通过；模组命令/方块/掉落（doTileDrops 默认 true）与 `tick_control`/`perf_report`/`jfr_recording`、以及传送/重生/位置相关探针全部 PASS；各 slug 关停写回 level.dat 为 11 个受管字段（含 10 条 gamerule）；`/locate` 类命令未被重型探针调用，`worldgen` 新增的 relocate 逻辑不影响其它路径。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父 `6225564` B4-126）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`（**不推 main**）。
- 下一轮优先：① 地下/下界/末地结构 locate（stronghold/trial_chambers/ancient_city/mineshaft/bastion/fortress/end_city/nether_fossil；需镜像对应生成规划块）；② `/place feature`；③ `/execute store ... if <condition>` 与 `store block`（容器 `Items` 数值路径）；④ XP 经验球 / `PlayerDeathEvent` / 掉落归属；⑤ `fire_spread_radius_around_player` 整数半径；⑥ `naturalRegeneration`/`doEntityDrops` 等无执行器规则。
