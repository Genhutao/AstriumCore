# 全量真实缺口/阻塞清单 v2（round 123，2026-12-28；HEAD `8017d5a` + 本轮 B4-103）

> **后续更新**：本清单为 round 123 版本；round 124 雪屋地下室、round 125 化石已闭合，收官版见 [`2026-12-28-final-gap-report.md`](2026-12-28-final-gap-report.md)。
> 口径：以当前代码、当前探针与最新 audits（round 104–123）为准；旧版 [`2026-12-18-complete-gap-inventory.md`](2026-12-18-complete-gap-inventory.md)（round 42 时代）仅作对照。
> 分类：**已闭合（有当前实测证据）** / **真缺（完全未实现）** / **简化（有实现但非原版语义）** / **验证边界（未测/未压测/缺环境）**。
> 证据均来自本仓库探针/日志/审计；未复测项显式标“旧基线，未逐项复测”。本轮不把“计划”“仅注册”“init-safe”写成已实现。

## 0. 先纠正四条过时陈述

1. **“剩余原版命令 48 个占位”已过时**：`BuiltinPermissions` 86 个已知命令名 **86/86 均有真实执行器**（`CommandExecutionSelfTest` 505/505 含 `registry.86 names all real executors (none Unimplemented)`；`command_probe` 485 项；`UnimplementedCommand` 仅作权限表新增名的防御兜底）。真实缺口在**子语法/子分支**（§2.5）而非命令名。
2. **“19/19 load、strict 0/19 init”已过时**：当前 `screen-heavy` **19/19 root-init、95/95 initialized（loaded=95、failed=0、skipped=15、discovered=110、mixin-targets=469、RSS 674 MiB）**；heavy `--all` **13/13 首跑全绿**（10 个命令/世界内容 + 2 个 wire-only + roguelike 存档区 diff 验证）。见 §2.8。
3. **“无世界生成结构/无多维度/无红石/无容器扩展”已过时**：当前 13 群系 + 25 类结构 + 下界（5 群系/堡垒/堡垒遗迹/巨型菌）/末地（外岛/末地城/末地船/紫颂/黑曜石柱/传送门）；红石 155 断言 + 容器/附魔/铁砧/切石/锻造/酿造探针均过。见 §2.1–§2.7。
4. **“附魔台/铁砧/酿造/切石/锻造未实现”已过时**：现均有真实 host+协议/vanilla jar 实测（`rel-anvil` 10/10、`rel-enchanting` 16/16、`rel-brewing` PASS、`rel-stonecutter` PASS、`rel-smithing` PASS）；`barrel`/`shulker` 也在 `container_round2` 66 项内。

## 1. 当前证据基线（本轮 / 最近）

| 检查面 | 当前结果 | 证据 |
| --- | --- | --- |
| 统一回归 `run_rel`（低负载） | **32 项**（A 21 + B 9 + C 2）：**32/32 PASS**（round 123 r176；新增 `rel-brewing`）；A 21 = 原 20 + 酿造；worldgen **124/124**；selftest 505；红石 155；container 66；screen 19/19 95/95 469；r175 首跑 31/32（managed-early 时序，修复后 r176 32/32）；**旧 r173** 31/31 | `build/tmp/lead17/r176-evidence/`、`r175-evidence/`、`r173-evidence/` |
| 重型 `--all`（独立运行） | **13/13 首跑全绿**（`02:05:09–02:35:48`，exit 0）：10 命令/世界内容、2 wire-only、roguelike diff 25,014/y −60..116/36 项；fish 293.0s 一次过（restart attempts=1、feed_attempts=1） | `r173-evidence/join-r173-final.log` |
| 世界生成 | no-bot **116/116**、full **124/124**（含 4 项确定性：`(22,8)/(-17,-27)` 新结构重生成、`(5,5)` 堡垒、`(6,6)/(7,6)` 末地） | `worldgen-r173/`、`r173-evidence/` |
| 命令 | 86/86 真实执行器；selftest 505/505；command_probe 485；`known - implemented = []` | `r173-evidence/rel-rel-command-selftest.log`、`cmd-inventory` |
| 红石 | 26+50+48/44+31 + 155 断言；moving_piston 动画、火把烧毁、压力板、绊线、阳光、陷阱箱 analog | `rel-redstone`、`cprobe-redstone-*` |
| 容器/交互 | container 66、crafting 15、anvil 10、enchanting 16、brewing PASS、stonecutter PASS、smithing PASS | `r175-evidence/` |
| 生物/维度/流体/世界模拟/火 | mob 14、dimension 14、end-portal 17、managed-early 9、fluids2 12、worldsim PASS、worldspawn PASS | `run_rel` |
| 重型屏幕 | 19/19 root-init、95/95 init、failed=0、RSS 674 | `r173-evidence/rel-screen-heavy.log` |

