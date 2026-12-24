# 第 134–135 轮（round 96–97）：重型模组世界内容验证闭环 + 负坐标命令装载修复 + roguelike 完整塔/上层房间/农场 + region 读取器更正（round 95 勘误）

- 日期：2026-12-24（round 96 工作时段 13:27–13:46；round 97 工作时段 17:55–19:05 +08:00）
- 目标：继续推进 goal 第 2 项“重型模组真实 onInitialize/命令进入真实运行时，可进服并在世界中实际使用”。本轮把 **roguelike `dungeon here` 的真实世界写入从“外部临时脚本事后比对”升级为重型探针内置的保存世界断言（`content.world_content_verified` / `world_effect_verified=True`）**；修复命令层负坐标/动态装载区块的 `loadState` 误判（`/fill` 等真实玩法命令）；并用**实体地形**（`/fill` 石质平台 + 平坦世界地表）实测 roguelike 完整生成塔、上层宝藏房间与地表农场。
- 同时更正 round 95 的 region 读取器错误：旧 `scan_region.py` 把 Anvil section Y 当世界 y 且每段只取顶层 256 格，导致 round 95 的“虚空世界 / 基岩 y=-4 / 228 方块 / 房间被 SUPPORTED 跳过”结论错误；本轮已修正并重算（§1.3、§2、round95 审计勘误）。
- 分支/提交：`protocol-393-play-verifier`（只推送该分支；`java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java` 为既有未暂存脏文件，本轮不暂存）。
- 轮次：goal round 96–97/128（goal 保持 active，不标完成）。

## 0. 结论（先看）

