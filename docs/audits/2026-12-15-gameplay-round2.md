# 2026-12-15 第二轮：主要玩法补齐 + 重型模组初始化推进（总览）

承接 `2026-12-15-functional-audit.md`（基线 `79d4a79` 之后的 check62）。用户要求：
1) 把未补齐的主要玩法内容全面补齐；2) 重型模组兼容升级加强直到完全可玩。
本轮在**不伪造成功、不把占位当真实语义**的前提下推进，并把所有可实测项跑通、留证据。

> 结论先行：**原版生存玩法已从"核心联机 + 容器/合成/熔炉 + 红石元件"扩展到"生物/自然刷怪/AI/近战/掉落/`/summon`、
> 水/重力/作物/树苗/树叶/火/草蔓延、红石火把反相/烧毁/阳光传感器/压力板、+10 个命令"**；
> 但**不是完整原版**：地形生成/流体（岩浆）/维度/更多容器/部分红石与命令仍缺（§4）。
> **重型模组仍是 19/19 加载、strict 0/19 初始化**：本轮把 Fabric API 模块初始化和根因推进了一层，
> 但离"可玩"仍有明确阻断（10/19 缺构造器、5/19 静态 null，见 `2026-12-15-heavy-init-round2.md`）。

## 1. 本轮新增/修复

| 领域 | 交付 | 文档 |
| --- | --- | --- |
| 生物子系统 | `mobs.h/.cpp` + 157 类型表 + 网络同步 + `/summon` JNI + 武器伤害 + 掉落 + 自然刷怪/AI/战斗 | `2026-12-15-mobs.md` |
| 世界模拟 | `worldplay.h/.cpp`：水流动/衰减、重力方块（沙/砾石/混凝土粉末）、作物生长、橡树苗长树、树叶腐烂、火蔓延/烧尽、草蔓延；随机刻采样 + 方块刻 | `2026-12-15-worldsim.md` |
| 红石第二轮 | 火把 lit 反相（立地/墙）2 tick + 烧毁（60 tick 内 8 次→熄灭 160 tick 恢复）、阳光传感器（20 tick 节拍/inverted）、16 种压力板（石/木/轻/重，玩家踩踏）、线/灯/中继/比较器联动 | `2026-12-15-redstone-round2.md` |
| 命令第二轮 | 38→48 真实执行器：`/title`、`/me`、`/teammsg`(`/tm`)、`/tag`、`/defaultgamemode`、`/tps`、`/save-on`、`/save-off`、`/trigger`、`/summon` | `2026-12-15-commands-round2.md` |
| 重型模组 | 12+12 条真实 `java_native` 初始化器 + 影子树/表重建（38,054 / 指纹不变）；strict 根 init 仍 0/19，large init 51→52 | `2026-12-15-heavy-init-round2.md` |
| 基础设施 | `mc_store_visit_chunks` / `mc_store_chunk_section_mask`（世界模拟遍历已装载区块/段）；`NativeBridge.worldSummon/worldLastError`；`NativePlayerData` 独立 JVM 数据源可用性判定修复 | 本文件 §3 |

## 2. 关键实现说明（跨模块）

- **mob 与实体池/战斗/掉落**：mob 复用冻结 48 B 池槽（type=1）+ 战斗侧车；玩家→mob 用 `mc_combat_attack`（含 10 tick
  无敌帧），mob→玩家走同一结算并复用 `EV_ENTITY_DAMAGE` / `PendingCombatHealthSync` / 0x19/0x29/0x66/0x61 / 0x63；
  掉落物由既有 itemdrop 侧车生成与广播（Add Entity type=71）。
- **世界模拟与方块刻**：`worldplay` 通过 `blockupdates` 多规则槽（kind 100..103）写回，写回必经 `iface->set_state`
  → 宿主 observer 广播/光照/红石通知；不会绕过引擎直接写 store。规则槽总数：火把 1 + 红石 3 + worldplay 3 = 7 ≤ 8。