## 2. 逐项对照 objective（真实状态 / 缺口 / 阻塞）

### 2.1 动态世界生成

**已实现并有当前实测**（`worldgen` 124 项）：
- 13 群系：`ocean/deep_ocean/beach/plains/forest/windswept_hills/desert/taiga/snowy_plains/swamp/jungle/savanna/badlands`（温度/湿度 + 噪声地表；`r114–r116`）。
- 结构 25 类：要塞、末地传送门环、试炼密室、远古城市、女巫小屋、丛林神庙、掠夺者前哨、船难（2 站点）、雪屋、沙漠金字塔、村庄、水井、废弃传送门、废弃矿井、紫晶洞、下界要塞桥、堡垒遗迹、巨型菌、末地城、末地船、林地府邸、古迹废墟、海底神殿、**海底废墟（本轮）**、**埋藏宝藏（本轮）**；另有矿脉/深板岩/岩浆/池塘/黏土/南瓜/树/植被。
- 重生成确定性：`(16,0)`、`(22,8)` 古迹、`(-17,-27)` 神殿、`(5,5)` 堡垒、`(6,6)/(7,6)` 末地城/船。

**真缺 / 简化 / 阻塞**（详见 §3.1）：
- 真缺：**化石**（沙漠/下界）、**雪屋地下室**、**试炼密室玩法**（仅方块结构，无试炼刷怪笼/宝库/风弹/钥匙系统）、**海底废墟变体与战利品**、**埋藏宝藏战利品/BlockEntity/藏宝图**、村庄交易/村民、下界化石/更多下界结构、末地折跃门/末影龙/末地返回传送门机制等。
- 简化：13 群系（原版 1.21 约 64 群系）；结构为**固定站点 + 自研简化布局**（非 vanilla 模板/非哈希分布/无 loot/BE/实体）；海洋结构仅 4 条目（船难/神殿/废墟/宝藏）；地形/结构不是 per-seed 原版复刻。
- 验证边界：store 级逐格/逐列断言（无客户端）；`(17,3)/(18,-1)` 等新结构位于出生点 7×7 视野之外，不验协议观测。

### 2.2 流体

**已实现/实测**：水（源/水平 1..7/下落 8/干涸/无限水源）、岩浆（慢扩散 2/4/6 + 下落 8）、岩浆-水反应（黑曜石/圆石/石头/玄武岩）、草方块褪色、含水？无。`cprobe-worldsim`、`cprobe-fluids2` 12/12、`fluids_round2_probe`。
**缺口**：无 waterlogged/含水方块、无流动方向/流向视觉、无海带/气泡柱/滴落延迟、无实体（掉落物/生物）在岩浆/火中伤害与点燃、无 `BlockFormEvent`/fizz 音效粒子；水位衰减为仓库约定简化模型；未在真实客户端验证流动观感（旧 `worldsim` 审计 §6，本轮未改）。

### 2.3 生物/刷怪/战斗与 `/summon`

