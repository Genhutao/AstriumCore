# 第 136 轮（round 98）：村庄农田四作物（小麦/胡萝卜/马铃薯/甜菜根）+ 负坐标与动态区块命令回归入 REL（B4-79）

- 日期：2026-12-24（工作时段 19:00–20:05 +08:00）
- 目标：继续推进 goal 第 1 项主玩法缺口与回归纪律：
  1. 世界生成：把 round 131 明确列出的村庄农田残余边界（“仅 2×7 单一小麦”）补成原版四主粮作物（小麦/胡萝卜/马铃薯/甜菜根），并更新 worldgen 探针的精确逐格/逐村断言；
  2. 回归：把 round 97 修复的“负坐标/动态装载区块命令 `loadState`”锁进 REL command 探针（466 → 485 checks），并覆盖 forceload → 负坐标 `/fill` → 读回 → 移除 → 跨零 2×2 chunk 边界。
- 分支/提交：`protocol-393-play-verifier`（只推送该分支；`java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java` 为既有未暂存脏文件，本轮不暂存）。
- 轮次：goal round 98/128（goal 保持 active，不标完成）。

## 0. 结论（先看）

| 项 | round 97 基线（`206f825`） | **round 98（本轮，B4-79）** |
| --- | --- | --- |
| 村庄农田作物 | 2×7：1 水 + 13 格全成熟小麦（单一作物） | **四种原版主粮**：1 水 + **小麦 6**（dx=0 列，age=7）+ **胡萝卜 3**（dx=1, dz -3..-1，age=7）+ **马铃薯 2**（dz 0..1，age=7）+ **甜菜根 2**（dz 2..3，age=3），全部湿润耕地 `moisture=7`、成熟态；3 村合计 **wheat 18 / carrots 9 / potatoes 6 / beetroots 6** |
| worldgen 探针 | 84/84（no-bot）/ 92/92（full） | **85/85 / 93/93**：新增 `features.village_farm_crops` 精确计数断言；`features.villages` 逐格验证四作物分带；3 村位置/base_y 不变（`(18,-3,7,7,69)`、`(15,3,8,8,90)`、`(40,0,8,8,92)`） |
| REL command 探针（负坐标/动态区块） | 466 checks；无负坐标/forceload 回归（round 97 修复只由 heavy 预命令覆盖） | **485/485 checks**（+19）：未装载远负 chunk (-7,-7) 拒绝 → `forceload add -7 -7` → `/fill -100 100 -100 -98 100 -98 stone` 9 块 → `cmdstate` 读回 → (-8,-8) 仍拒绝 → `forceload remove`；跨零 `/fill -1 100 -1 0 100 0 glass` 4 块（4 chunk）读回；含负坐标 `/fill`/forceload/读回全链路 |
| REL r138（9 项） | r137 9/9 | **9/9**：selftest 504/504、crafting 15、container 66、**command 485**、func-op 45（首跑 `cmd_list` 瞬态 → 单跑重试 45/45）、func-nonop 36、harvest 44、mob 14、dimension 14 |
| screen large / selftest | 19/19、95/95、469 / 157 | **19/19、95/95、469**（`large 19 32 0 679`）/ **157** |
| heavy `--all` | 13/13 clean（9 批跑 + 4 瞬态重试） | **13/13 首跑全清洁、零重试**（roguelike `MOD WORLD CONTENT VERIFIED`、diff 25,001、36/36、110.0s；big-globe 236.2s；见 §5） |

**诚实结论**：本轮两项都做成了可复跑的实测闭环——村庄农田从单一小麦扩展到原版四作物（“成熟态直接生成”，不做生长阶段演示），worldgen 探针逐格/逐村计数验证通过；负坐标/动态区块命令链（round 97 修复）现在有 19 个 REL 回归检查锁死，且验证了“未装载仍拒绝、forceload 后可写可读、跨零 4 chunk 可写”的真实语义。过程中两处假设被实测纠正：① 作物计数最初误用 chunk 局部坐标 → 读到 air；② 近处负 chunk (-1,-1)/(-2,-2) 已被玩家视距加载，不能当“未装载”样本 → 改用 fixture `r.-1.-1` 内未加载的远处 chunk (-7,-7)/(-8,-8)。

