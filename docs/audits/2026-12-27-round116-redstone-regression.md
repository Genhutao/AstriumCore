# 第 161 轮（round 116）：红石 round1/2/3 全量复验并正式入库（155 断言；run_rel 24/24）

- 日期：2026-12-27 20:08–21:25 +08:00
- 目标：继续 objective 第 1 项（红石剩余项/主玩法验证）与第 3 项（每项以协议/无客户端实测为准、回归既有探针）。本轮不改玩法代码，而是把**历史上已实现但未进入统一回归**的红石 round1/2/3 能力做当前构建全量复验、修复可复现性、正式纳入 `run_rel`，并给出诚实差距清单。
- 分支/提交：`protocol-393-play-verifier`（只推该分支；`FabricApiClassLoader.java` 为既有未暂存脏文件）。
- 轮次：goal round 116/128（goal 保持 active）。

## 0. 结论（先看）

| 项 | round 115 基线（`bd3508b`） | **round 116（本轮，B4-96）** |
| --- | --- | --- |
| 红石 round2（火把反相/烧毁/恢复、阳光传感器、压力板） | 代码已实现（历史提交），**不在 `run_rel`**；本轮前未在当前构建复验 | **50/50 PASS**（当前 bridge DLL + fixture region） |
| 红石 round3（绊线+钩、moving_piston 动画、陷阱箱 analog） | 代码已实现（`b0db0ca`），**不在 `run_rel`**；本轮前未在当前构建复验 | **48/48 PASS**（带 oracle 陷阱箱 region；piston_anim=on）；无 trapped region 时 44/44；`MCCHAJIAN_PISTON_ANIM=0` 时 31/31 |
| 红石 round1 协议（真实 host + 协议 bot + `/cmdstate`） | 历史探针；本轮运行暴露参数/插件问题 | **26/26 PASS**（`--piston-anim`：中继器/比较器/观察者/活塞/粘性/不可推/支撑掉落/0x08 中间态） |
| 统一回归 `run_rel` | 20 项（A 9 + B 9 + C worldgen/screen） | **24 项**（A **13** = 原 9 + 红石 4；B 9；C 2）；`screen-heavy` 与 heavy 不再并发 |
| 回归 | 低负载 r159b 20/20；heavy 首跑 10/13 + 3 重试 | **r161 24/24 PASS**（`20:34:07–20:49:01`，含红石 155 断言）；**heavy 独立运行 13/13 首跑全绿**（`20:49:07–21:18:23`，无并发负载；见 §5） |

**诚实结论**：红石核心（线/灯/火把/中继器/比较器/观察者/活塞/粘性/粘液/蜂蜜/QC/支撑/压力板/绊线/阳光/陷阱箱 analog/moving_piston 中间态）在当前构建上全部实测通过，并已纳入统一回归；但**红石仍有明确未实现项**（Bukkit 红石/活塞事件、探测铁轨/标靶/避雷针电源、部分 analog 源、比较器缓存持久化、移动方块碰撞/光照/音效、逐 state face-sturdy、破坏/失去支撑无掉落物等），见 §4。

## 1. 红石三套探针复验（当前构建）

环境：`build/native/msvc-x64-rel/mcchajian_bridge.dll`、`build/native/msvc-x64-rel/mcchajian_host.exe`、`J:/MC-chajian/fixtures/world-20261209/region`。

| 探针 | 命令（要点） | 结果 |
| --- | --- | --- |
| `redstone_round2_probe.py`（纯 DLL/ctypes） | `--dll <bridge> --region <fixture>/region` | **50/50 PASS**（`r161-evidence/redstone-r2-r161.log`） |
| `redstone_round3_probe.py`（纯 DLL/ctypes） | `--dll <bridge> --region <fixture>/region --trapped-region build/analog8/trapped/region` | **48/48 PASS** `piston_anim=on`；无 trapped region **44/44**；`MCCHAJIAN_PISTON_ANIM=0` **31/31** |
| `redstone_probe.py`（真实 host + 协议 bot） | `--host <host> --region <fixture>/region --plugins build/cmd-probe/plugins --out build/redstone-net-r161 --seconds 160 --piston-anim` | **26/26 PASS**（`result.json` 26/26） |

