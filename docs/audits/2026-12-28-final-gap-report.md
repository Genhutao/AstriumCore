# 最终差距 / 阻塞清单与结项报告（round 128，2026-12-28）

> 本文保留 2026-12-28 当时的基线。后续代码、测试范围与剩余差距见[2027-01-01 验收记录](2027-01-01-release.md)及[当前交接](../HANDOVER.md)。

> 口径：以当前 HEAD（`a158518` B4-104 + B4-105 化石 + B4-106 `/fillbiome` 群系 tag + B4-107 `/gamerule doWeatherCycle` + B4-108 `/locate biome` 混合搜索 + B4-109 `/gamerule doMobSpawning` + B4-110 `/gamerule doMobLoot` + B4-111 `/gamerule doFireTick` + B4-112 `/gamerule randomTickSpeed` + B4-113 `/gamerule pvp` + B4-114 `/data get block` 容器只读 NBT + B4-115 `/execute if data` + B4-116 `/execute if loaded`+`if function` + B4-117 `/execute if items` + B4-118 `/loot insert` + B4-119 `/data merge|modify|remove block` + B4-120 `/gamerule doTileDrops` + B4-121 `/execute align` + `/execute store` + B4-122 玩家死亡掉落 + `/gamerule keepInventory` + B4-123 `/tp`/`/spreadplayers` 服务端位置持久化 + B4-124 `/gamerule doImmediateRespawn` 自动重生 + B4-125 运行期 gamerule 持久化到 level.dat + B4-126 `max_block_modifications` 持久化 + **B4-127 `/locate structure`（13 类主世界结构）**，round 104–147）的代码、探针与最新 audits 为准。
> 前序对照：[`2026-12-18-complete-gap-inventory.md`](2026-12-18-complete-gap-inventory.md)（round 42 时代基线）、[`2026-12-28-round123-gap-inventory-v2.md`](2026-12-28-round123-gap-inventory-v2.md)（round 123 版；本文件为其收官更新，新增 round 124 雪屋地下室、round 125 化石，并给出最终逐项结论）。
> 分类：**已实现（有当前实测证据）** / **部分实现（简化模型）** / **真缺（完全未实现）** / **阻塞/环境限制（缺硬件/客户端/数据源，非代码可短时闭合）** / **验证边界（仅协议/ctypes/影子树，未真机/真客户端）**。
> 原则：不把“计划”“仅注册”“init-safe”“静态标记方块”写成“完整玩法”；每项给证据位置。

## 0. 最终状态一览（当前构建实测）

