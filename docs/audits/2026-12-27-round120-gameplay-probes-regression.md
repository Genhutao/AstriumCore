# 第 168 轮（round 120）：玩法探针入库（世界模拟/流体/世界出生点/铁砧/附魔台/切石机/锻造）——7 项既有探针复验，runner 24→31 项

- 日期：2026-12-27 23:45–2026-12-28 00:50 +08:00
- 目标：objective 第 1 项（流体、物理/重力/随机刻/火；容器扩展：附魔台/铁砧/切石机/锻造等）与第 3 项（每项以实测为准、回归既有探针/自测）。历史轮次已实现这些子系统并留有专项探针（`worldsim_probe`、`fluids_round2_probe`、`worldspawn_probe`、`anvil_probe`、`enchanting_probe`、`stonecutter_probe`、`smithing_probe`），但**均未进入统一 `run_rel`**；本轮在当前构建上逐项复验、修复参数约定、正式接入统一回归（仿 round 116 红石入库）。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 120/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 119 基线（`06ebabb`） | **round 120（本轮，B4-100）** |
| --- | --- | --- |
| `worldsim_probe`（native worldplay：流体/重力/随机刻/火/树叶/作物/观察者广播） | 历史探针，不在 `run_rel`；本轮前未在当前构建复验 | **PASS（0 failure）**：火老化/烧尽/蔓延/消耗易燃物、草蔓延、水无限源、沙堆 3 格下落、岩浆水平 2/4/6 与下落 8、树叶距离/断木衰减、作物/树苗失支撑掉落、屋顶下草褪色、观察者广播（13054 调用/2135 写/5 种块）、断源后流体衰减 |
| `fluids_round2_probe`（岩浆-水反应/玄武岩/草褪色） | 历史探针，不在 `run_rel` | **12/12 PASS** |
| `worldspawn_probe`（`/setworldspawn` 重启语义） | 历史探针，不在 `run_rel` | **PASS（exit 0）**：广播、不传送、相对/局部旋转、新加入与重生、save-all 保留无关 NBT、重启后新出生点/旋转/中心区块/回归玩家位置 |
| `anvil_probe`（铁砧 MenuType 8） | 历史探针，不在 `run_rel` | **10/10 PASS**：打开/改名/附魔合并/冲突/XP 花费/取回（host 日志 `cost=1`、`cost=3` 等） |
| `enchanting_probe`（附魔台 MenuType 13） | 历史探针，不在 `run_rel` | **16/16 PASS**：offers（cost/clue/level）、付费选项按钮、青金石/等级扣除、3 次附魔生效 |
| `stonecutter_probe`（切石机） | 历史探针，不在 `run_rel` | **PASS（exit 0）**：Update Recipes 对照 vanilla jar（1.21.11）、选项切换/输入替换重置、shift 输入、关开两轮、2 铜→8 切制台阶、热键交换、1 石→1 石砖/1 铜→4 切制铜；PLAY 774 host exit 0 |
| `smithing_probe`（锻造台） | 历史探针，不在 `run_rel` | **PASS（exit 0）**：12 个 vanilla 变换、13 次取货、生存重启重连、playerdata 槽位/数量/名称/伤害；host0/host1 exit 0 |
| 统一回归 `run_rel` | 24 项（A 13 + B 9 + C 2） | **31 项**（A **20** = 原 13 + 7；B 9；C 2）；**r168 31/31 PASS**（`23:47:38–00:04:04`）；heavy 首跑 12/13 + `fish-of-thieves` 第 3 次尝试 PASS（前两次为 restart host2 退出/烟熏炉点击瞬态；见 §3.1） |

**诚实结论**：上述 7 套探针在当前构建上全部实测通过，并已纳入统一回归——覆盖 objective 的「流体/重力/随机刻/火」与「附魔台/铁砧/切石机/锻造」容器扩展、以及 `/setworldspawn`；但它们只覆盖各自专项场景（非全量 vanilla 规则），且 `stonecutter`/`smithing` 依赖外部 vanilla server jar、`worldspawn` 依赖本地 fixture region（缺失时 SKIP）；红石事件/部分 analog 源、海底废墟/埋藏宝藏/雪屋地下室等缺口不变（见 §4）。