| 项 | round 95 基线（`9be1948`） | **round 97（本轮，B4-78）** |
| --- | --- | --- |
| 重型探针世界效果验证 | 无：`world_effect_verified` 恒 False，roguelike 只报 `command_only`；世界写入靠外部 `scan_region.py` | **内置 `world_assert` + `pre_commands`**：独立保存世界 region diff（`tools/server-bench/world_region_scan.py`）；单根 **107.3s、`MOD WORLD CONTENT VERIFIED`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`**；heavy `--all` 见 §5 |
| roguelike 真实生成内容 | 声称 335 diff / 228 非空气块 / y -4..7（**读取器 bug，仅每段顶层切片；结论作废**） | **完整真实地下城内容**：总 diff **≈25,011**（3 次 25,004 / 25,011 / 25,019）；**塔** `x -6..6, y -4..115, z -6..6`（831 stone_bricks、182 stone_brick_stairs、285 cracked、219 cobblestone、193 mossy 等）；**上层宝藏房间** y≈100（钻石块 5、绿宝石块 3、金块 6、青金石块 1、铁栏杆 8、橡木原木 6、橡木楼梯 13）；**地表农场** y -60..-58（dirt 128–142、小麦 9、土豆 3–4、胡萝卜 1）；`cave_air` 659；12 个 dirty chunk 写回；y -60..116、x -10..60、z -24..60 |
| region 读取器 | 错误：把 section Y 当世界 y、每段只读 ly=15 顶层 256 格（fixture 仅解出 4.15M 块） | **修正**：完整 4096 格/段解码（`world y = Y*16 + ly`、`i=(ly*16+lz)*16+lx`）+ 按 chunk raw payload 流式对比（未变 chunk 不解码）；fixture **676 chunks / 66,453,504 blocks / 82,262 非空气**；全量 diff 1.7s；仅解码 12 个变化 chunk |
| fixture 真实形态 | 误判为“仅 y=-4 基岩的虚空世界” | **平坦世界**：原点列 y -60 草方块、-61..-63 泥土、-64 基岩；676 chunks（r.-1.-1/r.-1.0/r.0.-1/r.0.0），section Y -4..19 |
| 负坐标 / 动态装载区块命令 | `/fill` 在 x/z<0 报 `That position is not loaded`（`BlockStates.loadState` 使用启动时 16-chunk StoreView 静态矩形、0 原点）；forceload 也无法绕过 | **修复**：`BlockStates.loadState` 查询权威 store `mc_store_chunk_is_loaded`（新 JNI `NativeBridge.storeChunkLoaded` + 旧 native 回退）；6 个 chunk `forceload add` + **`/fill -10 -36 -24 10 -5 8 minecraft:stone` → `Successfully filled 22176 block(s)`**，保存世界 22,176 stone（其中 y≤-10 的 27 层 18,711 块）真实落盘 |
| roguelike 命令 | `/roguelike dungeon here` 可执行（reply 捕获），但内容/方块结论错误 | 仍捕获 `Generating dungeon at [0 0 0]`；无 `ERROR roguelike`；本轮以保存世界完整 diff 断言（36 项）证明真实生成 |
| screen large | 19/19、95/95、targets 469 | **19/19、95/95、targets 469**（`large 19 32 0 675`） |
| MixinSelfTest / worldgen | 157 / 84-84 / 92-92 | **157 / 84/84 / 92/92** |
| REL r137（9 项） | r136 9/9 | **9/9**：selftest 504/504、crafting 15/15、container 66/66、command 466/466、func-op 45/45、func-nonop 36/36、harvest 44/44、mob 14/14、dimension 14/14（首跑全过） |
| 重型 `--all` | 13/13 clean（roguelike 仅 `command_only`） | **13/13 clean**：批跑 9/13 一次清洁（roguelike 批内 **MOD WORLD CONTENT VERIFIED**、`content_state=world_content`、`failed=[]`、110.4s；`diff=25,011`、36/36 断言）；4 根（artifacts / farmers-delight / graveyard / decocraft）命中既有瞬态 `client.command_tree_received`，逐根重试均 `failed=[]` 清洁（§5） |

**诚实结论**：本轮让重型探针**自己**用保存世界 region diff 证明重型模组真实写入并持久化世界内容（不再依赖事后手工脚本），同时修掉命令层对负坐标/动态区块的真实误判，使 `/fill` 能在平坦世界负坐标区准备实体地形；roguelike 在实体地形上真实生成了 120+ 格高的塔、y≈100 的宝藏房间（钻石/绿宝石/金/青金石/铁栏杆/橡木）与 y -58 的农场作物，全部写回 12 个 chunk。**round 95 的 228 块/虚空解释因读取器 bug 作废**（塔/世界写入本身真实，但旧数字与边界解释错误；见 §1.3 与 round95 审计勘误）。仍未建模的部分（结构放置引擎、标签、逐方块 voxel 形状、block entity 存储等）保留在 §3。

## 1. 本轮改动

```
 M java/rt/src/com/mcchajian/rt/NativeBridge.java                 +6    （storeChunkLoaded）
 M java/rt/src/com/mcchajian/rt/command/builtin/BlockStates.java  +21/-6（loadState 查询权威 store + 旧 native 回退）
 M native/src/host/jvm_host.cpp                                   +18   （mc_jni_storeChunkLoaded + 注册）
 M tools/server-bench/heavy_join_probe.py                         +149/-14（pre_commands / world_assert / world_content verdict）
 A tools/server-bench/world_region_scan.py                        +383  （流式 Anvil 读取 + diff + world_assert 断言）
 A docs/audits/2026-12-24-round96-97-mod-world-content-verify.md  （本文件）
 M docs/audits/2026-12-24-round95-mod-world-write.md              （round 95 勘误）