| 验证面 | 最终结果 | 证据 |
| --- | --- | --- |
| 统一回归 `run_rel`（低负载，33 项） | 见 §6（r232，A 22 + B 9 + C 2；r230 33/33） | `build/tmp/lead17/r232-evidence/`、`r230-evidence/` |
| 重型 `--all`（独立运行，13 slug） | **13/13 首跑全绿**（r233：`18:47:00–19:16:36`，exit 0，`failed=[]`，无重试；B4-125 原生 leveldat/worldsave/main + Java）；13/13 含 fillbiome tag 断言 + 重启持久化 + `/loot insert` 真实回读 + `/data ... block` 写入回读（见 §6） | `r233-evidence/join-r233-final.log`、`r233-evidence/slugs/` |
| 重型屏幕 `screen-heavy` | 19/19 root-init、95/95 loaded/initialized、failed=0、skipped=15、discovered=110、mixin-targets=469、RSS 672 | `r179-evidence/rel-screen-heavy.log` |
| 世界生成 `worldgen_probe` | no-bot **134/134**、full **226/226**（含 4 项确定性 + round 128 locate biome 30 项 + **round 147 locate structure 66 项**：C ABI 20 + 13 类生成标记一致性 13 + host/bot 命令 33） | `r236-evidence/`、`r234-evidence/` |
| 命令 | 86/86 已知名真实执行器；`CommandExecutionSelfTest` **633/633**；`command_probe` **816**；dimension_probe **21**（+6 重启持久化 +1 nether locate）；`/locate structure` 13 类主世界结构（`minecraft:village_plains` 等，真实 host/bot + 生成标记一致性）；`/fillbiome` 68 个群系 tag；`/gamerule` **13** 条真实写规则（+`doImmediateRespawn`/`immediate_respawn`、`keepInventory`/`keep_inventory`、`doTileDrops`/`block_drops`），其中 **10 条 live 规则关停写回 level.dat、重启读回**（`pvp`/`block_drops`/`mob_drops`/`spawn_mobs`/`random_tick_speed`/`advance_weather`/`fire_spread_radius_around_player`/`keep_inventory`/`immediate_respawn`/`max_block_modifications`；`advance_time` 既有）——**所有有执行器的 live gamerule 均持久化**；`/locate biome` 混合搜索 1024；`/data get block` 容器 BE 只读 NBT；`/execute if data <block|entity|storage>` + `if loaded` + `if function` + `if items entity|block` 真实条件；`/loot insert` 真实容器写入（含溢出掉落）；`/data merge|modify|remove block` 容器 `Items` 写回；`/execute align` + `store (result|success)` score/bossbar/storage（含命令输出值通道；fill/clone/random/scoreboard get/嵌套 execute 精确 result）；**玩家死亡掉落 + `keepInventory`**（`keepInventory=false`：真实掉落物实体/清背包/XP 清零/清效果；`true`：背包+XP 保留/不掉落/清效果；尸体不拾取；重生后第二次死亡 0x42 修复）；**`/tp`/`/spreadplayers` 服务端位置持久化**（Java 主动推送 → native tick 采纳进 `PlaySlot::position` + 连接线程同步 `PlayRuntime::position`；静态客户端 1s+ 不回滚）；**`doImmediateRespawn` 自动重生**（死亡处理完成后请求 → 0x42 写出后连接线程合成 PERFORM_RESPAWN → 0x50/0x46/0x66/0x65/0x3E；与 keepInventory 组合、可重复、关回后回退手动 0x0B）；**运行期 gamerule 持久化**（9 条 live 规则关停写回 `game_rules`（11 个受管字段）+ 启动 native/Java 双端加载；dimension 探针同存档重启 9 条全部回读新值；`[gamerules] loaded from level.dat` 日志）；harvest 探针 **61/61**（+17 `doTileDrops` 正反/容器内容物/本体抑制） | `r232-evidence/` |
| 红石 | 26+50+48/31 + 26（**155** 断言）+ animoff 31；moving_piston 动画、火把烧毁、压力板、绊线、阳光、陷阱箱 analog | `rel-redstone`、`cprobe-redstone-*` |
| 容器/交互 | container **71/71**（+3 `if items block` 真实 hopper/chest 槽位 + 2 `/data get block` Items）、crafting 15、anvil 10、enchanting 16、brewing PASS（34 条）、stonecutter PASS、smithing PASS；`/loot insert` 真实写入 chest/barrel/hopper/dispenser + 溢出掉落（command 35 项）；`/data merge|modify|remove block` 容器 `Items` 写回（command 28 项） | `r213-evidence/` |
| 生物/维度/流体/世界模拟/火 | mob **16/16**（`doMobSpawning` 自然刷怪 + `doMobLoot` 击杀掉落正反对照）、dimension 14、end-portal 17、managed-early 9、fluids2 12、worldsim PASS（0 failure；round 131 `doFireTick` + round 132 `randomtickspeed.zero_suppresses`/`nonzero_resumes` 正反对照 + 既有火/观察者断言）、worldtime 24/24、worldspawn PASS | `r195-evidence/` |
| 新闭合（round 104–141） | 多维度/下界 5 群系/末地；27 项结构/特征（含雪屋地下室、海底废墟、埋藏宝藏、2 类化石）；附魔/铁砧/酿造 GUI/切石/锻造；重型 95/95 init + 13/13 join；`/fillbiome` 群系 tag（68 tags，逐 cell 确定性填充 + 持久化）；`/gamerule doWeatherCycle` 真实天气周期门控；`/locate biome` 混合最近搜索（存档 attrs + 世界生成，1024 格，flat 不搜 worldgen）；**`/gamerule doMobSpawning` 真实自然刷怪门控（关闭抑制/恢复正对照）；`/gamerule doMobLoot` 真实击杀掉落门控（关闭不掉落/恢复掉猪排正对照）；`/gamerule doFireTick` 真实火方块刻门控（关闭火不老化/不蔓延/不烧尽，恢复后正常烧尽/蔓延）；`/gamerule randomTickSpeed` 真实随机刻采样门控（0 停随机刻/64 恢复草蔓延，与 vanilla 默认 3 对齐）；`/gamerule pvp` 真实玩家互攻门控（关闭拒绝/开启命中掉血，双 bot 正反对照）；`/data get block` 容器 BE 只读 NBT 视图（native 快照→SNBT→复用路径/缩放引擎；真实 hopper/chest Items + 空箱/非 BE/告示牌/只读写 全测）；`/execute if data <block|entity|storage>` 真实数据条件（复用容器 BE 快照/玩家 NBT 子集/命令存储 + 单标签路径语义；正反/非 BE/告示牌报错/多目标/多匹配 全测）；`/execute if loaded`（真实区块加载查询 + `/forceload` 联动）与 `/execute if function`（真实数据包函数执行 + `/return` 条件：`return 0` 真 / `return fail`/无返回 假 / `return run function` 透传；`as/at` 上下文）；`/execute if items entity|block`（真实背包/容器槽位 + 物品谓词 `*`/id/`#tag`；真实 oak_log `#minecraft:logs`、hopper/chest 槽位正反；组件/数量明确不支持）；`/loot insert` 真实容器写入（确定性战利品表→真实容器槽位；chest/barrel/hopper/dispenser 回读、5/9 槽填满、溢出真实掉落；furnace 不支持/stone 非容器/未加载明确报错）；**`/data merge|modify|remove block` 容器 `Items` 写回（快照→现有 Snbt 操作→校验→native 槽位 diff；chest merge/modify count/id/append、`from block` 复制、remove 索引/全部、furnace 槽写 + 计时只读、非 Items/组件/越界/重复/非 BE/告示牌 全测）；`/gamerule doTileDrops`（+`block_drops` 别名）真实方块破坏掉落门控：`false` 时生存破坏照常破块/掉耐久但方块本体（战利品表/默认掉落）不产生掉落物、容器内容物仍掉落而容器本体不掉；`true` 恢复；普通破块 + 容器 managed-break 双路径；harvest 61/61 正反对照；**`/execute align`（xyz 取整）+ `store (result|success)`（score 真实计分板 / bossbar value·max / storage 六类型+scale+nested 路径；命令输出值通道；fill/clone/random/scoreboard-get/嵌套 execute 精确 result；block/entity 与 store-without-run 明确边界）** | 各轮 audits（见 §5） |