## 1. 本轮改动

```
 M native/src/world/worldgen.cpp             +24/-2   （VillageProtos +carrots/potatoes/beetroots；农田四作物分带）
 M tools/server-bench/worldgen_probe.py      +29/-4   （surface/above 白名单 + 逐格四作物断言 + features.village_farm_crops）
 M tools/server-bench/command_probe.py       +38      （§4b 负坐标/forceload/跨零回归 19 checks）
 A docs/audits/2026-12-24-round98-village-crops-negative-cmd-regression.md （本文件）
```
（`FabricApiClassLoader.java` 既有脏文件不暂存；构建产物不入库。）

### 1.1 村庄农田四作物（`native/src/world/worldgen.cpp`）

- `VillageProtos`（L356–364 附近）新增 `carrots`、`potatoes`、`beetroots`；初始化（L520–538）：
  - `wheat/carrots/potatoes`：`keys={"age"}, vals={"7"}`（成熟态）；`beetroots`：`keys={"age"}, vals={"3"}`（甜菜根最大 age=3）；`farmland` 保持 `moisture=7`；全部走 `state_with(... default_state_of(...))` 真实注册表状态，缺方块/属性则解析失败不伪造。
- 农田布局（L1585–1612，原 2×7 水 1 + 13 小麦）：
  - `dx=0` 列（dz -3..3，除 `(0,0)` 水格）：6 格成熟小麦；
  - `dx=1` 列：胡萝卜 `dz -3..-1`（3 格）、马铃薯 `dz 0..1`（2 格）、甜菜根 `dz 2..3`（2 格）；
  - 其余逻辑（湿润耕地、水格位置、村庄足迹/房屋/道路/路灯/高度图/随机序列）**完全不变**——仅替换 by+1 作物状态，不改变任何高度/群系/特征坐标；3 村位置与 base_y 与 round 131 完全一致。
- 未改 `out.ok` 必需方块清单（village 特征本就只在所需方块解析可用时运行；新增作物 ids 为 0 时 `emit_at` 不落块，探针会明确 FAIL 而非静默通过）。

### 1.2 worldgen 探针（`tools/server-bench/worldgen_probe.py`）

- `surface` 顶层允许集合与 `land-above` 允许集合加入 `carrots`、`potatoes`、`beetroots`（原仅 `wheat`/`farmland`/`water`）。
- `features.villages` 逐格校验（L1838–1852）：`(fdx=0,fdz=0)` 水格；其余 `farmland`；by+1 期望作物按分带：`fdx==0 → wheat`；`fdx==1 && fdz<=-1 → carrots`；`fdx==1 && fdz<=1 → potatoes`；否则 `beetroots`。
- 新增独立检查 **`features.village_farm_crops`**（L1861–1880）：遍历每个已识别村庄的 13 个作物格，统计实际方块名；要求每村 `wheat≥6, carrots≥3, potatoes≥2, beetroots≥2`；证据输出 `{'villages': 3, 'crops': {'wheat': 18, 'carrots': 9, 'potatoes': 6, 'beetroots': 6}}`。

### 1.3 负坐标/动态区块命令回归（`tools/server-bench/command_probe.py` §4b，L736–785）

在 `/fill` 错误段之后、`effect` 段之前新增 19 个检查（466 → 485）：
1. `fill.negative unloaded before forceload`：`/fill -100 100 -100 -98 100 -98 stone`（chunk (-7,-7)，fixture `r.-1.-1` 内存在但未装载）→ `That position is not loaded`。
2. `forceload.negative add`：`/forceload add -7 -7` → `Force-loaded chunk (-7, -7)`。
3. `fill.negative coords 3x1x3`：同 `/fill` → `Successfully filled 9 block(s)`。
4. `fill.negative corner/center state` + 断言：`cmdstate block -100 100 -100` / `-99 100 -99` 读回 `minecraft:stone`（负坐标读回走 StoreView 越界回退 `storeGet`）。
5. `fill.negative outside loaded still rejected`：`/fill -120 100 -120 -118 100 -118 stone`（chunk (-8,-8) 未装载）→ 仍 `not loaded`（不因修复而放宽）。
6. `forceload.negative remove`：`/forceload remove -7 -7` → `Removed force-load for chunk (-7, -7)`。
7. 跨零边界：`/forceload add -1 -1` + `/fill -1 100 -1 0 100 0 glass` → `Successfully filled 4 block(s)`；`(0,100,0)`、`(-1,100,0)`、`(0,100,-1)`、`(-1,100,-1)` 四点 `cmdstate` 均 `minecraft:glass`（覆盖 chunk (0,0)、(-1,0)、(0,-1)、(-1,-1)）。
- 依赖：fixture `r.-1.-1.mca` 含 chunk (-7,-7)/(-8,-8)；`forceload add -7 -7` 从源 region 真实装载；未装载时仍按 vanilla 拒绝。

