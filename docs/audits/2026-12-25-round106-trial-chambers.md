# 第 139 轮（round 106）：地下试炼密室（trial chambers：凝灰岩厅 + trial_spawner / vault / 亮铜灯 / 铜格栅；worldgen 97/97）

- 日期：2026-12-25（09:15–10:10 +08:00）
- 目标：继续 objective 第 1 项（动态世界生成）。round 103 补要塞（stronghold）、round 104–105 补末地门闭环；本轮补 **1.21 旗舰地下结构——试炼密室（trial chambers）**：13×13 凝灰岩厅（tuff/polished/chiseled 混砌）、中央 `trial_spawner`、四角 `vault`、四向亮 `copper_bulb[lit=true,powered=false]`、南/东墙 `copper_grate` 窗；位于 y∈[-24,-9]，与要塞(-40..-28)/紫水晶洞(2..18)/矿井(33..42)/基岩(-64..-57) 互不重叠，且远低于地表/海床（不改地表/水位/高度图/树/植被断言）。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 106/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 105 基线（`aebd10c`） | **round 106（本轮，B4-86）** |
| --- | --- | --- |
| 试炼密室生成 | 无（`worldgen.cpp` 无 tuff/trial_spawner/vault/copper_bulb/copper_grate 生成；probe 无断言） | **新增**：区块哈希 1/10（salt 439）；`y0∈[-24,-14]`（结构 y∈[-24,-9]）；足迹 x,z∈[1,13]（13×13，整块在区块内）；要求足迹列 h≥0（生成集 52 chunks 最小 h=34）；**6 站点**：(15,-1,-22)、(19,-1,-21)、(17,0,-16)、(19,2,-15)、(20,20,-18)、(-20,-20,-24) |
| 厅布局 | — | 全封闭凝灰岩厅：地板 y0 / 顶棚 y0+5 / 外墙环 y0+1..y0+4 = `tuff_bricks`/`polished_tuff`/`chiseled_tuff` 按坐标哈希混砌（salt 511/512/513）；厅内 x,z∈[2,12]、y0+1..y0+4 空气；南墙 (7,13,y0+2) 与东墙 (13,7,y0+2) = `copper_grate` ×2；中央 (7,7,y0+1) = `trial_spawner`；四角 (3,3)/(3,11)/(11,3)/(11,11) = `vault` ×4；四向 (7,3)/(7,11)/(3,7)/(11,7) = `copper_bulb[lit=true,powered=false]` ×4 |
| 探针 | worldgen 95/95 | 新增 `features.trial_chambers` + `features.trial_chamber_layout`；**no-bot 89/89、full 97/97 PASS**（6 站点全过：spawner 1 中央、vault 4、亮铜灯 4 且 `lit=true,powered=false`、格栅 2、地板/顶棚/墙族、内部空气、地表未改） |
| 回归 | run_rel 17/17；worldgen 95/95；screen 19/19；heavy 13/13 | **run_rel 17/17 PASS（A 8 含 end-portal 17 + B 9 REL 504/15/66/485/45/36/44/14/14）；worldgen 97/97；screen 19/19、95/95、469（RSS 662）；heavy 12/13 首跑清洁 + 1 例已知瞬态单根重试清洁（big-globe `client.command_tree_received`；roguelike diff 25,015、36/36）** |

**诚实结论**：试炼密室作为**真实生成的静态结构**落地（tuff 族厅 + spawner/vault/亮铜灯/格栅全部方块状态真实写入、探针逐块校验，6 站点/地表不变）；但**不是试炼玩法**——`trial_spawner`/`vault` 只是默认态方块（无 BE/NBT/波次/实体/战利品/奖励/钥匙/ominous），铜灯为静态 `lit=true`（无红石/氧化/锁存逻辑），厅为单间封闭自定义布局（无走廊/房间/楼梯/罐子/蜡烛/箱子），非 vanilla jigsaw 逐块复刻；详见 §4。

## 1. 方块集合（1.21.11 均在 blocks.json/注册表，已核对）

| 方块 | 默认/使用状态 | 说明 |
| --- | --- | --- |
| `tuff_bricks` | default 24073 | 厅主体 |
| `polished_tuff` | default 23661 | 混砌（哈希 <34%） |
| `chiseled_tuff` | default 24072 | 混砌（哈希 <8%） |
| `trial_spawner` | default 29461（ominous=false, state=inactive） | 中央 (7,7,y0+1)；仅方块状态，无 BE |
| `vault` | default 29471（facing=north, ominous=false, state=inactive） | 四角 |
| `copper_bulb` | `lit=true,powered=false`（`state_with` 2 属性，值 26864 族） | 四向地面亮铜灯；probe 用 `mc_reg_state_string` 校验 |
| `copper_grate` | default 26846 | 南/东墙窗 ×2 |

