# 全量真实缺口总清单（HEAD `c05ac8d`，2026-12-18）

> 口径：以当前代码 + 最新 audits（round16–42）为准，旧文档（12-09~12-15）只作对照。
> 证据来自代码 `path:line`、探针/日志、审计文档；未实测项标“待核实”。
> 分类：**真缺（完全未实现）** / **简化（有实现但语义大幅缩水）** / **显式拒绝（可诊断报错）** / **验证边界（未测/未压测）** / **文档漂移**。
> 生成方式：4 路只读并行审计（Java/Bukkit API、native 玩法、模组兼容、协议/性能/平台）+ 主代理抽查复核。

## 0. 先纠正三条错误/过时陈述

1. **“原版村民 297 报价已可用、堆肥/繁殖既有能力不变”是错误表述**（出现在 round40 审计）。
   实际：`farmer_offers_probe.py` 是**隔离 Fabric 宿主里的交易工厂调用测试（文档明写 “not a world test”）**，
   验证的是 297 条报价数据能生成；游戏内**无村民实体、无交易 GUI、无村民 AI、无繁殖**（`native/src/world/mobs.*` 无
   villager/trade/breed 实现；`McPlayer.openMerchant` 为 UOE；`0x32 merchant_offers` 无发送点）。堆肥桶已实现。
2. **“20 并发未验证”不准确**：20 个**回环协议 bot** 已验证（1 GiB/4 核、60 路红石、128–1024 掉落物、300s、20 TPS，
   `docs/audits/2026-12-14-lite-capacity-limits.md`、`lite-limits.md`）；**未验证**的是 20 个真人客户端 / 带重型模组组合。
3. **“命令缺很多”不准确**：86 个已知命令名**全部**有真实执行器或原生实现（`BuiltinCommandRegistry.java:38-143`），
   只剩下列子分支显式拒绝（见 §2）。

## 1. 玩法系统（native 侧）—— 真缺 / 简化