**已实现/实测**：`/summon`、可见/移动/近战/掉落/自然刷怪（昼夜+距离+已载区块+地表）、`mob_probe` 14、`spawn_group_probe` 模组刷怪组接入、`/summon` 真实实体进服/持久化侧车（`mobs.dat`/`mob_persistence`）、graveyard horde 实体数据/装备（r111/113b）、friends-and-foes 等模组实体进世界。
**缺口（`2026-12-15-mobs.md` §5 仍适用，未逐项复测）**：无寻路/跳跃/游泳/飞行/远程/爆炸/目标选择/繁殖/驯服/交易/骑乘；自然刷怪不看光照/群系/结构/难度/刷怪笼；战斗无附魔/暴击/护甲/盾牌/药水，mob 攻击固定 3.0，mob 受害者不派发 `EntityDamageEvent`；无 mob metadata/血量同步、无 velocity 同步；mob 不持久化到区域存档（侧车）；掉落仅常见生物表、无附魔/抢夺/经验；`kMaxMobs=512`、自然 256；未用真实客户端验证。
**阻塞**：原版寻路/战斗/实体 AI 规模大、且需真实客户端渲染验证；本轮未动。

### 2.4 物理/重力/随机刻/火

**已实现/实测**：`worldsim_probe` PASS（0 failure）：火（age/烧毁/蔓延/消耗）、草蔓延/遮光退化、无限水源、沙重力堆叠、岩浆水平/下落、树叶距离/腐烂、作物/树苗支撑弹出、观察者广播（13054 调用/2135 写入/5 类）；`fire_world_probe`/火钩子；`fluids_round2` 12/12。`cprobe-worldsim` 已入 runner A。
**缺口（旧 `worldsim`/`fire-world`/`fluids2` 边界，未改）**：重力即时落地无掉落实体/伤害/音效、不处理铁砧/滴水石；随机刻非 vanilla 精确 3/section（热点表近似）、仅覆盖有限方块；火/流体为规则近似（非完整 BlockState/BlockEntity/事件）；无实体物理；未在真实客户端验证 0x08 观感。

### 2.5 原版命令

**已实现/实测**：86/86 已知名有真实执行器（别名 `?`/`w`/`who`）；selftest 505/505（含 86 名全真实执行器断言）；`command_probe` 485 项；`/place jigsaw/structure`、`/loot give|spawn`、`/data storage+玩家只读`、`/execute` 核心、`/function|return|schedule`、`/recipe`、`/fillbiome`（直接群系 id）、`/setworldspawn`、`/forceload`、`/tick` 等已入探针/审计。
**真实缺口（旧 12-18 清单 §2 + 本轮实测补充；未逐项复测的标“旧基线”）**：
- 本轮仍见真实拒绝：`/data get block`——`Block-entity NBT access is not implemented by this runtime`（r120 fish host 日志）；`/fillbiome` 不支持群系 tag——`Biome tags are not supported by /fillbiome in this runtime: #minecraft:is_forest`（同上）。
- 旧基线（2026-12-18，未逐项复测）：`/place` 的 `feature` 未实现、`/place structure` 仅 jigsaw `start_pool`（无 processors/碰撞/BE 应用）；`/loot insert` 未实现、`bonus_rolls`/函数/条件缺失；`/locate structure` 不支持、`/locate biome` 仅 ±64 已载入扫描；`/debug function` 未实现；`/data` 玩家仅只读子集、`modify ... string` 源未实现；`/execute in` 未支持、`if function/items/loaded/predicate` 报错、`if dimension` 仅 overworld；`/gamerule` 仅 4 条写规则（**当前代码仍为 `advance_time/doDaylightCycle/max_block_modifications/commandModificationBlockLimit`**，本轮核对 `BuiltinCommands.java:87-89`）；`/give`/`/item`/`/summon` 不支持组件/NBT、`/item` 无 modify；`/function` 宏参数/`with` 未实现；`/spectate`/`/attribute`/`/ride` 仅玩家；`/forceload`/`/datapack` 仅进程内；`/particle` 复杂 options 拒绝；`/advancement` 无自动触发。
- 阻塞：BlockEntity NBT/组件/战利品表/函数宏等需运行时代码与数据源补齐；本轮未动命令运行时代码。

### 2.6 容器扩展

