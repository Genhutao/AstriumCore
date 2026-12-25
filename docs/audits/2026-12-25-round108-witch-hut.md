# 第 143 轮（round 108）：沼泽女巫小屋（witch hut：7×7 高脚屋 + 炼药锅/工作台；worldgen 101/101）

- 日期：2026-12-25（10:50–12:10 +08:00）
- 目标：继续 objective 第 1 项（动态世界生成）。前几轮补地下结构（要塞/试炼密室/远古城市）；本轮补**地表结构——沼泽女巫小屋（witch hut）**：仅在 `swamp` 群系生成 7×7 高脚屋（圆石地基/云杉木板墙/云杉原木角柱/阶梯屋顶/北墙 2×2 门洞），室内炼药锅 + 工作台；base_y=足迹最大地形高度、低洼列圆石填基到 base_y-1（不悬空/不埋没），足迹内不长树/植被、不改地表/次表层/保护层/矿层断言。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 108/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 107 基线（`5b58b4a`） | **round 108（本轮，B4-88）** |
| --- | --- | --- |
| 女巫小屋生成 | 无 | **新增**：仅 `Biome::Swamp`；足迹 x∈[1,7]、z∈[5,11]（7×7，中心 (4,8)）；区块哈希 1/2（salt 449，y 序 980；`hash3 % 2 == 0`）；要求全足迹沼泽、h∈[63,100]、`base_y=max h∈[66,100]`；避开同区块水井/废弃传送门/村庄/金字塔；**1 站点**：chunk `(0,-12)`、`base_y=87`（足迹 h 84..87 全 swamp 54；该区块深部另有要塞 y0=-32，y 段不相交） |
| 布局 | — | 7×7 高脚屋：地基（低洼列 `hh+1..base_y-1` 圆石）；地板 `base_y`（角柱位圆石、其余云杉木板）；墙 `base_y+1..+3`（角柱云杉原木；`+1` 非角/非门圆石；`+2/+3` 云杉木板；北墙 z=5 的 x=3..4 为 2×2 门洞，`+3` 门楣）；室内 x∈[2,6], z∈[6,10] 空气 + 炼药锅 (2,6,+1) + 工作台 (6,10,+1)；屋顶 `+4` 7×7、`+5` 5×5、`+6` 3×3 云杉木板 + `(4,+7,8)` 云杉原木顶饰 |
| 探针 | worldgen 99/99 | 地形检查新增 `hut_here`（扫 y 70..100 的 `cauldron`）+ 顶层/above 例外；新增 `features.witch_huts` + `features.witch_hut_layout`；**no-bot 93/93、full 101/101 PASS**（足迹全沼泽、地基/地板/墙/角柱/门洞/室内/屋顶/顶饰/屋顶上方无树干/炼药锅+工作台） |
| 回归 | run_rel 17/17；worldgen 99/99；screen 19/19；heavy 12/13+1 瞬态重试 | **worldgen 101/101；`run_rel.sh --with-worldgen --with-screen` 一体全量 19/19 PASS（A8+B9+worldgen 101+screen 19、95/95、469、RSS 689）；heavy 11/13 首跑 + 2 例命令树瞬态加固版重试 clean（roguelike diff 25,006、36/36）；并修复探针 5 处时序/解码缺陷（§5.3）** |

**诚实结论**：女巫小屋作为**真实生成的地表静态结构**落地（真实方块状态 + 探针逐块校验 + 地形/树/矿保护层检查全过、1 站点）；但**不是女巫/炼药玩法**——无女巫/黑猫实体、无炼药锅交互/水位/药水、无工作台合成 GUI、无战利品/箱子/花盆/栅栏、无光照/音效；非 vanilla 逐块复刻（自定义 7×7 高脚屋，沼泽地表 h 84–87 的高地）；详见 §4。

## 1. 方块集合（1.21.11 均在 blocks.json/注册表，已核对）