## 1. 各探针实测（当前构建，`build/native/msvc-x64-rel`）

环境：`bridge=build/native/msvc-x64-rel/mcchajian_bridge.dll`、`host=build/native/msvc-x64-rel/mcchajian_host.exe`、`fixture=J:/MC-chajian/fixtures/world-20261209`、`vanilla jar=J:/MC-chajian/build/tmp/server-1.21.11.jar`。

| 探针 | 调用要点 | 结果 |
| --- | --- | --- |
| `worldsim_probe.py` | 位置参数 `[bridge.dll] [region_dir]`（注意不是 `--dll`） | **PASS** `[worldsim-probe] RESULT PASS: 0 failure(s)`；`worldplay init rc=0` |
| `fluids_round2_probe.py` | `--dll <bridge>`（fixture 内置默认） | **12/12 PASS** |
| `worldspawn_probe.py` | `--host <host>`（使用仓库 `fixtures/world-20261209`；本地存在 region，未入库） | **PASS**（exit 0） |
| `anvil_probe.py` | `--host <host> --region <fixture>/region --out build/anvil-* --seconds 22` | **10/10 PASS** |
| `enchanting_probe.py` | `--host <host> --region <fixture>/region --out build/enchanting-* --seconds 14` | **16/16 PASS** |
| `stonecutter_probe.py` | `--host <host> --jar <vanilla jar> --seconds 15`（`--classes` 默认 `java/rt/build/classes;java/demo/build/classes`） | **PASS**（exit 0） |
| `smithing_probe.py` | `--host <host> --jar <vanilla jar> --seconds 20` | **PASS**（exit 0） |

- `worldsim_probe` 实测断言（摘录）：`fire.ages_and_burns_out`、`fire.spreads_to_flammable`、`fire.consumes_flammable`、`grass.spreads_to_dirt`、`grass.fades_under_roof`、`water.infinite_source`、`fluid.decay_after_source_removed`、`gravity.stack3_lands`、`lava.horizontal_slow_2_4_6`、`lava.falling_level8`、`leaves.distance_from_log`、`leaves.decay_after_log_removed`、`crop.pops_without_farmland`、`sapling.pops_without_soil`、`observer.writes_broadcast`（13054 调用 / 2135 写 / 5 种块）、`worldplay init`/`post-shutdown tick`（无崩溃）。
- `fluids_round2_probe` 断言（摘录）：`no_reaction.separated_by_wall`、`obsidian.water_falls_onto_lava_source`、`grass.fades_under_roof`、`grass.open_sky_stays_grass` 等 12 项。
- `stonecutter_probe`：先按 vanilla 1.21.11 jar 解析/对照 `Update Recipes`，再在临时世界用真实协议交互验证（输入替换重置、shift 输入、关开两轮、2 铜→8 切制台阶、热键交换、1 石→1 石砖、1 铜→4 切制铜；PLAY 774 host exit 0）。
- `smithing_probe`：对照 vanilla 12 个锻造升级变换（含模板/材料/结果计数），生存模式 13 次取货 + 重启重连后 playerdata 槽位/数量/名称/伤害一致，host0/host1 exit 0。
- `anvil_probe` / `enchanting_probe`：真实协议 `Open Window`（MenuType 8 / 13）+ 槽位映射 + 点击/按钮 + 回执/背包/等级校验；`anvil` 10/10（含 cost=1 仅改名、cost=3 合并）、`enchanting` 16/16（offers、付费按钮、青金石 6→5、3 次生效）。

## 2. 入库改动（`tools/server-bench/run_rel.sh`，A 13→20，总 24→31）

