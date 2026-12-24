# 第 136 轮（round 103）：地下要塞（stronghold：石砖房间 + 12 末地传送门框架 / 3×3 末地传送门 + 走廊；worldgen 95/95）

- 日期：2026-12-25（01:05–02:00 +08:00）
- 目标：回到 objective 第 1 项（主玩法缺口——动态世界生成）。round 112–131 已落地 13 群系 + 河流/湖泊/水塘/水井/废弃传送门/村庄/农田/废弃矿井/紫水晶洞/沙漠金字塔/金合欢/下界要塞桥/巨型菌/末地城/外岛等；**地下要塞（stronghold）与末地传送门**仍是空白（`worldgen.cpp` 无 stronghold/end_portal_frame/end_portal 生成，probe 无断言）。本轮新增紧凑要塞结构（自定义布局，非 vanilla jigsaw 逐块复刻），并保持地表/水位/高度图/树/植被既有断言不变。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件，不暂存）。
- 轮次：goal round 103/128（goal 保持 active，不标完成）。

## 0. 结论（先看）

| 项 | round 102 基线（`d83e051`） | **round 103（本轮，B4-84）** |
| --- | --- | --- |
| 地下要塞 stronghold | 无（`worldgen.cpp` 无 stronghold/末地传送门生成；probe 无检查） | **新增**：区块哈希 1/8（salt 438）；`y0∈[-40,-32]`（结构 y∈[-40,-28]）；9×9 房间（石砖/苔石/裂纹/雕纹混砌；墙/地/顶）+ 西侧 3 宽走廊（x0..3,z6..10；侧墙/端墙/顶棚/地板、2 铁栏窗、2 火把）|
| 末地传送门 | 无 | 5×5 框架环 **12 个 `end_portal_frame`**（去四角；`facing` 朝外；`eye=true` 2 个：北中 (8,6)/东中 (10,8)）+ 中央 **3×3 `end_portal`**；`state_with` 精确写 `eye`/`facing` 状态（probe 用 `mc_reg_state_string` 校验） |
| 站点/足迹 | — | 生成集 52 chunks 中 **5 站点**：`(15,-3,y0=-35)`、`(15,-1,-38)`、`(19,1,-38)`、`(0,-12,-32)`、`(15,15,-38)`；足迹 x∈[0,12]×z∈[4,12]（13×9，整块在本区块内）；要求足迹列 `h>=0`（生成集最小 h=34 → 海/陆下方都远低于地表；**不碰**矿井 y33..42、紫水晶洞 y2..18、基岩 -64..-57） |
| 地表不变量 | worldgen 93/93 | 既有 93 项全过 + 新增 2 项：**no-bot 87/87、full（含协议 bot）95/95**；`features.strongholds` 5 站点、`features.stronghold_layout` 每站 12 框架/9 传送门/2 眼/4 朝向/走道/墙/顶/走廊/铁栏/火把/足迹列地表未改 |
| 回归 | screen 19/19、95/95、469（RSS 681）；REL 9/9；heavy 13/13 | **screen 19/19、95/95、469（RSS 674）；REL r143 9/9 首跑清洁（504/15/66/485/45/36/44/14/14）；`run_rel --extras-only` 7/7；heavy `--all` 13/13 首跑全清洁（无重试；roguelike `MOD WORLD CONTENT VERIFIED` diff 25,005、36/36）** |

**诚实结论**：要塞 + 末地传送门结构已真实生成并可被独立 probe 逐块校验（5 站点、12 框架状态含 eye/facing、9 末地传送门、房间/走廊/铁栏/火把/地表未变）；但**末地传送门是静态结构**——未实现“12 眼激活 → 传送门打开 → 进入末地”的玩法闭环，站入 `end_portal` 不会传送到末地（末地仍靠 `/execute in the_end run tp`；下界传送门是既有唯一真实传送流程）。要塞为紧凑自定义布局（9×9 房间 + 单走廊），非 vanilla 多房间 jigsaw（无图书馆/喷泉/楼梯/银鱼刷怪笼/箱子/岩浆）；详见 §4。

## 1. 实现（`native/src/world/worldgen.cpp`）

### 1.1 选址

```cpp
const std::uint64_t sh = hash3(s, cx, 950, cz, 438);
if ((sh % 8u) == 0) {
    const int y0 = -40 + static_cast<int>((sh >> 8) % 9u); // -40..-32
    // 足迹 x∈[0,12] × z∈[4,12]；要求全部 13×9 列 heights[lz][lx] >= 0
```
- 站点由 `seed`（level.dat 世界种子）决定；同一 seed 确定性。默认 fixture 世界种子 `2357701890557313181` 下 52 个生成集 chunks 命中 5 站（见 §0）；此前用 `mc_worldgen_default_seed()`（6840335469300290070）估算为 6 站——**真实站点由 level.dat 种子决定**（探针/审计已按 level.dat 种子核对）。
- 选址条件仅 `h>=0`：生成集最小 h=34；结构最高 `y0+4<=-28`，始终低于地表/海床至少 28 格 → 不改变任何列的地表/次表层/水/高度图/树/植被；也不与既有地下结构 y 段重叠（矿井 33..42、紫水晶洞 2..18、基岩 -64..-57）。
- `emit_at` 允许 `y∈[-64,319]`；`0xFFFF` carve 在 `bridge/store.cpp worldgen_emit` 中任意 y 有效（`yr=y+64`）。