### 1.1 真缺（完全未实现）
| # | 缺口 | 证据 | 影响 |
|---|---|---|---|
| A1 | **多维度（下界/末地/传送门/维度 tick）**：仅 overworld 单 store；Join Game 下发 3 个维度名仅元数据；`playerdata Dimension≠0` 强制按 overworld 进服；`worldgen`/`leveldat` 排除 `DIM-1`/`DIM1`；无传送门创建/切换、坐标缩放、维度地形、末地龙/返回门；红石/实体/天气均单世界 | `acceptor.cpp:4183-4186`、`worldgen.cpp:433-439`、`join_game.cpp:32-53`、`round31-fillbiome.md:55` | 目标 1 点名项，架构级 |
| A2 | **附魔台 / 铁砧 / 桶 / 潜影盒 / 末影箱 / 砂轮 / 织布机 / 制图台 / 信标 / 讲台 / 合成器(crafter) / 命令方块 / jigsaw / 结构方块 / vault / decorated_pot GUI 与行为**：全部归 `container_other`，只消费右键并打日志 `container (GUI not implemented)` | `play_state.cpp:3264-3283`、`acceptor.cpp:11489-11515,11561-11567` | 大量原版方块不可用 |
| A3 | **生存/战斗数值**：无护甲减伤、附魔战斗效果、暴击、攻击冷却、盾牌、横扫；**无摔落/火焰/溺水/窒息/饥饿掉血**；无自然回血/饥饿消耗/饱和度消耗；无死亡掉落/keepInventory；无经验球/挖矿击杀经验；重生只用世界出生点（无床/重生锚/`/spawnpoint` 个人点） | `acceptor.cpp:6545-6575,11760-11800`、`DamageCommand.java:14-18`、`GameRuleCommand.java:19-29`、`round28`、`worldspawn.md` | 生存循环不成立 |
| A4 | **物品使用**：仅“食物可吃”（nutrition/saturation）；药水/牛奶/蜂蜜/桶/弓/弩/鱼竿/雪球/末影珍珠/三叉戟投掷/打火石/水桶/盾/望远镜等明确 `unsupported`；`RELEASE_USE_ITEM` 无 active-use；**药水效果只做状态/0x82/0x4C/到期，不结算速度/回血/抗火/伤害等**；瞬时药水拒绝 | `Bootstrap.java:2479-2535`、`acceptor.cpp:7189-7495,12144,13665-13675`、`EffectCommand.java:47-65` | 战斗/药水体系缺口 |
| A5 | **生物 AI/生态**：敌对仅 16 格直线追踪+2.2 格近战（无寻路/LOS/跳跃/远程/爆炸/游泳/飞行/骑乘/装备）；自然刷怪固定 4 敌对+4 被动，**不看光照/群系/结构/难度/刷怪笼**；无村民/交易/繁殖/驯服；无箭/弹射物/矿车/船/falling_block/TNT 实体；生物无 metadata/装备/属性同步；mob 受害不派发 Java `EntityDamageEvent` | `mobs.h:5-13`、`mobs.cpp:494-550,1035-1165`、`acceptor.cpp:6911-6915`、`round40` | 原版生物玩法仅最小集 |
| A6 | **方块行为**：门/活板门/栅栏门仅手动右键 `open`，**无红石开关门、无支撑掉落、无形状更新**（栅栏/墙/楼梯/玻璃板连接）；**无 waterlogged/含水方块/海带/气泡柱**；水流无方向/不推实体；重力方块“即时落地”（sand/gravel/red_sand/混凝土粉末，无掉落实体/摔落伤害）；作物仅小麦/胡萝卜/马铃薯/甜菜+橡树苗，无仙人掌/甘蔗/耕地湿润/菌丝/蘑菇/骨粉/下界疣/甜浆果/南瓜西瓜茎/可可；火无雨灭/无 soul fire/TNT 引燃/不烧实体；**无床/睡眠、音符盒、唱片机、地图、旗帜、铁轨/矿车/船、告示牌/吊牌、结构方块、蜂巢/营火/炼药锅交互** | `play_state.cpp:3213-3259,3327-3355`、`worldplay.cpp:1640-1655`、`worldsim.md` §6、`fluids-round2.md:49-54`、`fire-world.md:11`、`blockupdates.h:20-24`、`acceptor.cpp:12997-13002` | 大量原版方块/交互缺失 |
| A7 | **红石 1.21 新元件**：sculk sensor / calibrated sculk sensor / target / lightning rod / **crafter** 未实现；探测/激活/动力铁轨无信号（且无矿车）；比较器输出缓存不持久；**无 Bukkit `BlockRedstoneEvent`/活塞事件**（round41 验证的是协议级方块更新） | `redstone.cpp:1021,4028-4032`、`redstone.h:48-52`、`round41` | 红石剩余真实边界 |
| A8 | **世界生成（原版语义）**：自研 value-noise 地形，仅 6 群系（ocean/deep_ocean/beach/plains/forest/hills），无气候/温度/降水/其余 59 群系；**无结构、无 configured feature、无村庄/矿洞结构/植被**；生成块不主动写回；4×4×4 群系取中心列；flat 不生成；**模组群系/世界生成不参与地形**（仅注册 ID + `/fillbiome` 覆盖） | `worldgen.h:13-20`、`worldgen.cpp:1-22`、`worldgen-p0.md` §3/§6、`round37:86-90` | 目标“动态世界生成”仅 P0 |
| A9 | **方块实体/存档**：告示牌编辑不落盘（重进旧文本）；非容器方块实体无 NBT 更新；物品实体不持久化；玩家属性/药水效果不持久化；实体（除 mobs 侧车）不写区块 NBT；`/data block` 无方块实体 NBT 视图 | `play_state.cpp:3528-3530,3595-3607`、`round25/28/32/35` | 存档完整性边界 |
| A10 | **天气/时间玩法**：雷暴不随机打雷、无闪电；雨不灭火/不影响作物；`setStorm/setThundering` Bukkit API UOE | `worldtime.h:29-31`、`McWorld.java:2499-2511`、`fire-world.md:11` | 天气仅状态与视觉 |
| A11 | **模组实体**：血量恒 20 HP（未读 `createAttributes`）；无模组自定义 AI/装备/交易/繁殖/自然刷怪/寻路/远程/药水；模组实体不参与自然刷怪 | `round40:19-21,89-98`、`mobs.cpp:816-845` | 目标 2 真实可玩缺口 |
| A12 | **模组物品**：仅原型（一律 64 堆叠、无组件；非空组件持久化拒绝；无工具/食物/护甲/药水行为）；模组方块属性/硬度/工具见 §4 | `round17:30-47`、`round42` | 模组物品深度语义 |