```
（`FabricApiClassLoader.java` 既有脏文件不暂存；构建产物不入库。）

### 1.1 重型探针世界内容验证（`heavy_join_probe.py` + `world_region_scan.py`）

- 目标可选字段：
  - `pre_commands`：在 mod 命令之前执行的真实原版准备命令（带逐条 `ok` 判定：`/fill` 必须含 `Successfully filled`，`/forceload add` 必须含 `Force-loaded chunk`，否则 `content.pre_commands_ok` FAIL；绝不静默忽略）。
  - `world_assert`：保存世界 vs staged 源世界的 diff 断言；可选 `blocks`（各 plain 方块最小数量）、`deep`（y≤阈值的最小数量）、`high`（y≥阈值的最小数量）、`y_span`（最小/最大 y 覆盖）、`bbox`（指定 ids 的 x/y/z 包络）。
- 执行流程：host 退出并完成写回后，调用 `verify_world_assert(world_src/'region', world/'region', spec)`；结果存入 `result['evidence']['world_content']`（含 `verified`、`checks`、`details`、`plain_counts`、`serialized_top`、`diff_total`、`non_air_diff`、`y_min/y_max`、`changed_chunks/changed_chunk_coords`），并新增 check **`content.world_content_verified`**。
- verdict：
  - 新增 `world_content_verified`、`world_content`；当且仅当独立 region diff 验证通过时 `content_state='world_content'`、`world_effect_verified=True`、`content_visible_in_runtime=True`；摘要 `JOIN_OK; root init; MOD WORLD CONTENT VERIFIED (saved-world region diff)`；`content_not_visible_reasons` 不再把“仅 registry/tags 无 mod 条目”当作不可见原因。
  - 其它目标（无 `world_assert`）行为与 round 95 完全一致（`world_command_only`/`command_only`/`wire_only`）。
- 探针自身仍**不**凭命令回执或 mod 日志宣称成功：世界写入的唯一提升条件是保存世界 diff（`content_visible = bool(world_content_verified)`）。

### 1.2 负坐标 / 动态装载区块命令校验修复（`BlockStates.loadState` + JNI）

- 现象：`/forceload add -1 -2`… 6 个 chunk 全部返回 `Force-loaded chunk (...)`，但 `/fill -10 -36 -24 10 -5 8 minecraft:stone` 仍报 `That position is not loaded`。
- 根因：`BlockStates.loadState` 在 `StoreView.isAttached()` 分支直接使用启动时视图 `chunksX()*16`（默认 `--store-area 4` → 4×4 chunks=16、原点 (0,0)），把 x/z<0 及动态装载/懒加载区块一律判 `NOT_LOADED`。而真实 store 通过 `forceload`/`mc_store_load_chunk`/lazy 机制支持 676 chunks 与负坐标区（round 95 塔即写在负坐标 chunk (-1,-1)/(0,-1)）。
- 修复：
  - `native/src/host/jvm_host.cpp`：新增 `mc_jni_storeChunkLoaded(cx,cz)` → `mc_store_chunk_is_loaded`（不触发加载），注册为 `storeChunkLoaded (II)I`。
  - `NativeBridge.java`：`public static native int storeChunkLoaded(int cx, int cz)`。
  - `BlockStates.loadState`：store 分支改为 `storeChunkLoaded(x>>4, z>>4) > 0 ? LOADED : NOT_LOADED`；旧 native 未绑定该 JNI 时回退按 `StoreView.chunksX/Z` 范围判断（保持兼容，不再出现负坐标硬拒）。
- 效果：6 个 `forceload` chunk（(-1,-2),(0,-2),(-1,-1),(0,-1),(-1,0),(0,0)）后 `/fill` 成功写入 **22,176** 块并全部落盘（32 层 × 693 列；y -36..-5；其中 y≤-10 共 18,711 块）；所有走 `BlockStates.positionError` 的命令（`/fill`、`/fillbiome`、`/place`、`/setblock` 等）在负坐标/动态区块上语义修正。未加载区块仍按 vanilla 报 `That position is not loaded`（不自动生成/不伪造）。

### 1.3 region 读取器更正（round 95 勘误）

- 旧 `scan_region.py`（及初版 `world_region_scan.py`）bug：
  1. 把 Anvil section 的 `Y` 直接当世界 y；真实语义是 section 坐标 → `world y = Y*16 + ly`。
  2. 解码循环 `for i in range(4096): out[(i&15, y, i>>8)]` 中 `i>>8` 只到 15，只写出每段 16×16=256 格（最后被 `ly=15` 顶层覆盖），丢失 16 层中的 15 层。
- 影响：fixture 实际是 **平坦世界**（原点列：草方块 y=-60、泥土 -61..-63、基岩 -64；676 chunks；66,453,504 blocks）；旧读法把 section Y -4..19 标成 y -4..19、只看到每段顶层，于是 round 95 误报“虚空世界/基岩 y=-4/335 diff/228 方块/y -4..7”，并把“房间未生成”错误归因于 `Fill.SUPPORTED` 在空气中不支持。实际塔从地面向上 120 格，上层房间/农场也已生成（旧读法只偶发读到各段顶层切片）。
- 修正后实现（`tools/server-bench/world_region_scan.py`，383 行）：
  - 完整 4096 格/段解码（单元素 palette 无 data；多位 palette 按 `bits=max(4,ceil(log2(n)))`、`per=64//bits` 解包；`data` long 数组）。
  - **流式 diff**：先按 chunk 原始压缩 payload 字节比较，相同则跳过；仅解码变化 chunk（本次 12 个）并逐块 diff。全量 fixture 不再构建 6600 万项 dict（旧版会 MemoryError）；耗时 ~1.7s。
  - `verify_world_assert` 支持 `blocks/deep/high/y_span/bbox`；CLI 可独立复跑。