- palette 新增 7 字段（`tuff_bricks`/`polished_tuff`/`chiseled_tuff`/`trial_spawner`/`vault`/`copper_bulb_lit`/`copper_grate`）；必需守卫：`tuff_bricks+polished_tuff+chiseled_tuff+trial_spawner+vault` 任一缺失 → 跳过选址（不伪造）；灯/格栅可选（缺失时对应格不写，probe 会失败——生成集全存在）。
- 发光/红石/氧化/含水等行为不在本轮：`copper_bulb` 仅写 `lit=true,powered=false` 状态；无光照重算/红石响应验证；`copper_grate` 不 waterlog。

## 2. 生成（`native/src/world/worldgen.cpp`）

```cpp
const std::uint64_t th = hash3(s, cx, 960, cz, 439);
if ((th % 10u) == 0) {
    const int y0 = -24 + static_cast<int>((th >> 8) % 11u); // -24..-14
    // 足迹 x,z∈[1,13]；要求全部 13×13 列 heights[lz][lx] >= 0
```
- 生成顺序：基岩/岩石/矿/洞穴/深板岩（base）→ 紫水晶洞 → 废弃矿井 → 要塞 → **试炼密室** → 地表植被/树/水井/传送门/村庄/金字塔/湖泊/河流/金合欢等。试炼密室在 y∈[-24,-9]，晚于 base/geode/mineshaft/stronghold 发射，保证 carve/方块覆盖下方地形与洞穴水囊；其后地表结构仅在 y≥地表工作，不冲突。
- 循环与强敌结构用同一 `0xFFFF` carve 哨兵（air）；`emit_at` 限 y∈[-64,319]。
- 与要塞 y 段：stronghold y0∈[-40,-32] → 结构 y∈[-40,-28]；trial y∈[-24,-9] → 间隙 ≥4；与 geode（球心 y 2..18，半径 5 → y∈[-3,23]? 实为 gy0-5≥-3..23；**注：geode 最小 y = gy0-5，gy0∈2..18 → 最低 -3；trial 最高 -9 < -3** ✓ 不重叠）；mineshaft y∈[33,45]（y0 33..42 + 2）✓；基岩最低 -64..-57 ✓。
- 实测：chunk (15,-1) 同时含要塞（y0=-38）与试炼密室（y0=-22）→ 同区块双地下结构互不干扰（worldgen probe 两者均 PASS）。

## 3. 探针（`tools/server-bench/worldgen_probe.py`，+2 项）

- `features.trial_chambers`：扫描 `gen_chunks` 中 y∈[-26,-7] 的 `trial_spawner`；恰 1 个/区块、位于 (7, y0+1, 7)、`y0∈[-24,-14]`；无坏站；记录站点列表。
- `features.trial_chamber_layout`：逐站校验——
  - 地板 y0 / 顶棚 y0+5（x,z∈[1,13]）均为 tuff 族；
  - 外墙环（x/z∈{1,13}，y0+1..y0+4）为 tuff 族，除南墙 (7,13,y0+2)、东墙 (13,7,y0+2) 为 `copper_grate`；
  - 厅内 x,z∈[2,12]、y0+1..y0+4：除 (7,7,y0+1)=`trial_spawner`、四角 `vault`、四向 `copper_bulb`（并 `state_string` 含 `lit=true` 且 `powered=false`）外均为 air；
  - 足迹列（x,z∈[1,13]）地表 y=h 不为 tuff 族/air/试炼功能方块（结构不穿出地表）。
- 实测结果：`features.trial_chambers PASS {'trial_chambers': [(15,-1,-22), (19,-1,-21), (17,0,-16), (19,2,-15), (20,20,-18), (-20,-20,-24)], 'count': 6, 'bad': []}`；`features.trial_chamber_layout PASS {'sites': 6, 'size': [13,13], 'spawners': 1, 'vaults': 4, 'lit_bulbs': 4, 'grates': 2, 'bad': []}`。
- worldgen：**no-bot 89/89**（原 87 + 2）、**full（含协议 bot）97/97**（原 95 + 2），0 失败；既有洞穴/矿/树/结构断言均未受影响。

## 4. 边界与差距清单（诚实）

