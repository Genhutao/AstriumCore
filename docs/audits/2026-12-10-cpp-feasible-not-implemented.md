# C++ 可行性但未实现 —— 293 条 UOE/桩的逆向审计（2026-12-10）

> 审计方：`cpp-gap-audit`（独立审计，**全程只读**；写域仅 `docs/audits/**`）
> 输入：`build/api-surface/uoe-list.txt`（293 条不同 UOE）、`coverage.md`、`B1-报告.md`、
> `docs/C++优先准则与搬运度矩阵.md` §2/§3/§7/§9、`native/src/**`、`native/gen/**`、`java/rt/src/**`
> 命题：不是"有多少没实现"，而是**其中有多少本来可以在 C++ 做却没做**。

---

## 1. 结论摘要

| 判定 | 条数 | 含义 |
| --- | --- | --- |
| **A. C++ 可直接实现** | **66** | 数据/逻辑 native 侧**已存在**，只差暴露/接线 → **真缺口** |
| **B. C++ 需新建子系统** | **149** | native 无数据，需造新模块（光照/红石/AI/配置/调度…） |
| **C. 应留在 Java** | **63** | 纯 Java 语义（集合/字符串/枚举/事件机制/线程身份）；搬去反而慢 |
| **D. 结构性不可行** | **1** | 依赖 JVM ClassLoader 机制（`registerInterface`） |
| 小计（四类） | **279** | |
| **P. 进行中（单独标注，不计入四类）** | **14** | ItemStack 依赖 9、Vector 依赖 5（`Vector.java`/`ItemStack.java` 已落盘）；HandlerList 11 条已派归 C ⏳ |
| 合计 | **293** | A+B+C+D+P = 293 |

**一句话**：293 条里约 **22.5%（66 条）的 native 数据已经躺在仓库里**——版本串甚至已经由 C++ 写进环境变量
（`native/src/host/main.cpp:903-907`）而 Java 侧仍在抛 UOE；方块 flags/hardness 已在生成表里
（`native/gen/block_registry.gen.cpp:2362-2364`）却没有任何访问器；配方/数据包/插件 jar 在宿主启动时已经解析完
（`main.cpp:862/867/881`）但结果只 `printf` 后丢弃。**这是"缺接线"，不是"缺能力"。**

> **口径声明**：`uoe-list` 是去重快照（"不同 UOE"293 条）；实际 `throw new UnsupportedOperationException` 有 **370 处**
> （`McServer.java` 单文件 184 处）。本审计逐条判定 293 条；未进清单的同类缺口在 §6 单列。
> P 类按任务要求**不重复计入** A，也不进 TOP_GAPS。

---

## 2. A 类逐条表（最重要：66 条，按证据分组）

列说明：「现有数据/API」全部标注 native 侧文件:行号；「缺什么」是 A 类成立的关键——只差这一层。

### 2.1 Server / McServer（A=45：McServer 41 + Server 接口 4）

| 方法 | 现有数据/API（文件:行号） | 缺什么 | 工作量 |
| --- | --- | --- | --- |
| `getVersion` / `getBukkitVersion` / `getMinecraftVersion`（3） | **宿主已导出**：`main.cpp:903-907` `_putenv_s("MCCHAJIAN_MC_VERSION"/"MCCHAJIAN_API_VERSION")`；`main.cpp:152-153` 默认值 | Java 侧读 `System.getenv`（UOE 在 `McServer.java:137/141/145`）；C++ 侧 0 改动 | 0.2 人日 |
| `getPort` / `getIp`（2） | `acceptor.h:47` `port()`；`acceptor.h:32` 构造；`main.cpp:929-937` 取端口并打印；`acceptor.cpp:313` bind `INADDR_ANY`(=0.0.0.0) | 端口/绑定地址经 env（仿 `MCCHAJIAN_MAX_PLAYERS` `main.cpp:912-920`）传给 Java；`McServer.java:153/165` | 0.3 人日 |
| `getMotd` / `motd` / `setMotd`（3） | `net/status.h:28` `description` = MOTD，**SLP 正在用**（`acceptor.cpp:559`）；`status.h:24` version_name | 加 `--motd` → env → Java（`McServer.java:633/637`）；C++ 结构体已存在 | 0.5 人日 |
| `getCurrentTick` / `getTPS` / `getAverageTickTime` / `getTickTimes`（4） | tick 号：`NativeBridge.java:48` `native long readTicks()`（bridge header `tick_index`，`main.cpp:987`）；tick 循环/计时：`main.cpp:966-1027`（`steady_clock`）；`version.h:5` `kTickMs=50` | `getCurrentTick` 转发 1 行；TPS/tickTimes 需在 native 循环里记 100 tick 环形缓冲（~50 行）+ env 导出 | 0.5–1 人日 |
| `isStopping` / `isPaused` / `allowPausing` / `shutdown` / `restart` / `isTickingWorlds`（6） | 主循环状态机：`main.cpp:969-1027`；世界已挂载标志：`StoreView.isAttached()`（`main.cpp:771-780` 写 `MCCHAJIAN_STORE_VIEW`） | 状态原子位 + env/1 JNI + Java getter；`restart` 用 re-exec（`CreateProcess`/`execv`） | 1 人日 |
| `getPluginsFolder` / `getUpdateFolder` / `getUpdateFolderFile` / `getWorldContainer`（4） | `main.cpp:139` `std::string plugins_dir`（`--plugins`，`main.cpp:265-266`）；运行根目录 = 进程 cwd（`Options` 相对路径 `main.cpp:122-124`） | 把 `plugins_dir`/cwd 经 env 传出；update 目录 = plugins/update | 0.3 人日 |
| `getOnlineMode` | `login.h:4`「**只实现 online-mode=false 离线模式**」；离线 UUID 实现 `login.cpp:198` | 返回 false 是**真实实现状态**（非编造）；接 `--online-mode` 后转配置 | 0.2 人日 |
| `getRegistry` | `registry/api.h:15-23`（名字/flags/light/filter）+ `registry/state.h:26,55-58`（state↔block 表）+ `BlockRegistry.java:63-65`（Java 侧已有两表基址） | Java `org.bukkit.Registry` 门面（枚举/键）包在已有表上；C++ 侧零新数据 | 1 人日 |
| `getWorld(Key)` | `Bootstrap.java:157` 建 `McWorld`；`McServer.java:324/329` 的 String/UUID 重载**已实现** | Key→String 后复用已实现路径（1 行） | 0.1 人日 |
| `getEntity` | 实体池：`bridge/entitypool.cpp` 槽布局 48B（id/type/x/y/z/health/dead，注释 :39-47）；`main.cpp:797` 导出 `MCCHAJIAN_ENTITY_POOL`；Java 已直读 `entity/McEntity.java:96` | 槽内补 16B UUID（或 Java 侧 slot↔UUID 映射）+ `getEntity(UUID)` 查池 | 0.5 人日 |
| `createBlockData`（4 重载合并 1 条） | `registry/state.h:26` `mc_reg_state_of(block,keys,vals,n)`（字符串→stateId 已有）；`state.h:55-58` default-state 表 | Java `BlockData` 壳（L2 类型）+ 调 `mc_reg_state_of`；**解析逻辑 native 已写好** | 0.5 人日 |
| `addRecipe` / `clearRecipes` / `getCraftingRecipe` / `getRecipe` / `getRecipesFor` / `recipeIterator` / `removeRecipe` / `resetRecipes` / `updateRecipes`（9 + Server 接口 `addRecipe`/`removeRecipe` 2 条重复条目） | **C++ 已解析配方**：`datapack/recipe.h:36` `mc_datapack_load_recipes`；`main.cpp:867-880` 启动时真跑、只打印前 3 条 | native 持久配方表（现在只填调用方数组）+ JNI 导出 + Java `Recipe` 壳；匹配逻辑留 C++ | 2 人日 |
| `getDatapackManager` / `getTag` / `getTags` / `getLootTable`（4） | `datapack/datapack.h:31` `mc_datapack_scan`（`main.cpp:862` 已跑）；`pack.h:41` 逐文件遍历回调；`json.h` 完整只读 JSON 解析器 | 在遍历结果上补 tag / loot_table 解析（JSON 解析器已有）+ Java 门面 | 3 人日 |
| `getServerTickManager` | `version.h:5` `kTickMs` + 主循环 `main.cpp:966`（tick 率由 C++ 独占） | TickManager 门面（setTickRate 改 native 循环） | 0.5 人日 |
| `Server.Spigot.restart` | 同 `restart`（`main.cpp:969` 循环） | 同 restart | 计上 |
| `Server.getWorld` | `McServer.getWorld(String/UUID)` 已实现（`McServer.java:324/329`）；`Server.java:125` 接口缺默认实现 | 接口 default 转发 `BukkitBridge.server()` | 0.1 人日 |