### 1.2 简化模型（有实现但非原版）
- **worldgen**：自研噪声/矿点/隧道/橡树；生成块不写回；光照邻区临时生成（`worldgen-p0.md`）。
- **生物 AI/战斗**：直线追踪+1 格台阶+重力+游荡；无寻路/远程/爆炸/游泳/飞行；玩家近战按主手武器表（木石铁钻金下界合金剑/斧、三叉戟 9.0、空手 1.0）；`mobs.dat` 为侧车非区块 NBT（`mobs.h`、`round35`）。
- **worldplay**：水（level 0..7/下落 8、无限水源、干涸）、岩浆（30t 慢扩散、水平 2/4/6）、水岩反应、随机刻作物仅 4 种、树叶腐烂、草蔓延/遮光退化；随机刻非 vanilla 序列；火默认名称子串近似（启用模组时用 Fabric 206 项赔率）（`worldplay.h`、`worldsim.md`、`fire-world.md`）。
- **容器/自动化**：hopper 无六面 `WorldlyContainer` 规则、熔炉侧面燃料槽未做；dispenser 仅放块/丢出（无桶/打火石/骨粉/TNT/弹射物/装备/潜影盒）；酿造仅基础药水/无自定义颜色效果；熔炉/酿造/堆肥/漏斗跨重启已测；堆肥不存剩余刻数（`containers-round1/2`、`composter.md`、`brewing-menu.md`）。
- **交互/放置**：仅 24 种物品有精确放置态（`PlacementStateTable.java:33-42`），其余回退默认态；成对第二半（门/床/高草）放置**待核实**。
- **红石**：元件级较完整（线/灯/拉杆/按钮/中继器/比较器/观察者/活塞+moving_piston/火把烧毁/压力板/绊线/阳光/铜灯/43 种 analog 源）；无活塞移动实体/碰撞/事件；`redstone.h` 顶部“火把烧毁/活塞动画未实现”是过期注释。
- **属性/附魔/经验**：`/attribute` 有 35 属性表+0x81+max_health 服务端生效；其余属性只到客户端；属性不持久；`/enchant` 写组件+兼容/互斥；玩法仅战利品读取 looting/火附加/精准/时运；无耐久/效率/保护/锋利/经验修补；经验仅命令来源（`round28`、`EnchantCommand.java`）。
- **世界边界**：6 个协议包+API+`world_border.dat` 持久化齐全；**服务端移动夹取/越界伤害未发现（待核实）**。
- **天气/时间/出生点**：时间/昼夜/雨/雷状态机+level.dat 读写+同步；`/setworldspawn` 写 level.dat；重生世界出生点。
- **Lite 模式**：低内存调优 profile（JVM 参数、SHM 256MB、worker、光照/缓存/批处理参数），**非玩法子集**；与核心模式同 ABI/包；`ASTRIUM_LITE_WIRE_DEDUP` 才启用红石去重（默认/仅 Lite 走旧路径）。

## 2. 命令子分支（86/86 有执行器，仅下列显式拒绝）

| 命令 | 缺口 |
|---|---|
| `/place` | `feature` 未实现；`structure` 仅 jigsaw `start_pool`，无 `terrain_matching`、processors、碰撞检测、block_entities/entities 应用；jigsaw 简化（`PlaceCommand.java:1903-1907,1955-1960`、`round37:86-90`） |
| `/loot` | `insert` 未实现；`bonus_rolls`/quality/未知条目/函数/条件、`furnace_smelt`、`copy_state/components` 明确报错或回退（`LootCommand.java:230`、`LootTables.java`） |
| `/locate` | `structure` 不支持；`biome` 仅 ±64 已载入扫描（`LocateCommand.java:18-24,65-69`） |
| `/debug` | `function` 未实现；`start/stop` 可用（`DebugCommand.java:87-94`） |
| `/data` | `block` 分支 UOE；玩家仅只读子集；`modify ... string` 源未实现；SNBT 路径不支持复合过滤/引号键（`DataCommand.java:35-52`、`Snbt.java:614-671`） |
| `/execute` | `in` 未支持；`store/align/on/summon`、`if function/items/loaded/predicate` 报错；`if dimension` 仅 overworld 为真（`ExecuteCommand.java:45-56,509,804-826`） |
| `/gamerule` | 仅写 4 条规则（`advance_time`/`doDaylightCycle`/`max_block_modifications`/`commandModificationBlockLimit`），其余 `No live executor`（keepInventory/pvp/doWeatherCycle 等无模型）（`GameRuleCommand.java:19-29`） |
| `/give` `/item` `/summon` | 不支持组件/NBT；`/item` 无 modify；`/place template` 忽略 BE/entity NBT（`GiveCommand:56-101`、`ItemCommand:16-22`、`SummonCommand:43`） |
| `/fillbiome` | 不支持 `replace` 过滤/群系 tag/`^`；仅主世界（`FillBiomeCommand.java:137-140,184`、`round31`） |
| `/function` `/return` `/schedule` | 宏参数与 `with` 未实现（`FunctionCommand.java:52-53`、`CommandFunctions.java:48-50,326`） |
| `/spectate` `/attribute` `/ride` | 仅玩家；无 `@e`/生物/载具（`SpectateCommand.java:25-27,76`、`AttributeCommand.java:79`、`RideCommand.java:20-22`） |
| `/forceload` `/datapack` | 仅进程内不持久化；zip 数据包不支持（`ForceloadCommand.java:18-20`、`DatapackCommand.java:17-19`） |
| 其他 | `/particle` 复杂 options/局部坐标拒绝；`/tps` tickTimes 缺；`/advancement` 仅命令无自动触发 |

