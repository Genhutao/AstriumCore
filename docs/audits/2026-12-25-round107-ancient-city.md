# 第 141 轮（round 107）：地下远古城市（ancient city：深板岩砖厅 + 强化深板岩传送门框 + 幽匿/灵魂火/亮蜡烛；worldgen 99/99）

- 日期：2026-12-25（09:55–11:10 +08:00）
- 目标：继续 objective 第 1 项（动态世界生成）。round 103 要塞、round 104–105 末地门、round 106 试炼密室；本轮补 **远古城市（ancient city / deep dark）**：深板岩砖厅（deepslate_tiles/bricks/cracked/polished 混砌 + 幽匿斑块）、中央 z=7 平面 **5×5 强化深板岩传送门框**（16 格环、3×3 开口）、地板灵魂沙 + 灵魂火、点亮蜡烛、幽匿催化体；位于 y∈[-52,-41]（**要塞 -40..-28 之下**、基岩 -57 之上，与试炼密室 -24..-9 / 紫水晶洞 / 矿井 / 地表互不重叠）。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 107/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 106 基线（`7e35861`） | **round 107（本轮，B4-87）** |
| --- | --- | --- |
| 远古城市生成 | 无 | **新增**：区块哈希 1/10（salt 447，y 序 970）；`y0∈[-52,-47]`（结构 y∈[y0,y0+6]⊆[-52,-41]）；足迹 x,z∈[1,13]（13×13 整块在区块内）；要求足迹列 h≥0；**4 站点**：(16,0,-47)、(19,0,-50)、(19,2,-48)、(-12,-12,-52) |
| 布局 | — | 13×13 深板岩厅（地板 y0 / 顶棚 y0+6 / 外墙环 y0+1..y0+5，深板岩族 + 幽匿按坐标哈希混砌）；中央 z=7 平面 **5×5 强化深板岩框环**（x 5..9、y y0+1..y0+5；16 格；3×3 开口）；地板 (4,4)/(10,10) 灵魂沙 + 上方 (4,y0+1,4)/(10,y0+1,10) 灵魂火；地板 (7,y0+1,3)/(7,y0+1,11) 点亮蜡烛（`lit=true`）；(2,y0+1,12)/(12,y0+1,2) 幽匿催化体（`bloom=false`） |
| 探针 | worldgen 97/97 | 新增 `features.ancient_city` + `features.ancient_city_layout`；**no-bot 91/91、full 99/99 PASS**（4 站点：16 强化框/3×3 开口/深板岩族地板顶棚墙/灵魂沙×2/灵魂火×2/亮蜡烛×2/催化体×2/幽匿/内部空气/地表未改） |
| 回归 | run_rel 17/17；worldgen 97/97；screen 19/19；heavy 12/13+1 瞬态重试 | **worldgen 99/99；screen 19/19、95/95、469（RSS 669）；`run_rel` 低负载重跑 17/17 PASS（首次与 heavy 并发时 3 项时序瞬态，见 §5）；heavy 12/13 首跑 + farmers-delight 单根重试 clean（roguelike diff 25,001、36/36）** |

**诚实结论**：远古城市作为**真实生成的静态地下遗迹**落地（深板岩砖厅 + 强化深板岩 5×5 框 + 灵魂沙/灵魂火/亮蜡烛/幽匿催化体/幽匿全部真实方块状态写入，4 站点探针逐块校验、地表不变）；但**不是远古城市玩法**——无幽匿扩散/幽匿传感器/尖叫体/监守者（warden）/战利品箱/冰窖/回响碎片/强化深板岩不可破坏性；框内无传送门/传送；`soul_fire` 仅静态方块（无点燃/熄灭/灵魂火伤害）；无光照重算；详见 §4。

## 1. 方块集合（1.21.11 均在 blocks.json/注册表，已核对）