### 2.2 Block / McBlock / BlockPlaceEvent（A=9）

| 方法 | 现有数据/API（文件:行号） | 缺什么 | 工作量 |
| --- | --- | --- | --- |
| `Block.getDestroySpeed` / `McBlock.getBreakSpeed`（2） | **硬度已在生成表**：`gen_registry.py:125-126` 把 hardness 以 IEEE754 写入；`block_registry.gen.cpp:2362-2364` `struct Attrs{flags,light,hardness_bits}`（如 stone=0x3FC00000=1.5） | `api.h` **没有 hardness 访问器**（只有 flags/light/filter，`api.h:21-23`）→ 加 `mc_reg_hardness()` + Java 读；工具速度用 items.json/enchant | 0.5 人日 |
| `McBlock.isSolid` / `isCollidable` / `isPassable` / `isBuildable`（4） | **flags 位已生成**：`api.h:17-20` `TRANSPARENT/SOLID/DIGGABLE`；`gen_registry.py:118-122`（boundingBox!=empty→SOLID）；`block_registry.gen.cpp:4822` `mc_reg_flags` 已实现 | C++ accessor 已存在（`mc_reg_flags` 已实现），**Java 侧无任何读路径**（无 JNI/env）→ 暴露 1 个函数即可 | 0.5 人日 |
| `McBlock.getState` / `BlockPlaceEvent.getBlockReplacedState`（2） | stateId 现成：`WorldView.rawState` / `StoreView.getState`（`McBlock.java:112-116` 已在用例如 `getType()`）；`state.h:31-40` 正反查 | `BlockState` 壳（L2 Java 对象）包 stateId；**数据不需要新造** | 0.5 人日 |
| `McBlock.rayTrace` | 世界数据：`storeview.h`/`WorldView` 读块；注册表：`api.h`/`state.h` | C++ DDA 体素射线（~120 行，`FluidCollisionMode` 用 flags/liquid 判定）；属于"世界计算"必须 C++ | 1.5 人日 |

### 2.3 Location / 实体查询 / 事件 / 插件（A=12）

| 方法 | 现有数据/API（文件:行号） | 缺什么 | 工作量 |
| --- | --- | --- | --- |
| `Location.getNearbyEntities` / `getNearbyEntitiesByType` / `getNearbyLivingEntities` / `getNearbyPlayers`（4） | 实体池已有坐标：`entitypool.cpp` 槽 +8/+16/+24 为 `f64 x/y/z`；`main.cpp:797` 已导出基址 | native 侧加"球/盒半径扫池"（64 槽，~60 行）或 Java 直读内存（仍是 C++ 数据）；现在 Java 侧 `McWorld` 同类方法返回 `emptyList()` | 1 人日 |
| `EntityDamageEvent.getDamage` | 事件对象**已存 `amount`**（`EntityDamageEvent.java:77,98-104`：`getFinalDamage()/setDamage()/getDamage(BASE)` 都已实现） | 只是 `getDamage()` 没转发 `amount`（1 行） | 0.1 人日 |
| `EntityDamageEvent.getEntityType` / `EntityDeathEvent.getEntityType`（2） | `McEntity.getType()` 真实实现（`McEntity.java:118/253-257` type→EntityType）；实体池 +4 存 type | 事件的 entity 字段→`entity.getType()`（2 行） | 0.1 人日 |
| `Plugin.getDataPath` | 插件名来自 C++ 扫描：`plugin/discovery.h:33-42,47`（`mc_plugin_meta.name`，`main.cpp:881` 已解析） | 插件目录/name → `plugins/<name>/`（依赖 §2.3 插件接线） | 0.2 人日 |
| `SimplePluginManager.loadPlugin` / `loadPlugins`（2） | **C++ 已完成一半**：`plugin/discovery.h:47` `mc_plugin_parse_jar`、`:51` `mc_plugin_scan_dir`（递归扫 jar + plugin.yml + depend）；`plugin/zip.h` 可 `mc_zip_extract` 取 class 字节；`main.cpp:881-891` 已跑 | JNI 导出 `mc_plugin_meta[]` → Java `PluginDescriptionFile`；Java 侧 `URLClassLoader` 定义类（classloading 属 L2 必留 Java）；`SPM.java:269/273/277/281` | 2 人日 |
| `SimplePluginManager.isTransitiveDepend` / `isTransitiveDependency`（2） | plugin.yml `depend[]` 已被 C++ 解析（`discovery.h:38-39`，`main.cpp:889-891` 打印） | 依赖图传递闭包（C++ 或 Java 均可；数据已就绪） | 0.5 人日 |

---

## 3. B 类清单（149 条：C++ 可做，但 native 侧**无数据**，必须新建子系统）