- **红石输入**：`acceptor::tick_world` 每 tick 把 `mc_worldtime_day_time` 与在线玩家脚坐标喂给
  `mc_redstone_set_day_time` / `mc_redstone_set_entities`；`main.cpp` 每 tick 在 `mc_world_updates_tick` 之前
  `mc_redstone_tick_pump`（原有接线不变）。
- **世界模拟 tick**：`main.cpp::host_blockupdates_tick` 在 `mc_redstone_tick_pump` 之后、引擎 tick 之前调用
  `mc_worldplay_tick`（排程 due=t+1，下一 tick 落盘；与探针的 engine→worldplay 顺序等价，实测无差异）。
- **默认路径零回归**：无 mob、无 worldplay 相关方块/玩家时，mob/worldplay 各只做一次空判断；默认 `40 --fast` 输出不变
  （functional/command 探针回归通过）。

## 3. 回归矩阵（2026-12-15，新默认构建宿主 `build/native/msvc-x64-rel/mcchajian_host.exe`）

构建：`build-native.ps1 -Preset msvc-x64-rel` → EXIT 0（`build/native/msvc-x64-rel/`，host 20:52 / dll 20:56，
后随 Java/文档改动无 native 变更；新分发表与 `build/fabric-intermediary/cpp` 一致，38,054 项）。
Java：`build-java-rt.ps1` → `[java-build] ok`。

| 探针 | 命令（省略公共 `--host ... --region fixture`） | 结果 | 证据 |
| --- | --- | --- | --- |
| 功能 OP | `functional_probe.py --out build/func-r2-op2 --mode op --seconds 24` | **41/41 PASS** | `build/func-r2-op2/result.json` |
| 功能 非OP | `... --out build/func-r2-nonop --mode nonop --seconds 24` | **32/32 PASS** | `build/func-r2-nonop/result.json` |
| 命令协议 | `command_probe.py --world-dir build/functional-probe-listener/world --plugins build/cmd-probe/plugins --out build/final-cmd-r2 --seconds 60` | **244/244 PASS** | `build/final-cmd-r2/result.json` |
| 命令自测 | `java -cp ... com.mcchajian.rt.command.CommandExecutionSelfTest` | **164/164 PASS** | 本轮终端 |
| 持久化/重连 | `persistence_probe.py --plugins build/probe-plugins --world-probe-jar build/plugin-mod-current/plugins/WorldHashProbe.jar --out build/final-persistence-r2 --seconds 12` | **9/9 PASS** | `build/final-persistence-r2/result.json` |
| 合成 | `crafting_probe.py --out build/final-crafting-r2 --seconds 55` | **15/15 PASS** | `build/final-crafting-r2/result.json` |
| 熔炉 | `furnace_probe.py --out build/final-furnace-r2 --seconds 40` | **10/10 PASS** | `build/final-furnace-r2/result.json` |
| 熔炉持久化 | `furnace_persistence_probe.py --out build/final-furnace-persist-r2 --seconds 10` | **5/5 PASS** | `build/final-furnace-persist-r2/result.json` |
| 光标/箱子 | `container_cursor_probe.py --out build/final-cursor-r2 --seconds 14` | **7/7 PASS** | `build/final-cursor-r2/result.json` |
| 红石协议 | `redstone_probe.py --plugins build/cmd-probe/plugins --out build/final-redstone-r2 --seconds 55` | **24/24 PASS** | `build/final-redstone-r2/result.json` |
| 红石 round2（ctypes） | `python -B tools/server-bench/redstone_round2_probe.py` | **50/50 PASS** | `build/redstone-round2-probe/result.txt` |
| 世界模拟 | `python -B tools/server-bench/worldsim_probe.py` | **10/10 行为 + 4 导出 PASS** | 终端 / `build/native/msvc-x64-rel/mcchajian_bridge.dll` |
| 生物（C++ 自检） | ctypes `mc_mobs_probe_run(store)` | **7/7 PASS** | 终端（`build/mobs-probe/`） |
| 生物（协议） | `mob_probe.py --out build/mob-probe-run3 --seconds 45` | **13/13 PASS** | `build/mob-probe-run3/mob_probe.json` |
| 重型 strict | `screen_heavy.py build/fabric-intermediary/classes-real-intermediary build/lite-host/check62-fabric/final/mcchajian_host.exe --pinned --named-shadow ...` | 根 **0/19 init**；large 95/52/43；mixin 118 | `build/heavy-init/round2d-strict.log`、`build/heavy-pack/screen-8wq5kv3j/` |
| 重型 init-safe | 同上 `--init-stubs` | 根 **1/19 init**（占位）；large 95/53/42 | `build/heavy-init/round2d-initsafe.log`、`build/heavy-pack/screen-qseayx7g/` |
| 缺口门禁 | `scripts/verify-gap.ps1` | **PASS**（FAIL 0 / WARN 5 / INFO 2；UOE 1,193 / 裸 UOE 0；静默假值未登记 0；allowlist 88 条含新命令空别名/空补全 14 条） | `build/gap-r2b.log`、`build/gap-audit/gap-report.md` |