## 1. 四条过时陈述（再次确认）

1. **“剩余原版命令 48 个占位”过时**：86/86 已知命令名均有真实执行器；`known - implemented = []`。真实缺口在**子语法/子分支**（§2.5）。
2. **“19/19 load、strict 0/19 init”过时**：`screen-heavy` 95/95 initialized、19/19 root-init；heavy `--all` 13/13 首跑全绿（真 onInitialize + 进服 + 世界命令/存档 diff）。
3. **“无世界生成结构/无多维度/无红石/无容器扩展”过时**：13 群系 + 27 项结构/特征、下界/末地、红石 155 断言、容器/附魔/铁砧/酿造/切石/锻造实测。
4. **“雪屋地下室/化石未实现”过时**：round 124 雪屋地下室 `(31,-8)`（y60..65 石室 + 酿造台/炼药锅/箱子/梯子竖井）；round 125 沙漠化石 `(16,2,y60)` + 下界化石 `(14,8)`。**但均为静态简化**（见 §2.1）。

## 2. 逐项 objective 对照与真实缺口

### 2.1 动态世界生成

**已实现（当前实测，`worldgen` 130 项）**
- 13 群系：ocean/deep_ocean/beach/plains/forest/windswept_hills/desert/taiga/snowy_plains/swamp/jungle/savanna/badlands（温度/湿度 + 噪声地形；矿/深板岩/岩浆/池塘/黏土/南瓜/树/植被/河湖）。
- **27 项结构/特征**：要塞、末地传送门环、试炼密室、远古城市、女巫小屋、丛林神庙、掠夺者前哨、船难（2）、雪屋（`(31,-8)`）**+ 雪屋地下室**、沙漠金字塔、村庄、水井、废弃传送门、废弃矿井、紫晶洞、下界要塞桥、堡垒遗迹、巨型菌、末地城、末地船、林地府邸、古迹废墟、海底神殿、海底废墟、埋藏宝藏、**沙漠化石**、**下界化石**。
- 重生成/重载确定性：`(16,0)`、`(22,8)`、`(-17,-27)`、`(5,5)`、`(6,6)/(7,6)`。

**真缺 / 简化**
| # | 缺口 | 状态与证据 |
| --- | --- | --- |
| G1 | 试炼密室仅方块结构 | 无 trial_spawner/vault/风弹/钥匙/奖励；`features.trial_chamber_layout` 仅结构块 |
| G2 | 海底废墟/埋藏宝藏为静态 | 无战利品/BlockEntity/海带/珊瑚/溺尸；埋藏宝藏仅静态 `chest`（无 loot/BE/藏宝图/海洋之心） |
| G3 | 雪屋地下室/化石为静态 | 地下室：`brewing_stand`/`cauldron`/`chest` 无 BE/loot、无村民/僵尸；化石：无 loot/BE/头颅细节；煤矿仅 2 点缀 |
| G4 | 固定站点/自研布局 | 全部结构为固定坐标 + 自研简化布局（非 vanilla 模板/非哈希分布/多数无 loot/BE/实体）；海洋结构仅 4 条目 |
| G5 | 13 群系 vs 原版约 64 | 无气候细分/群系变体；模组群系不参与自然生成 |
| G6 | 末地/下界机制 | 无末影龙/折跃门/返回传送门；下界除桥/堡垒/巨型菌/化石外无更多结构；下界化石为自研单层 |
| G7 | 模组内容不驱动自然世界生成 | 模组方块/群系不参与地形/结构生成（仅 `/place`/命令/手动） |

### 2.2 流体

- **已实现**：水（源/水平 1..7/下落 8/干涸/无限水源）、岩浆（慢扩散 2/4/6 + 下落 8）、水岩反应（黑曜石/圆石/石头/玄武岩）、草方块遮光褪色；`worldsim` + `fluids2 12/12`。
- **缺口**：无 waterlogged/含水方块、无流动方向/视觉、无海带/气泡柱/滴落延迟；无实体在岩浆/火中的伤害与点燃；无 `BlockFormEvent`/fizz 音效粒子；水位衰减为约定简化模型；未在真实客户端验证流动观感。

### 2.3 生物 / 刷怪 / 战斗 / `/summon`

- **已实现**：`/summon`、实体可见/移动/近战/掉落/自然刷怪、`mob_probe` 14、`spawn_group_probe` 模组刷怪组、实体侧车持久化、graveyard horde 数据/装备、friends-and-foes 等模组实体。
- **缺口（`2026-12-15-mobs.md` §5 + 后续未改）**：无寻路/跳跃/游泳/飞行/远程/爆炸/目标选择/繁殖/驯服/交易/骑乘；自然刷怪不看光照/群系/结构/难度/刷怪笼；战斗无附魔/暴击/护甲/盾牌/药水，mob 伤害固定 3.0、mob 受害者不派发 `EntityDamageEvent`；无 mob metadata/velocity 同步；mob 不写区域存档；掉落仅常见生物表、无附魔/抢夺/经验；`kMaxMobs=512`、自然 256；未用真实客户端验证。