## 3. Java / Bukkit / 插件 API 缺口

### 3.1 会阻断玩家/插件真实使用
1. **事件覆盖仅约 16 种**（`BlockBreak/Place`、`EntityDamage/Death`、`AsyncPlayerChat/AsyncChat`、`PlayerCommandPreprocess`、`PlayerInteract/Join/Move/Quit/Respawn`、`ServerLoad`、`WorldLoad/Save/Unload`）；生成树有 268 个 Bukkit 事件 + 101 个 Paper 事件；**注册未接线事件抛 ISE**（`InventoryClickEvent`、`PlayerDeathEvent`、`PlayerDropItemEvent`、`PlayerItemHeldEvent`、`BlockPhysicsEvent`、`SignChangeEvent`、`EntityDamageByEntityEvent` 等），发生在 `onEnable` 未捕获会禁用插件（`SimplePluginManager.java:266-342`、`PluginLoader.java:510-515`）。
2. **Chunk 句柄 / PDC 缺失**：`McWorld.getChunkAt/getChunkAtAsync/...` 全 UOE；`Entity.getChunk` UOE；`addPluginChunkTicket` 恒 false；PDC 仅物品可用，玩家/实体/世界/OfflinePlayer UOE（`McWorld.java:972-1092,1434-1460`、`McEntity.java:881-883,1019-1021`、`McWorld.java:1601-1602`）。
3. **多世界/跨世界传送**：`createWorld/unloadWorld/getRespawnWorld` UOE；`getWorlds` 单例；跨世界 `teleport` 拒绝；`getEnvironment/getCoordinateScale` UOE（`McServer.java:534-551`、`McPlayer.java:3494-3505`）。
4. **BlockData/红石读取 API**：`Block.getBlockData` 除 `getMaterial/clone/getAsString` 外基本 UOE；`setBlockData` 仅取 Material 丢 `[props]`；`breakNaturally` 5 重载、`isBlockPowered/isBlockIndirectlyPowered/getBlockPower` UOE（`BukkitBridge.java:328-398`、`McBlock.java:380-385,466-487,564-583`）。
5. **容器/GUI/会话 API**：`openInventory/getOpenInventory/getItemOnCursor/closeInventory/openWorkbench/openAnvil/openEnchanting/openMerchant`、`InventoryView`、`getEquipment`、`getPing/getAddress/performCommand`（真实玩家）等 UOE（`McPlayer.java:959-960,2119-2120,2681-2682,3232-3416,3651-3656`）。
6. **生命周期语义**：`PlayerQuitEvent` 监听器看到离线玩家（`PlayerRegistry.java:347-353`、`PlayerEventDispatcher.java:196-208`）；`PlayerRespawnEvent.setRespawnLocation` 只日志不生效（`Bootstrap.java:2425-2451`）；`EntityDeathEvent` 掉落/经验修改不回写；无 `PlayerDeathEvent` 派发（`Bootstrap.java:1961-1963`）。
7. **Paper 插件宿主窄**：`JavaPlugin.registerCommand` 4 重载 UOE；`Plugin.getComponentLogger/getSLF4JLogger/getLog4JLogger` UOE；`paper-plugin.yml` 拒绝 `dependencies/bootstrapper/loader/defaultPerm/load` 且不回退 `plugin.yml`；`plugin.yml` 忽略 `softdepend/loadbefore`（`JavaPlugin.java:350-372`、`Plugin.java:59-68`、`discovery.cpp:324-368,414-420,502-515`）。
8. **ServicesManager/经济**：`Server.getServicesManager()`/`Bukkit.getServicesManager` UOE；无 Vault/经济实现（`McServer.java:521-523`）。
9. **NBT/组件命令缺口**见 §2。