1. **静态结构，非试炼玩法**：`trial_spawner`/`vault` 仅默认态方块，无 BlockEntity/NBT/数据组件：无试炼波次生成（breeze/slime 等）、无 `trial_spawner_state` 变化、无 vault 解锁/战利品/钥匙/ominous、无 spawner 风/闪电/奖励；玩家挖掘/交互沿用通用方块语义（`trial_spawner`/`vault` 破坏掉落/交互未建模）。
2. **铜灯/铜格栅仅静态状态**：`copper_bulb[lit=true,powered=false]` 不接红石（无 powered/lit 动态、无锁存、无氧化/打蜡）、无光照更新（`play_store_write_block` 不重算光照）；`copper_grate` 不 waterlog/不接流体。
3. **单间封闭自定义布局**：13×13 全封闭厅（无门洞/走廊/多房间/楼梯/罐子/蜡烛/箱子/床/铜门）；非 vanilla jigsaw；固定 `y0` 范围；不跨区块；不做结构间碰撞（与其它结构按 y 段/区块哈希避让，仅保证不穿地表——足迹列 h≥0 + 结构 y≤-9；在极小 h 的自定义世界可能不满足 h≥0 而无密室）。
4. **探针覆盖**：仅 6 个生成集站点（store 级真实 `mc_store_get`）；bot 进服视图（chunks -3..3）不含试炼密室站点 → 协议层未直接解码其方块（chunk 编码/wire 由其它区块与 end-portal 探针覆盖）；无实体/BE/战利品断言（不存在）。
5. **旧边界不变**：13 群系/非 vanilla 逐 seed/哈希矿/其余世界生成结构缺失（海底神殿、船难、埋藏宝藏、海底废墟、林地府邸、掠夺者前哨、丛林神庙、女巫小屋、雪屋、堡垒遗迹、远古城市、废弃矿井已补/要塞已补/试炼密室本轮已补）；`run_rel.sh` 未纳入 worldgen（单独运行）；heavy 不生成/校验试炼密室；round 95 停用代码清理等。

## 5. 回归与重型 `--all`

- **`run_rel.sh` 完整**（`--out build/rel-r146 --log build/tmp/lead17/rel-r146`，`09:23:31–09:32:38`，exit 0）：**17/17 PASS（0 FAIL / 0 SKIP）**
  - A 8：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17；
  - B 9：rel-command-selftest 504、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- worldgen：**no-bot 89/89、full 97/97**（`r146-evidence/worldgen-*.log`）。
- screen heavy：**19/19 root、95/95 initialized、469 targets、failed=0**（RSS 662）。
- heavy `--all`：见 §5.1（后台 `bash-e6f76d1ffbe64257`，日志 `join-r146-final.log`）。

### 5.1 重型 `--all`（round 106 最终）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r146-final.log 2>&1
```
批跑 `09:23:25–09:53:25`（exit 0；归档 `r146-evidence/join-r146-final.log` + retry/结果）：
- **首跑 12/13 清洁（`failed=[]`）**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、fish-of-thieves。
- `roguelikedungeons`：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`；**`diff_total=25,015`、changed_chunks=12、36/36 断言**（与 round 98–105 的 25,001..25,013 同构）。
- **1 例已知瞬态**：`big-globe` 仅 `client.command_tree_received`（root init/join/world command 均过；与 round 101 magic-vibe 同型瞬态）→ `--slug big-globe` 重试 **230.9s → `failed_checks=[]`**（`retry-r146-bigglobe.log` / `r146-heavy-bigglobe-retry-result.json`）；同批 `fish-of-thieves` 首跑清洁（上轮瞬态未复现）。
- 结论：试炼密室世界生成改动无回归；heavy 覆盖模组进服/初始化/真实世界内容/命令/持久化 13/13（12 首跑 + 1 瞬态重试）；heavy 不生成/校验试炼密室（边界）。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `aebd10c` B4-85）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（palette + 试炼密室生成）、`tools/server-bench/worldgen_probe.py`（trial chambers 2 项断言）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续缺失结构/玩法（船难/海底神殿/掠夺者前哨/丛林神庙/女巫小屋/雪屋/林地府邸/堡垒/远古城市；或试炼密室玩法：刷怪波次/实体/宝库战利品——依赖 mobs/loot）；② 末地门边界（出口传送门/出生点/多端门/框架交互细节）；③ 探针/回归（worldgen 纳入 runner、0x77 文本、heavy restart 消抖、host 断言）；④ 世界生成旧边界 + round 95 清理。