### 2.4 物理 / 重力 / 随机刻 / 火

- **已实现**：`worldsim` PASS（火 age/烧毁/蔓延/消耗、草蔓延/遮光退化、无限水源、沙重力堆叠、岩浆、树叶腐烂、作物/树苗支撑、观察者广播 13054 调用/2135 写入）；`fire_world`、`fluids2`。
- **缺口**：重力即时落地无掉落实体/伤害/音效、不处理铁砧/滴水石；随机刻非 vanilla 精确 3/section（热点表近似）、仅覆盖有限方块；火/流体为规则近似；无实体物理；无真实客户端 0x08 观感验证。

### 2.5 原版命令

- **已实现**：86/86 真实执行器；selftest 610；command_probe 704；`/place jigsaw|structure`、`/loot give|spawn|insert`、`/data storage+玩家只读`、**`/data get block` 容器 8 类只读 NBT + `merge/modify/remove block` 容器 `Items` 写回（非 Items 字段/组件/非容器 BE 明确拒绝且不写入）**、`/execute` 核心（`if data/loaded/function/items` 真实条件 + `align` + `store score|bossbar|storage`）、`/function|return|schedule`、`/recipe`、`/fillbiome`（直接 id + `#tag` 68 个群系 tag）、`/gamerule` 11 条真实写规则（`advance_time`/`doDaylightCycle`/`doWeatherCycle`/`doFireTick`/`randomTickSpeed`/`pvp`/`doTileDrops`/`doMobSpawning`/`doMobLoot`/`max_block_modifications`/`commandModificationBlockLimit`）、`/locate biome`（存档 attrs + 世界生成混合最近搜索，1024 格）、`/setworldspawn`、`/forceload`、`/tick` 等。
- **真缺（本轮核对/证据）**：
  1. `/data` 写入与非容器 BE：`/data get block`（round 134）与 `merge/modify/remove block`（round 139，仅容器 `Items`：Slot/id/count）已闭合；非容器 BE（告示牌/头颅/横幅等）报 `has no NBT view`、非 Items 字段（计时/名等）与物品额外 NBT 载荷/组件仍只读或不支持；`/execute if data` 已由 round 135、`if loaded`/`if function` 已由 round 136、`if items` 已由 round 137 闭合；`execute align` 与 `store (result|success)` 的 score/bossbar/storage（含命令输出值通道）已由 round 141 闭合（`store without run`、`store block/entity` 明确不支持；其余命令 result 按 SINGLE_SUCCESS 1/0，`/function` void/return 输出值未建模）；`if predicate`、`execute in/on/summon` 仍未支持；
  2. `/gamerule` 其余规则仍无真实执行器：如 `naturalRegeneration`、`doEntityDrops`、`doPatrolSpawning`、`doTraderSpawning` 等（写 → `No live executor`；`doImmediateRespawn` 已由 round 144 真实生效；`keepInventory` 已由 round 142 真实生效；`doWeatherCycle` 由 round 127、`doMobSpawning` 由 round 129、`doMobLoot` 由 round 130、`doFireTick` 由 round 131、`randomTickSpeed` 由 round 132、`pvp` 由 round 133、`doTileDrops` 由 round 140 闭合；`max_block_modifications` 由 round 146 补齐持久化；其中 10 条 live 规则（pvp/doTileDrops/doMobLoot/doMobSpawning/randomTickSpeed/doFireTick/doWeatherCycle/keepInventory/doImmediateRespawn 由 round 145，max_block_modifications 由 round 146）全部持久化到 level.dat 并在重启读回（含重启后 `/fill` 上限实测）；其余规则无执行器、不写回；
  3. `/place feature` 未实现；`/place structure` 仅 jigsaw `start_pool`（旧基线，未逐项复测）；
  4. `bonus_rolls`/函数/条件缺（`/loot insert` 已由 round 138 闭合：真实容器槽位 + 溢出掉落，通用存储 7 类；`loot replace`/`loot fish` 未实现）；`/locate structure` 已由 round 147 支持 13 类主世界地表/固定站点结构（`village_plains`/`desert_pyramid`/`swamp_hut`/`jungle_temple`/`pillager_outpost`/`shipwreck_beached`/`igloo`/`woodland_mansion`/`trail_ruins`/`ruined_portal`/`ocean_monument`/`ocean_ruin_cold`/`buried_treasure`；`#village` 别名；`/execute store result` 存距离；地下/下界/末地及变体明确 `known but not indexed`；`/locate biome` 已由 round 128 扩为 1024 格混合搜索）；`/debug function` 未实现；`/data` 玩家仅只读子集；`/execute in` 未支持、`if predicate` 报错（`if data`/`if loaded`/`if function`/`if items` 已闭合）；`/give`/`/item`/`/summon` 不支持组件/NBT；`/function` 宏参数/`with` 未实现；`/spectate`/`/attribute`/`/ride` 仅玩家；`/forceload`/`/datapack` 仅进程内；`/particle` 复杂 options 拒绝；`/advancement` 无自动触发（以上 4–5 为 12-18 旧基线，未逐项复测，标注以免误报）。

### 2.6 容器扩展