| 子系统 | 条数 | 覆盖 UOE | 现有基础 | 预估 |
| --- | --- | --- | --- | --- |
| 服务器配置源（server.properties / paper 配置） | 56 | `getViewDistance`/`getSimulationDistance`/`getSpawnRadius`/`getSpawnLimit`/`getTicksPer*Spawns`（12 条生成上限/间隔）/`getAllowEnd`/`getAllowNether`/`getAllowFlight`/`isHardcore`/`getWorldType`/`getResourcePack*`/`Spigot.getXxxConfig`… | **全仓无 server.properties 解析**（grep 零命中）→ 新建配置模块（键值解析很小，但要设计"配置→C++ 行为"通路） | 2–3 人日 |
| 方块行为引擎 | 28 | `McBlock.tick`/`fluidTick`/`randomTick`/`canPlace`/`applyBoneMeal`/`getLightLevel`/`getLightFromSky`/`getLightFromBlocks`/红石 4 条/`getBiome`/`getTemperature`/`getHumidity`/`getBoundingBox`/`getCollisionShape`/`getPistonMoveReaction`/`isBurnable`/`isReplaceable`/`isSuffocating`/`getSoundGroup`… | blocks.json **没有**这些字段：boundingBox 只有 `block`/`empty` 两值（无楼梯/台阶/活板门形状），无 burnable/replaceable/suffocating/piston/sound 字段 → 须从 vanilla 数据挖掘造表 | 光照+红石+碰撞形状各 5–10 人日 |
| 玩家数据（档案/封禁/白名单/OP/离线/存档） | 15 | `getBanList`/`getBannedPlayers`/`getIPBans`/`banIP`/`unbanIP`/`getOperators`/`getWhitelistedPlayers`/`hasWhitelist`/`setWhitelist`/`reloadWhitelist`/`getOfflinePlayer*`/`savePlayers`/`isEnforcingSecureProfiles` | 无玩家数据目录/JSON 存储；**但 `datapack/json.h` 解析器可复用** | 3 人日 |
| 消息 / Adventure / Messenger | 8 | `broadcast`×3、`sendPlainMessage`/`sendRichMessage`、`getMessenger`、`getServerLinks`、`shouldSendChatPreviews` | 无聊天组件/收件人模型 | 3 人日 |
| 调度器 / region 线程 | 4 | `getScheduler`/`getAsyncScheduler`/`getGlobalRegionScheduler`/`getRegionScheduler` | tick 循环在 C++（`main.cpp:966`），但**任务注册/延迟/重复/异步语义**需新模块，回调面是 Java `Runnable`（L2） | 5 人日 |
| 世界管理 / 边界 / 区块 / 结构 | 5 | `createWorld`/`unloadWorld`/`createWorldBorder`/`createChunkData`/`getStructureManager` | store 只有已生成块，无区块生命周期/生成器；无多世界/结构 | 5–8 人日 |
| BossBar / 计分板 / 地图 / 进度 / 交易 / 药水 / 物品栏 / 实体工厂 / AI | 21 | `createBossBar`/`getBossBar(s)`/`removeBossBar`、`getScoreboard*`、`getMap`/`createMap`/`createExplorerMap`、`getAdvancement`/`advancementIterator`、`createMerchant`/`getPotionBrewer`/`createInventory`/`getItemFactory`、`getEntityFactory`/`getMobGoals`、`createProfile*` | 全无；均为独立子系统 | 每项 3–10 人日 |
| 重载 / 资源更新 / 转移 / Paper 配置 | 6 | `reload`/`reloadData`/`reloadPermissions`/`updateResources`、`isAcceptingTransfers`、`getServerConfig` | datapack 扫描有（`datapack.h:31`），但"热重载/资源下发/转移"链路无 | 3 人日 |
| 掉落/破坏系统 | 1 | `Block.breakNaturally`（无 ItemStack 版） | blocks.json 有 `drops`/`harvestTools`（gen 未生成），但"破坏→掉落物实体→进背包"链路不存在 | 3 人日 |
| Location 语义缺子系统 | 5 | `createExplosion`、`getChunk`、`isGenerated`、`toHighestLocation`×2 | 无爆炸/高度图/区块生成 | 3 人日 |

> 小计：56+28+15+8+4+5+21+6+1+5 = **149** ✅（与 §1 B=149 一致）。
> 「21」的精确构成：BossBar 4 + 计分板 2 + 地图 4 + 进度 2 + 药水 1 + 交易 1 + 物品栏/物品工厂 2 + 实体工厂 1 + AI 1 + 玩家档案 3 = 21。
> B 类的共同点：**不是"没接线"，是"native 没有这份数据/规则"**。判定依据是逐项查证过的缺失字段
> （blocks.json 字段清单、全仓无 server.properties、无光照/红石/爆炸模块），不是"现在没有现成 API"。

---

## 4. C/D 类简表（63+1 条：为什么不该搬）

| 类别 | 条数 | 代表方法 | 判定依据 |
| --- | --- | --- | --- |
| Location 值运算（Rotation 等） | 6 | `add/subtract(Location,dx,dy,dz)`、`addRotation/getRotation/setRotation/subtractRotation(Rotation)` | 纯值语义数学（§3 矩阵 J 类 L2 API 面）；搬 C++ 反而每次多一次边界开销 |
| McBlock 旧版/字符串语义 | 2 | `getData`（legacy byte data）、`getTranslationKey` | 现代 state 模型无 legacy data 对应（强推=编造值）；translationKey 是字符串拼接 |
| McBlock 流体判定 | 1 | `isLiquid` | Material/名字语义，Java 侧名单判断即可；无 native 聚合数据需求 |
| Java 事件机制（**已派 ⏳**） | 11 | `Event.getHandlers`、`BlockBreakEvent/BlockPlaceEvent/EntityDamageEvent/EntityDeathEvent/PlayerJoinEvent` 的 `getHandlerList/getHandlers` | HandlerList = Java 监听器表，属事件桥（§4.2 裁决）；api-surface 遗留、即将派 |
| 权限系统 | 16 | `SimplePluginManager.addPermission/getPermission/getPermissions/subscribeTo*/getDefaultPerms/unsubscribe*…` | 纯 Java 集合 + 插件对象；native 无数据可提供（搬去 C++ 无收益） |
| 插件生命周期/事件注册/timings | 6 | `enablePlugin/disablePlugin/disablePlugins/clearPlugins`、`registerEvent`、`useTimings` | `onEnable`/`onDisable` 必须调 Java 插件方法（L2 插件宿主） |
| 命令/控制台/服务/Unsafe/图标/线程身份（McServer 侧） | 17 | `getCommandMap/getHelpMap/dispatchCommand/selectEntities/getConsoleSender/createCommandSender/suggestPlayerNames/getServerIcon/loadServerIcon/getUnsafe/getServicesManager/isPrimaryThread/isGlobalTickThread/isOwnedByCurrentRegion…` | Brigadier 不搬（§7 反模式）；图像=BufferedImage；线程身份=Java `Thread` 比较 |
| Server 接口 region 判定 | 1 | `Server.isOwnedByCurrentRegion` | 同线程身份（单 tick 线程下=primaryThread） |
| 插件日志 | 3 | `Plugin.getComponentLogger/getLog4JLogger/getSLF4JLogger` | slf4j/log4j 是 Java 日志实现 |
| **D 结构性不可行** | 1 | `SimplePluginManager.registerInterface(Class<? extends PluginLoader>)` | 注册的是 JVM ClassLoader 加载器，C++ 侧无对应概念 |

---

## 5. 最该先补的 10 条（按"收益/工作量"排序）