| 方块 | 默认/使用状态 | 说明 |
| --- | --- | --- |
| `deepslate_tiles` | default 28546 | 地板/顶棚/墙主体 |
| `deepslate_bricks` | default 28957 | 混砌 |
| `cracked_deepslate_bricks` | default 29369 | 混砌（哈希 <22%） |
| `cracked_deepslate_tiles` | default 29370 | 混砌（哈希 <29%） |
| `polished_deepslate` | default 28135 | 混砌（哈希 <37%） |
| `sculk` | default 24968 | 混砌（哈希 <14%）+ 斑块 |
| `reinforced_deepslate` | default 29390 | 5×5 框环 ×16 |
| `soul_sand` | 复用既有 palette（default 6797） | 地板 (4,4)/(10,10) |
| `soul_fire` | default 3686 | (4,4)/(10,10) 上方 ×2 |
| `sculk_catalyst` | default 25098（bloom=false） | (2,12)/(12,2) ×2 |
| `candle` | `state_with({"lit","waterlogged"},{"true","false"})` | (7,3)/(7,11) ×2 亮蜡烛；probe 断言 `state_string` 含 `lit=true` |

- palette 新增 11 字段（`sculk`/`reinforced_deepslate`/`deepslate_bricks`/`deepslate_tiles`/`cracked_deepslate_bricks`/`cracked_deepslate_tiles`/`polished_deepslate`/`soul_fire`/`sculk_catalyst`/`candle_lit`；`soul_sand` 复用既有字段——首轮编译因重复声明报 C2086，已去重）；必需守卫：`sculk+reinforced_deepslate+deepslate_bricks+deepslate_tiles+soul_sand+soul_fire` 任一缺失 → 跳过选址（不伪造）；cracked/polished/催化体/蜡烛可选（生成集全存在）。
- 注：`candle` state_with 只给 `lit`/`waterlogged`，`candles` 用默认（1）；`soul_fire` 为默认状态（无 NBT/年龄）；`sculk_catalyst` 默认 `bloom=false`。

## 2. 生成（`native/src/world/worldgen.cpp`）

```cpp
const std::uint64_t ah = hash3(s, cx, 970, cz, 447);
if ((ah % 10u) == 0) {
    const int y0 = -52 + static_cast<int>((ah >> 8) % 6u); // -52..-47
    // 足迹 x,z∈[1,13]；要求全部 13×13 列 heights[lz][lx] >= 0
```
- 发射顺序：base（岩石/矿/洞穴/深板岩）→ 紫水晶洞 → 废弃矿井 → 要塞 → 试炼密室 → **远古城市** → 地表植被/树/水井/传送门/村庄/金字塔/湖泊/河流/金合欢等。
- y 段避让（实测/公式）：
  - 远古城市 y∈[-52,-41]（y0 -52..-47，顶棚 y0+6 -46..-41）；
  - 要塞结构 y∈[-40,-28]（y0 -40..-32）→ 间隙 ≥1（无重叠）；
  - 试炼密室 y∈[-24,-9] → 间隙 ≥17；
  - 紫水晶洞 y∈[-3,23]（gy0 2..18，半径 5）→ 间隙 ≥38；
  - 废弃矿井 y∈[33,45]；基岩层 -64..-57（实心 -64..-57，稀疏 -63..-61）→ 远古城市最低 -52 在基岩之上 ≥5；
  - 地表 h≥34（52 chunks 最小）→ 结构在地表下 ≥75 格，且要求足迹 h≥0。
- 发射顺序保证远古城市覆盖基岩上方、深层岩石/矿/洞穴（洞穴 y∈[-56,h-8] 可能穿过 -52..-41，由远古城市 carve/方块覆盖；洞穴水囊 y∈[-30,-10] 不在此段）；后续地表阶段不触及 y<0。

## 3. 探针（`tools/server-bench/worldgen_probe.py`，+2 项）

- `features.ancient_city`：扫描 `gen_chunks` 的 `reinforced_deepslate`（y -56..-39）；每区块恰 16 格且恰为 z=7 平面 5×5 环（x 5..9，y y0+1..y0+5）；`y0=min(y)-1 ∈ [-52,-47]`；记录 4 站点。
- `features.ancient_city_layout`：逐站校验——
  - 3×3 开口（x 6..8、y y0+2..y0+4、z=7）为 air；
  - 地板 y0 / 顶棚 y0+6（x,z∈[1,13]）：深板岩族或 sculk；地板 (4,4)/(10,10)=`soul_sand`；
  - 外墙环（x/z∈{1,13}，y0+1..y0+5）：深板岩族或 sculk；
  - 厅内（x,z∈[2,12]，y0+1..y0+5）：框环格为 `reinforced_deepslate`、`soul_fire` ×2、`sculk_catalyst` ×2、`candle` ×2（并 `state_string` 含 `lit=true`），其余 air；
  - 足迹列（x,z∈[1,13]）在 y=h 处不为远古城市族/air（不改地表）。