- 新增变量：`VANILLA_JAR="${MCCHAJIAN_VANILLA_JAR:-J:/MC-chajian/build/tmp/server-1.21.11.jar}"`、`FIXTURES_WORLD="$ROOT/fixtures/world-20261209"`。
- A 段 `rel-redstone` 之后新增 7 项（各自条件缺失时 SKIP 并注明）：
  1. `cprobe-worldsim`：`worldsim_probe.py "$BRIDGE_ABS" "$WORLD/region"`（180s）；
  2. `cprobe-fluids2`：`fluids_round2_probe.py --dll "$BRIDGE_ABS"`（180s）；
  3. `rel-worldspawn`：`worldspawn_probe.py --host "$HOST_ABS"`（需 `$ROOT/fixtures/world-20261209/region`；180s）；
  4. `rel-anvil`：`anvil_probe.py --host ... --region "$WORLD/region" --out "$OUT/anvil" --seconds 22`（240s）；
  5. `rel-enchanting`：`enchanting_probe.py --host ... --region "$WORLD/region" --out "$OUT/enchanting" --seconds 14`（240s）；
  6. `rel-stonecutter`：`stonecutter_probe.py --host ... --jar "$VANILLA_JAR" --seconds 15`（240s；jar 缺失 SKIP）；
  7. `rel-smithing`：`smithing_probe.py --host ... --jar "$VANILLA_JAR" --seconds 20`（240s；jar 缺失 SKIP）。
- 运行器文档更新：A 20 项 + B 9 项 + worldgen 118 + screen 19 = 31 项；新增 7 项实测总耗时约 2 分钟（`worldspawn`≈8s、`anvil`≈15s、`enchanting`≈8s、`stonecutter`≈25s、`smithing`≈50s、`worldsim`≈3s、`fluids2`≈1s）。
- 未改探针本体；未改 native/Java 玩法代码（本轮为复验+回归入库）。

## 3. 回归与重型 `--all`

- **runner r168（低负载，31 项）**：见 §3.2；**heavy `--all`（独立运行）**：见 §3.1。

### 3.1 重型 `--all`（round 120）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`00:04:06–00:35:04`，exit 0；独立运行、无并发；归档 `r168-evidence/join-r168-final.log`、fish 三次尝试的 result/host 日志）。

- **首跑 12/13 清洁（`failed=[]`）**：cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、streams-reflowing（wire_only）、prefab、friends-and-foes、decocraft、roadweaver（wire_only）、roguelikedungeons（`MOD WORLD CONTENT VERIFIED`、**diff 25,007、y −60..116、36/36、107.3s**）、big-globe。
- **`fish-of-thieves` 本轮不稳定（3 次尝试，第 3 次 PASS）**：
  1. 首跑（307.9s）：`failed=['server.fillbiome_persist','server.data_persist','server.recipe_persist','server.place_persist','server.entity_persist','server.modblock_persistence']`；`restart_persist.joined=false、exit_code=1`：重启阶段 `host2.log` 在 `[registry-sync] done` 后无 summary/G1-OK 即退出（有限速宿主启动异常；首跑自身内容检查均通过）。`second_save_clean=true、second_region_ok=false`。
  2. 第 1 次单 slug 重试（376.7s）：restart 恢复（`joined=true、exit_code=0`），仅 `server.mod_recipes` FAIL：`smelt.after_feed={'1':[896,2]}`（煤入槽 1，鱼未留在槽 0）、`smoker_fed_input_fuel=false`——烟熏炉槽位点击/状态同步瞬态（与 r166 同项）。
  3. 第 2 次单 slug 重试（`retry2`，226.8s）：**PASS、`failed=[]`**（restart joined=true exit 0；全部持久化与烟熏炉检查通过）。
- 结论：heavy 合计 **13/13 通过**（12 首跑 + fish 第 3 次尝试）；其它 12 个 slug 连续多轮稳定。`fish-of-thieves`（49 模组、fish 内容最重）在重启阶段的有限速 host2 启动（registry-sync 后 exit 1，无报错）与烟熏炉点击同步上呈偶发（r166 1 次重试、r168 3 次尝试）；属探针/限速宿主稳定性问题而非本轮回归（本轮仅改 `run_rel` 与审计，未动运行时/模组）。建议后续：重试循环覆盖 restart 阶段与 `mod_recipes` 槽位（或在 fish 上放宽 restart 启动等待/内存限制），并调查 host2 秒退是否与 JobMemoryLimit 相关。