- round 95 审计勘误（已追加到 `docs/audits/2026-12-24-round95-mod-world-write.md` 顶部）：round 95 “228 非空气块 / y -4..7 / 虚空 fixture / 房间因 SUPPORTED 跳过”作废；`rl-dungeon-evidence/r133q-region-diff.txt` 等旧 diff 证据无效（保留为历史，不再引用为结论）；round 95 “首次真实世界写入 + 命令/结果捕获”的定性结论仍成立，但真实内容规模远大于 228 块。旧保存世界已被后续运行覆盖，故不重算旧 diff；本轮以修正读取器重新实测为准。

### 1.4 roguelike 完整生成实测（实体地形准备）

目标 `roguelikedungeons` 新增：
```
pre_commands:
  forceload add -1 -2 / 0 -2 / -1 -1 / 0 -1 / -1 0 / 0 0
  fill -10 -36 -24 10 -5 8 minecraft:stone
world_assert: 22 个 blocks 下限 + deep(stone/dirt/wheat) + high(stone_brick_stairs/diamond/emerald/gold/iron_bars/torch)
              + y_span(stone_bricks/dirt/torch/wheat: min<=-58, max>=115) + bbox(x -12..62, y -62..120, z -26..62)
```
地形解释：fixture 平坦地面在 y=-60..-64；`/fill` 在 y -36..-5 造出 22,176 块石质平台（x -10..10, z -24..8）；`findSurface` 从世界顶向下找到平台顶 y=-5；塔建于 y=-4 向上；上层房间 y≈100；农场落在未填区域的地表 y -58。`world_assert` 以实际运行校准并留余量（核心结构计数在 3 次运行中稳定：stone 22,237、stone_bricks 831、stone_brick_stairs 182、cracked 285、cobblestone 219、mossy 193、mossy_stairs 53、cobble_stairs 43、mossy_cobble_stairs 22、gravel 83、torch 14、iron_bars 8、diamond 5、emerald 3、gold 6、lapis 1、wheat 9、carrots 1、oak_log 6、oak_stairs 13、cave_air 659；农场 dirt 128–142、potatoes 3–4 存在小幅随机波动，总 diff 25,004–25,019）。

## 2. 真实模组实测与证据

### 2.1 单根 roguelike（world content verified，成功）