## 2. 实测与证据

### 2.1 worldgen

命令（native 重建并部署后）：
```
timeout 600 python -B -X utf8 tools/server-bench/worldgen_probe.py --no-bot --out build/worldgen-r138c
timeout 600 python -B -X utf8 tools/server-bench/worldgen_probe.py --out build/worldgen-r138c
```
结果（`build/tmp/lead17/worldgen-{nobot,full}-r138c.log`，归档 `r138-evidence/`）：
- no-bot：`RESULT PASS (85/85 checks, 0 failure(s))`；full：`RESULT PASS (93/93 checks, 0 failure(s))`。
- `features.village_farm_crops PASS {'villages': 3, 'crops': {'wheat': 18, 'carrots': 9, 'potatoes': 6, 'beetroots': 6}}`。
- `features.villages PASS {'villages': [(18,-3,7,7,69),(15,3,8,8,90),(40,0,8,8,92)], 'count': 3}`（位置/base_y 与 round 131 一致）。
- 失败尝试（诚实记录）：首版（`r138a`）新增 `features.village_farm_crops` 读到 `{'air': 39}` 并 FAIL（85 项中 1 失败）——原因：`village_sites` 存的是 `(vcx, vcz, clx, clz, by)`，其中 `clx/clz` 是 chunk 局部坐标，统计用了 `clx+3` 而非 `vcx*16+clx+3`；改为世界坐标后 PASS。（`features.villages` 逐格校验一直通过，说明作物确实已生成。）
- 作物体积/随机序列：仅替换 by+1 的作物状态；无水/耕地/高度/地形/其他特征变化（`features.*` 与 `bad=[]` 全部保持）。

### 2.2 command 探针（负坐标回归）

命令：
```
timeout 400 python -B -X utf8 tools/server-bench/command_probe.py \
  --host build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --world-dir J:/MC-chajian/fixtures/world-20261209 \
  --plugins build/cmd-probe/plugins --out build/tmp/lead17/cmdneg-r138 --seconds 60
```
结果（`build/tmp/lead17/cmdneg-r138.log`、`command-probe-r138-result.json`）：`{"pass": true, "checks": 485, "failed": [], "host_exit": 0}`；19 个新增检查全 PASS（见 §1.3 列表）。
失败尝试（诚实记录）：首版把“未装载负坐标”设为 (-10,-10)（chunk (-1,-1)）与 (-20,-20)（chunk (-2,-2)），实际 `/fill` 成功未报 not loaded——因为玩家进服视距已加载近处负 chunk 并使 `cmdstate` 可读；调整为 fixture `r.-1.-1` 内未加载的远 chunk (-7,-7)/(-8,-8) 后语义正确（未 forceload 拒绝、forceload 后成功）。

### 2.3 回归

- screen heavy（`screen-r138a.log`）：`large 19 32 0 679`、19/19 root init、95/95 initialized、targets 469、exit 0。
- MixinSelfTest：`157 passed, 0 failed`（`selftest-r138a.log`）。
- REL r138（`build/rel-r138/`、`build/tmp/lead17/rel-r138-*.log`，归档 `r138-evidence/`）：
  - selftest **504/504**；crafting **15/15**；container **66/66**；**command 485/485**；func-op **45/45**（首跑 `cmd_list` 1 项失败：`/help` 命令列表文本捕获瞬态；单跑 `funcop-retry-r138` 45/45 clean，证据 `funcop-retry-r138.log` / `rel-r138-funcop-retry-result.json`）；func-nonop **36/36**；harvest **44/44**；mob **14/14**；dimension **14/14**。