覆盖内容（探针断言，非口头）：
- **round2（50）**：红石火把 `lit` 反相 2 tick 延迟、8/60 tick 烧毁、160 tick 恢复；`daylight_detector` 昼夜功率曲线/反相/20 tick 节拍/右键切 inverted；压力板（石/木/轻质/重质，实体在位/离开、信号 15/1..15、线供电、10 tick 释放）；火把失支撑掉落；统计计数（`torch_toggles/burnouts/daylight_writes/plate_writes` 等）。
- **round3（48）**：A 绊线/绊线钩（放置 `attached/sides`、实体上线 → 线/钩 powered → 线 15、10 tick 复核释放、断线 → 钩临时供电 10 tick 后 detach、重放重挂、断钩 detach）；B `moving_piston` 中间态（伸出/收回写 `moving_piston[facing,type]`、+2 tick 落终态 `piston_head`/被推块/底座；粘性收回拉回；`MCCHAJIAN_PISTON_ANIM=0` 立即终态；`piston_anim_moves/finalize` 计数）；C 陷阱箱 analog（`--trapped-region` 的 oracle 世界：9 剑 + 8×64 石 → 比较器 `powered=true`、线 **power=10**，与 Paper oracle 一致）。
- **round1 协议（26）**：真实网络路径 `/setblock` → 邻居通知 → 红石块更新（`0x08`/`0x52`）→ bot 观测；中继器放置/延迟/亮灭/右键切延迟、比较器 compare/subtract/切模式、观察者脉冲、活塞伸出/推块/活塞头/收回/清头、粘性推/拉、不可推方块、拉杆失支撑掉落；`--piston-anim` 断言扩展/收回期间 bot 收到 `moving_piston` 中间态（0x08）与最终态。

运行要点（本轮踩坑，已写入脚本/文档）：
- `redstone_probe.py --region` 必须是 **region 目录**（`.../world-20261209/region`；探针自动从 `region.parent` 取 level.dat）。传 world 目录会把 world 拷成 `world/region`，导致 `/setblock` 报 “That position is not loaded”。
- 需要 `CommandStateProbe.jar`（`/cmdstate` 读 host 内真实状态）与 `DemoPlugin.jar`（插件集）；缺 `CommandStateProbe` 时所有交互检查为 false。
- `--seconds` 为 host 保持秒数；26 项协议步骤约 160s，需 `--seconds ≥ 160`（runner 用 220 留余量）。
- `redstone_round3_probe.py --trapped-region` 同样要传 **region 目录**（`build/analog8/trapped/region`）；传 world 目录会加载 0 区块 → `apply_silent failed at (3,-59,50)`。

## 2. 入库改动（可复现）

1. **`tools/server-bench/run_rel.sh`**：
   - A 段新增 4 项（位于 managed-early 之后）：
     - `cprobe-redstone-r2`：`redstone_round2_probe.py --dll "$BRIDGE_ABS" --region "$WORLD/region"`；
     - `cprobe-redstone-r3`：`redstone_round3_probe.py ...`；若 `build/analog8/trapped/region` 存在则追加 `--trapped-region "$ROOT_WIN/build/analog8/trapped/region"`（48 项），否则 44 项；
     - `cprobe-redstone-animoff`：`env MCCHAJIAN_PISTON_ANIM=0 redstone_round3_probe.py ...`（31 项）；
     - `rel-redstone`：`redstone_probe.py --host "$HOST_ABS" --region "$WORLD/region" --plugins "$ROOT_WIN/build/cmd-probe/plugins" --out "$OUT/redstone" --seconds 220 --piston-anim`（26 项；420s 超时）。
   - 开场自动 `bash tools/server-bench/ensure_cmdstate_plugin.sh`（失败不致命，`rel-redstone` 缺 jar 时 SKIP）。
   - 文档更新：A 13 项 + B 9 项 + worldgen 112 + screen 19 = 24。