- 实测：`features.ancient_city PASS {'ancient_cities': [(16, 0, -47), (19, 0, -50), (19, 2, -48), (-12, -12, -52)], 'count': 4, 'bad': []}`；`features.ancient_city_layout PASS {'sites': 4, 'size': [13,13], 'reinforced_frame': 16, 'soul_fire': 2, 'lit_candles': 2, 'sculk_catalysts': 2, 'bad': []}`。
- 联调：首轮编译 `soul_sand` 与既有 palette 重名（C2086）→ 复用；探针 `special`/`candle_cells` 键序写成 `(lx,y,lz)` 而查找 `(lx,lz,y)` → 修正后过；既有 89 项（no-bot）/97 项（full）全部保持 PASS。
- worldgen：**no-bot 91/91（89+2）、full 99/99（97+2）PASS**；既有洞穴/矿/树/结构/下界/末地/群系断言均未受影响（含下界 `soul_sand` 计数 1103 不变）。

## 4. 边界与差距清单（诚实）

1. **静态遗迹，非远古城市玩法**：无 warden/监守者、无 sculk sensor/shrieker（未生成/无振动/无晕眩/无黑暗效果）、无幽匿扩散（catalyst `bloom=false` 静态；无 sculk spread/charge）、无战利品箱/冰窖/回响碎片/唱片/附魔金苹果等、无强化深板岩特殊破坏规则（按普通方块）、无框传送/触发、无幽匿脉络（sculk_vein 的多面状态未用）。
2. **`soul_fire`/`candle` 仅静态状态**：`soul_fire` 无点燃/熄灭/伤害/光照；`candle` 仅 `lit=true` 静态（无打火/熄灭、`candles` 默认 1、无蛋糕/光）；`sculk` 仅方块（无经验掉落/扩散）；无光照重算（`play_store_write_block` 不更新光照）。
3. **单厅封闭自定义布局（非 vanilla 远古城市 jigsaw）**：13×13 单房间、无走廊/多房间/冰窖/城墙/雕像/红石/羊毛/头颅/箱子；固定 5×5 框尺寸与位置；固定 y0 范围；不跨区块；不做结构碰撞（靠 y 段/区块哈希避让；足迹列 h≥0 保证在地表/海床下；极小 h 的自定义世界可能因 h<0 跳过）。
4. **探针覆盖**：4 个生成集站点、store 级真实 `mc_store_get`；bot 进服视图（chunks -3..3）不含远古城市站点（(16,0)、(19,0) 等）→ 协议层未直接解码其方块；无实体/BE/战利品断言（不存在）；`run_rel` 未纳入 worldgen（单独运行）；heavy 不生成/校验远古城市。
5. **旧边界不变**：13 群系/非 vanilla 逐 seed/哈希矿/其余缺失结构（海底神殿、船难、埋藏宝藏、海底废墟、林地府邸、掠夺者前哨、丛林神庙、女巫小屋、雪屋、堡垒遗迹）；已补：矿井/要塞/紫水晶洞/试炼密室/远古城市；末地门边界（无龙/出口传送门/出生点）；round 95 清理等。

## 5. 回归与重型 `--all`