**已实现/实测**：箱子/双箱、barrel、shulker、工作台（crafting 15）、熔炉/高炉/烟熏炉、漏斗、发射器/投掷器、酿造台（`rel-brewing` PASS：GUI 类型 11/41 槽/0x39/0x37/0x11/0x12/0x13、药水组件 49、过时 state 拒绝、重启持久化、满背包关闭掉落、生存挖掉掉落）、附魔台（16/16）、铁砧（10/10）、切石机（对照 vanilla jar）、锻造升级（对照 vanilla jar）、堆肥桶、发射器/漏斗 BE 规则（`container_round2` 66/66）。
**缺口**：
- 真缺（旧 12-18 清单；本轮未逐项复测，工具/审计未见实现）：砂轮、织布机、制图台、信标、讲台、合成器（crafter）、末影箱、命令方块、jigsaw/结构方块、vault、decorated_pot 等的 GUI/行为。
- 真实边界（`2026-12-16-containers-round2.md` §5、`brewing-menu` 边界，部分仍适用）：关窗/断线时 cursor 直接清空（拾到光标后关窗丢物品）；creative 破块不掉内容物；带组件栈（药水 `potion_contents`）破块/掉落按原型 id（组件被 `stripped`，药水显示回默认水）；`/data` 读不到 BlockEntity NBT；酿造台等配方边界（未列组合/自定义效果不转换）；无 `BlockEntity` 完整 NBT 同步。
- 验证边界：均为 host+协议 bot/ctypes；真实客户端 GUI 交互未验证。

### 2.7 红石剩余项

**已实现/实测**（`2026-12-27-round116-redstone-regression.md`）：线/灯/火把/中继器/比较器/观察者/活塞/粘性/粘液/蜂蜜/QC/支撑/压力板/绊线/阳光/陷阱箱 analog/moving_piston 中间态；红石 155 断言（26+50+48/44+31 + 26）+ animoff 31；`rel-redstone` 入 runner。
**真实缺口（r116 §4.2，本轮未改）**：
1. **Bukkit/插件事件**：`BlockRedstoneEvent`、`BlockPistonExtendEvent`/`BlockPistonRetractEvent`、红石元件右键 `PlayerInteractEvent` 未派发（当前 `PlayerInteractEvent` 仅由真实破/放块派生）。
2. **其它电源未实现（返回 0）**：`detector_rail`（矿车）、`target`（弹射物）、`lightning_rod`（雷击）；`trapped_chest` 仅比较器 analog，无直接/强信号语义。
3. **比较器 analog 未接源**：唱片机、物品展示框、讲台、雕纹书架、幽匿感测体、信标、装饰陶罐、合成器、命令方块、双箱合并读数、末影箱等；已接常规容器/陷阱箱/堆肥桶/切石机/熔炉等。
4. **比较器输出缓存无 BlockEntity 持久化**（仅进程内）。
5. **moving_piston 仅为方块状态动画**：移动中方块不参与碰撞/光照/实体推动；无移动方块实体；无 DESTROY 掉落实体；失支撑/活塞破坏无掉落；活塞不移动方块实体/掉落物；无音效/事件。
6. **face-sturdy 按默认 state 采样**（slab/stairs/trapdoor 等状态差分未建模）；粘液/蜂蜜分支简化。
7. 未做：铜灯自然氧化、红石火把/拉杆掉落物实体、`/tick` 调试等。
**阻塞**：矿车/弹射物/雷击/BlockEntity 源需实体与天气系统；事件需 Java 事件桥扩展；移动方块碰撞/光照需引擎级支持。

### 2.8 多维度 / 下界 / 末地