- **已实现**：箱子/双箱、barrel、shulker、工作台、熔炉/高炉/烟熏炉、漏斗、发射器/投掷器、酿造台（GUI：`type=11 count=41`、Data `{0,1}`、组件 49、过时 state 拒、重启持久化、满背包/生存掉落；34 条）、附魔台（16）、铁砧（10）、切石机（对照 vanilla jar）、锻造升级（对照 vanilla jar）、堆肥桶、容器 BE 规则（container 68/68）；`/data get block` 容器 BE 只读 NBT 视图（round 134：真实 hopper `Slot:2b stone×64`+`TransferCooldown:0`、chest `Slot:0b stone×6`；空箱/路径/缩放/非 BE/告示牌/写只读均实测）。
- **缺口**：砂轮、织布机、制图台、信标、讲台、合成器（crafter）、末影箱、命令方块、jigsaw/结构方块、vault、decorated_pot 等 GUI/行为（旧基线，未逐项复测，工具/审计未见实现）；cursor 关窗/断线直接清空（丢物品）；creative 破块不掉内容物；带组件栈（药水 `potion_contents`）破块/掉落按原型 id（组件 `stripped`）；酿造台 BE 为 3 槽模型（vanilla 5 槽，GUI 层已按 5 槽窗口映射）；无 BlockEntity 完整 NBT 同步；静态雪屋/埋藏宝藏箱子无 BE/loot。

### 2.7 红石剩余项

- **已实现**（`2026-12-27-round116-redstone-regression.md`）：线/灯/火把/中继器/比较器/观察者/活塞/粘性/粘液/蜂蜜/QC/支撑/压力板/绊线/阳光/陷阱箱 analog/moving_piston 中间态；155 断言 + animoff 31 + 26。
- **真缺（r116 §4.2，未改）**：
  1. **事件**：`BlockRedstoneEvent`、`BlockPistonExtendEvent`/`BlockPistonRetractEvent`、红石元件右键 `PlayerInteractEvent` 未派发；
  2. **其它电源**：`detector_rail`（需矿车）、`target`（需弹射物）、`lightning_rod`（需雷击）返回 0；`trapped_chest` 仅比较器 analog；
  3. **比较器 analog 未接源**：唱片机、物品展示框、讲台、雕纹书架、幽匿感测体、信标、装饰陶罐、合成器、命令方块、双箱合并、末影箱等；
  4. **比较器缓存无 BlockEntity 持久化**（仅进程内）；
  5. **moving_piston 仅方块状态动画**：移动方块无碰撞/光照/实体推动/移动 BE；无 DESTROY 掉落；失支撑/活塞破坏无掉落；活塞不推方块实体/掉落物；无音效/事件；
  6. **face-sturdy 按默认 state 采样**（slab/stairs/trapdoor 状态差分未建模）；粘液/蜂蜜简化；
  7. 铜灯自然氧化、红石火把/拉杆掉落物实体、`/tick` 调试等未做。

### 2.8 多维度 / 下界 / 末地

- **已实现**：三 store（overworld/DIM-1/DIM1）；下界 5 群系、地形/熔岩海、要塞桥、堡垒遗迹 `(5,5)`、巨型菌、**下界化石 `(14,8)`**；末地地形/外岛/末地城 `(6,6)`/末地船 `(7,6)`/紫颂/黑曜石柱/末地传送门；`end_portal_probe` 17/17（休眠/末影之眼/传送/返回）、`dimension_probe` 14/14、确定性 `(5,5)/(6,6)/(7,6)`；`/setworldspawn` 重启（worldspawn PASS）。
- **缺口**：末影龙/末地折跃门/末地返回传送门机制；下界更多结构/群系细节；`/execute in` 旧基线未支持；维度切换的完整实体/战斗/掉落同步；真实客户端维度切换画面/音效未验证；下界/末地为自研生成非 vanilla 模板。

### 2.9 重型模组兼容

- **已实现/实测**：
  - `screen-heavy`：19/19 root-init、95/95 loaded/initialized、failed=0、skipped=15、discovered=110、mixin-targets=469、RSS 672。
  - `heavy --all`：**13/13 首跑全绿**（r177；r179 收官轮另跑见 §6）：cc-tweaked、artifacts、farmers-delight、magic-vibe-decorations、graveyard、prefab、friends-and-foes、decocraft、big-globe、fish-of-thieves（命令/世界内容）；roguelikedungeons（存档区 diff 验证：diff 25,007、y −60..116、36/36）；streams-reflowing、roadweaver（wire-only）。
  - 真实 `onInitialize` + 进服 + 世界命令/存档 diff；fish 探针加固后连续 r171/r173/r177/r179 首跑通过（`mr_click` 0x12 轮询、烟熏炉 3 次喂料重试、重启 host2 预重试+1536 MiB）。
- **缺口/阻塞**：
  - 2 个 wire-only slug（streams-reflowing/roadweaver）无世界内容可证；13 join 目标≠全部重型生态（旧 100 模组清单/长尾未全跑；15 skipped；Forge/NeoForge/Paper 仅样例）。
  - Mixin 特性仍被跳过（fish 日志：`@ModifyReturnValue handler signature`、`@Redirect into constructor`、`@Inject ...` 等）；无真实 Fabric 客户端连接验证；无客户端渲染/专有内容验证。
  - fish 偶发根因未彻底定位（重启 host2 exit 1 无 JVM 报错；探针预重试/1536 MiB 后稳定）；通过态重试分支未触发。
  - 历史边界：managed placement r148 残留（已由 managed-early 9/9 覆盖 defer/commit 路径）、transfer 槽窗口、`CommandBridge` >7s；`FabricApiClassLoader.java` 为既有未暂存脏文件。