2. **新增 `tools/server-bench/ensure_cmdstate_plugin.sh`**：`build/cmd-probe/plugins/CommandStateProbe.jar` 缺失或源码更新时，用当前 JDK 从 `tools/server-bench/command-probe/CommandStateProbe.java` + `plugin.yml` 重建；编译 classpath = `java/rt/build/classes` + `java/demo/build/classes` + `tools/codegen/deps-cp.txt`（paper-api 等）+ `J:/MC-chajian/_testserver/libraries/net/kyori` 下 Adventure jar；`-proc:none`；Java 路径检测与 run_rel 一致（`MCCHAJIAN_JAVA`/`PATH`/`F:/JDK21/jdk-21.0.3+9`）。
   - 实测：移走旧 jar 后运行 → `[ensure-cmdstate] built .../CommandStateProbe.jar`（4846 字节，含 `plugin.yml`+`probe/CommandStateProbe.class`）；runner 内插件 `loaded=2 enabled=2 failed=0`、`/cmdstate` 正常应答。
   - 意义：此前 `rel-redstone`/`command_probe` 依赖 `build/cmd-probe/plugins` 历史产物（未入库）；现在可从源码复现（仍依赖外部 `_testserver/libraries` 与 fixture，缺失时项 SKIP）。
3. 未改 native/Java 玩法代码（本轮为验证+回归入库）。
4. `build/analog8/trapped/region` 为本地 Paper oracle 生成的陷阱箱世界（未入库）；缺失时 `cprobe-redstone-r3` 自动回退 44 项并在日志中体现。

## 3. 统一回归（r161，低负载）

`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-r161 --log build/tmp/lead17/rel-r161`（`20:34:07–20:49:01`，exit 0，**24/24 PASS，0 FAIL / 0 SKIP**）：

- **A 13**：cprobe-item-tags 41、cprobe-block-tags 44、cprobe-block-items 58、selftest-item-tags 33、selftest-block-tags 29、selftest-block-items 116、selftest-mixin 157、end-portal 17、managed-early 9、**cprobe-redstone-r2 50**、**cprobe-redstone-r3 48**（trapped oracle region 命中）、**cprobe-redstone-animoff 31**、**rel-redstone 26**（共 155 条红石断言）。
- **B 9**：rel-command-selftest 504、rel-crafting 15、rel-container 66、rel-command 485、rel-func-op 45、rel-func-nonop 36、rel-harvest 44、rel-mob 14、rel-dimension 14。
- **C 2**：worldgen **112/112**（含 round 115 林地府邸 `(-4,-40,72)`、末地船等）；screen-heavy **19/19 root、95/95 initialized、469 targets、failed=0**（RSS 673）。
- 证据：`build/tmp/lead17/r161-evidence/`（`runrel-full-r161.log`、`rel-r161/*.log`、`rel-r161-results/`、红石独立日志、`redstone-net-standalone/`）。

## 4. 红石当前能力 vs 差距清单（诚实）