**已实现/实测**：多维度 store（overworld / DIM-1 / DIM1）；下界 5 群系（nether_wastes/soul_sand_valley/crimson_forest/warped_forest/basalt_deltas）、地形/熔岩海/下界要塞桥、堡垒遗迹（`(5,5)`）、巨型菌（crimson/warped）；末地地形/外岛/末地城 `(6,6)`/末地船 `(7,6)`/紫颂/黑曜石柱/末地传送门；`end_portal_probe` 17/17（休眠/末影之眼激活/传送/返回）、`dimension_probe` 14/14、`worldgen` 下界/末地断言 + 确定性 `(5,5)/(6,6)/(7,6)`；`/setworldspawn` 重启（worldspawn PASS）。
**缺口**：
- 真缺：末影龙/末地折跃门/末地返回传送门机制、下界化石、下界更多结构/群系细节、维度切换的完整实体/战斗/掉落同步（`/execute in` 旧基线未支持）。
- 简化：下界/末地为自研生成（固定站点/13 群系外的下界 5 群系），非 vanilla 模板；下界/末地结构与战利品/BlockEntity 缺失。
- 验证边界：协议/ctypes 实测；真实客户端维度切换画面/音效/方块渲染未验证；旧 12-18 清单中“无多维度”已闭合。

### 2.9 重型模组兼容

**已实现/实测**：
- `screen-heavy`：**19/19 root-init**、**95/95 loaded/initialized**、failed=0、skipped=15、discovered=110、mixin-targets=469、RSS 674 MiB（x64/1024 MiB/4 核）。
- `heavy --all`：**13/13 首跑全绿**（r173）：10 个模组真实 `onInitialize` 后进服成功并执行世界命令/内容检查（cc-tweaked、artifacts、farmers-delight、magic-vibe-decorations、graveyard、prefab、friends-and-foes、decocraft、big-globe、fish-of-thieves）；`roguelikedungeons` 世界内容存档 diff 验证（diff 25,014、y −60..116、36/36）；`streams-reflowing`、`roadweaver` wire-only（协议数据面，无世界内容可测）。
- 稳定性：fish 探针加固后（r121：`mr_click` 0x12 轮询、烟熏炉 3 次喂料重试、重启 host2 预重试+1536 MiB）连续 r171/r173 两轮 heavy 首跑通过；r173 fish 293.0s（restart attempts=1、feed_attempts=1）。
**缺口 / 阻塞**：
- `streams-reflowing`/`roadweaver` 为 wire-only（`MOD WIRE DATA ONLY`），无世界内容可证；非“可玩世界内容”闭环。
- 13 个 join 目标 ≠ 全部重型生态：旧 100 模组清单/长尾未全部实跑；15 skipped（client-only/nested 等）；Forge/NeoForge 仅样例；Paper 插件仅样例。
- Mixin/影子树：fish 日志仍见 `@ModifyReturnValue handler signature`、`@Redirect into constructor`、`@Inject` 等不支持特性被跳过（日志 `[mod] mixin ... skipped`）；无真实 Fabric 客户端连接验证（全部协议 bot/影子 Java）；重模组客户端渲染/客户端专有内容未测。
- 资源/环境：全部为 Windows x64 本机；**ARM64 真机/工具链仍未验证**；1 GiB 级机顶盒未实测；`FabricApiClassLoader.java` 为既有未暂存脏文件（未清理/未提交）；managed placement r148 残留、transfer 槽窗口、`CommandBridge` >7s 等历史边界仍在。
- fish 偶发根因未彻底定位（重启 host2 exit 1 无 JVM 报错；探针改为预重试+1536 MiB 后连续通过）；重试分支在通过态未触发。

## 3. 完整缺口清单（按类别）

### 3.1 世界生成（真缺 / 简化）
| # | 缺口 | 证据/状态 |
| --- | --- | --- |
| G1 | 化石（沙漠/下界）未实现 | 本轮候选已扫描（沙漠 `(16,2)` 等、下界 soul_sand_valley），未实现；`worldgen` 无 bone_block 结构 |
| G2 | 雪屋地下室未实现 | `features.igloos` 仅雪屋本体；无地下室/酿造台/炼药锅/梯子 |
| G3 | 试炼密室仅方块结构，无玩法 | 无 trial_spawner/vault/钥匙/风弹/试炼奖励；探针仅结构块检查 |
| G4 | 海底废墟/埋藏宝藏为静态简化 | 无战利品/BlockEntity/海带/珊瑚/溺尸；埋藏宝藏仅静态 `chest`（无 BE/loot/藏宝图/海洋之心）、固定深度 h-4 |
| G5 | 结构为固定站点/自研布局 | 非 vanilla 模板、非哈希分布；多数结构无 loot/BE/实体；海洋结构仅 4 条目 |
| G6 | 13 群系 vs 原版约 64 | 无气候细节/群系变体/模组群系自然生成 |
| G7 | 末地/下界机制缺口 | 无末影龙/折跃门/返回传送门；下界无化石/更多结构 |