### 3.2 runner r168（低负载，31 项）

命令：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r168 --log build/tmp/lead17/rel-r168`（`23:47:38–00:04:04`，exit 0，**31/31 PASS，0 FAIL / 0 SKIP**）：

- **A 20**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9、cprobe-redstone-r2 50、cprobe-redstone-r3 48、cprobe-redstone-animoff 31、rel-redstone 26（红石 155）、**cprobe-worldsim PASS（0 failure）**、**cprobe-fluids2 12/12**、**rel-worldspawn PASS**、**rel-anvil 10/10**、**rel-enchanting 16/16**、**rel-stonecutter PASS**、**rel-smithing PASS**。
- **B 9**：rel-command-selftest **505/505**、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **118/118**（含 `ocean_monuments (-17,-27,54)`、`trail_ruins (22,8,74)`、`bastions (5,5,38)`、`mansions`、`end_ship` 等）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 675）。
- 新增 7 项顺序与耗时（runner 日志时间戳）：`cprobe-worldsim`+`cprobe-fluids2`（23:52:38，秒级）→ `rel-worldspawn` 23:52:39–23:52:46（~7s）→ `rel-anvil` 23:52:46–23:53:21（~35s）→ `rel-enchanting` 23:53:21–23:53:37（~16s）→ `rel-stonecutter` 23:53:37–23:53:53（~16s）→ `rel-smithing` 23:53:53–23:54:23（~30s）；A 段整体仍 < 8 分钟。
- 证据：`build/tmp/lead17/r168-evidence/`（`runrel-full-r168.log`、`rel-r168/*.log`、`rel-r168-results/`、各独立日志）。

## 4. 边界（诚实）

1. **探针范围**：7 套探针覆盖各自专项场景，不等于全量 vanilla 语义——如 `worldsim` 只跑固定场景（火/草/水/岩浆/沙/叶/作物/树苗/观察者）；`anvil` 覆盖改名/合并/冲突/cost；`enchanting` 覆盖表 offers/按钮/扣级；`stonecutter` 以 jar 对照配方 + 若干交互场景；`smithing` 12 个升级变换；`worldspawn` 重启/广播/旋转。其它子行为（如铁砧材料修复耐久、附魔台书架加成、全部切石机配方逐一交互、锻造模板消耗细节等）未逐项实测，按既有专项审计为准。
2. **外部依赖**：`stonecutter`/`smithing` 依赖 `J:/MC-chajian/build/tmp/server-1.21.11.jar`（`MCCHAJIAN_VANILLA_JAR` 可覆盖；缺失 → 项 SKIP）；`worldspawn` 依赖本地 `fixtures/world-20261209/region`（仓库仅跟踪 README/baseline/level.dat/data 5 个文件，region 4 个 `.mca` 未入库 → 干净检出缺失时 SKIP）；其余依赖 `J:/MC-chajian/fixtures/world-20261209` 与 `_testserver/libraries`（既有约定）。
3. **未修**：`heavy_join_probe` 的 `fish-of-thieves`/`friends-and-foes` `mod_recipes` 烟熏炉点击同步偶发（round 119 已记录；本轮未改 `mr_click`）；`CommandBridge` >7s 长命令、transfer 槽窗口、managed placement r148、round 95 清理。
4. **旧边界不变**：13 群系；缺失结构（海底废墟/埋藏宝藏/雪屋地下室/试炼密室玩法等）；红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；命令仅覆盖注册/执行器与既有 485 项（子语法/副作用未全量）。
5. `FabricApiClassLoader.java` 未暂存。

## 5. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `06ebabb` B4-99）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`tools/server-bench/run_rel.sh`（A +7 项、31 项总览、变量/文档）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① 世界生成继续补缺（海底废墟/埋藏宝藏/雪屋地下室）或 `dimensions.*_deterministic` 扩到 `(5,5)` 堡垒/`(22,8)` 古迹/`(-17,-27)` 神殿；② 红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；③ `fish/friends` `mod_recipes` 点击同步加固；④ 接近 round 128 时统一差距/阻塞清单审计（各子系统已实现/缺口/阻塞证据）。