### 3.2 显式拒绝的高频/高级 API（UOE 规模）
- grep：`org/bukkit` 源码 130 处抛出点；`com.mcchajian.rt` 918 处（剔除自检/probe/Mixin/mod 后 902）；集中 **`McWorld` 301、`McPlayer` 249、`McServer` 130、`McEntity` 69、`McItem` 68、`McBlock` 29、`McScheduler` 9**。
- 成组缺口：爆炸 15 重载、`generateTree` 5 重载、`rayTrace*`、音效/粒子 API、`setStorm/setThundering`、`getTPS/getTickTimes`、Paper 区域/异步调度器、`World.getGameRuleValue(GameRule<T>)`、主计分板持久化/numberFormat、Player 级 world border、`ItemMeta` 约 70 方法、`ItemStack` 28 方法（ItemFlag/custom_model_data/rarity/food/tool/enchantable/can_break 等）。
- 语义差异：调度器任务抛异常会取消周期任务（Paper 继续并派发 `ServerExceptionEvent`，本实现无该事件）；`PlayerInteractEvent` 仅从破/放块派生（无 PHYSICAL/右键空气/实体交互）；`WorldUnloadEvent` 取消不阻止退出；`PlayerChatEvent` 明确否决；聊天签名/`deleteMessage` UOE；`MessageWire` click/hover 组件 UOE；`PluginDescriptionFile` 的 permissions/commands 为空、description/website/prefix 为 null、save UOE；`Server.reload` 不发现新 jar；`ops.json` 无路径源时 UOE。

## 4. 模组兼容 / 重型包缺口

### 4.1 模组内容进运行时
1. **世界生成不用模组数据**：地形仍为自研 6 群系；模组群系/维度只同步 ID+tags 与 `/fillbiome` 覆盖；bigglobe/biomeswevegone/oh-the-biomes/roguelikedungeons 等不参与自然生成；`/place feature` 未实现。
2. **模组配方不进真实合成/熔炼**：native 配方源仅世界 datapack/vanilla；`RecipeRegistry` 对结果含模组物品的配方整条跳过；`/recipe` 仅原版 1470 条（`main.cpp:2218,2564`、`RecipeRegistry.java:41`、`round33:68`）。
3. **模组方块属性覆盖**：shadow `Block.<init>` 只建 shell、不调 `createBlockStateDefinition`、`Builder.create` 为 cannotDispatch → big-globe 106 块仅 5 块有真实变体；`charred_door/mango_fruit/coffin` 等单 state，`block_state_property` 表回退自身物品（`round42:82-88`）。
4. **硬度/工具未驱动玩法**：`destroySpeed`/`requiresCorrectToolForDrops`/`mineable/<tool>` 已登记，但挖速仍即时破坏、无“工具不对不掉落”（`round42:89-92`）。
5. **模组实体**最小语义：20 HP、无 AI/装备/交易/繁殖/自然刷怪/寻路/远程/药水；击杀仅玩家近战结算（`killed_by_player` 恒 true）；火焰/摔落/命令死因不结算。
6. **模组物品**：仅原型（64 堆叠、无组件；非空组件持久化拒绝）；无工具/食物/护甲/药水语义；`/give` 不支持组件 NBT。
7. **战利品/结构剩余**：模组自定义 condition/function、`furnace_smelt`、`copy_state/components` 不支持/回退；`/place structure` 仅 jigsaw；模板 BE NBT 忽略；`/loot insert` 未实现。
8. **模组注册表同步边界**：静态注册表（block/item/entity_type/fluid/game_event/POI）模组条目在 Update Tags 按客户端静态 id 寻址 → 被跳过并计数（无 `fabric:registry_sync` 载荷）；非网络 tag 不发送；动态条目只发 ID 不校验 JSON；非 core 路径不追加自定义注册表帧（`tags_runtime.cpp:286-293`、`round39:90-99`）。
9. **模组自定义 worldgen/结构/配方/交易数据**：仅数据可读（`/place` 手动放置）；不驱动世界生成、村民交易、配方书、熔炉等。

### 4.2 Mixin / 影子树 / API 面
- **Mixin 跳过规模**：最新大包日志中 `[mod] mixin skipped ...` 500+ 条（子代理统计约 524；按关键词粗计 491 `unsupported` + 84 `skipped` 行）：`@Inject handler signature`（约 204）、`@Inject.at.target`（约 98）、`@At("TAIL")`（约 66）、`@Redirect`（约 35）、`@ModifyArg`（约 19）、`CallbackInfoReturnable`（约 18）、`@Mutable`（约 8）、`@Pseudo`（约 7）、`@ModifyVariable.index`（约 7）、`@At("STORE")`（约 5）、`@ModifyConstant`（约 4）、`@Dynamic`（约 4）、`@Final`（约 3）等；另有 abstract/interface mixin with instance handlers、目标类不在影子树（`screen-3ne47z59/large/screen.log`、`MixinScanner.java:30-32,701`）。
- **影子树/分发表**：r12z 生成源 **17,748 处 `cannotDispatch`（3,583 文件）**；dispatch **38,190 项，仅 2,195 curated（cpp 233 + java_native 1,962），35,995 项 `fn=nullptr`**（`build/fabric-r12z/generate.log:11`；复核一致）。
- **Fabric API 仅最小面**：39 类/241 成员，签名取自 `0.119.9+1.21.5`（重包为 `0.141.7+1.21.11`）；非事件成员抛 UOE（`FabricApiSurfaceData.java:2-3`、`FabricApiSurface.java:29-30,589`）；`ServerPlayNetworking` 仅签名桩；Fabric Networking 真实线缆 codec 未实现；`fabric:registry_sync` 未实现。
- **生态实测面**：Fabric 是唯一真实重型实测生态；Forge/NeoForge 仅样例（`forgeexample/forgeruntime/neomod`；85 类/38 minimal），Paper 插件仅样例（DemoPlugin/DemoGradle/WorldHashProbe）；7 个 client-only Fabric 模块 + 大量 client mixin 跳过（15 skipped = 7 client-only + 8 nested jar）。
- **无真实图形客户端验证重模组**：全部协议 bot / 影子 Java 证据；重模组客户端渲染/客户端专有内容未验证。