```
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug roguelikedungeons \
  --shadow build/fabric-r12z/classes-real-intermediary
```
`18:04:49–18:06:36`，**107.3s**，`failed_checks=[]`：
- `PASS content.pre_commands_ok`：6×`Force-loaded chunk (...)` + `Successfully filled 22176 block(s)`。
- `PASS content.world_content_verified`：`verified=True`、`diff_total=25011`、`changed_chunks=12`、`y=-60..116`、36/36 断言通过（`checks` 全 True）。
- verdict：`content_state='world_content'`、`world_content_verified=True`、`world_effect_verified=True`、`content_visible_in_runtime=True`、`summary='JOIN_OK; root init; MOD WORLD CONTENT VERIFIED (saved-world region diff)'`。
- 证据：`build/tmp/lead17/rl-worldcontent-evidence/`（`single-worldcontent-r136e.log`、`single-worldcontent-r136e-result.json`、`single-worldcontent-r136e-host.log`、`single-worldcontent-r136e-wire.json`、`r136e-world-diff.json`）。
- 失败尝试（诚实记录）：
  1. 首次 `pre_commands` 用 `/forceload add -2 -2 2 2` → `Usage: /forceload add|remove <x> <z>`；`/fill` `That position is not loaded`；且 `ok` 判定漏掉 "not loaded" 文本 → 修正为 6 个 chunk 坐标 forceload + 严格成功回执判定。
  2. 修正 forceload 后 `/fill` 仍报 not loaded → 定位并修复 `BlockStates.loadState` 负坐标/静态视图问题（§1.2）；之后 fill 成功。
  3. 首次 world_assert 运行（`rl-worldcontent-r136d.log`）：`deep:minecraft:stone` 阈值 20,000 偏高（实际 y≤-10 为 18,711），且同时命中已知瞬态 `client.command_tree_received`（随机根；`content.command_tree_has_mod_commands` 连带失败）；调整阈值至 18,000 后重跑单根即全过。
- 完整 diff 统计（`r136e-world-diff.json`）：`plain_counts` 见 §1.4；`changed_chunk_coords`: (-1,-2),(-1,-1),(-1,0),(0,-2),(0,-1),(0,0),(1,0),(2,0),(2,1),(3,0),(3,1),(3,3)；`changed_chunks=12`、`source_chunks=saved_chunks=676`、`decoded_chunks=12`。
- 内容分区（按 y 带，r136c 完整分析）：
  - y[-65..-50]：141（dirt 128、wheat 9、potatoes 3、carrots 1）——地表农场/土地。
  - y[-49..-37]：0。
  - y[-36..-5]：22,176（全部 minecraft:stone，`/fill` 平台）。
  - y[-4..15]：160（塔基：stone_bricks 96、stairs 26、cracked 22、cobble 7、mossy 3/6）。
  - y[16..63]：392（塔身：stone_bricks 236、stairs 63、cracked 46、cobble 27、mossy 3/17）。
  - y[64..130]：2,135（塔顶/上层房间：cave_air 659、stone_bricks 499、cracked 217、mossy 187、cobble 185、stairs 93、gravel 83、stone 61、cobble_stairs 43、mossy_stairs 30、mossy_cobble_stairs 22、torch 14、oak_stairs 13、iron_bars 8、oak_log 6、gold_block 6、diamond_block 5、emerald_block 3、lapis_block 1 等）。
- 探针证据链：`result.json` 的 `evidence.pre_commands` / `evidence.world_content`；`verdict.world_content_verified=True`；host.log 无 `ERROR roguelike`；`[worldsave]` 显示 dirty 12 / written 12 chunks。

### 2.2 回归

- screen heavy（`build/tmp/lead17/screen-r137a.log`）：`large 19 32 0 675`、19/19 root init、95/95 initialized、targets 469、exit 0。
- MixinSelfTest：`157 passed, 0 failed`（`selftest-r137a.log`）。
- worldgen：no-bot **84/84**、full **92/92**（`worldgen-{nobot,full}-r137a.log`）。
- REL r137（`build/rel-r137/`、`build/tmp/lead17/rel-r137-*.log`）：selftest **504/504**、crafting **15/15**、container **66/66**、command **466/466**、func-op **45/45**、func-nonop **36/36**、harvest **44/44**、mob **14/14**、dimension **14/14**；首跑全部通过，无重试。
- 重型 `--all`：见 §5。