补充：`functional_probe` 在 20:53 首跑出现 `placed_at_expected`/`broken_at_expected_air` 失败，根因是 worldplay
初版把草方块上方长成 `short_grass`（非原版）；已改为原版语义的"草向邻近泥土蔓延"后 41/41 通过（见 worldsim 文档 §7）。

## 4. 仍未补齐 / 未验证（必须如实认知）

1. **世界生成**：仍无噪声地形/群系/结构/矿脉/洞穴生成；`--store-attach` 只读预置 region；缺失区块默认发全 air
   （仅当 level.dat 为"无结构超平坦"且 data_version 匹配时才按 flat 预设补全并落盘，见 `flat_chunk_completion.py`）。
   本轮新增的"已装载区块遍历"只服务模拟/随机刻，不等于地形生成。
2. **维度**：下界/末地未实现（只有 overworld store/维度）。
3. **流体**：水已实现，**岩浆未实现**；无 waterlogged/无限水源/流向/气泡柱/海带；水不推动实体。
4. **容器/方块实体**：仍只有箱子/陷阱箱（kind 已枚举但未接行为）、工作台、熔炉/高炉/烟熏炉；
   **漏斗、发射器/投掷器、酿造台、附魔台、铁砧、切石机、锻造台、堆肥桶、炼药锅、箱子矿车**等未实现。
5. **红石剩余**：绊线/绊线钩、标靶/避雷针（缺弹射物/雷击）、探测/动力铁轨、陷阱箱、`moving_piston` 中间态/移动方块、
   `BlockRedstoneEvent`/`PlayerInteractEvent` 事件派发、mob/掉落物对压力板的输入（当前仅玩家）、活塞移动实体、
   火把/压力板音效粒子。
6. **生物**：无寻路/远程/爆炸/游泳/飞行/繁殖/交易/骑乘/装备/持久化；自然刷怪不看光照/群系/结构；mob 受害者不派发
   Java `EntityDamageEvent`；creative 玩家不免疫 mob 伤害；仅 8 类自然刷怪类型 + 常见 8 类掉落表。
7. **命令**：86 个命令名中 48 个有真实执行器；`/setworldspawn` 缺出生点写入数据源；`/defaultgamemode` 不持久化；
   `/save-on/off` 仅状态开关（无周期自动存档调度）；`/tps` 仅墙钟采样；**`/attribute`、`/bossbar`、`/clone`、
   `/data`、`/datapack`、`/debug`、`/execute`、`/fillbiome`、`/forceload`、`/function`、`/item`、`/jfr`、`/locate`、
   `/loot`、`/particle`、`/perf`、`/place`、`/playsound`、`/publish`、`/random`、`/recipe`、`/return`、`/ride`、
   `/schedule`、`/scoreboard`、`/setidletimeout`、`/spectate`、`/spreadplayers`、`/stopsound`、`/tag` 之外的
   `/team`、`/tick`、`/timings`、`/title` 之外的 `/transfer`、`/bossbar` 等仍为显式 `UnimplementedCommand` 或占位**
   （准确列表见 `BuiltinCommandRegistry` 与 `/help`；本轮只交付上表 10 个）。