| # | 补什么 | **已经有 X（文件:行号），只差 Y** | 解锁 | 工作量 |
| --- | --- | --- | --- | --- |
| 1 | `getVersion/getBukkitVersion/getMinecraftVersion` | 已有 `main.cpp:903-907` 把 `MCCHAJIAN_MC_VERSION/API_VERSION` 写进环境变量；只差 Java `System.getenv`（`McServer.java:137/141/145` 仍 UOE） | 3 条 | 0.2d |
| 2 | `getPort` / `getIp` | 已有 `acceptor.h:47` `port()`、`acceptor.cpp:313` bind 地址、`main.cpp:929-937` 取用；只差 env 传值 | 2 条 | 0.3d |
| 3 | `getCurrentTick` | 已有 `NativeBridge.java:48` `native long readTicks()`（bridge header `tick_index`）；只差 1 行转发布 | 1 条 | 0.1d |
| 4 | 方块属性族 `isSolid/isCollidable/isPassable/isBuildable`（+Material 壳） | 已有 `registry/api.h:21-23` `mc_reg_flags/light_emit/filter_light`、`block_registry.gen.cpp:4822` 实现、`gen_registry.py:118-122` 生成；只差 **JNI/env 暴露 + Java 读路径**（数据与 C++ accessor 均已就绪） | 4 条 UOE + ≥4 个 Material 壳 | 0.5d |
| 5 | `getDestroySpeed/getBreakSpeed` | 已有 hardness 数据 `gen_registry.py:126` + `block_registry.gen.cpp:2362-2364`（如 stone=0x3FC00000(=1.5f)）；只差 **`api.h` 缺一个 hardness 访问器** | 2 条 + Material 属性 | 0.5d |
| 6 | `getMotd/motd/setMotd` | 已有 `net/status.h:28` `description`（MOTD）且 SLP 正在用（`acceptor.cpp:559`）；只差 `--motd` → env → Java | 3 条 | 0.5d |
| 7 | `getOnlineMode/isStopping/shutdown/isTickingWorlds/allowPausing/isPaused` | 已有 `login.h:4`（只实现离线模式，值真实）、主循环 `main.cpp:969-1027`、`MCCHAJIAN_STORE_VIEW`（`main.cpp:778`）；只差状态位+env | 6 条 | 1d |
| 8 | 插件接线：`getPluginsFolder/getDataPath/loadPlugin/loadPlugins/isTransitiveDepend/Dependency` | 已有 `plugin/discovery.h:47/51` 扫 jar+plugin.yml、`zip.h` 取 class 字节、`main.cpp:881-891` 已解析（**结果被丢弃**）；只差 JNI 导出 + Java ClassLoader 接线 | 6+ 条 | 2–3d |
| 9 | 配方 9 条 | 已有 `datapack/recipe.h:36` + `main.cpp:867-880`（启动时已加载 256 条配方，仅打印）；只差持久表+JNI+Java `Recipe` 壳 | 9+ 条 | 2d |
| 10 | `getEntity/getRegistry/createBlockData/getWorld(Key)/getWorldContainer` | 已有实体池（`entitypool.cpp` 槽布局、`main.cpp:797` 导出）、注册表（`api.h`/`state.h`）、`McWorld`（`Bootstrap.java:157`）；只差 UUID 映射/查询门面/BlockData 壳 | 5 条 | 1.5d |

---

## 6. 意外发现（"看起来不可行，其实是 A 类"）

1. **native 侧已经把工作做完了，Java 没接**：`main.cpp:903-907` 的版本 env 是 2026-12-10 才加的，但 `McServer.java:137/141/145`
   还是 UOE —— 这是全仓最便宜的 3 条缺口，0.2 人日。