| 方块 | 默认/使用状态 | 说明 |
| --- | --- | --- |
| `spruce_planks` | default 16（新增 palette） | 地板/墙/屋顶主体 |
| `spruce_log` | 复用既有（`axis=y`，default 140） | 角柱 `base_y+1..+3` ×4 + 顶饰 `(4,base_y+7,8)` |
| `cobblestone` | 复用既有（default 14） | 地基填基、角柱地板、墙 `+1` 层、门洞两侧 |
| `cauldron` | default 9259（新增） | 室内 (2, base_y+1, 6)；仅方块，无 BE |
| `crafting_table` | default 5109（新增） | 室内 (6, base_y+1, 10)；仅方块，无 GUI/BE |

- palette 新增 3 字段（`spruce_planks`/`cauldron`/`crafting_table`）；`spruce_log`/`cobblestone` 复用既有字段。必需守卫：`spruce_planks+spruce_log+cobblestone+cauldron+crafting_table` 任一缺失 → 跳过选址（不伪造）。
- 注：`cauldron` 为默认空锅（无 `level`/含水/内容物；1.21 炼药锅无 BE）；`crafting_table` 默认；`spruce_log` 轴=y（角柱竖放/顶饰竖放）；无 `flower_pot`/`oak_fence`/`glass_pane`/`spruce_stairs`（避免多状态/阶梯形状复杂度），屋顶用整块阶梯收分。

## 2. 选址与生成（`native/src/world/worldgen.cpp`）

```cpp
const std::uint64_t hh_hash = hash3(s, cx, 980, cz, 449);
if (!well_chunk && !portal_chunk && !village.exists && !pyramid.exists
        && (hh_hash % 2u) == 0) {
    // 足迹 x∈[1,7], z∈[5,11]：全 Biome::Swamp、h∈[63,100]、base_y=max h
    if (ok && base_y >= 66 && base_y <= 100) { hut.exists = true; hut.base_y = base_y; }
}
```
- 选址在结构选择阶段（地形发射前）：`well_chunk = hash3(s,cx,900,cz,430)%9==0`；`portal_chunk = !well && hash3(s,cx,910,cz,431)%24==0`；与村庄/金字塔互斥；`biomes[lz][lx]` 需全 `Biome::Swamp`；`base_y = max heights`。
- 本种子生成集：`gen_chunks` 52 个中仅 `(0,-12)` 为 swamp 群系；该区块 well%9=5、portal%24=9、village%4=2、pyramid%4=0（沙漠条件不满足）、trial%10=5、ancient%10=6、hut%2=0 → **仅小屋**；区块内 deep stronghold `y0=-32`（结构 y -32..-28）与小屋 y 87..94 不相交；footprint x1..7,z5..11 全 swamp（54），h 84..87，`base_y=87`。
- 发射顺序：base 地形 → 紫水晶洞 → 矿井 → 要塞 → 试炼密室 → 远古城市 → 地表植被/树 → 水井/传送门/村庄/金字塔 → **女巫小屋**（在金字塔之后、`return 0` 之前）→ 覆盖足迹内先前地表植被/树；树木/植被循环已加 `hut.exists && 1≤lx≤7 && 5≤lz≤11 → continue`（与村庄/金字塔同模式），避免小屋足迹内生成树干/草花。
- 地形处理：低洼列 `h+1..base_y-1` 填圆石；`base_y` 层铺地板；不挖地表以下、不动保护层 `[h-7,h]`/次表层 `h-1..h-3`；高于/等于 base_y 的列最多只覆盖 `h+1` 处（门洞/墙/室内/屋顶），见探针结果（`terrain.surface_bedrock_water_columns` 全过）。
- 邻树树冠可从小屋足迹外伸到屋顶上方（如 (7,95,9) `oak_leaves`）；探针只禁止屋顶上方出现原木（树干），允许树叶。

## 3. 探针（`tools/server-bench/worldgen_probe.py`）