8. **重型模组**：strict 根 init 仍 **0/19**，未进服验证；10/19 根缺带参构造器、5/19 静态 Codec/注册表 null、
   BigGlobe AutoCodec/GlitchCore/Registry 深层语义未实现；`CustomPacketPayload#codec`、`StringRepresentable.fromEnum`
   为"真实对象但简化语义"，不可宣称模组功能可用；100 个大模组/ARM64 1GiB/64GB eMMC/20 真人未实测。
9. **其他**：`/setworldspawn`、Bukkit API 广度（UOE 统计仍高）、Paper 专有 API、完整事件全集、Vault/经济生态未做；
   默认（非 Lite）长时运行与真实客户端画面未验证。

## 5. 复现（PowerShell，仓库根；均用 `build/**` 一次性世界副本）
```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
# 功能/命令/容器/红石/持久化（示例；完整命令见上表）
python -B tools/server-bench/functional_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/func-r2-op2 --mode op --seconds 24
python -B tools/server-bench/mob_probe.py --host build/native/msvc-x64-rel/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/mob-probe-run3 --seconds 45
python -B tools/server-bench/worldsim_probe.py
python -B tools/server-bench/redstone_round2_probe.py
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/verify-gap.ps1
```
重型模组命令与环境（树/表/宿主/日志路径）见 `2026-12-15-heavy-init-round2.md` §2。

## 6. 后续更新（2026-12-15 23:00）：重型模组第三轮 + worldplay 审查修复

- **重型模组第三轮**（`2026-12-15-heavy-init-round3.md`）：真实带参构造器生成（4,569 个 / 3,947 类）+
  生成器静态 Codec/StreamCodec 初始化 + 186 条新 `java_native` + 重型运行 classpath 补全真实库
  （netty/guava/gson/slf4j/brigadier/fastutil）。结果：**strict 根 init 0/19 → 2/19**
  （`roadweaver`、`decocraft`）；`geckolib` 依赖 strict 初始化成功；large **95 loaded / 63 init / 32 failed**
  （基线 51/44）；mixin 118。17/19 根仍未初始化（10 UOE/reference-param、5 静态注册表/常量 null、
  1 缺类、1 AutoCodec ClassCast），仍不可宣称"可玩"。
- **worldplay 独立审查修复**（commit `b4b6098` + `3268419`）：lava、火耗材、叶 distance、重力叠层、
  作物 farmland 支撑、无限水源、非碰撞方块替换、树苗泥土支撑 + `sky_bright` 光照近似；
  生产默认每段 3 采样 + watch 关闭。`worldsim_probe.py` **21/21 PASS**、`p0_verify.py` 13/13、
  worldsim 二次只读复核 `review3.py` 7 项符合预期；functional op 41/41、nonop 32/32；
  redstone_probe 24/24 + oracle golden 72/72/components 59/59（15line 18.70µs / 100elem 122.10µs，
  对比红石基线 18.20/117.30 仅 +0.50/+4.80µs）；mob_probe 13/13、redstone_round2 50/50。
  残留：lava 不干涸/水岩浆无 stone-obsidian 反应、水仍 1 tick 铺满、草被石盖不 fade、光照为列近似等（见 worldsim §8.4）。

## 7. 后续更新（2026-12-16）：命令/红石第三轮 + 重型第四轮

- 命令第三轮：48→58 个真实执行器；`CommandExecutionSelfTest` 218/218、`command_probe` 380/380、
  缺口门禁 PASS；剩余 28 命令保持 Unimplemented 并更新原因（见 `2026-12-15-commands-round3.md`）。
- 红石第三轮：绊线/绊线钩、moving_piston 中间态、trapped_chest analog；ctypes 48/48、协议 24/24
  （`--piston-anim` 26/26）、round2 50/50、oracle 逐状态一致（见 `2026-12-15-redstone-round3.md`）。
- 重型第四轮：strict 根 init 2/19 → 5/19（roadweaver、decocraft、roguelikedungeons、
  streams-reflowing、prefab）、large 95/67/28（见 `2026-12-16-heavy-init-round4.md`）。
- 总览与缺口清单见 `2026-12-16-gameplay-round3.md`。