- **worldgen**：no-bot 91/91、full 99/99 PASS。
- **screen heavy**：19/19 root、95/95 initialized、469 targets、failed=0（RSS 669；`screen-r147.log`）。
- **`run_rel.sh` 完整（首次，与 heavy `--all` 并发）**：`10:03:10–10:12:39` → **14 PASS / 3 FAIL**：
  - `rel-container` 65/66：`hopper.restart_persists` FAIL（`type=None slot0=(0,0) slot2=(0,0)`；host1 全过/exit_zero，host2 重启窗口未等到窗口包——高负载下重启等待超时型）；
  - `rel-command`：`RuntimeError: ProbeA did not reach PLAY: login disconnect: 服务器正在启动，请稍后重试。`（command_probe 不重试启动中拒绝登录；高负载启动慢）；
  - `rel-func-op` 43/45：`chest_click_responded`、`cmd_difficulty_hard`（0.45s/0.35s 固定等待在 heavy 并发下超时；命令/箱子本身其它断言通过）。
  - 三者均为**并发高负载下的时序/启动等待瞬态**（非 worldgen 改动路径：hoppers/BE、chest (8,100,8)、/difficulty 命令）；**低负载单跑结果见 §5.2**。
- **heavy `--all`**：见 §5.1。

### 5.1 重型 `--all`（round 107）

命令：
```
timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary > build/tmp/lead17/join-r147-final.log 2>&1
```
批跑 `10:03:04–10:35:23`（exit 0；归档 `r147-evidence/join-r147-final.log` + retry/结果）：
- **首跑 12/13 清洁（`failed=[]`）**：cc-tweaked、artifacts、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、**roguelikedungeons**、big-globe（本轮首跑清洁）、fish-of-thieves（首跑清洁）。
- `roguelikedungeons`：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、`content_state=world_content`、`world_content_verified=True`、`world_effect_verified=True`、`failed_checks=[]`；**`diff_total=25,001`、changed_chunks=12、36/36 断言**。
- **1 例已知瞬态**：`farmers-delight-refabricated` 仅 `client.command_tree_received`（`root_init=True join=True content_state=world_command_only`；247.3s；与 round 101 magic-vibe / round 106 big-globe 同型瞬态）→ 低负载 `--slug farmers-delight-refabricated` 重试 **108.3s → `failed_checks=[]`**（`retry-r147-farmers.log` / `r147-heavy-farmers-retry-result.json`）。
- 结论：远古城市世界生成改动无回归；heavy 13/13（12 首跑 + 1 瞬态重试）；heavy 不生成/校验远古城市（边界）。

### 5.2 低负载重跑（round 107 最终）

首次完整 `run_rel.sh` 与 heavy `--all` 并发（`10:03:10–10:12:39`）出现 3 项**高负载时序/启动等待瞬态**（详见 §5 上）：`rel-container` 65/66（`hopper.restart_persists` host2 重启窗口未等到）、`rel-command`（`ProbeA did not reach PLAY: login disconnect: 服务器正在启动`；command_probe 无启动重试）、`rel-func-op` 43/45（`chest_click_responded`、`cmd_difficulty_hard` 固定 0.35–0.45s 等待超时）。

heavy 结束后**低负载重跑完整 `run_rel.sh`**（`--out build/rel-r147b --log build/tmp/lead17/rel-r147b`，`10:38:52–10:48:05`，exit 0）：
- **17/17 PASS（0 FAIL / 0 SKIP）**
  - A 8：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17；
  - B 9：rel-command-selftest 504、rel-crafting 15、rel-container 66（含 `hopper.restart_persists`）、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- 结论：3 项失败均为**并发高负载瞬态**，与 worldgen 改动无关（hoppers/BE、chest (8,100,8)、`/difficulty` 路径均未改）；低负载全量清洁。**待办**：给 `command_probe` 加启动中重试、`func-op`/`container restart` 改轮询等待，避免 heavy 并发时误报。

## 6. 提交

- 提交到 `protocol-393-play-verifier`（父提交 `7e35861` B4-86）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（palette + 远古城市生成）、`tools/server-bench/worldgen_probe.py`（ancient city 2 项断言）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 继续缺失结构（船难/海底神殿/掠夺者前哨/丛林神庙/女巫小屋/雪屋/林地府邸/堡垒遗迹）或远古城市玩法（sculk sensor/warden 等，依赖实体+AI）；② 末地门边界/试炼密室玩法（spawner wave/vault loot）；③ 探针/回归：降低 REL 并发时序瞬态（启动重试/等待加长/`command_probe` start retry、`func-op` 轮询等待、container restart 轮询），`run_rel --with-worldgen/--with-screen`、0x77 文本、heavy restart 消抖；④ 旧边界 + round 95 清理。