2. **方块属性不是"缺数据"，是"缺访问器"**：`kAttrs[]` 里 flags/emitLight/filterLight/**hardness** 四类数据全有
   （`block_registry.gen.cpp:2362-2364`，1166 块全覆盖），但 `registry/api.h` 只暴露 flags/light/filter，
   **hardness 连 C++ accessor 都还没写** → `getBreakSpeed/getDestroySpeed` 被误报成"缺破坏速度计算实现"，实际是 A。
3. **MOTD 一直在用**：`StatusConfig.description`（`status.h:28`）就是服务端列表 ping 的 MOTD，只是没映射到 Bukkit。
4. **jar/数据包/配方在 JVM 创建前就解析完了**：`main.cpp:862/867/881` 在 `jvm.create`（`:894`）之前执行，
   结果只 `printf`。所谓"缺插件/数据包/配方系统"的接线工作量因此远小于账面。
5. **隐藏第二层缺口：`Material` 生成壳有 50 个 stub**（`tools/codegen/gen-api/org/bukkit/Material.java:14-63`：
   `isSolid/isOccluding/isAir/isCollidable/isBurnable/translationKey/getKey/createBlockData/getMaxStackSize…` 全 `throw UOE("stub")`），
   **完全不在 293 清单里**，而其中 `isSolid/isOccluding/isAir/isCollidable` 的数据就在 registry flags 里 → 也是 A。
6. **清单本身滞后**：实际 `throw new UnsupportedOperationException` 370 处（`McServer.java` 184、`McBlock.java` 49），
   293 是去重快照；例如 `EntityDamageEvent.getDamageSource/setDamage(DamageModifier)` 未进清单。
7. **反向意外（更危险）**：`McWorld` 有 ~360 个方法**静默返回 `null/false/emptyList`**（`McWorld.java:22-476`；规模见 `docs/audits/2026-12-10-round15.md:180`：三大壳占全部桩 1,141/1,147=99.5%），
   它们不是 UOE，却违反 §9.2「永远禁止返回编造值」——插件会基于错值继续跑。比 UOE 更难查，建议另开任务。
8. **看起来像"C++ 线程标识数据源"的其实是 Java**：`isPrimaryThread/isGlobalTickThread` 只需在
   `Bootstrap.start` 记录线程对象后比较（C 类），不需要 native 暴露线程号。

---

## 7. 方法/局限（供复核）

- **A 的证明责任**：每条 A 必须指到 native 侧具体 struct/函数/表/环境变量；查不到就降为 B（"要造"）或 C（"该留 Java"）。
  反例已排除：`getBoundingBox/getCollisionShape` 虽有 blocks.json，但只有 `block/empty` 两值（无楼梯/台阶形状）→ **B**；
  `isBurnable/isReplaceable/isSuffocating/getPistonMoveReaction/getSoundGroup` 在 blocks.json **无字段** → **B**；
  `getLightLevel` 需光照引擎 → **B**。
- **P 类（14 条，不计入 A）**：ItemStack 依赖 9（`Block.breakNaturally(ItemStack)`、`McBlock.{breakNaturally, getDrops×2,
  isPreferredTool, isValidTool}`、`BlockPlaceEvent.getItemInHand`、`Server.craftItem`、`McServer.craftItemResult`）
  + Vector 依赖 5（`Location.{add(Vector), getDirection, setDirection, subtract(Vector), toVector}`）。
  `Vector.java`（529 行）/`ItemStack.java`（647 行）已真实落盘，故标注"进行中"而非"A 类待补"。
  HandlerList 11 条归 C 并标 ⏳（api-surface 遗留、即将派），未计入 A。
- 本审计**未修改任何代码/文档**（只读），所有行号对应当前工作树。

`CPP GAP AUDIT: A=66 B=149 C=63 D=1 TOP_GAPS=10`

---

## 附录：一个环境级坑（2026-12-10 实测）

**宿主进程（沙箱 token）对 `plugins/` 目录只有读权限，对 `build/` 可写。**

实测对照（同一个 host 进程、同一个写功能）：
```
host --store-load ... --region-write "build/tmp/rwtest"          → 成功
host --store-load ... --region-write "plugins/.astrium-cache/rw" → cannot create output directory
```

ACL 差异：
```
build/   : S-1-4-427962487-496285707  Write, Delete, Synchronize  Allow   ← 沙箱可写
plugins/ : BUILTIN\Users  ReadAndExecute, Synchronize  Allow              ← 宿主无写权限
```

**影响**：任何"宿主向 `plugins/` 写文件"的设计都不可行（包括插件 manifest 缓存）。

**解法**：改用**环境变量传递**（`MCCHAJIAN_PLUGIN_MANIFEST`）—— manifest 仅 ~700 字节，
Windows 环境变量上限 32KB，0 JNI、0 文件、无权限问题、无清理问题。

> **教训**：设计"写临时文件"方案前，先用宿主已有写功能在**目标目录**做一次探针。
> 我差点把失败归因为 `std::ofstream`/`fs::path` 的代码 bug，实际是权限。

---

## 附录 C：一个"测试夹具污染产品路径"的案例（2026-12-10）

### 现象
`--store-attach` + JVM demo 运行后，**新连接的客户端只能收到 12 个区块就断连**：
```
[chunk] encode: state 0x8707 (34567) at section index 1367 exceeds 15-bit wire limit
[net] conn=2 play initial sequence failed: play: chunk (0,0) encode failed (rc=-4), closing
```

### 根因
`java/demo/.../DemoPlugin.java` tick20 有一行：
```java
writeBlock(7, 5, 5, 34567);   // 第 3 次普通写
```

**34567 > 注册表最大值 29670**，也不是合法的 Minecraft 状态 id。
而 Chunk Data 的**直接调色板只有 15 bit（0..32767）**，编码器如实拒绝（`rc=-4`，不截断、不伪造）。

### 为什么之前没暴露
- 单元/门禁测试**只读 store**，不经过区块编码器 → 34567 在 u16 store 里"看起来正常"
- 网络路径是后来才接的 → 一接就炸

### 修复
把 demo 的 34567 改成 **23456**（`minecraft:tuff_wall[...]`，同样是非默认语义 state，保留"语义 state 往返"测试意图）。
修复后：**25 个区块全部收到，0 编码错误**。

### 教训
> **测试夹具不应该向权威数据写入产品路径上不可表示的值。**
> 如果确实要测"越界拒绝"，应该在独立沙箱里测（或用专门的 selftest），
> 而不是把非法值写进真实世界、让所有下游消费者踩雷。

> 顺带：这次是靠**给编码器加诊断输出**（打印越界 state 与 section index）才定位到的。
> 原本 `rc=-4` 只有错误码没有上下文 —— **错误信息里带诊断数据，能省掉大量排查时间**。

---

# 绝对铁律（2026-12-10 追加，最高优先级）

> **在实现任何代码或修复错误的过程中，要做的永远是"解决问题"，而不是"回退功能"。**

## 具体含义

| 错误做法（禁止） | 正确做法 |
| --- | --- |
| 功能有 bug → 把功能删掉/禁用 | 找到 bug 根因并修好 |
| 测不过 → 改测试的期望值 | 修实现让它真的对 |
| 性能不达标 → 砍掉功能 | 优化热点，保持功能完整 |
| 并发不安全 → 退回单线程 | 加锁/CAS/队列，保持并行 |
| 解析器死循环 → 不支持这种输入 | 修状态机，让它正确拒绝或接受 |
| 尺寸/格式不符 → 截断/降级 | 修对格式，不丢信息 |
| 集成困难 → 放弃该生态 | 手搓缺失的层 |
| 某个 API 难实现 → 返回假值 | 实现它，或明确 UOE 并写清缺什么 |

## 唯一允许的"减法"

**只允许"消除浪费"，不允许"消除能力"**：
- ✅ 删掉重复计算、冗余分配、无用缓存（不改变可观察行为）
- ✅ 懒加载（不使用时零开销）—— 能力仍在，只是按需激活
- ✅ 修掉非法/无效的测试数据（如 demo 写非法 stateId 34567）—— 这是修正错误，不是砍功能
- ❌ 删掉一个有 bug 的功能
- ❌ 降低精度/功能范围来规避问题

## 判定标准

问自己：**"这个改动会让用户能做的事变少吗？"**
- 是 → **停下来，这是回退**
- 否 → 继续

---

## 附录 D：GAP 审计的当前状态（2026-12-10 晚）

> **性质**：原文（§1–§7 + 附录 + 铁律）**逐字保留**，本附录只做**对照式状态标注**，不改旧结论。
> **判据**：✅ 已实现（代码 + 数据源 + 实跑证据）· 🟡 部分实现（有真实数据/接线但能力受限）·
> ❌ 仍未实现（仍是 UOE，或 native 仍无数据）。**“接口已占位”不算已实现。**
> **复核基准**：`native/src/**`、`java/rt/src/**`、`tools/codegen/gen-api/**`、本轮 CI/专项证据
> （见 `docs/项目状态-2026-12-10.md` §五）。
> **一句话**：原审计的 A/B/C 三分法**仍然成立**（哪些能在 C++ 做、哪些该留 Java，判定没被推翻），
> 但 **A 类的落地进度已过半**；同时必须修正一个口径——**UOE 数量从 293 涨到手写层 836 处**
> 不是退步，而是 Task-121「禁止返回编造值」把大量静默 `null/false` 改成了**诚实 UOE**。

### D.0 总览（按原分类）

| 原分类 | 原始条数 | 当前已实现 | 当前部分 | 当前仍缺 | 说明 |
| --- | --- | --- | --- | --- | --- |
| **A. C++ 可直接实现（真缺口）** | 66 | 8 行（约 19 条方法） | 6 行（约 18 条方法） | 12 行（约 32 条方法） | 原表 26 行归并对照，见 D.1 |
| **B. C++ 需新建子系统** | 149 | 约 2–4 条（配置项/掉落进背包等边角） | 5 个子系统部分 | 其余 | 判定不变；难度在“造数据/造规则”，见 D.2 |
| **C. 应留在 Java** | 63 | 约 25–30 条已真实实现 | 若干 | HandlerList/日志/线程身份等仍 UOE | **判定完全不变**：仍应留 Java，见 D.3 |
| **D. 结构性不可行** | 1 | 0 | 0 | 1（`registerInterface` 仍 UOE） | 判定不变 |
| **P. 进行中（ItemStack/Vector 依赖）** | 14 | ItemStack/Vector 已真实落盘 | 依赖 B 的掉落/工具项仍缺 | — | 见 D.4 |
| 合计 | 293 | — | — | — | 原 293 是**去重快照**；当前实现口径见 D.5 |

### D.1 A 类逐条对照（原 §2 的 26 个条目）

> 列含义：原 GAP（保留原文归并）→ 当前状态 → 现状与证据。方法级数字见每行“覆盖”。

#### D.1.1 Server / McServer（原 §2.1，A=45）

| 原 GAP（条数） | 状态 | 现状与证据 |
| --- | --- | --- |
| `getVersion`/`getBukkitVersion`/`getMinecraftVersion`（3） | ✅ | `McServer.java:137-149` 读宿主导出的 `MCCHAJIAN_API_VERSION`/`MCCHAJIAN_MC_VERSION`；缺 env 抛 UOE（不编造版本） |
| `getPort`/`getIp`（2） | ✅ | `McServer.java:155-186` 读 `MCCHAJIAN_PORT`/`MCCHAJIAN_BIND_IP`；未开网络监听 → 明确 UOE |
| `getMotd`/`motd`/`setMotd`（3） | ✅ | `McServer.java:638-673` 进程内覆盖值优先，回退 `MCCHAJIAN_MOTD`；两者都无 → UOE |
| `getCurrentTick`/`getTPS`/`getAverageTickTime`/`getTickTimes`（4） | 🟡 | `getCurrentTick` ✅（`McServer.java:873` 转发 `readTicks`）；TPS/平均 tick/环形缓冲 3 条仍 ❌（native 主循环未导出 100-tick 环形缓冲） |
| `isStopping`/`isPaused`/`allowPausing`/`shutdown`/`restart`/`isTickingWorlds`（6） | ❌ | 6 条全仍 UOE（`McServer.java:486/833/881/945/949/316`）；native 主循环状态机未导出状态位 |
| `getPluginsFolder`/`getUpdateFolder`/`getUpdateFolderFile`/`getWorldContainer`（4） | 🟡 | 宿主已导出 `MCCHAJIAN_PLUGINS_DIR`；`Bukkit.getPluginsFolder()` 真实（`Bukkit.java:71-79`）；但 `McServer.getPluginsFolder()` 与 update/worldContainer 3 条仍 UOE |
| `getOnlineMode`（1） | ❌ | 仍 UOE（`McServer.java:470`）。注意：原建议“返回 false 是真实状态”，现按 Task-121 铁律改为**明确 UOE**，不返回未配置的值 |
| `getRegistry`（1） | ❌ | 仍 UOE（`McServer.java:822`）；C++ 侧 1,166 方块/29,671 状态数据齐备，缺 Java `Registry` 门面 |
| `getWorld(Key)`（1） | 🟡 | `getWorld(String/UUID)` 真实（`McServer.java:340-349`）；`getWorld(NamespacedKey)` 与 `getWorld(Key)` 仍 UOE（少 1 行 Key→String 转发） |
| `getEntity(UUID)`（1） | ❌ | 仍 UOE（`McServer.java:758`）；实体池 64 槽已有坐标/血量，缺 UUID 映射 |
| `createBlockData`（4 重载） | ❌ | 4 条仍 UOE（`McServer.java:786-800`）；`mc_reg_state_of` 已有字符串→stateId，缺 Java `BlockData` 壳 |
| `addRecipe` 等配方 9 条（+ Server 接口 2 条） | ❌ | 全仍 UOE（`McServer.java:386-438`）；C++ 启动已解析 256 条配方但只打印、未建持久表 |
| `getDatapackManager`/`getTag`/`getTags`/`getLootTable`（4） | 🟡 | C++ `mc_datapack_scan` 启动已跑；Java 侧 4 条门面仍 UOE（`McServer.java:802-812/889`） |
| `getServerTickManager`（1） | ❌ | 仍 UOE（`McServer.java:217`） |
| `Server.Spigot.restart`（1） | ❌ | 仍 UOE（`Server.java:387`） |
| `Server.getWorld` 接口 default（1） | 🟡 | String/UUID 重载已真实；接口 `getWorld(NamespacedKey)` default 仍 UOE（`Server.java:126`） |

#### D.1.2 Block / McBlock / BlockPlaceEvent（原 §2.2，A=9）

| 原 GAP（条数） | 状态 | 现状与证据 |
| --- | --- | --- |
| `Block.getDestroySpeed`/`McBlock.getBreakSpeed`（2） | ✅ | `McBlock.java:468-500` 从 C++ `kAttrs[].hardness_bits` 0 JNI 直读 base 破坏速度（stone=1.5）；**工具效率/附魔/急迫加成未实现**（属 B，返回 base 不编造） |
| `McBlock.isSolid`/`isCollidable`/`isPassable`/`isBuildable`（4） | ✅ | `McBlock.java:363-487` 从 `Material.isSolid/isCollidable`（← C++ flags）派生；`isBuildable` 按注册表语义等价 `isSolid` |
| `McBlock.getState`/`BlockPlaceEvent.getBlockReplacedState`（2） | ❌ | 仍 UOE（`McBlock.java:305-312`、`BlockPlaceEvent`）；**BlockState 承载是当前第一优先级 A 类缺口**（见 D.5 与状态文档 §六-4） |
| `McBlock.rayTrace`（1） | ❌ | 仍 UOE（`McBlock.java:504`）；C++ DDA 体素射线未实现 |

#### D.1.3 Location / 实体查询 / 事件 / 插件（原 §2.3，A=12）

| 原 GAP（条数） | 状态 | 现状与证据 |
| --- | --- | --- |
| `Location.getNearbyEntities*`/`getNearbyLivingEntities*`/`getNearbyPlayers`（4） | 🟡 | **等价能力已在 `McWorld` 真实实现**（`McWorld.java:326-364`：C++ 实体池坐标 + BoundingBox/球半径 + 谓词 + 类型过滤）；但 `Location` 上的 4 个重载仍 UOE（`Location.java:384-402`） |
| `EntityDamageEvent.getDamage`（1） | ❌ | 仍 UOE（`EntityDamageEvent.java:154`）；`getFinalDamage/setDamage(BASE)` 已实现——原审计判断的“只差 1 行转发”至今没接 |
| `EntityDamageEvent.getEntityType`/`EntityDeathEvent.getEntityType`（2） | ❌ | 2 条仍 UOE（`EntityDamageEvent.java:174`、`EntityDeathEvent.java:139`）；`McEntity.getType()` 已真实 |
| `Plugin.getDataPath`（1） | ✅ | `Plugin.java` default → `PluginLoader.dataPathFor`（`<pluginsDir>/<name>`，按需创建） |
| `SimplePluginManager.loadPlugin`/`loadPlugins`（2） | ✅ | `SimplePluginManager.java:301-338` → `PluginLoader`（C++ manifest + Java URLClassLoader），真实 jar 实测通过 |
| `SimplePluginManager.isTransitiveDepend`/`isTransitiveDependency`（2） | ✅ | `SimplePluginManager.java:575-592` → `PluginLoader` 依赖图 |

### D.2 B 类对照（原 §3，149 条）

| 原子系统（条数） | 状态 | 现状与证据 |
| --- | --- | --- |
| 服务器配置源（56） | 🟡 | CLI 已覆盖 version/motd/port/bind/max-players/`--world-time` 等并导出 env；**仍无 server.properties/paper 配置解析**，绝大多数配置 getter 仍 UOE |
| 方块行为引擎（28） | 🟡 | 数据面已具备：hardness/flags/light_emit/filter（`registry/api.h`）、biome/height/light 读取（`bridge/attrs.h:24-27`，来自 Anvil）；**光照传播/红石/碰撞形状/可燃烧/可替换/窒息/活塞/声音组仍缺** |
| 玩家数据（15） | 🟡 | OP 判定已真实（`PermissionService` + `OpsJsonSource` 读 ops.json，进程内写、持久化会明确 WARN）；**白名单/封禁/离线玩家/存档/`getOperators` 名单仍 UOE** |
| 消息 / Adventure / Messenger（8） | 🟡 | 网络层 System Chat(0x77) 已实现并实测广播；**Bukkit `broadcast`/`getMessenger`/`sendRichMessage` 仍 UOE** |
| 调度器 / region 线程（4） | ❌ | 4 条仍 UOE（`McServer.java:303/901` 等）；C++ tick 循环在跑，但任务注册/延迟/重复/异步语义未建 |
| 世界管理 / 边界 / 区块 / 结构（5） | ❌ | 5 条仍 UOE；无区块生成器/多世界/世界边界/结构 |
| BossBar/计分板/地图/进度/交易/药水/物品栏/实体工厂/AI（21） | 🟡 | **物品栏 41 槽真实实现**（`inventory/PlayerInventoryImpl`，插件可见、C++ 读主手）；其余 20 项仍缺（ItemFactory/EntityFactory/MobGoals 等 UOE） |
| 重载 / 资源更新 / 转移 / Paper 配置（6） | ❌ | 全仍 UOE |
| 掉落/破坏系统（1） | 🟡 | 破块掉落已“直接进背包”（`inventory-system` 46/46）；**掉落物实体 + `breakNaturally` + blocks.json drops 表链路未建** |
| Location 语义缺子系统（5） | ❌ | `createExplosion`/`getChunk`/`isGenerated`/`toHighestLocation` 等仍返回默认或 UOE；无爆炸/高度图/区块生成 |

> B 类判定**完全不变**：共同点仍是“native 没有这份数据/规则”。变化只在于**个别子系统有了数据面**
> （方块属性、群系/高度/光照读取、物品栏），离“行为引擎”仍远。

### D.3 C / D 类对照（原 §4，63+1 条）

| 原类别（条数） | 判定是否变化 | 当前实现进度 |
| --- | --- | --- |
| Location 值运算（6） | 不变（仍该留 Java） | 仍 UOE（纯值数学，优先级低） |
| McBlock 旧版/字符串语义（2） | 不变 | `getData`/`getTranslationKey` 仍 UOE（不编造 legacy 语义） |
| McBlock 流体判定（1） | 不变 | `isLiquid` 仍 UOE |
| Java 事件机制 HandlerList（11） | 不变（⏳ 已派给 C，判断正确） | 仍 UOE（`Event.getHandlers` 等；生成壳 `HandlerList` 构造器仍是桩） |
| 权限系统（16） | 不变（仍该留 Java） | **已真实实现**：`PermissionService`/`PermissibleBase`/`PermissionAttachment`/OP 判定/继承环检测；不再是缺口 |
| 插件生命周期/事件注册/timings（6） | 不变 | `loadPlugin/enablePlugin/disablePlugin/disablePlugins/clearPlugins` 真实；`registerEvent` 真实；`useTimings` 仍 UOE |
| 命令/控制台/服务/Unsafe/图标/线程身份（17） | 不变 | 部分已真实：`getCommandMap`/`dispatchCommand`/`getConsoleSender`（`CommandRegistry`，0 JNI）；其余（ServicesManager/ServerIcon/Unsafe/isPrimaryThread/isGlobalTickThread…）仍 UOE |
| Server 接口 region 判定（1） | 不变 | `isOwnedByCurrentRegion` 仍 UOE |
| 插件日志（3） | 不变 | 仍 UOE |
| **D. 结构性不可行**（1） | **不变** | `registerInterface` 仍 UOE，且 C++ 侧确无对应概念 |

### D.4 P 类对照（原 §1 注 + §7，14 条）

| 原 P 项 | 状态 | 说明 |
| --- | --- | --- |
| ItemStack 依赖 9（`breakNaturally`/`getDrops`/`isPreferredTool`/`isValidTool`/`BlockPlaceEvent.getItemInHand`/`Server.craftItem`…） | 🟡 | `ItemStack.java` 已真实落盘（647 行，非桩）；`BlockPlaceEvent.getItemInHand` 已真实（携带真实 ItemStack）；**但依赖 B 类掉落/工具子系统的 `breakNaturally`/`getDrops`/`isPreferredTool` 仍 UOE** |
| Vector 依赖 5（`Location.add(Vector)`/`getDirection`/`setDirection`/`subtract(Vector)`/`toVector`） | 🟡 | `Vector.java` 已真实落盘（511 行）；`Location` 的 Vector 重载部分仍 UOE（与 C 类“值运算”重叠，属可补的低优先项） |

### D.5 口径修正（必须与旧审计一起读）

1. **UOE 数量 293 → 手写层 836 处（生成壳另 6,462 处）**：不是实现退步。Task-121 把 `McWorld` 等
   壳里大量“静默返回 null/false/空集合”改成**逐方法显式 UOE 并写明缺什么**（原审计 §6-7 的“反向意外”
   正是这个问题的反面）。因此“缺口数变多、但每个缺口都可枚举可消”——这正是审计想要的形态。
2. **原 A 类中“基础设施已就绪、只差接线”的判断全部成立且被验证**：版本串（env）、端口/绑定（env）、
   MOTD（env + SLP）、方块属性（flags/hardness accessor）、nearby 查询（实体池坐标）、插件加载
   （C++ manifest + Java ClassLoader）都按原审计指出的路径实现了。**原审计的“最便宜 10 条”里已落地 6 组。**
3. **原 A 类里“只差 1 行”的少数项反而还欠着**：`EntityDamageEvent.getDamage`、`EntityType` 转发、
   `getWorld(Key)`、`McServer.getPluginsFolder` —— 这些不是难，是**没排到**；属于下一轮性价比最高的一批。
4. **B 类不能因为“数据面有了”就降级**：群系/高度/光照是“能读值”，离“方块行为/光照传播/红石”的
   **规则**还差整个子系统；原审计把这类判为 B 是正确的。
5. **C 类判定不变**：权限/命令/生命周期这类最终仍应留 Java（JVM 机制专属）；本轮只是把它们**真实实现**了，
   不等于“该搬 C++”。

`GAP AUDIT 当前状态（2026-12-10 晚）：A 已落地约 1/3（8/26 行全实现、6 行部分、12 行仍缺）；
B 判定不变、数据面局部改善；C/D 判定不变；P 数据面已落盘。诚实口径见 §D.5。`


---

# 铁律第二条：积少成多，优化到极致，不留任何遗留（2026-12-10 追加，最高优先级）

> **只要能优化就优化到极致；不留任何遗留项目。**

## 具体含义

| 维度 | 要求 |
| --- | --- |
| **性能** | 每一处热点都要测、要优化到 theoretical floor。不允许"够用就行"。微小收益（1-2 ns、1-2 ms）也要累积。 |
| **覆盖率** | 每一项能力缺口都要盘点、分级、逐条清零。不允许"以后再说"。 |
| **正确性** | 每一个静默假值、空实现、过时断言、过时注释都要清。 |
| **技术债** | 每一个 TODO / FIXME / "临时方案" / "后续优化" 都要么**立刻做掉**，要么**明确记录为"永不做"并给理由**。 |
| **遗留清单** | 任何交付必须附"遗留清单"；清单里的每一项都必须有**归属**（谁做、何时做）或**明确否决**（为什么不做）。 |

## 判定标准

问自己三个问题：
1. **这个数字还能不能更好？**（性能）
2. **这个能力有没有缺口？**（覆盖）
3. **这条遗留我做不掉吗，还是我不想做？**（诚实）

## 唯一允许的"遗留"

**只允许"明确否决"，不允许"默认遗留"**：
- ✅ "不实现 Forge ModLauncher 完整语义，因为需要重写 Forge 加载器且收益低于成本" —— 明确否决，有理由
- ❌ "Forge 运行时待完善" —— 默认遗留，禁止

## 执行方式

- 每个 agent 交付时必须回答：**这一轮我消除了哪些遗留？新增了哪些遗留？**（后者必须是"明确否决"或"需要前置"）
- 定期跑 `legacy-sweep` 全仓盘点，驱动清零
- **微优化也要做**：哪怕只是省一次 `call/ret`、合并一次 `sqrt`、少一次 JNI、少一次分配

---

# 铁律第三条：一开始就优化到极致，不事后补票（2026-12-10 追加，最高优先级）

> **AI 在做的时候就直接优化到极致，不再事后补票。优化过程不停止开发进程。**

## 具体含义

| 要求 | 说明 |
| --- | --- |
| **首次即最优** | 实现一个新功能时，**第一版就要考虑性能**：数据结构、内存布局、调用次数、分配次数。不允许"先做对再优化"。 |
| **不事后补票** | 不允许交付时写"性能待优化"。要么已优化，要么明确否决并给理由。 |
| **优化不停开发** | 性能优化与功能开发**并行**进行，不是串行阶段。优化 agent 与开发 agent 同时跑。 |
| **性能前置** | 每个功能交付前必须自己测 ns/op / µs/op / 包体 / 内存，并给出与理论下限的差距。 |

## 具体做法

新建任何功能时，第一版就要回答：
1. **热路径在哪？**（每次调用 / 每 tick / 每包）
2. **这个热路径的 theoretical floor 是多少？**（纯内存操作？1 次 JNI？几次 call/ret？）
3. **我现在的实现离下限差多少？为什么？**
4. **数据结构是最优的吗？**（SoA vs AoS、cache line 对齐、分支预测）
5. **有没有多余分配/拷贝/加锁/跨语言调用？**

**如果差距 > 2×，必须当场优化，不允许留到"后续"。**

## 性能审计的强制节奏

**每个阶段结束必须派性能审计 agent**（与正确性审计并列，缺一不可）。

审计内容：
- 独立复测所有声称的性能数字
- **找出"看起来快但实际有隐藏成本"的地方**
- 对比理论下限，找出差距最大的 3 个
- 给出可执行优化建议

## 违规判定

- ❌ 报告里出现"性能待优化"、"后续优化"、"暂未测量" → **违规**
- ❌ 只做功能不测性能 → **违规**
- ❌ 优化阶段停止功能开发 → **违规**
- ✅ "实测 X ns，理论下限 Y ns，差距原因 Z，已优化/明确否决" → 合规

---

# 铁律第四条：数据必须溯源自权威，绝不瞎猜（2026-12-10 追加，最高优先级）

> **如果缺少权威数据，一定要从网上（最好是 GitHub）拉取，千万不要瞎猜。**

## 具体含义

| 场景 | 正确做法 | 禁止做法 |
| --- | --- | --- |
| 需要协议包 ID / payload 格式 | 反汇编 Vailla/Paper jar（本地有）+ 对照 GitHub 上的 mcproto / wiki.vg 协议文档 | ❌ 凭记忆写 `0x1F`、按"看起来像"猜顺序 |
| 需要注册表数据（附魔/药水/属性/群系/战利品表） | 从 jar 内 `data/**` JSON 导出，或从 GitHub 上的 `PrismarineJS/minecraft-data` / `misode/mcmeta` 拉取 | ❌ 按名字排序、按"常见值"填空 |
| 需要 NBT/DataComponent 结构 | 反汇编真实 codec（`STREAM_CODEC`）+ GitHub 上的 `misode/mcmeta` 数据包仓库 | ❌ 从其它版本记忆迁移 |
| 需要算法（噪声/光照/随机） | 反汇编 vanilla 实现逐指令复刻 + 用真实 jar 的输入输出对拍 | ❌ "近似就行"、"看着差不多" |
| 需要 API 签名（Paper/Bukkit/Fabric） | `javap` paper-api jar，或 GitHub `PaperMC/Paper` 源码 | ❌ 按 Bukkit 老版本记忆写 |
| 需要版本元数据（客户端 jar/资源） | `piston-meta.mojang.com`（**已验证可达**） | ❌ 本地拼凑 |

## 判定标准

**"这个数字/这行字节，我能指出它来自哪个权威文件的具体哪一行吗？"**
- ✅ 能 → 合规
- ❌ 不能 → **停下来去拉取，或明确写"未知/未实现"**

## 数据源优先级（从高到低）

1. **本地真实 jar 反汇编**（`_testserver/versions/1.21.11/paper-1.21.11.jar`、`build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar`）—— 最权威，与目标版本严格一致
2. **Mojang 官方映射**（`piston-data.mojang.com` 的 `client.txt`/`server.txt`）
3. **GitHub 权威数据仓库**（联网可达时）：
   - `misode/mcmeta` —— vanilla 数据包全量（tags/loot_tables/worldgen/registry）
   - `PrismarineJS/minecraft-data` —— 协议/注册表结构化数据
   - `PaperMC/Paper`、`Bukkit/CraftBukkit` —— API 签名与实现语义
4. **wiki.vg / minecraft.wiki 协议文档**
5. **本地已导出并验证过的 `reference/mcdata/*.json`**（有 provenance 注释说明来源）

## 已验证可达性（2026-12-10 实测）

| 端点 | 状态 |
| --- | --- |
| `piston-meta.mojang.com` | ✅ **可达**（版本清单/资源索引）|
| `piston-data.mojang.com` | ✅ **可达**（jar + mappings 直链）|
| `resources.download.minecraft.net` | ✅ **可达**（资源对象）|
| `raw.githubusercontent.com` | ✅ **可达** |
| `github.com` / `api.github.com` | ❌ 不可达 |
| `repo1.maven.org` / `maven.fabricmc.net` | ❌ 不可达 |

**因此拉取 GitHub 数据的正确姿势**：用 `raw.githubusercontent.com/<owner>/<repo>/<branch>/<path>` 直链，而不是 `github.com` clone/API。

## 违规判定

- ❌ 报告里出现"估计值"、"凭经验"、"应该是"、"常见值是" → 违规
- ❌ 用"自洽往返验证"代替权威参照 → 违规（这是已经踩过 3 次的坑：Update Tags / Sync Position / PalettedContainer）
- ✅ "从 X 文件第 N 行反汇编得出" / "从 raw.githubusercontent.com 的 Y 文件获取" / "明确标注未知 + 为什么无法获取" → 合规