## 3. 边界与差距清单（诚实）

1. **round 95 数据勘误**：旧 `scan_region.py` 只读每段顶层且错标 y；round 95 的 228 块/335 diff/y -4..7/虚空解释作废（§1.3）。旧证据文件保留但不得再引用为结论；后续审计统一使用 `world_region_scan.py`。
2. **命令层负坐标/动态区块仍以“已加载”为前提**：`BlockStates.loadState` 现在查询真实 store，但**不会**自动触发区块加载（不伪造）；`/fill` 等对未装载区块仍报 `That position is not loaded`（vanilla 行为）；需要先 `/forceload add`（或区块因玩家/视图加载）。`forceload` 记录仍仅本进程有效（未写 level.dat `forced_chunks`，既有边界）。
3. **`--store-area 4` 初始视图仍只 16 chunks**：StoreView 静态快路径覆盖初始 4×4；动态/负坐标区块读写走 StoreView 越界回退 `NativeBridge.storeGet/storeSet`（逐格 JNI；`/fill` 22,176 块实测成功但比视图内慢）。本轮只修了命令 `loadState`，未重建 StoreView 覆盖动态 chunk。
4. **结构放置引擎 / 标签 / voxel 形状 / block entity 存储**仍为 round 95 的边界：`isStructureChunk` 恒 false；`is(TagKey)` 空视图；形状仅满/空模型；`getBlockEntity` null、无 BE 存储。roguelike 宝藏房间目前写入的是方块（钻石块/绿宝石块/金块/青金石块/铁栏杆/橡木），若带箱子等 BE 内容则不会物化。
5. **上层房间位于空中**：y≈100 的房间位于 x 34..54 / z 8..20，超出了石质填充区（x -10..10,z -24..8），即 roguelike 的房间 Fill 谓词并不要求支撑；这是模组自身生成语义（真实写入了方块），不是支撑判定缺失导致；`Fill.SUPPORTED` 只在部分生成路径使用（例如塔/农场落在表面）。
6. **农场/战利品小随机**：3 次运行核心结构计数完全一致，但 dirt（128/135/142）、potatoes（3/4）与总 diff 有 ±15 波动（随机地表装饰/作物）；`world_assert` 阈值留余量，证据文件中保存精确计数。
7. **重型探针覆盖范围**：`world_assert` 目前仅 roguelike 目标有；其余 12 根仍按原 state（`world_command_only`/`wire_only`），不因本轮改动而提升。`content.world_content_verified` 只对声明 `world_assert` 的目标生效。
8. **`/fill` 预命令只在 roguelike 目标启用**：heavy `--all` 中 roguelike 会多耗约 5–10s（fill 22k 块）并在其 run world 中留下 22k stone；其它目标世界不受影响。
9. **未完成的主玩法/红石/容器/命令缺口**：objective 第 1 项仍有多项未补齐（48 个原版命令占位、红石剩余项、容器扩展、多维度等，见既有审计）；本轮聚焦第 2 项世界内容验证 + 负坐标命令修复，第 1 项仅顺带修复命令层负坐标校验。下一轮继续按差距清单推进。

## 4. 关键文件/行号索引

- `tools/server-bench/world_region_scan.py`（新，383 行）：`read_region_payloads`、`chunk_blocks`（完整 4096 格/段）、`diff_world_regions`（流式 payload 对比）、`verify_world_assert`（blocks/deep/high/y_span/bbox）、CLI。
- `tools/server-bench/heavy_join_probe.py`：
  - 导入 `verify_world_assert`（L58）；roguelike 目标 `pre_commands`/`world_assert`（L218–288）。
  - `pre_commands` 执行与 `content.pre_commands_ok`（L3580–3607）。
  - 保存世界验证 `content.world_content_verified`（L5589–5611）；`content_state`/`content_visible` 仅由 region diff 提升（L5644–5650）；verdict `world_content_verified`/`world_content`（L5688+）；summary 分支 `world_content`。