- 重型 `--all`：见 §5。

## 3. 边界与差距清单（诚实）

1. **作物为成熟态直接生成**：worldgen 放置即 `age=7`（甜菜根 `age=3`），不演示播种→随机刻生长阶段（生长由 `worldplay` 随机刻作物机制另行处理，本轮未改）；无堆肥桶/干草/谷仓/动物/踩踏/干燥变化。
2. **农田仍为 2×7 单一水格**（与原布局一致，仅作物多样化）；村庄仍 9×9 足迹、单栋木屋、2 支落地火把、无门/村民；其余世界生成边界同 round 131。
3. **命令负坐标装载前提**：`BlockStates.loadState` 以真实 store 已加载区块为准；未 forceload 且不在玩家视距/已加载集合的 chunk 仍报 `That position is not loaded`（vanilla 语义，不自动生成）；近处负 chunk 因视距加载可直接写（本轮实证），回归改用远处 chunk 以覆盖 forceload 路径。`forceload` 记录仍仅进程内有效。
4. **`cmdstate` 读回路径**：经 `World.getBlockAt → McBlock.rawStateId → StoreView.getState`（越界回退 `NativeBridge.storeGet`，按需 ensure 区块）；本轮只验证负坐标可读回，未改其加载语义。
5. **REL 瞬态**：`func-op` 的 `cmd_list` 与 heavy 的 `client.command_tree_received` 同属高负载下命令/文本捕获瞬态（单跑即 clean）；证据保留首跑失败与重试结果，不掩盖。
6. **未变边界**：结构放置引擎、标签成员、voxel 形状、block entity 存储、round 95 停用实验代码清理等既有边界不变。

## 4. 关键文件/行号索引

- `native/src/world/worldgen.cpp`：`VillageProtos` 作物字段（L356–364）、状态初始化（L520–538）、农田四作物分带（L1585–1612）。
- `tools/server-bench/worldgen_probe.py`：surface/above 白名单（L630–635、L665–670）、逐格农场校验与 `features.village_farm_crops`（L1836–1884）。
- `tools/server-bench/command_probe.py`：§4b 负坐标/forceload/跨零回归（L736–785）。
- 证据：`build/tmp/lead17/r138-evidence/`（worldgen 日志、command 探针日志/结果、screen/selftest、REL r138 日志与结果、func-op 重试）。

## 5. 重型 `--all`（round 98 最终）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r138-final.log 2>&1
```
批跑（`19:24:22–19:54:40`，exit 0；归档 `r138-evidence/join-r138-final.log`）：
- **13/13 JOIN_OK、root init 全过、`failed_checks=[]`；首跑全清洁、零重试**（本轮无 `client.command_tree_received` 瞬态）。
- `roguelikedungeons`：`JOIN_OK; root init; MOD WORLD CONTENT VERIFIED (saved-world region diff)`，`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`、110.0s；`evidence.world_content`：`diff_total=25,001`、`changed_chunks=12`、`y -60..116`、36/36 断言（归档 `r138-heavy-roguelike-result.json`）；`pre_commands`：6×`Force-loaded chunk` + `Successfully filled 22176 block(s)`。
- 其余 12 根：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、big-globe（236.2s）、fish-of-thieves；全部 `failed=[]`。
- 本轮仅改 `worldgen.cpp`（村庄农田作物）与探针；平坦 fixture 的 heavy 路径行为不变，13/13 与 round 97 一致。

## 6. 提交

- 本轮变更提交到 `protocol-393-play-verifier`（父提交 `206f825` B4-78），并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`；审计文件随该提交入库。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续 objective 第 1 项残余边界（村庄作物生长阶段/堆肥桶/干草/动物或其它世界生成特征；结构放置引擎/标签/voxel 形状/BE 存储）；② 清理 round 95 停用实验代码（`RealShadowSemantics.neutralizeBlockStateDefinition`、`ShadowBlockItems.defaultState`、`ShadowVanillaBlockSchemas.mergeMissing`）；③ 若新增 `world_assert` 目标，扩展重型世界内容验证覆盖面。
