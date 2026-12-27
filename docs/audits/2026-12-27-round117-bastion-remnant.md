# 第 162 轮（round 117）：下界堡垒遗迹（bastion remnant 桥式前哨，区块 (5,5)，base_y=38）+ 86 命令全真实执行器显式自测

- 日期：2026-12-27 21:19–22:20 +08:00
- 目标：objective 第 1 项——世界生成补下界结构缺口（**堡垒遗迹 bastion remnant**，此前下界仅要塞桥/巨型菌/菌岩/熔岩海/萤石），以及“剩余原版命令占位”的机器可验证收尾（第 116 轮盘点发现 86 已知名均已有执行器；本轮把“86 名全部非 `UnimplementedCommand`”写进自测）。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 117/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 116 基线（`53fe25e`） | **round 117（本轮，B4-97）** |
| --- | --- | --- |
| 下界堡垒遗迹 | 无（下界：要塞桥 y=64 / 巨型菌 / 5 群系 / 熔岩海 / 萤石 / 矿） | **新增**：固定区块 `(5,5)`、13×13 桥式前哨；`by = 足迹内最大地面 h + 1 = 38`（足迹内 max h=37）；黑石填基 + 黑石砖/磨制黑石平台 + 4 角镀金 + 外墙（雕纹角/南门 3×2/北东西窗/黑石砖）+ 室内 2×2 金块 + 4 镀金基座 + 全屋顶 + 垛口（8 菌光体灯/16 砖/4 雕纹角）+ 中央 3×3 塔（by+5..+7 砖环、by+8 全雕纹、by+9 金块顶饰）；**540 块**（黑石砖 374 / 磨制黑石 117 / 金块 5 / 镀金 8 / 雕纹 28 / 菌光体 8） |
| 探针 | worldgen 112/112（no-bot 104） | 新增 `features.bastions` + `features.bastion_layout`（由最小金块 y−1 反推 by；6 类方块**逐格逐 y 期望地图精确比对** + 精确计数）；下界顶层允许集仅对 `(5,5)` 足迹放行 4 种顶块；下界计数表加入 5 个新方块名（`n_other=0` 保持）；**no-bot 106/106、full 114/114 PASS** |
| 命令占位 | 86 已知名均映射真实执行器（静态盘点）；自测仅 stopsound/particle 显式非 Unimplemented | `CommandExecutionSelfTest` 增 `registry.86 names all real executors (none Unimplemented)` 循环断言（逐名 `BuiltinCommandAdapter.builtin()` 非 `UnimplementedCommand`）；**selftest 504→505** |
| 回归 | r161 24/24；heavy 13/13 首跑 | **r162 24/24 PASS**（`21:24:05–21:37:52`，含 selftest 505、worldgen 114、红石 155）；**heavy 独立运行 13/13 首跑全绿**（`21:38:02–22:06:43`；roguelike diff 25,004、y −60..116、36/36） |

**诚实结论**：下界新增一座**真实生成的 13×13 桥式堡垒前哨**（黑石/磨制黑石/黑石砖/雕纹/镀金/金块/菌光体真实方块状态，逐格校验），但不含猪灵/疣猪兽/蛮兵、战利品箱、熔岩/岩浆块、跨区块塔桥或 vanilla 逐块复刻；命令侧把“86 个已知名全部为真实执行器”变成可重复断言，但**不等于每个命令的全部子语法/副作用都有实测**（见 §4）。

## 1. 堡垒遗迹生成（`native/src/world/worldgen.cpp`，`generate_nether_chunk` 末尾）