### 1.2 布局（本地坐标；房间中心 (8,8)）

| 部分 | 坐标 / 内容 |
| --- | --- |
| 房间地板 y0 | x,z∈[4,12] 石砖族混砌（`stone_bricks`/`mossy_stone_bricks`/`cracked_stone_bricks`/`chiseled_stone_bricks`，坐标哈希 501） |
| 房间外墙 y0+1..y0+3 | 环 x==4||x==12||z==4||z==12；西墙 x=4,z=7..9 留 3 宽门洞（air） |
| 房间顶棚 y0+4 | x,z∈[4,12] 石砖族（哈希 504） |
| 房间内部 y0+1..y0+3 | x,z∈[5,11] 挖空；走道环（x=5/11 或 z=5/11）为 air；角 (5,5)/(11,11) y0+1 放 `torch`（2 支） |
| 末地传送门 y0+1 | 3×3 `end_portal` 于 (7..9,7..9)；5×5 框架环于 (6..10,6..10) 去四角 → **12 个 `end_portal_frame`** |
| 框架状态 | `facing` 朝外：dz=-2→north、dz=2→south、dx=-2→west、dx=2→east；`eye=true` 仅北中 (8,6) 与东中 (10,8)（2 眼；其余 eye=false） |
| 走廊 | x∈[0,3], z∈[6,10]：地板 y0（x0..3,z6..10）；内部 x1..3,z7..9 air（高 3）；侧墙 z=6/10（x0..3,y0+1..y0+3；x=2,y0+2 为 `iron_bars` 窗 ×2）；端墙 x=0（z6..10,y0+1..y0+3）；顶棚 y0+4（x0..3,z6..10） |
| 门洞 | x=4, z=7..9, y0+1..y0+3 air（连通房间走道 (5,7..9) 与走廊） |

- palette 新增 7 字段：`stone_bricks`、`mossy_stone_bricks`、`cracked_stone_bricks`、`chiseled_stone_bricks`、`end_portal_frame`、`end_portal`、`iron_bars`（缺任一 → 跳过要塞选址，不伪造）。
- 石头混砌 `brick()`：按 `hash3(seed, wx, y, wz, salt)%100`：`<16` mossy、`<27` cracked、`<31` chiseled、其余 stone_bricks（salt 501..507 区分地板/墙/顶/走廊）。
- 无 tile entity/战利品/刷怪笼/实体/光照传播（既有边界）；结构仅在生成期写入内存区块，不主动标脏写回。

## 2. 探针与断言（`tools/server-bench/worldgen_probe.py`）

- `Bridge` 新增 `mc_reg_state_string` 绑定 + `state_string(state)`（输出如 `minecraft:end_portal_frame[eye=true,facing=north]`），用于校验框架 `eye`/`facing`。
- 新增 2 项检查（位于紫水晶洞之后）：
  1. `features.strongholds`：扫描 `gen_chunks` 中 `end_portal_frame`；要求至少 1 站、无坏站；记录 `(chunk, y0)` 列表。
  2. `features.stronghold_layout`：逐站校验——
     - 12 框架恰在同一 y；中心 (8,8)、`y0∈[-40,-32]`；5×5 环去四角位置/`facing`/`eye`（2 眼：北中+东中）；四角为 air；
     - 3×3 `end_portal`；走道环 air；角火把 2 支；房间地板/外墙/顶棚为石砖族（门洞除外）；
     - 走廊地板/顶棚/侧墙/端墙/内部 air/门洞 air/铁栏窗 2 个；
     - 足迹列地表（`y=h`）不得为要塞方块/air/传送门（结构不碰地表）。
- 结果：`features.strongholds PASS {'strongholds': [(15,-3,-35),(15,-1,-38),(19,1,-38),(0,-12,-32),(15,15,-38)], 'count': 5, 'bad': []}`；`features.stronghold_layout PASS {'sites': 5, 'frames_per_site': 12, 'portal_blocks': 9, 'eyes': 2, 'bad': []}`。

## 3. 实测与证据（`r143-evidence/`）