### 4.3 规模与验证
- 实际实跑：**32 制品**（19 个 ≥200 类根 + 13 依赖），11,856 类/214.9MB；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0 mixin-targets=254`；`strict root-init=19/19`。
- `heavy_join_probe` TARGETS 13 个 join 目标；round39–42 仅重跑 5 个全绿（big-globe、fish、graveyard、artifacts、friends-and-foes）；其余 8 个（cc-tweaked、farmers-delight、magic-vibe-decorations、streams-reflowing、prefab、decocraft、roadweaver、roguelikedungeons）需回归确认当前全绿。
- **100 重型模组未实跑**：manifest 155 行（3 下载失败）；100 模组清单仅下载/静态分析；重型单根 join 105–202s；屏幕峰值 573 MiB（1024 MiB/4 核、40 tick）。
- 15 skipped 中 client-only 模块、nested jar 等明细见 `screen-r22.log`。

## 5. 协议 / 会话 / 网络缺口

1. **真实 Fabric/Forge 模组客户端无法正确进服**：`fabric:registry_sync` 缺；静态注册表模组条目在 Update Tags 被跳过；Fabric Networking 未实现；未用真实模组客户端验证失败形态。
2. **配置阶段仅 5 包**（EnabledFeatures/SelectKnownPacks/RegistryData/UpdateTags/Finish）；CookieRequest/StoreCookie/Transfer/ResourcePack/CustomPayload/KeepAlive/Ping/CustomReportDetails/ServerLinks/Dialog 无发送点；C→S 仅 SelectKnownPacks/Finish 处理，其余 8 类白名单丢弃且不校验；known packs 5s 超时回退全量 NBT 路径不追加模组注册表（`config_state.h:34-41,88-92`、`acceptor.cpp:740-754,17405-17425`）。
3. **无运行时重配置/tag 热更新**：PLAY 无 `0x74 start_configuration`、`0x84 update_tags`；`/datapack`、`/reload`、注册表变化不重同步客户端（`play_state.h:176-285`、`acceptor.cpp:18620-18650`）。
4. **Clientbound 缺发送点的关键包**（对照 139 个 C→S 实测 dump）：`0x03 award_stats`、`0x0D chunks_biomes`、`0x15 cookie_request`、`0x16 cooldown`、`0x24 explode`、`0x28 mount_screen_open`、`0x2D level_event`、`0x31 map_item_data`、`0x32 merchant_offers`、`0x35 move_minecart`、`0x37 move_vehicle`、`0x38 open_book`、`0x3A open_sign_editor`、`0x3D place_ghost_recipe`、`0x40/0x41 combat enter/end`、`0x45 player_look_at`、`0x47 player_rotation`、`0x62 set_entity_link`、`0x72 sound_entity`、`0x74 start_configuration`、`0x76 store_cookie`、`0x79 tag_query`、`0x84 update_tags`、`0x85 projectile_power`、`0x86/0x87`、`0x88 waypoint`、`0x89/0x8A dialog`、调试类 0x1A–0x1E（部分已核对无发送点，完整口径待复核）。
5. **Serverbound 被忽略**：`0x03 change_difficulty`、`0x05 chat_ack`、`0x09 chat_session_update`、`0x13 container_slot_state_changed`、`0x14 cookie_response`、`0x17 edit_book`、`0x1A jigsaw_generate`、`0x21/0x22 vehicle/boat`、`0x26 place_recipe`（配方书点击无幽灵物品）、`0x2F rename_item`、`0x30 resource_pack`、`0x32 select_trade`、`0x33 set_beacon`、`0x35-0x39` 命令/结构/jigsaw 方块、`0x3D teleport_to_entity`、`0x41 custom_click_action`、`0x01/0x18 tag query`；`0x10` 按钮仅切石机（`acceptor.cpp:15739-15751,15811-15832`）。
6. **已实现包的最小字段**：`0x2E` 粒子仅 `/particle`；`0x73` 音效仅开/关箱、攻击、受伤、`/playsound`（无破坏/放置音）；`0x06` 仅告示牌（吊牌拒绝）；`0x61` 仅物品/玩家 health+姿态；`0x82/0x4C` 仅在线玩家；`0x64` 装备以玩家为主；生物仅 Add Entity/坐标/转头/受伤/移除，无 metadata/装备/属性；`0x44` 仅 4 动作；无地图/书/告示牌编辑/交易/信标/命令方块/结构方块/载具交互。
7. **自定义载荷**：仅 Bukkit 插件通道 `minecraft:register/unregister` + 已订阅 channel 转发；未知 channel 忽略；无 `minecraft:brand`/`fabric:*` 消费；Fabric Networking codec 未实现（`acceptor.cpp:15212-15360`）。
8. **认证/加密**：离线默认；online-mode RSA/AES-CFB8/sessionserver 仅 Windows BCrypt+WinHTTP；非 Windows RSA 生成失败；性能/容量测试全离线无加密（`crypt.cpp:5-6,540-592,794+`、`acceptor.cpp:16496-16507`）。
9. **协议偏差**：Paper 不发 chunk batch 而本实现发 0x0C/0x0B（有意保留 vanilla 语义）；未用 `0x00 bundle_delimiter`；R2 严格比较仍有 44 个地形编码指纹差异；`0x29` 包名漂移（代码称 Entity Action，实测 `player_command`）待真客户端确认。

## 6. 平台 / ARM64 / 性能 / ABI / 规模

1. **ARM64：验证为 0**。`CMakePresets.json` 仅 msvc-x64；`build-native.ps1` 仅两档；CI Windows 全量、Ubuntu 仅 native 构建+生成器+G2 且跳过 G1；无 ARM64 preset/runner/工具链/真机；`arm64_lite.py` 仅脚本（要求 Linux aarch64 + 预置 cgroup v2，limit 检查仅用模拟文件跑 6/6）；目标机顶盒 64GB eMMC/1GiB 未测。
2. **非 Windows 平台硬缺口**：online-mode RSA/会话仅 Windows；POSIX 分支未做运行验证。
3. **规模/并发验证**：20 回环 bot 通过（Lite、无重模组、4×4 flat、300s、20 TPS、P99≈28–29ms、峰值提交≈200MiB；1024 掉落物/76 灯 233MiB）；**20 真人未测**；**20 玩家 + 重型模组混合未测**；**100 重型模组未测**；4096 并发满载未端到端压测；慢客户端/背压/outbox 满/部分写失败/并发进退服未专项测。
4. **性能/稳定性**：长稳最长 10 分钟（无小时/天级、无反复重启/重载、无 GC/堆/元空间/native 侧车泄漏测试）；无长距离跑图/区块流式/磁盘冷启动/eMMC 冷读；无故障注入（分配失败/延迟堆满/磁盘满）；共享内存真实争用仅合成 4 线程 relight；50ms 单帧目标未全场景满足（首批亮灯/多灯首屏曾超 50ms；优化后 76 灯 P99 34–43ms 仍偶发 over50）；平均 20 TPS 掩盖尖峰；**默认非 Lite 模式压力路径存在既有失败**（`arch-complete.md:41`、`lite-lamp-capacity.md:47`）；Release 基线是 12-13 口径且 CDS 未命中，round16–42 后未重基线；最新 heavy-r22 峰值内存未记录。
5. **线程模型**：tick 主循环单线程 C++ 驱动 Java；并行仅区块装载/写回、光照批、读盘；A5 工作窃取/区域化 tick/迁移仅计划未实现；网络每连接线程 + outbox（64MiB 上限）+ writer 池默认 2。
6. **ABI/布局**：Bridge ABI v1、写通知环 v1、侧车布局单源（combat ABI2/ext ABI1/itemdrop ABI4）与版本/magic 校验在；**风险**：`gen_layout.py --check` 未接入 CI/`ci-local.ps1`；文档漂移（`entity-pool-v1.md` 写容量 64、`McEntity.java:93` 注释 512 vs `sidecar_layout.json` 4096）；`--shm-max-mb` 不含 17.2MiB BSS/堆/线程栈。
7. **重载/运维**：`/reload` 只重载既有 manifest 不发现新 jar；`/datapack` 仅进程内；`/forceload` 不持久化。

## 7. 已闭合（防止误报，简述）

- 命令 86/86 有执行器（83 执行器对象+别名）；`/place template|jigsaw|structure`（仅 feature 缺）、`/loot give|spawn`、`/data storage+玩家只读`、`/execute` 核心、`/function|return|schedule`、`/tick`、`/datapack`、`/recipe`、`/attribute`（玩家）、`/spectate`、`/transfer`、`/debug start|stop`、`/fillbiome`、`/setworldspawn`、`/publish`、`/jfr|perf|timings`、`/random`、`/ride`、`/stopsound|particle` 等均已实现（旧“21 个占位/缺 26 命令”过期）。
- 重型：fish Fabric-ASM、big-globe AutoCodec、moderner-beta、接口 mixin、frostiful/critters/biomeswevegone 等已解；`loaded=95 initialized=95 failed=0`、`strict root-init=19/19`（旧 0/19、18/19 过期）。
- 容器：箱子/双箱/工作台/熔炉族/漏斗/发射器/投掷器/酿造/切石/锻造/堆肥 已实现并实测（57/57、24/24、10/10、32/32 等）。
- 红石：26/26（moving_piston 动画）、50/50（火把烧毁/日光/压力板）、44/44（绊线等）、analog 1817/1817。
- 世界：区块读写/写回、worldgen 59/59、流体 12/12、worldsim、火 206 项钩子。
- 模组世界层：模组方块/物品/实体进运行时、持久化、战利品表、Registry Data/Update Tags 动态同步、多变体 state（5 块 big-globe）、block_state_property/match_tool 等。
- 协议/客户端：官方 1.21.11 原版客户端 R1–R10 三端进 PLAY（首屏/区块/光照/移动/破放块/箱子/掉落/聊天/命令/时间天气/边界/难度/重连/多玩家）；AstriumClient 外部模组通信 1,866 帧三端一致；但 12-14 后新增能力未用官方客户端复测（待核实）。
- 性能/ABI：20 回环 300s 20 TPS、1024 掉落物/76 灯、700 玩家注册、ABI/布局单源、光照/区块/写回字节差分通过。

## 8. 待核实（避免误报）

- 世界边界服务端移动夹取/越界伤害是否存在；门/床/高草等双格方块第二半放置；比较器读双箱合并；`/locate structure` 当前状态。
- `/fillbiome` 对 round39 后模组群系的 wire id 支持；non-core 包客户端同步。
- 最新 HEAD 用官方 1.21.11 客户端全流程复测；真实正版 online-mode 端到端与加密性能；真实 Fabric/Forge 模组客户端失败形态。
- 100 模组清单与 32 制品包的关系及是否有全量实跑记录。
- 真实 Forge/NeoForge/Paper 插件（非样例）实测。
- `0x29` 包名/字段与真实客户端行为；Clientbound 缺失包清单完整口径（以 `compact_ids.txt` 重新全量对照）。
- `heavy_join_probe` 其余 8 个 join 目标当前是否全绿。

## 9. 建议批次（与用户六项对应）

| 批次 | 内容 | 覆盖缺口 |
|---|---|---|
| **B1** | 附魔台 + 铁砧 + barrel/shulker/ender chest 等 GUI；物品使用扩展（药水/桶/投射物）；药水效果结算；生存数值（护甲/摔落/火/溺水/饥饿/回血/死亡掉落） | A2–A4 |
| **B2** | 多维度（多 store + `/execute in` + 传送门切换 + 维度 chunk 流 + 维度 tick）+ 世界生成扩展（结构/feature/更多群系/模组群系） | A1/A8 |
| **B3** | 模组方块：shadow 生成层 `createBlockStateDefinition` 织入、挖速/工具门控；模组实体血量/装备/交易/自然刷怪；模组配方入合成/熔炼；模组世界生成 | A11/A12 + §4.1 |
| **B4** | Mixin 能力扩展（@Inject 签名/at/TAIL、Redirect、ModifyArg/Variable/Constant、abstract/interface mixin）、shadow `cannotDispatch` 收敛、Fabric API 面、`fabric:registry_sync`；协议缺包（map/book/sign/merchant/combat/vehicle/level_event/cooldown 等）；命令子分支（/place feature、/locate structure、/data block、/execute in、/gamerule 等） | §4.2/§5/§2 |
| **B5** | Bukkit 事件覆盖/Chunk 句柄/PDC/BlockData/容器 API/生命周期语义/Paper 宿主；ARM64 构建+真机；20 真人/重型包、100 模组、长稳/泄漏/性能重基线；文档漂移清理 + 旧审计纠错 | §3/§6 |