- **位置**：固定区块 `(5,5)`（世界 x80..95, z80..95），远离 x 轴要塞桥（z6..10）与出生点；足迹本地 `x∈[1,13], z∈[1,13]`（13×13，中心 (7,7)）；单区块内，不跨区块。
- **基准**：`by = max(ground_h) + 1`（足迹内地面高度公式与下界地形一致：`31 + floor_n*26 + floor_d*6`，钳制 22..70）；本种子实测 `by=38`（max h=37）。
- **新 palette（4）**：`polished_blackstone`（22040）、`polished_blackstone_bricks`（22041）、`chiseled_polished_blackstone`（22043）、`gilded_blackstone`（22454）；复用 `blackstone`、`gold_block`、`shroomlight`。守卫 7 方块任一缺失则跳过。
- **结构**（`ring` = x∈{1,13} 或 z∈{1,13}；`corner` = 两向都在 {1,13}）：
  1. **地基**：足迹内每列 `h+1..by-1` 黑石（低洼列/熔岩海列填至平台下；不挖地表以下、不动岩层/矿/熔岩海 y≤31）。
  2. **`by` 平台**：环 `polished_blackstone_bricks`；内 `x2..12,z2..12` `polished_blackstone`；4 角饰 `(3,3)(11,3)(3,11)(11,11)` `gilded_blackstone`。
  3. **外墙 `by+1..by+3`**：4 角 `chiseled_polished_blackstone`（12）；南门 `z=13, x=6..8` 的 `by+1..by+2` 空气（3×2），`by+3` 门楣雕纹（3）；北窗 `z=1,x=6,7`、东窗 `x=13,z=6,7`、西窗 `x=1,z=6,7`（均 `by+2` 空气，6）；其余环黑石砖（117）。
  4. **室内 `x2..12,z2..12`**：`by+1..by+3` 空气；`by+1` 中央 2×2 金块 `(6..7,6..7)`（4）+ 4 镀金基座 `(5,6)(8,6)(5,7)(8,7)`。
  5. **屋顶 `by+4`**：整层 13×13 黑石砖（169）。
  6. **塔/垛口（`by+5..by+9` 先全足迹清空气，防巨型菌/地形残留）**：
     - 垛口 `by+5` 环：4 角雕纹；8 灯位 `(1,6)(1,8)(13,6)(13,8)(6,1)(8,1)(6,13)(8,13)` 菌光体；`(lx+lz)` 奇数格黑石砖（16）；其余空（含门/窗上方缺口）。
     - 中央 3×3 塔 `x6..8,z6..8`：`by+5..by+7` 砖环（8/层，中心 `(7,7)` 空）；`by+8` 全 3×3 雕纹黑石（9）；`by+9` 顶饰 `(7,7)` 金块。
  7. 其余位置上方保持下界洞穴空气；不填 `by+10+`。
- **精确方块计数**：黑石砖 **374**（平台环 48 + 屋顶 169 + 外墙 117 + 垛口 16 + 塔环 24）、磨制黑石 **117**、金块 **5**（4 室内 + 1 顶饰）、镀金黑石 **8**（4 角饰 + 4 基座）、雕纹黑石 **28**（墙/门楣 15 + 垛口角 4 + 塔顶 9）、菌光体 **8**；合计 540（黑石地基数量随地形变化，不计入）。
- **兼容性**：`(5,5)` 原本就在探针 `n_chunks` 中（显式列表），无需新增/改列表；要塞桥在 `cz=0` 不受影响；`(5,5)` 若原有巨型菌被足迹覆盖（先清后放），其它区块的菌/根/菌光体计数仍满足 `dimensions.nether_huge_fungi`；`n_other=0` 通过把 5 个新方块名加入计数表保持；顶层检查仅对 `(5,5)` 足迹放行 `{polished_blackstone_bricks, chiseled_polished_blackstone, shroomlight, gold_block}`。

## 2. 探针（`tools/server-bench/worldgen_probe.py`，+2 项）