- `native/src/host/jvm_host.cpp`：`mc_jni_storeChunkLoaded`（L1758–1768）、注册 `storeChunkLoaded`（L3071）。
- `java/rt/src/com/mcchajian/rt/NativeBridge.java`：`storeChunkLoaded`（L77）。
- `java/rt/src/com/mcchajian/rt/command/builtin/BlockStates.java`：`loadState` 权威 store 查询 + 旧视图回退（L617–641）。
- 审计：`docs/audits/2026-12-24-round96-97-mod-world-content-verify.md`（本文件）、`docs/audits/2026-12-24-round95-mod-world-write.md`（顶部勘误）。

## 5. 重型 `--all`（round 97 最终）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r137-final.log 2>&1
```
批跑（`18:16:52–18:50:38`，exit 0；归档 `rl-worldcontent-evidence/join-r137-final.log`）：
- **roguelikedungeons：`JOIN_OK; root init; MOD WORLD CONTENT VERIFIED (saved-world region diff)`**，`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`、110.4s；`evidence.world_content`：`diff_total=25,011`、`changed_chunks=12`、`y -60..116`、36/36 断言；`pre_commands`：6×`Force-loaded chunk` + `Successfully filled 22176 block(s)`。保存世界复算（`r137-heavy-world-diff.json`）计数与单根一致（stone 22,237、stone_bricks 831、stairs 182、cracked 285、cobble 219、mossy 193、glow/iron/diamond/emerald/gold/lapis/oak/wheat/potato/carrot/dirt 134 等）。
- 批跑一次清洁 **9/13**：cc-tweaked、magic-vibe-decorations、streams-reflowing、prefab、friends-and-foes、roadweaver、**roguelikedungeons**、big-globe（243.7s）、fish-of-thieves。
- 4 根命中既有已知瞬态 `client.command_tree_received`（`content.command_tree_has_mod_commands` 在 graveyard 连带失败）：artifacts、farmers-delight-refabricated、the-graveyard-fabric、decocraft。逐根重试（`join-r137-retry.log`，归档 `rl-worldcontent-evidence/join-r137-retry.log` + `retry-*-result.json`）：
  - artifacts：`failed=[]`，125.0s；farmers-delight-refabricated：`failed=[]`，108.3s；the-graveyard-fabric：`failed=[]`，162.2s；decocraft：`failed=[]`，124.8s。
- **最终重型结果：13/13 JOIN_OK、root init 全过、无遗留 failed**；唯 roguelike 为唯一 `world_content` 状态（其它 8 根 `world_command_only`、2 根 `wire_only`），且 4 根瞬态重试与 round 94/95 的 `command_tree_received` 同源（Declare Commands 0x10 高负载偶发未被 bot 收到，随机根；非本轮引入，重试即清洁）。

## 6. 提交

- 本轮变更提交到 `protocol-393-play-verifier`（父提交 `9be1948` B4-77），并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`；审计文件与 `world_region_scan.py` 随该提交入库。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 把负坐标/动态区块命令校验的回归纳入 REL command 探针（当前由 heavy roguelike `pre_commands` + 世界 diff 覆盖）；② 继续 objective 第 1 项主玩法缺口（48 命令占位、红石剩余、容器扩展、多维度等）；③ 结构放置引擎/标签成员/voxel 形状/block entity 存储；④ 清理 round 95 停用实验代码（`RealShadowSemantics.neutralizeBlockStateDefinition`、`ShadowBlockItems.defaultState`、`ShadowVanillaBlockSchemas.mergeMissing`）。