- 地形检查（`check_generated_terrain`）新增 `hut_here`：区块内 y 70..100 出现 `cauldron` 即判定；`top_name` 例外（足迹 `1≤lx≤7, 5≤lz≤11` 且 `spruce_planks`/`cobblestone`）；`above_ok` 追加 `spruce_planks`/`spruce_log`/`cauldron`/`crafting_table`。
- 新增 `features.witch_huts`：扫描 `gen_chunks` 内 y 70..100 的 `cauldron`；每站恰 1 个且位于本地 (2, 6)，`base_y = cauldron_y - 1 ∈ [66,100]`；记录站点。
- 新增 `features.witch_hut_layout`：逐站校验——
  - 足迹 x∈[1,7], z∈[5,11] 全部 `mc_worldgen_biome == swamp`；
  - 低洼列 `hh<base_y`：原地表为 `grass_block`/`water`，`hh+1..base_y-1` 全 `cobblestone`；`hh>base_y` 不存在（base_y=max h）；
  - 地板 `base_y`：角柱位 (1,1)/(1,7)/(7,1)/(7,7) 圆石，其余 `spruce_planks`；
  - 墙 `base_y+1..+3`：角柱 `spruce_log`；北墙 z=5 的 x=3..4 在 `+1/+2` 为 air（门洞）；`+1` 其余圆石、`+2/+3` 其余云杉木板、`+3` 门楣木板；
  - 室内 x∈[2,6], z∈[6,10], y `+1..+3`：air + 炼药锅 (2,6,+1) + 工作台 (6,10,+1)；
  - 屋顶：`+4` 7×7、`+5` 5×5、`+6` 3×3 云杉木板；`(4,+7,8)` 云杉原木顶饰；
  - 屋顶上方 `+8..+12`：仅 air 或树叶（无原木）。
- 实测：`features.witch_huts PASS {'witch_huts': [(0, -12, 87)], 'count': 1, 'bad': []}`；`features.witch_hut_layout PASS {'sites': 1, 'size': [7,7], 'cauldrons': 1, 'crafting_tables': 1, 'door': [3,4], 'bad': []}`。
- 联调：首跑仅 `above_roof (7,95,9)=oak_leaves` 失败（邻树树冠外伸，非结构错误）→ 放宽为仅禁止原木后通过；既有地形/树/矿/结构断言（含村庄/金字塔/水井/传送门/要塞/试炼密室/远古城市）全部保持 PASS。
- worldgen：**no-bot 93/93（91+2）、full 101/101（99+2）PASS**。

## 4. 边界与差距清单（诚实）

1. **静态地表建筑，非女巫/炼药玩法**：无女巫/黑猫/女巫 AI/药水投掷；`cauldron` 仅空锅方块（无水位/内容物/炼药/染色/灭火/投掷物交互/BE）；`crafting_table` 仅方块（无合成 GUI/配方面板交互——既有容器 GUI 仅覆盖工作台? 边界见旧审计）；无战利品/箱子/花盆/栅栏/窗；无光源（无火把/灯笼，洞穴/夜晚光照不变）；无音效/粒子；无红石。
2. **自定义 7×7 高脚屋（非 vanilla 逐块复刻）**：单间 + 阶梯屋顶 + 顶饰；固定 footprint 位置（x1..7, z5..11，非中心对称）；屋顶整块收分（无楼梯/台阶形状）；沼泽地表 h 84–87 的高地（非 vanilla 沼泽水面高脚屋）；`base_y=max h` 决定高脚高度；无地下室。
3. **选址/覆盖边界**：仅 `Biome::Swamp` 且全足迹 swamp；`hash % 2 == 0`；避开同区块水井/传送门/村庄；不避让其它地下结构（y 段不同；`(0,-12)` 要塞 y-32 与小屋 y87..94 不交）；不跨区块；`h∈[63,100]`；`base_y∈[66,100]`；本种子生成集仅 1 站点；足迹外树冠可外伸/遮挡（不清理）。
4. **探针覆盖**：1 个站点、store 级真实 `mc_store_get`；bot 进服视图（chunks -3..3）不含 `(0,-12)` → 协议层未直接解码小屋方块；无实体/BE/战利品/交互断言（不存在）；`run_rel.sh` 本轮新增 `--with-worldgen --with-screen`（默认关闭）可一条命令覆盖 A8+B9+worldgen+screen（§5）；heavy 不生成/校验女巫小屋。
5. **旧边界不变**：13 群系/非 vanilla 逐 seed/哈希矿/其余缺失结构（船难、海底神殿、海底废墟、埋藏宝藏、林地府邸、掠夺者前哨、丛林神庙、雪屋、堡垒遗迹）；已补：废弃矿井、紫水晶洞、沙漠水井、废弃传送门、村庄+农田、沙漠金字塔、要塞、末地门闭环、试炼密室、远古城市、女巫小屋；末地门边界（无龙/出口传送门/出生点）；round 95 清理等。