### 3.2 命令（子语法/子分支）
见 §2.5；本轮确认仍缺：`/data block`（无 BE NBT）、`/fillbiome` tags、`/gamerule` 仅 4 条写规则；旧基线其余（`/place feature`、`/loot insert`、`/locate structure`、`/execute in`、`/give|summon` 组件/NBT 等）未逐项复测。

### 3.3 红石
见 §2.7（r116 §4.2 七类）；本轮未改。

### 3.4 容器
见 §2.6；本轮新增 `rel-brewing` 实测并入库；旧缺（砂轮等）与边界（cursor 关窗丢失、creative 不掉、组件 stripped）未改。

### 3.5 生物/战斗/流体/物理/随机刻/火
见 §2.2–§2.4；均为既有简化模型/未覆盖项，本轮未改。

### 3.6 平台 / 协议 / Java API / 验证边界（旧 12-18 清单 §3/§5/§6，未逐项复测，仍为真实环境边界）
- **ARM64：验证为 0**（仅 x64 Windows 构建/实测；无 ARM64 preset/工具链/真机）。
- 真实图形客户端/真实 Fabric 客户端未验证；全部为协议 bot / 影子 Java / ctypes。
- Bukkit/Paper API：事件覆盖窄（约 16 种，缺 `BlockRedstoneEvent` 等）、Chunk/PDC/多世界/BlockData/容器 API 大量 UOE、生命周期语义偏差、ServicesManager/经济缺失（旧基线，未逐项复测）。
- 协议：配置阶段仅 5 包、无运行时重配置/tag 热更新、Fabric Networking/`fabric:registry_sync` 缺、部分 Serverbound 包忽略、认证/加密仅 Windows 等（旧基线）。
- 规模/长稳：20 回环 bot 已验证；20 真人/重模组并发、小时级长稳、ARM64 1 GiB 未测。

## 4. 结论（诚实）

- **已实质闭合**：原“48 命令占位 / 无世界生成 / 无多维度 / 无红石 / 无容器扩展 / 19/19 load strict 0/19 init”均已过时；当前有 86/86 命令执行器、13 群系 + 25 结构、下界/末地、红石 155 断言、容器/附魔/铁砧/切石/锻造/酿造实测、重型 13/13 首跑 + 95/95 init。
- **未达成 objective 全量**：世界生成仍有化石/雪屋地下室/试炼玩法/战利品与 BE 等真缺与简化；红石事件/analog/移动方块碰撞光照未补齐；命令子语法/BlockEntity NBT/组件仍缺；容器长尾与组件掉落边界仍在；生物 AI/战斗/流体/物理为简化模型；重型 2 个 wire-only、100 模组长尾未实跑、无真实客户端、无 ARM64 真机；fish 偶发根因未定位。
- **证据边界**：所有实测为 Windows x64 + 协议 bot / 影子树 / ctypes；未用真实客户端或 ARM64 硬件；store 级断言不等价于客户端观感。
- **后续批次**（与 objective 对齐）：① 世界生成（化石/雪屋地下室/试炼玩法/结构 loot+BE）；② 红石（事件/analog 源/moving_piston 碰撞光照/铜灯氧化）；③ 命令（`/data block`、`/fillbiome` tags、`/gamerule` 扩展、`/place feature`、`/execute in`）；④ 容器长尾 + cursor/组件边界；⑤ 重型长尾（wire-only 说明、mixin 特性、真实客户端/ARM64 验证需环境）；⑥ 每轮保持 runner+heavy 回归与证据归档。

_（本轮新增证据：`2026-12-28-round123-brewing-gap-audit.md`、`r175-evidence/`；前序：`round122` ocean ruins/buried treasure、`round121` heavy hardening、`round120` gameplay probes。）_