### 4.1 已实现并本轮实测
- 红石线：15 级衰减、连接形状（含上坡/拐角/支撑）、支撑掉落、右键切换。
- 红石灯（亮立即/灭 4 tick 复核）、铜灯（4 氧化级别 + 涂蜡；仅上升沿翻转、断电保持亮灭；不传导强信号；无翻转音效/自然氧化）。
- 拉杆/按钮（石 20/木 30 tick、失支撑掉落）、红石火把/墙火把（信号源、失支撑掉落、**lit 反相 2 tick + 8/60 tick 烧毁 + 160 tick 恢复**）、**阳光传感器**（昼夜曲线/反相/20 tick/右键切）、**压力板**（石/木/轻质/重质，数据驱动 `*_pressure_plate`，实体在线信号）、**绊线/绊线钩**（attach/sides/powered/10 tick 复核/断线临时供电/重挂/断钩）。
- 中继器（delay 1..4、locked、定向、短脉冲展宽、右键循环）、比较器（compare/subtract、侧输入、容器/状态读数、隔导体、2 tick 缓存、右键切模式；**陷阱箱 analog 与 Paper oracle 一致 power=10**）。
- 观察者（2 tick 脉冲）、活塞/粘性活塞（推 12、不可推表、DESTROY、粘液/蜂蜜、收回/粘性拉回、QC、强信号；**moving_piston 2 tick 动画**：`MCCHAJIAN_PISTON_ANIM` 默认开，爆/收回中间态 + 终态；可关）。
- 支撑/交互：失支撑掉落、右键交互（拉杆/按钮/中继器/比较器/阳光传感器）。

### 4.2 未实现/降级（真实缺口，未以“已实现”冒充）
1. **Bukkit/插件事件**：`BlockRedstoneEvent`、`BlockPistonExtendEvent`/`BlockPistonRetractEvent`、红石元件右键的 `PlayerInteractEvent`（当前 `PlayerInteractEvent` 仅由真实破块/放块派生）未派发；无活塞/火把烧毁/铜灯翻转音效与粒子。
2. **其它电源未实现（返回 0）**：`detector_rail`（矿车）、`target`（弹射物命中）、`lightning_rod`（雷击）；`trapped_chest` 仅比较器 analog，无直接/强信号语义；陷阱箱“查看人数”特殊 analog 未建模（按容器丰度读，oracle 场景一致）。
3. **比较器 analog 未接源**：唱片机（jukebox）、物品展示框、讲台、雕纹书架、幽匿感测体、信标、装饰陶罐、合成器、命令方块、双箱合并读数、末影箱等；已接：常规容器、炼药锅各形态、堆肥桶、蛋糕/蜡烛蛋糕、重生锚、蜂巢/蜂箱、末地传送门框、铜灯、铜傀儡雕像、陷阱箱（oracle 验证）。
4. **比较器输出缓存无 BlockEntity 持久化**：缓存表仅进程内；跨重启/重载按输入重算；不保持“输出锁存”类状态。
5. **moving_piston 仅为方块状态动画**：移动中方块不参与碰撞/光照/实体推动；无移动方块实体；被 DESTROY 方块无掉落实体；失支撑/活塞破坏均无物品掉落；活塞不移动方块实体（原版多数 BE 本就不可推）。
6. **face-sturdy 按默认 state 采样**：slab/stairs/trapdoor 等状态变化时支撑面差异未逐 state 建模（完整方块/hopper/trapdoor 默认态已精确）；粘液/蜂蜜分支为简化实现（未逐实体/逐块全语义）。
7. **未做**：铜灯自然氧化、红石火把/拉杆等掉落物实体、活塞音效/事件、`/tick` 相关调试等。

## 5. 重型 `--all`（独立运行，无并发）