- 常量：`BASTION_CHUNK=(5,5)`、`BASTION_TOPS`（4 种顶块）。
- 下界顶层循环：当 `(cx,cz)==(5,5)` 且 `1≤lx≤13, 1≤lz≤13` 时 `allowed |= BASTION_TOPS`（仅该足迹；其它列/区块不变）。
- `ncnt` 已知方块清单追加：`polished_blackstone, polished_blackstone_bricks, chiseled_polished_blackstone, gilded_blackstone, gold_block`（`dimensions.nether_terrain_and_bedrock` 的 `other=0` 保持）。
- **`features.bastions` / `features.bastion_layout`**：
  - 扫描 `(5,5)` 足迹 `x1..13,z1..13,y20..95` 的 6 类方块 → `b_actual`；无金块 → 失败；`by = min(gold_y) - 1`；要求 `24≤by≤80`。
  - 用与生成完全相同的规则构建 `b_exp`（平台/墙/门/窗/室内/屋顶/垛口/塔/顶饰），**逐格逐 y 精确比对**（`b_actual == b_exp`；多/少均报错）。
  - 精确计数：gold 5、gilded 8、chiseled 28、shroomlight 8、bricks 374、polished 117。
  - 实测：`features.bastions PASS {'bastion': [5, 5, 38], 'blocks': 540, 'gold_blocks': 5, 'bad': []}`；`features.bastion_layout PASS {'chunk': [5, 5], 'base_y': 38, 'footprint': [13, 13], 'gold_blocks': 5, 'gilded': 8, 'chiseled': 28, 'shroomlight': 8, 'bricks': 374, 'polished': 117, 'gate': [[6, 7, 8], 13], 'tower': [[6, 8], [6, 8]], 'bad': []}`。
- worldgen：**no-bot 106/106（104+2）、full 114/114（112+2）PASS**；下界 5 群系/巨型菌/要塞桥/熔岩海/矿/`n_other=0`/要塞桥 `/forceload` 等既有断言全部保持。

## 3. 命令占位显式自测（`CommandExecutionSelfTest.java`）

- 第 116 轮静态盘点：`BuiltinPermissions` 86 个已知名；`BuiltinCommandRegistry` 83 执行器 / 89 命令名（含别名）；`known - implemented = []`。
- 本轮在 `CommandExecutionSelfTest` 的“86 名可调度”断言后新增：
  ```java
  int realExecutors = 0;
  for (String name : BuiltinCommands.knownNames(server)) {
      Command command = map.getCommand(name);
      if (command instanceof BuiltinCommandAdapter adapter
              && !(adapter.builtin() instanceof UnimplementedCommand)) realExecutors++;
  }
  check("registry.86 names all real executors (none Unimplemented)",
        realExecutors == EXPECTED_KNOWN_NAMES, "real=" + realExecutors);
  ```
- 自测总数 **504 → 505**（`rel-command-selftest`）；旧“48 占位”口径至此有机器断言收尾：86/86 全部真实执行器，0 `UnimplementedCommand`。
- 边界：该断言证明**注册/执行器覆盖**（不是 Unknown、不是占位报错），不证明每个命令的每个子语法/参数/副作用都完整（如若干命令的子命令边界、NBT 全量、实体/容器特殊语义等），需以 `rel-command` 485 项与各专项探针为准。

## 4. 边界（诚实）

1. **静态堡垒前哨，非堡垒玩法**：无猪灵/猪灵蛮兵/疣猪兽/炽足兽/烈焰人；无战利品箱/金块战利品房/岩浆块/熔岩；无跨区块塔桥/堡垒城墙延长；无“宝藏室/疣猪兽棚/居住区”等 vanilla 变体；`gilded_blackstone` 仅装饰（不建模挖掘掉落/猪灵吸引）；无方块实体/刷怪。
2. **选址固定**：`(5,5)` 单站点、非哈希分布、不跨区块；`by` 随地形（本种子 38，范围 23..71 内合法）；巨型菌在足迹内被清/覆盖；不与要塞桥重叠（桥在 `cz=0`）。
3. **探针覆盖**：下界 store 级真实方块读取 + 逐格期望地图 + 精确计数 + 顶层允许集 + `n_other=0`；bot 协议层不直接解码下界（`n_chunks` 只做 store 校验）；未做混沌/重载/重生成一致性以外的跨维度联动（`dimensions.nether_deterministic` 仍只测 `(0,0)`，未测 `(5,5)` 重生成——确定性由固定公式保证，下轮可补）。
4. **旧边界不变**：13 群系；其余缺失结构（海底神殿/海底废墟/埋藏宝藏/雪屋地下室/试炼密室玩法等）；红石缺口见 round 116 审计 §4；`CommandBridge` >7s、transfer 槽窗口、managed placement r148 类失败、round 95 清理；`FabricApiClassLoader.java` 未暂存。