## 3. 无法达成 / 真实阻塞（环境与系统级）

1. **ARM64 机顶盒真机验证 = 0**：全部构建/实测为 Windows x64（`CMakePresets.json` 仅 msvc-x64）；无 ARM64 工具链/真机/1 GiB 长稳；本会话无法获得 ARM64 硬件，因此“在 ARM64 机顶盒可玩”只能给 x64 等价证据 + 代码可移植性说明，不能宣称已验证。
2. **真实图形客户端 / 真实 Fabric 客户端 = 未验证**：全部为协议 bot（774）+ 影子树 + ctypes；无官方 1.21.11 客户端/真实 Fabric 模组客户端进服画面证据（旧轮次 R1–R10 客户端记录为历史，未在本轮复测）；客户端渲染/音效/动画/专有内容未验证。
3. **实体系统规模缺口**：矿车/弹射物/雷击/龙等缺失使 `detector_rail`/`target`/`lightning_rod`/`/ride`/末影龙等无法真实闭合；寻路/战斗 AI/繁殖/交易为独立大系统。
4. **BlockEntity NBT / 组件 / 战利品表**：`/data get block` 容器只读已闭合（round 134），但 `/data` 写（merge/modify/remove block）、非容器 BE NBT、容器物品额外 NBT 载荷、药水等组件掉落、`/give|summon` 组件、结构 loot/BE 仍受“无完整 BlockEntity NBT 写回/通用 BE 树”阻塞；`/fillbiome` tag 需群系 tag 数据源（当前运行时未暴露）。
5. **Mod 生态长尾**：100+ 模组清单/15 skipped/2 wire-only/真实 Fabric 客户端/Forge/NeoForge 仅样例；Mixin 高级特性与 Fabric Networking/`fabric:registry_sync` 未实现。
6. **长稳/规模**：20 回环 bot 曾验证；20 真人/重模组并发、小时级长稳、eMMC 冷读/GC/泄漏未测。
7. **外部依赖**：`J:/MC-chajian` fixture、vanilla server jar 为外部路径（缺则 SKIP）；fixture region `.mca` 未入 git；本机外部资源不可打包进仓库。

## 4. 已闭合清单（round 104–125，防误报）

- 世界生成：下界 5 群系/地形/矿/巨型菌/要塞桥；末地外岛/城/船/紫颂/柱/传送门；13 群系；矿/深板岩/岩浆/池塘/南瓜/树/植被；要塞/末地门/试炼密室/远古城市/女巫小屋/丛林神庙/前哨/船难/雪屋(+地下室)/金字塔/村庄/水井/废墟传送门/矿井/紫晶洞/府邸/古迹/海底神殿/海底废墟/埋藏宝藏/沙漠+下界化石；4 项确定性。
- 命令：86/86 执行器；610 selftest；704 probe；`/place`、`/loot give|spawn|insert`、`/data`、`/execute`、`/function`、`/recipe`、`/fillbiome`（直接 id + `#tag` 68 个群系 tag；round 126）、`/gamerule doWeatherCycle` 真实天气门控（round 127）、`/locate biome` 混合搜索（round 128）、`/gamerule doMobSpawning` 真实自然刷怪门控（round 129）、`/gamerule doMobLoot` 真实击杀掉落门控（round 130）、`/gamerule doFireTick` 真实火方块刻门控（round 131，原生 worldplay 正反对照）、`/gamerule randomTickSpeed` 真实随机刻采样门控（round 132，0/64 正反对照）、`/gamerule pvp` 真实玩家互攻门控（round 133，双 bot 正反对照）、`/loot insert` 真实容器写入（round 138）、`/data get block`（round 134）、`/data merge|modify|remove block` 容器 Items 写回（round 139）、`/gamerule doTileDrops` 真实方块破坏掉落门控（round 140，普通破块+容器 managed-break 双路径，harvest 61/61）、`/execute align` + `store score|bossbar|storage`（round 141，命令输出值通道 + fill/clone/random/get/嵌套 execute 精确 result）、**玩家死亡掉落 + `/gamerule keepInventory`（round 142：真实掉落物实体/清背包/XP 清零/清效果；true 保留背包+XP；尸体不拾取；重生后第二次死亡 0x42 修复）**、**`/tp`/`/spreadplayers` 服务端位置持久化（round 143：Java `/tp` 主动推送 → native tick 采纳 + 连接线程同步；修复静态客户端被 itemdrop 池同步回滚）**、**`/gamerule doImmediateRespawn` 自动重生（round 144：死亡掉落/清背包/清 XP/清效果完成后，0x42 已写出 → 连接线程合成 PERFORM_RESPAWN 发 0x50 帧；keepInventory 组合/可重复/关回手动 0x0B）**、**运行期 gamerule 持久化到 level.dat（round 145：9 条 live 规则关停写回 11 个受管字段 + 启动加载；dimension 探针重启 9 条回读；round 146：`max_block_modifications` 持久化 + 重启后 `/fill` 上限实测——全部 live 规则跨重启保留）**、`/execute if data/loaded/function/items`（round 135–137）、**`/locate structure`（round 147：13 类主世界结构选址 + 生成标记一致性 + `/execute store result` 距离）**、`/setworldspawn`、`/forceload` 等。
- 多维度/末地：3 store、维度测试 14、末地传送门 17、`/setworldspawn` 重启、下界/末地生成 + 确定性。
- 容器/交互：crafing/container(71)/anvil/enchanting/brewing(34 PASS)/stonecutter/smithing/barrel/shulker/hopper/dispenser/brewing BE；`/data get block` 容器 BE 只读 SNBT（round 134）；`/loot insert` 真实容器槽位写入 + 溢出掉落（round 138）；`/data merge|modify|remove block` 容器 Items 写回（round 139）。
- 红石：155 断言 + animoff 31 + managed-early 9；moving_piston 动画、火把烧毁、压力板、绊线、阳光、陷阱箱 analog。
- 世界模拟/流体/火：worldsim（round 131 `fire.dofiretick_*` + round 132 `randomtickspeed.*` 正反对照 + 既有火/观察者断言）、fluids2 12/12；observer 广播；9 项玩法探针（worldsim/fluids2/worldspawn/anvil/enchanting/brewing/stonecutter/smithing + 既有）；mob 16（round 129 `doMobSpawning` 自然刷怪 + round 130 `doMobLoot` 击杀掉落正反对照）。
- 重型：95/95 init、19/19 root-init；heavy 13/13（10 命令/世界 + 2 wire-only + roguelikedungeon 存档 diff）；fish 探针稳定性加固；managed-early 时序修复。