命令：`timeout 3600 python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（`20:49:07–21:18:23`，exit 0；**不并发 runner/其它重负载**；归档 `r161-evidence/join-r161-final.log` 与各 slug `result.json`）。

- **13/13 首跑全绿（`failed=[]`）**：
  - cc-tweaked、artifacts、farmers-delight-refabricated、magic-vibe-decorations、the-graveyard-fabric、prefab、friends-and-foes、decocraft、big-globe、fish-of-thieves：`root init; at least one world command succeeded`；
  - streams-reflowing、roadweaver：`MOD WIRE DATA ONLY`（wire_only，符合模组数据面性质）；
  - roguelikedungeons：`MOD WORLD CONTENT VERIFIED (saved-world region diff)`、**diff 25,006、y −60..116、changed_chunks 12、36/36**（单次地牢生成）。
- **与 r159 并发运行对比（同二进制/同探针，仅去掉并发负载）**：
  - r159（与 runner 并发，尤其 screen-heavy 限速宿主卡 300s）：首跑 10/13，`the-graveyard-fabric` 558s（4 项日志/命令失败）、`decocraft` 528s（`mod_summary_printed`）、`friends-and-foes` 206s（`mod_recipes`）；3 项低负载单 slug 重试全过。
  - r161（独立运行）：13/13 首跑全绿；`the-graveyard-fabric` 164s、`decocraft` 正常、`friends-and-foes` 正常。→ 证实 r159 的 3 项失败是**并发资源竞争**造成的慢启动/命令超时/早读日志瞬态，而非模组/运行时功能回归；r159 新增的 `mod_summary` 延迟补判在独立运行下无需触发。
- 结论：heavy 13/13（r161 独立首跑）+ 红石 155 断言 + r161 runner 24/24 + worldgen 112/112，本轮无玩法/运行时回归；后续保持“heavy 单独跑、runner 低负载跑”的调度即可避免 r159 类负载瞬态（`friends-and-foes` 的 `mod_recipes` 超时仍无专门加固，低负载下稳定）。

## 6. 附：原版命令占位盘点（为 round 117 入口；只读静态核对）

旧目标中“剩余原版命令（48 个占位）”已明显过时。本轮顺手做只读盘点（证据 `r161-evidence/cmdinv/out.txt`：`BuiltinCommandRegistry.implemented()` 逐项 `name()`/`aliases()`）：

- `BuiltinPermissions` 权限表命令名 **86 个**（vanilla 74 + Bukkit 专属 8：help/list/me/msg/tell/teammsg/tm/trigger + 插件侧 4：plugins/timings/tps/version）。
- `BuiltinCommandRegistry` 已实现执行器 **83 个**、命令名/别名 **89 个**（含 `?`、`w`、`who`、`tell`、`tm`、`xp` 等别名/重复项）。
- 差集：`known - implemented = []`（**86/86 已知名均有真实执行器**）；多余 3 个为别名 `?`/`w`/`who`。
- `UnimplementedCommand` 仍保留为“权限表新增但未实现命令名”的防御性兜底（`missingReason` 明确报缺数据源，不伪造执行）。
- 注意：以上只证明**注册/索引覆盖**，不等于每个命令的每个子语法/副作用都已实测（`rel-command` 485 项 + `rel-command-selftest` 504 项覆盖主要路径）；下一轮应做**运行时逐个已知名派发**（安全参数）验证不落 `UnimplementedCommand`/Unknown，并盘点剩余子语法缺口。

## 7. 提交与下一步

- 提交到 `protocol-393-play-verifier`（父提交 `bd3508b` B4-95）并推送 `origin HEAD:refs/heads/protocol-393-play-verifier`。
- 入库：`tools/server-bench/run_rel.sh`（4 项红石回归 + 自动插件构建）、`tools/server-bench/ensure_cmdstate_plugin.sh`（新增）、本审计。
- 不暂存既有脏文件 `java/rt/src/com/mcchajian/rt/mod/FabricApiClassLoader.java`。
- 下一轮优先项：① **命令运行时覆盖探针**（86 已知名逐个派发、确认无 Unimplemented/Unknown；子语法缺口清单——见 §6）；② 世界生成继续补缺（trail ruins / bastion remnant / ocean ruins / buried treasure / nether fossil 等）；③ 红石缺口（探测铁轨/标靶/避雷针/唱片机等 analog、BlockRedstoneEvent/活塞事件、移动方块碰撞/光照）；④ `CommandBridge` >7s 长命令、transfer 槽窗口、managed placement r148 类失败、round 95 清理。