| 测试 | 结果 |
| --- | --- |
| `worldgen_probe.py --no-bot` | **87/87 PASS**（85 + 2 要塞） |
| `worldgen_probe.py`（full，含协议 bot 进服/0x2C 解码） | **95/95 PASS**（93 + 2 要塞） |
| REL r143（`build/tmp/lead17/run-rel-r143.sh`） | **9/9 首跑清洁**：selftest 504、crafting 15、container 66、command 485、func-op 45、func-nonop 36、harvest 44、mob 14、dimension 14 |
| `run_rel.sh --extras-only` | **7/7 PASS**（C 探针 41/44/58 + 自测 33/29/116 + MixinSelfTest 157） |
| screen heavy（large） | **19/19 root、95/95 initialized、targets 469、failed=0**（RSS 674） |
| heavy `--all` | 见 §5 |

## 4. 边界与差距清单（诚实）

1. **末地传送门是静态结构，不是玩法闭环**：未实现“末地之眼放入框架（`eye=true` 交互）→ 12 眼激活 → `end_portal` 生成/开启 → 站入传送 → 末地”的流程；`end_portal` 方块放置/交互未接；下界传送门是既有唯一真实传送流程，末地仍通过 `/execute in the_end run tp` 进入。要塞里的 2 眼为确定性预置（非玩家放置）；末地龙/出口传送门/末地城战利品不在范围。
2. **紧凑自定义布局**：9×9 单房间 + 单条 3 宽走廊（不是 vanilla 多房间 jigsaw：无图书馆、喷泉、楼梯间、走廊拐角、银鱼刷怪笼、箱子/战利品、火把仅 2 支、无楼梯/台阶/铁栏杆走廊细节）；非 vanilla 逐 seed 复刻；`y0` 固定范围；不跨区块；不做结构间碰撞/地形贴合（仅保证在地表下）。
3. **probe 覆盖边界**：仅校验 5 个站点所在的生成集 chunks（`gen_chunks` 52 个）；bot 进服视图（chunks -3..3）不含要塞站点（站点 (0,-12) 等不在 7×7 spawn view）→ 协议层未直接解码要塞方块（由 store 级真实 `mc_store_get` 读出校验；chunk 编码与 wire 已由其它区块覆盖）。
4. **世界生成旧边界不变**：13 群系（无 ice_spikes/meadow/grove/cherry_grove/mushroom_fields/wooded_badlands/eroded_badlands/bamboo_jungle/sparse_jungle 等）；恶地无金矿/仙人掌；丛林无竹子/藤蔓/可可豆/丛林神庙；热带草原已加金合欢（round 124）；其余结构仍缺：**海底神殿、船难、埋藏宝藏、海底废墟、林地府邸、掠夺者前哨、丛林神庙、女巫小屋、雪屋、要塞已补（本轮）、堡垒遗迹、试炼密室、远古城市、废弃矿井已补、末地城已补**；矿为哈希散布；非 vanilla 逐 seed；生成区块仅内存不主动写回。
5. **未纳入 `run_rel.sh`**：worldgen 探针仍需单独运行（`python tools/server-bench/worldgen_probe.py`）；后续可给 runner 加 `--with-worldgen/--with-screen`。
6. **既有边界**：streams `RandomState` 唯一 WARN、动态注册表、BlockState 一般查询、WorldData 天气/规则、Component codec、DataFixers、ChunkHolder、ARM64 等不变。

## 5. 重型 `--all`（round 103 最终）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r143-final.log 2>&1
```
批跑 `01:17:12–01:45:32`（exit 0；归档 `r143-evidence/join-r143-final.log`）：
- **13/13 首跑全清洁（`failed=[]`，无 `--slug` 重试）**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、big-globe、fish-of-thieves。
- `roguelikedungeons`：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`；**`diff_total=25,005`、changed_chunks=12、36/36 断言**（与 round 98–102 的 25,001/25,004/25,008/25,013/25,004 同构 → 要塞生成未扰动模组世界内容/进服/存档）。
- 本轮 heavy 期间并行执行了 REL r143（01:17–01:25）、screen（01:25）与 extras（01:25），heavy 仍 13/13 全清洁；上轮两例瞬态（magic-vibe、fish）继续首跑通过。
- 结论：worldgen 新结构无回归；heavy 模组真实世界内容/进服/命令/持久化保持 13/13；`BlockItems`/`Item.byBlock`/铜类等 round 101–102 语义仍通过（extras 7/7）。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `d83e051` B4-83）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（palette + stronghold 生成）、`tools/server-bench/worldgen_probe.py`（state_string + 2 要塞断言）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① **末地传送门激活/传送闭环**（12 眼交互 → portal 开启 → 站入传送至末地 + 安全落点/返回；或先做末地进入的真实传送）；② 继续世界生成缺失结构（船难/海底神殿/掠夺者前哨/丛林神庙/女巫小屋/雪屋/林地府邸/堡垒/试炼密室/远古城市）；③ 给 `worldgen_probe` 加“传送/落点”或协议级要塞访问；④ host 内直接断言 & tracked runner 扩展 `--with-worldgen`；⑤ round 95 停用代码清理。