## 5. 证据索引

- 审计：`docs/audits/2026-12-28-round123-gap-inventory-v2.md`、`2026-12-28-round124-igloo-basement.md`、`2026-12-28-round125-fossils.md`、`2026-12-28-round126-fillbiome-tags.md`、`2026-12-28-round127-doWeatherCycle.md`、`2026-12-28-round128-locate-biome.md`、`2026-12-28-round129-doMobSpawning.md`、`2026-12-28-round130-doMobLoot.md`、`2026-12-28-round131-doFireTick.md`、`2026-12-28-round132-randomTickSpeed.md`、`2026-12-28-round133-pvp.md`、`2026-12-28-round134-data-get-block.md`、`2026-12-28-round135-execute-if-data.md`、`2026-12-28-round136-execute-if-loaded-function.md`、`2026-12-28-round137-execute-if-items.md`、`2026-12-28-round138-loot-insert.md`、`2026-12-28-round139-data-block-write.md`、`2026-12-28-round140-dotiledrops.md`、`2026-12-28-round141-execute-store-align.md`、`2026-12-28-round142-death-drops-keepinventory.md`、`2026-12-28-round143-tp-server-persistence.md`、`2026-12-28-round144-immediate-respawn.md`、`2026-12-28-round145-gamerule-persistence.md`、`2026-12-28-round146-maxblock-persistence.md`、`2026-12-28-round147-locate-structure.md`、`2026-12-28-round123-brewing-gap-audit.md`、`2026-12-27-round116-redstone-regression.md`、`2026-12-27-round119-ocean-monument.md`、`2026-12-27-round120-gameplay-probes-regression.md`、`2026-12-28-round121-heavy-hardening-determinism.md`、`2026-12-28-round122-ocean-ruins-buried-treasure.md`、`2026-12-18-complete-gap-inventory.md`（历史）等。
- 证据目录：`build/tmp/lead17/r235-evidence/`（round 146 重型）、`r234-evidence/`（round 146 runner 33/33 + dimension 重启持久化证据）、`r233-evidence/`、`r232-evidence/`、`r231-evidence/`（round 144 重型）、`r229-evidence/`（round 143 runner 33/33）、`r228-evidence/`（round 143 重型）、`r225-evidence/`（round 142 重型 13/13）、`r224-evidence/`（round 142 runner r224 + func-op 单跑）、`r218-evidence/`（round 140 重型）、`r217-evidence/`（round 140 runner/世界生成 + harvest 61/61）、`r216-evidence/`（round 139 重型 13/13）、`r215-evidence/`/`r214-evidence/`（round 139 重型诊断：tick 卡顿 `NOT EXECUTED`、旧断言/socket 抖动）、`r213-evidence/`（round 139 runner/世界生成）、`r212-evidence/`（round 138 重型）、`r211-evidence/`（round 138 runner/世界生成）、`r210-evidence/`（round 137 重型）、`r209-evidence/`（round 137 runner/世界生成）、`r208-evidence/`（round 136 重型）、`r207-evidence/`（round 136 runner/世界生成）、`r206-evidence/`（round 135 重型）、`r205-evidence/`（round 135 runner/世界生成）、`r204-evidence/`（round 134 重型）、`r203-evidence/`（round 134 runner/世界生成）、`r202-evidence/`（round 133 重型）、`r201-evidence/`（round 133 runner/世界生成）、`r200-evidence/`（round 132 重型）、`r198-evidence/`（round 132 重型 r198 + graveyard 加固日志）、`r197-evidence/`（round 132 runner/世界生成）、`r196-evidence/`（round 131 重型）、`r195-evidence/`（round 131 runner/世界生成）、`r194-evidence/`（round 130 重型）、`r193-evidence/`（round 130 runner/世界生成）、`r192-evidence/`（round 129 重型）、`r190-evidence/`（round 129 runner/世界生成 + r190 heavy 12/13 与 decocraft 加固日志）、`r188-evidence/`、`r185-evidence/`、`r183-evidence/`、`r181-evidence/`、`r179-evidence/`、`r177-evidence/`、`r176-evidence/`、`r175-evidence/`、`r173-evidence/`、`r171-evidence/`、`r168-evidence/` 等。
- 复现：`bash tools/server-bench/run_rel.sh --with-worldgen --with-screen --out build/rel-final`；`python -B -X utf8 tools/server-bench/worldgen_probe.py --out build/worldgen-final`；`python -B -X utf8 tools/server-bench/heavy_join_probe.py --all --shadow build/fabric-r12z/classes-real-intermediary`（独立运行）；`python -B -X utf8 tools/server-bench/container_round2_probe.py ...` 等。