## 5. 回归与重型 `--all`

- **worldgen**：no-bot **106/106**、full **114/114** PASS（`r162-evidence/`）。
- **runner r162（低负载）**：见 §5.2；**heavy `--all`（独立运行）**：见 §5.1。

### 5.1 重型 `--all`（round 117）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`21:38:02–22:06:43`，exit 0；独立运行、无并发；归档 `r162-evidence/join-r162-final.log`）。

- **13/13 首跑全绿（`failed=[]`）**：
  - 10 个命令/世界内容模组：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、prefab、friends-and-foes、decocraft、big-globe、fish-of-thieves → `root init; at least one world command succeeded`；
  - streams-reflowing、roadweaver → `MOD WIRE DATA ONLY`（wire_only）；
  - roguelikedungeons → `MOD WORLD CONTENT VERIFIED (saved-world region diff)`、**diff 25,004、y −60..116、changed 12、36/36**（106.6s，单次地牢）。
- 连续第二轮（r161/r162）独立运行 13/13 首跑全绿；本轮新增的堡垒遗迹仅下界（`(5,5)`），主世界 heavy 不受影响；`rel-command-selftest` 505 与红石 155 断言均保持通过。
- 结论：本轮无回归；heavy 独立运行稳定 ~28–30 分钟；runner 低负载 ~14 分钟（24 项）。

### 5.2 runner r162（低负载）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r162 --log build/tmp/lead17/rel-r162`（`21:24:05–21:37:52`，exit 0，**24/24 PASS，0 FAIL / 0 SKIP**）：

- **A 13**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石合计 155）。
- **B 9**：**rel-command-selftest 505/505 PASS**（含新增 `selftest 04 PASS registry.86 names all real executors (none Unimplemented)`；旧 504 项不变）、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **114/114**（`features.bastions` `(5,5,38)` 540 块 / 金块 5 / bad=[]；`features.bastion_layout` 13×13/雕纹 28/菌光体 8/黑石砖 374/磨制黑石 117；下界 5 群系/巨型菌/要塞桥/熔岩海/矿全过；既有 `end_ship`、`mansion` 等全过）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 679）。
- 证据：`build/tmp/lead17/r162-evidence/`（`runrel-full-r162.log`、`rel-r162/*.log`、`rel-r162-results/`、`worldgen-r162/`、`rel-r162/rel-rel-command-selftest.log` 中 505 行）。

## 6. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `53fe25e` B4-96）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`native/src/world/worldgen.cpp`（下界堡垒遗迹 palette+生成）、`tools/server-bench/worldgen_probe.py`（+2 项断言/顶层允许/计数）、`java/rt/src/com/mcchajian/rt/command/CommandExecutionSelfTest.java`（86 全真实执行器断言）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 世界生成继续补缺（trail ruins / ocean monument / ocean ruins / buried treasure / nether fossil 等）；② 红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；③ `nether_deterministic` 覆盖 `(5,5)` 与重生成一致性；④ `CommandBridge` >7s、transfer 槽窗口、managed placement r148、round 95 清理；⑤ 接近 round 128 时做统一差距/阻塞清单审计。