## 5. 回归、重型 `--all` 与探针加固

- **worldgen**：no-bot **93/93**（91+2）、full **101/101**（99+2）PASS（`r148-evidence/worldgen-*.log`）。
- **`run_rel.sh` 一体全量（新开关 `--with-worldgen --with-screen`）**：**19/19 PASS（0 FAIL / 0 SKIP）**（`build/rel-r148b`，`12:02:23–12:12:04`，exit 0）——
  - A 8：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17；
  - B 9：rel-command-selftest 504、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14；
  - C：worldgen **101/101**、screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0、RSS 689**。
  - 首次同命令（`build/rel-r148`，`11:31:22–11:41:25`）为 **17/19**：`worldgen` 4 项 bot 断言失败、`rel-container` 65/66（`hopper.placed state=None`）——均系**探针自身缺陷**（§5.3），修复后复跑 19/19；worldgen 改动本身无回归。
- **heavy `--all`**（见 §5.1）：11/13 首跑 + 2 例命令树瞬态（加固版单根重试 clean）→ 13/13；roguelike diff 25,006、36/36。

### 5.1 重型 `--all`（round 108）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`10:54:19–11:26:27`，exit 0；归档 `r148-evidence/join-r148-final.log` + retry/结果）。

- **首跑 11/13 清洁（`failed=[]`）**：cc-tweaked、artifacts、farmers-delight-refabricated、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、big-globe、fish-of-thieves。
- `roguelikedungeons`：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`；**`diff_total=25,006`、changed_chunks=12、36/36 断言**。
- **2 例同型瞬态**：`magic-vibe-decorations`（152.1s）与 `the-graveyard-fabric`（`bridge_ok=False` 级联）仅 `client.command_tree_received`（`root_init=True join=True world_command_only` 均过；均为**旧 0.6s 等待**下的运行进程，轮询加固在其启动后才落盘）。
  - 用加固版 `heavy_join_probe.py`（命令树轮询最多 6s）单根重试：magic-vibe **104.5s → `failed_checks=[]`**；graveyard **162.6s → `failed_checks=[]`、`bridge_ok=True`**（`retry-r148-*.log`）；确认根因=命令树包在重负载/模组命令注册多时晚于 0.6s 到达，加固有效。
- 结论：女巫小屋世界生成改动无回归；heavy 覆盖 13/13（11 首跑 + 2 瞬态重试）；heavy 不生成/校验女巫小屋（边界）。

### 5.2 低负载 `run_rel` / screen（round 108 最终）

见 §5 首条：`--with-worldgen --with-screen` **19/19 PASS**（`12:02:23–12:12:04`）；screen **19/19、95/95、469、RSS 689**；`rel-container` 66/66（含 `hopper.restart_persists`）；`worldgen` 101/101。

### 5.3 探针稳健性加固（本轮发现并修复；均在 `tools/server-bench/`）

| 文件 | 问题（真实日志证据） | 修复 |
| --- | --- | --- |
| `worldgen_probe.py` | runner 传**相对** `--out`；`run_bot_join` 用 `out=Path(out_dir)/'bot'` 未 resolve → host `cwd=out` 下 `--store-attach` 相对路径指向不存在目录 → host 回落默认世界（bot 见 plains、spawn 8.5、saved fixture mismatch；`r148` 首跑 4 项 FAIL；直接传绝对 out 时 101/101） | `out=(Path(out_dir)/'bot').resolve()`；`--out build/worldgen-r148` 复测 **101/101** |
| `container_round2_probe.py` | ① `hopper.placed state=None`：bot 在 host 进服同步（`equipment initial_sync`）前发 HOPPER 放置，managed placement 在 tick 排到后 `allowManagedPlacement`/`commitManagedPlacement` 未就绪 → 静默回滚（仅回 correction，无 applied/rejected 计数、无日志）——`r148` 首跑 & repro2；② 托管放置广播在同 tick 聚合时以 **0x52** 下发，旧 `place_block` 只认 0x08 → 明明已放置却判失败并触发二次放置（repro2 日志：目标已是 hopper 被 NOT replaceable 拒绝） | ① 新增 `wait_join_settled`（等 0x12+0x64）、`connect` 200 次/0.3s、`open_window` 重启轮询 12s、hopper 最多一次重试（seq 3）；② 新增 `iter_block_updates` 解码 0x08+**0x52**（SectionPos i64 + VarInt count + VarLong `state<<12|localPos`），`place_block`/三处破块等待统一使用；单跑 **66/66**、runner **66/66** |
| `command_probe.py` | 并发高负载下 host 启动 >15s，旧 60 次×~0.25s 重试耗尽 → `login disconnect: 服务器正在启动`（round 107 曾误报） | `_start_bot` 改 **45s 截止**（每次失败后 0.3s 再试） |
| `functional_probe.py` | `chest_click_responded`、`cmd_difficulty_hard` 固定 0.35–0.45s 等待在并发下超时（round 107 曾误报） | 命令回执/箱子点击改**轮询**（最多 2.5s，正常首包即返回） |
| `heavy_join_probe.py` | `client.command_tree_received` 在 chunks 后仅 `sleep(0.6)` 即断言（round 101/106/107/108 多次瞬态） | 断言前轮询等待命令树包最多 **6s**；重试 magic-vibe/graveyard 均 clean |
| `run_rel.sh` | 无 worldgen/screen 入口；并发高负载误报时序瞬态 | 新增 `--with-worldgen`（`worldgen_probe` 101）与 `--with-screen`（`screen_heavy` 19/19）；建议重负载下避免与 heavy 并发跑 REL（或依赖本轮加固） |

- **遗留（下一轮 host 侧加固）**：managed placement 在 tick 排到但 Java 玩家/背包未就绪时**静默回滚**（只发 correction block update，无日志）；建议 `managed_placement_drain` else 分支加受限日志（位置/前后态/entity/item/原因）并在就绪边界重试一 tick，以便真实客户端早期交互可诊断。本轮未改 host（保持与 heavy 同一二进制，避免回归面扩大）。
- 另：本轮首跑 `rel-container` 的失败链（managed 竞态 + 0x52 误读）说明 0x52 解码此前在探针里缺失；`end_portal_probe` 仅计数 0x52 未解码（其断言基于计数+行为，不受影响）。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `5b58b4a` B4-87）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（palette 3 新字段 + 女巫小屋选址/树排除/7×7 生成）、`tools/server-bench/worldgen_probe.py`（`hut_here` 例外 + witch hut 2 项断言 + out 绝对化）、`tools/server-bench/run_rel.sh`（`--with-worldgen/--with-screen`）、`tools/server-bench/command_probe.py`、`functional_probe.py`、`container_round2_probe.py`、`heavy_join_probe.py`（§5.3 探针加固）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续缺失结构（船难/海底神殿/掠夺者前哨/丛林神庙/雪屋/林地府邸/堡垒遗迹）；② host 侧 managed placement 静默回滚加固（日志/就绪重试）、heavy 瞬态根除；③ 探针/回归：`run_rel --with-worldgen --with-screen` 成为发布默认（文档化）、0x77 文本解析、0x52 统一解码工具化；④ 旧边界 + round 95 清理。