## 6. 最终回归（round 147 代码：B4-127 原生 worldgen/jvm_host + Java LocateCommand/probes）

- **runner r236**（低负载，33 项，`20:36:22–20:55:20`，exit 0）：**33/33 PASS，0 FAIL / 0 SKIP**：A 22（end-portal **17/17**、redstone 26/红石 155、worldtime 24、managed-early 9、enchanting 16、worldsim PASS 等）、B 9（selftest **633/633**、command **816/816**、func-op **45/45**、func-nonop 36/36、harvest 61/61、container 71/71、crafting 15、mob 16/16、dimension **21/21**）、C 2（worldgen **226/226**（含 locate structure 66 项）、screen **19/19 root、95/95 init、469、RSS 680**）。详见 `2026-12-28-round147-locate-structure.md` §5.1。
- **heavy `--all` r237**（独立运行，`20:55:39–21:25:46`，exit 0；B4-127 新原生 20:34 部署）：**13/13 首跑全绿**（`failed=[]`，无重试）：artifacts 124.7s、big-globe 238.4s、cc-tweaked 111.2s、decocraft 128.2s（forest/pyramid 真）、farmers-delight 110.1s、fish-of-thieves 253.8s、friends-and-foes 124.8s、magic-vibe 108.5s、prefab 109.6s、roadweaver 111.6s（wire_only）、roguelikedungeons 111.7s、streams-reflowing 110.5s（wire_only）、the-graveyard-fabric 162.8s（`dropped_item_ids=[1549]`，`loot_retry=None`）；均 `root_init=true join=true`；全部 `server.data_command`/`server.loot_command`/`server.fillbiome_command`/`server.place_command`/`server.fillbiome_persist` 通过；模组命令/方块/掉落与 tick/perf/jfr 无回归。
- **上一轮（round 146，B4-126）**：runner r234 33/33（`19:23:22–19:43:04`）；heavy r235 13/13 首跑全绿（`19:43:18–20:12:53`，`failed=[]`，无重试）；详见 `2026-12-28-round146-maxblock-persistence.md` §5。
- **结论**：当前 HEAD（B4-105…B4-124 + B4-125 gamerule 持久化 + B4-126 max_block_modifications 持久化 + **B4-127 `/locate structure`**：runner r236 33/33、worldgen 226/226、command 816/816、selftest 633、dimension 21/21、heavy r237 13/13 首跑）回归结果见上；后续轮次继续追加回归。

## 7. 结论

- **已取得**：主玩法与重型模组的绝大部分“从无到有/从 load 到真实运行”目标已落地并有当前实测：86/86 命令执行器、13 群系 + 27 项结构/特征（含雪屋地下室与 2 类化石）、下界/末地、红石 155 断言、容器/附魔/铁砧/酿造/切石/锻造实测、世界模拟/流体/火、重型 95/95 init + 13/13 首跑进服与真实世界内容（roguelike 存档 diff）。
- **未达成 objective 全量**：世界生成仍为 13 群系/固定站点/静态简化（试炼密室玩法、海底废墟/埋藏宝藏/雪屋地下室/化石的 loot+BE、无原版 64 群系/模板）；`/fillbiome` 已支持 68 个群系 tag（round 126；多成员 tag 为确定性逐 cell 选取，`replace` 过滤仍缺）；红石事件/analog/移动方块碰撞光照/铜灯氧化未补；命令子语法（`/data block`、`/fillbiome` tags、`/gamerule` 4 条、`/place feature` 等）未补；容器长尾与 cursor/组件边界仍在；生物 AI/战斗/流体/物理/随机刻为简化模型；重型 2 个 wire-only、长尾未实跑、Mixin 高级特性、无真实客户端/无 ARM64 真机；fish 偶发根因未定位。
- **阻塞性质**：剩余大项多需 ① ARM64/真实客户端环境；② 实体/BlockEntity NBT/群系 tag 等运行时基础设施；③ 大量独立 AI/渲染/内容工作；非本轮可短时闭合。
- **goal 状态**：**objective 未全量达成，goal 保持 active（不标记 complete）**；本报告即最终差距/阻塞清单与证据索引，供后续轮次/接手者继续。
