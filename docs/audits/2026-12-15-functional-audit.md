# 功能完善性实测审计（无完整 Minecraft 客户端）— 2026-12-15

> 目标：不启动完整 Minecraft GUI 客户端，用协议级机器人、宿主内置自测、插件/模组加载矩阵和持久化重连，
> 实测「原版功能是否可用 / 模组插件加载后是否可用 / 自有插件模组生态是否完善」，并修复能明确修复的缺口。

## 0. 结论摘要（先看这里）

| 范围 | 结论 | 关键数据 |
| --- | --- | --- |
| 原版联机核心链路 | **可用（headless 协议实测）** | 状态查询/登录/49 区块/双人可见/聊天/近战/放拆块/3 类容器 GUI/命令 45 项检查全部 PASS；另 36 项非 OP 权限检查 PASS；命令探针 244/244 PASS（38 个真实执行器） |
| 原版持久化 | **可用** | 玩家 NBT/世界 hash 9/9 PASS；熔炉跨重启计时器+输入/输出 5/5 PASS；箱子内容经光标写入并跨重启恢复 7/7 PASS（详见 `2026-12-15-furnace-complete.md`、`2026-12-15-crafting-cursor.md`） |
| 内置功能自测 | **已测项通过** | 背包 90/90、ItemMeta 88/0、BlockBehavior 57/57、配方 17/17、命令 152/152、聊天 93/93、BossBar 34/34、计分板 70/70、权限 54/54、调度 18/18、资源包 23/23、Tab 裁剪 12/12 等；协议/组件探针：命令 244、合成 15、熔炉 10、熔炉重启 5、光标/箱子 7、红石 24、红石内建 242 行 G1-OK |
| **完整原版生存玩法** | **仍不完整（明确缺口）** | 无动态地形生成/流体/自然刷怪与生物 AI；红石元件（中继器/比较器/观察者/活塞/QC/支撑/交互/容器读数）本轮已实现并对拍，但 moving_piston 动画、火把烧毁、Bukkit 红石事件等仍不做；86 个命令名 38 个真实执行器（48 个显式占位）；容器/熔炉/合成已补齐；大量 Bukkit API 仍为 UOE（静态统计 1,069 个抛出点） |
| Bukkit 插件加载与加载后可用性 | **样例级可用** | 3 个样例插件 loaded=3/enabled=3；另编 ListenerProbe：join/chat/place/break 事件、config、plugin.yml 命令、权限拒绝/放行全部实测通过 |
| Fabric/Forge/NeoForge 模组 | **样例级可用；重型模组 19/19 加载但 0/19 初始化（strict），仍不可玩** | 样例 4/4 加载初始化；真实新 intermediary 树+38054 项分发表下：19 个根模组 **19/19 load**，strict **0/19 init**（large 95 loaded/51 init/44 failed，`mixin-targets=118`；旧树 95/43/52/25）；init-safe（占位、非真实语义）**1/19 init**（roguelike），large 95/54/41；根 init 阻断=未实现 C++ handler 9、缺带参构造器 5、Codec null 2 等 |
| 100 模组 / 20 玩家 / ARM64 / 64GB 目标 | **未实测，不能宣称达成** | 重型包 32 个真实制品只完成加载筛选；当前所有实测为 Windows x64 本机 + 回环/协议代理；1GiB/4 核仅作为限额验证口径 |
| 自有生态（Astrium 原生插件 / AstriumClient 模组） | **SDK/样例级可用** | 原生插件矩阵：正常加载、坏插件隔离、事件、热重载、批处理、玩家事件 7/7；AstriumClient 模组加载器 14/14 通过 |

**一句话**：当前版本已经能作为「原版核心联机 + 持久化 + 容器/熔炉/合成 + 完整红石元件（有文档化边界）+ 样例插件/模组 + 自有 SDK」的 headless 运行时使用；但距离「完整原版 + 100 个真实模组 + 20 人 + ARM64 1GiB 盒子」仍有关键缺口：真实重型模组已从“缺类/指纹不匹配无法加载”推进到 **19/19 加载、Mixin 目标 118、真实值语义 404 方法**，但 **0/19 根模组能在 strict 下完成 onInitialize**（init-safe 仅 1/19，且非真实 MC 语义），以及 **原版生存内容（世界生成/流体/生物 AI/剩余命令）**。

> **收尾更新（2026-12-15 15:45）**：本文件 §0 表格与 §2.4/§3.3 已按收尾实测更新；新增专项审计：
> `2026-12-15-commands-complete.md`（命令 38 执行器/244 探针）、`2026-12-15-furnace-complete.md`（熔炉+重启）、
> `2026-12-15-crafting-cursor.md`（合成 15 项+光标/箱子）、`2026-12-15-redstone-complete.md`（红石对拍/协议/性能）、
> `2026-12-15-fabric-intermediary.md`（真实映射/新树/38k 表/覆盖率）、`2026-12-15-heavy-mod-compat.md`（重型 strict/init-safe 逐根）。
> 收尾统一交付宿主：`build/lite-host/check62-fabric/final/mcchajian_host.exe`（新 38054 项分发表 + 最终红石/合成/命令/模组修复）；旧 2,758 项表宿主 `build/lite-host/check61/final` 仅用于对照。

---

## 1. 环境与口径

- 分支/基线：`protocol-393-play-verifier`，审计基线提交 `2763933`；收尾统一交付构建 `build/lite-host/check62-fabric/final/mcchajian_host.exe`（新 38,054 表；旧表对照 `check61/final`）
  （Windows x64 MSVC RelWithDebInfo，12 逻辑 CPU 机器；重载/限额测试使用 4 核 + 1 GiB Job Object，与既有性能测试一致）。
- **不启动完整 Minecraft 客户端**：使用 `tools/server-bench/functional_probe.py`（纯 Python 协议 774 客户端）、
  `persistence_probe.py`、各语言自测入口、`--plugins`/`--mods` 宿主加载矩阵；所有探针在 `build/**` 的**一次性世界副本**上运行，
  主仓库 `fixtures/world-20261209` 保持 clean。
- 证据目录（均被 `.gitignore` 忽略，可由本文命令复现）：
  - `build/functional-probe-listener/`：OP 模式 45/45（含 ListenerProbe 事件/命令、3 类容器 GUI、近战、额外命令）
  - `build/functional-probe-nonop/`：非 OP 模式 36/36（权限拒绝、非 OP 放块/拆块）
  - `build/persistence-probe/`：9/9（玩家数据、世界写回、重连）
  - `build/selftest-matrix/`：各内置 Java 自测日志；`build/astrium-mods-test.log`：AstriumClient 模组 14/14
  - `build/plugin-mod-current/`：样例插件/模组矩阵；`build/heavy-screen-current.log` + `build/heavy-pack/screen-csde1d84/`：真实重型包
  - `build/panic` 等旧证据不在本轮范围；本报告只引用本轮重跑结果与仍存在的代码事实。
- 历史文档：`docs/全量可用性校验清单.md`（2026-12-11 的 117 项矩阵，88 PASS/15 PARTIAL/11 FAIL/3 UOE）与
  `docs/audits/2026-12-14-lite-limits.md`（重型包 0/19 主模组）、`docs/audits/2026-12-11-redstone.md`（红石范围与 10 条否决）。

---

## 2. 原版功能实测

### 2.1 协议级双人机器人（无客户端）

`functional_probe.py`：真实协议 774 握手（handshake→login→config→play），压缩阈值 256，双机器人 ProbeA/ProbeB，
跑在 4×4 预载世界的副本上，`--plugins` 同时加载 DemoPlugin、DemoGradle、ListenerProbe。

**OP 模式：45/45 检查 PASS**（`build/functional-probe-listener/result.json`）：

- 状态：MOTD、协议 774、max-players=8。
- 登录/视界：Join Game、49 个 Chunk Data、Sync Position、KeepAlive 应答（`keepalive_answered>=1`）、双人 Player Info/Add Entity。
- 聊天：公开聊天经 `Player Chat(0x3F)` 送达 2 人；`/msg` 私聊定向送达且不广播（目标收到 `ProbeA whispers to you...`，发送者收到回执）。
- 原版命令（协议回执实测）：`/help`、`/list`、`/seed`、`/time set day`（并收到 `Set Time 0x6F`）、`/gamemode survival|creative`、
  `/tp 8.5 100 8.5`（收到 Sync Position + 回应 teleport confirm）、未知命令明确 `Unknown command`；
  另测 `/weather clear`、`/difficulty hard|normal`、`/gamerule advance_time true`、`/worldborder get`、`/give ProbeB stone 1`、
  `/clear ProbeB`、`/kill ProbeB` 全部按预期回执。
- 插件命令/权限：`/demo-plugin`、`/demo-plugin reload`、`/demo-gradle`、`/lp-probe` 均成功；OP 下 reload 返回“配置已重载”。
- 方块交互：创造模式槽 36 放物品→`Set Equipment` 同步；`Use Item On` 在 (8,101,8) 放 STONE（state=1），收到 `Block Changed Ack(0x04)`
  与 `Block Update(0x08)`；`Player Action` 拆块回到 air(state=0)，收到 ack + Block Update(0x08)。
- 容器 GUI：箱子 `Open Window type=2 / 63 slots`；工作台 `type=12 / 46 slots`；熔炉 `type=14 / 39 slots`；均收到 `Container Set Content(0x12)`，
  关闭窗口有对应路径（箱子还发 `block.chest.close` 音效）；箱子点击收到 `0x12` 权威重同步（`click_pids=[18,43,111]`，18=0x12）。
- 近战：A 对 B 发 `Use Entity(0x19, ATTACK)`；B 收到 `Damage Event(0x19)`、`Hurt Animation(0x29)`、`Entity Velocity(0x63)` 击退，
  服务端日志 `health=20.000->19.000 result=HIT`，并派发 `EntityDamageEvent`（cancelled=0）。

**非 OP 模式：36/36 检查 PASS**（`build/functional-probe-nonop/result.json`）：

- `/give`、`/clear`、`/gamemode`、`/time`、`/tp`、`/seed` 等返回 `you do not have permission`；`/tp` 未产生传送；
- 插件 `demo-plugin reload` 返回 `你没有权限执行该命令。`；`/lp-probe`（default: true）与 `/demo-plugin` 等公开命令仍可用；
- 非 OP 玩家在出生点地面正常放 STONE 并拆除（不依赖 OP 传送）。

### 2.2 持久化与重连（`persistence_probe.py`，9/9 PASS）

1. 首轮：A 登录→`/tp 8.5 -59 8.5`→放 REDSTONE_BLOCK 于 `(8,-59,8)`（state=11109）→`/gamemode survival`→断开→宿主优雅退出。
2. 玩家存档 NBT（`world/playerdata/35deb110-...dat`，gzip NBT 解出）：
   - `Pos=[8.5,-59.0,8.5]`、`playerGameType=0`、`Health=20.0`；
   - `Inventory=[{Slot:0,id:"minecraft:redstone_block",count:1},{Slot:1,id:"minecraft:iron_pickaxe",count:1}]`。
3. 世界写回：宿主日志 `dirty=14 written=14 sections=313`，`WorldHashProbe` 哈希由原始 `0x993B81BCC9028257`
   变为 `0xD2F9AE6A1B5C8FE3`（区块 `(0,0)` 的 y=-59 方块确实落盘）。
4. 第二轮重启并重连同一玩家：Sync Position 恢复为 `[8.5,-59,8.5]`；`Player Abilities(0x3E)` flags=0（生存）；
   初始 `Container Set Content(0x12)` 中 slot 36 为 `item 719 (redstone_block) ×1`、slot 37 为铁镐。

结论：玩家数据、背包、游戏模式、世界方块写回与重连恢复均实测可用。**未测**：多世界/跨维度、区块卸载重载、
箱子内容物区块持久化（见 §4）。

### 2.3 内置自测（无客户端）

| 自测 | 结果 | 覆盖/备注 |
| --- | --- | --- |
| `MCCHAJIAN_NET_SELFTEST=1`（需 `--net-port`） | **PASS**（7/7 子项） | SHA-1、AES-128 block、AES-CFB8、zlib 往返、帧压缩、RSA 往返、RSA 篡改拒绝 |
| `MCCHAJIAN_INVENTORY_SELFTEST=1` | **90/90 PASS** | 背包槽位/同步/桥接/越界拒绝/摘要 |
| `MCCHAJIAN_INVENTORY_SELFTEST=1` + `ITEMSTACK` | **88 passed / 0 failed** | ItemMeta/PDC/序列化/线缆 golden/持久化 |
| `MCCHAJIAN_BLOCKBEHAVIOR_SELFTEST=1`（默认 64³ 世界，非 store-attach） | **57/57 PASS** | 方块行为/碰撞/包围盒/isSolid 等 |
| `MCCHAJIAN_RECIPE_SELFTEST=1` | **17/17 PASS** | 1470 条配方；类型分布 706 shaped/320 shapeless/254 stonecutting/73 smelting…；getRecipesFor 22.98 ns/op |
| `CommandExecutionSelfTest` | **37/37 PASS** | 18 个真实执行器、86 个已知命令名、权限拒绝文案、参数错误、`/help`、补全、性能 |
| `CommandSelfTest` | **35/35 PASS** | 命令桥/编码边界 |
| `BossSelfTest` | **34/34 PASS** | BossBar 注册/移除/广播 |
| `ScoreboardSelfTest` | **70/70 PASS** | 计分板/队伍/重发（无客户端时 0 连接不崩） |
| `ChatSelfTest` | **93/93 PASS** | 聊天组件/线缆/事件语义 |
| `MessageSelfTest` | **57/57 PASS** | 私聊定向/回执/不泄露第三方 |
| `SchedulerSelfTest` | **18/18 PASS** | 调度器取消/关闭/Future |
| `ResourcePackSelfTest` | **23/23 PASS** | URL/emoji/UTF-8/varint |
| `NamespacedKeySelfTest` | **19/19 PASS** | 键合法性/随机键/工厂 |
| `PermissionSelfTest` | **54/54 PASS** | ops.json 写回/重启生效、permissions.yml 组/继承/负权限、Attachment、ns/op 热路径 |
| `TabTrimSelfTest` | **12/12 PASS** | Tab 补全裁剪与性能 |
| `MixinSelfTest`（独立 JVM） | **25 项 PASS；case 3 harness error（不计 PASS）** | case 1/2（手写最小 Mixin/回调/取消/ModifyVariable）通过；case 3 真实影子类实例化依赖宿主 native `ShadowMemory`，独立 JVM 报 `nativeAlloc` 错误；宿主样例模组 Mixin 另有实测（§3.2） |
| `MCCHAJIAN_REG_SELFTEST=1` | 参考输出 | base/fnv/len=29671、default grass_block=9、state 0/10/29670 名称；无 PASS 计数，不作为通过项 |

### 2.4 原版缺口（实测 + 代码事实）

以下是**明确不完整**的部分，不能把上面的“核心链路 PASS”当成“原版完整”：

1. **命令**：本轮真实执行器 **18 → 38**（共 86 个已知命令名）；`/setblock`、`/fill`、`/effect`、`/xp`、`/enchant`、`/kick`、`/ban`、`/ban-ip`、`/pardon`、`/pardon-ip`、`/banlist`、`/whitelist`、`/op`、`/deop`、`/save-all`、`/stop`、`/reload`、`/plugins`、`/version`、`/tellraw` 等均已真实执行并由 244 项协议探针验证。
   剩余 48 个仍为显式 `UnimplementedCommand`：`/summon`、`/clone`、`/data`、`/particle`、`/recipe`、`/bossbar`、`/playsound`、`/save-off`、`/save-on`、`/titles`、`/setworldspawn`、`/defaultgamemode`、`/spreadplayers` 等；`/gamerule` 仅对真实接线规则生效，其余明确 `No live executor`。
2. **世界生成/流体/生物**：只加载预置 `--store-attach` 区域；未加载区块发全 air；无动态地形/结构生成；无流体 tick 模拟；
   无自然刷怪、生物 AI/寻路；实体池只有玩家/掉落物/测试实体路径。完整生存世界不可用。
3. **红石**：本轮已补齐**中继器（1-4 档延迟/锁存/脉冲展宽/右键改档）、比较器（比较/减法/侧输入/容器读数/右键切模式）、观察者（front 缓存/2tick 脉冲）、活塞/粘性活塞（12 块上限/不可推/破坏/粘液块/QC/收回拉回）、漏斗 enabled、支撑掉落、右键交互、容器变化通知**；与 Paper 1.21.11 oracle 对拍 **59/59 新元件 + 72/72 旧 golden 一致**，协议探针 24/24，C++ 内建探针 242 行 G1-OK，性能 15line 18.20µs / 100elements 117.30µs。
   仍不做/未覆盖（详见 `2026-12-15-redstone-complete.md` §5）：`moving_piston` 动画与移动方块实体（即时结算终态）、红石火把 lit 反相/烧毁、`PlayerInteractEvent`/`BlockRedstoneEvent` 派发、双箱/漏斗/发射器等更多 analog 源、比较器输出缓存不持久化、state 级光照发射、活塞 BlockPistonExtend/Retract 事件、压力板/绊线/阳光传感器等电源。红石是 **元件级完整、非全量原版**。
4. **容器/合成/熔炉**：**已补齐并通过实测**——箱子点击 0x12 重同步 + 光标事务 + 内容跨重启持久化（7/7）；熔炉真实烧炼（燃料/200tick 烧炼/100tick 每物品/点燃/`0x13` 进度/输出）10/10 + 跨重启计时器恢复 5/5；工作台 10 槽窗口 + 真实 1470 配方匹配（2x2 无序/有序、3x3 铁镐、镜像/标签、结果 shift-click 消耗）15/15。限制：光标仅无组件原型物品、关窗非空光标清空（未退回/掉落）、熔炉无经验/配方书/漏斗交互。
5. **战斗**：基础玩家近战（1 点伤害、Damage/Hurt/击退、EntityDamageEvent）已实测；无生物战斗/AI、护甲/附魔/暴击/火焰/摔落等完整伤害模型。
6. **Bukkit/Paper API 广度**：静态缺口审计当前统计 **UOE 原始 1,178 / 代码 1,110 / 抛出点 1,062**，集中在 `McWorld`(312)、
   `McPlayer`(258)、`McServer`(130)、`McEntity`(69)、`McItem`(68)、`McBlock`(29) 等；大量插件 API 会明确抛 UOE 而不是静默假实现。
7. **UI/协议**：BossBar/计分板/聊天/资源包自测通过，但本轮没有真实客户端截图/渲染验证（用户要求尽量不开客户端）；真实客户端仅历史证据。

---

## 3. 模组/插件加载完善性与加载后可用性

### 3.1 Bukkit/Paper 插件（`--plugins`，jar + plugin.yml）

- 样例矩阵（`build/plugin-mod-current/plugins.log`）：3 个 jar，`loaded=3 enabled=3 failed=0`；
  WorldHashProbe 哈希 `blocks=262144 fnv=0x993B81BCC9028257`（与原始世界一致）；插件请求优雅退出。
- **ListenerProbe（本轮新增夹具）**：`tools/server-bench/bukkit-listener-probe/`
  - 加载：`[plugin] name=ListenerProbe ... main=probe.ListenerProbe api=1.21`，`commands=1`、`permissions=1/1` 注册；
  - 配置：`saveDefaultConfig()` + `getConfig()` → `LP_ENABLE config=cfg-ok`；
  - 事件：`LP_JOIN McPlayer`、`LP_JOIN ProbeA`、`LP_JOIN ProbeB`、`LP_CHAT ProbeA:functional-probe-public-chat`、
    `LP_PLACE ProbeA STONE`、`LP_BREAK ProbeA AIR` —— 说明 join/chat/place/break 监听器真实派发；
  - 命令：`/lp-probe` → `LP_CMD lp-probe args=0 marker=cfg-ok`（plugin.yml 命令 + default:true 权限）；
  - 权限：`/demo-plugin reload` OP 成功 / 非 OP 返回 `你没有权限执行该命令。`。
- 既有 DemoPlugin/DemoGradle：命令 + `reloadConfig` 热重载（`/demo-plugin reload` → `配置已重载。`）实测可用。
- 结论：**单个样例/中小插件的加载、启停、配置、命令、权限、常见事件可用**。
  未验证：Paper 专有 API、完整 Bukkit 事件全集、插件依赖加载顺序/软依赖、复杂 GUI/物品栏事务、Vault/经济等第三方生态。

### 3.2 Fabric / Forge / NeoForge 样例模组（`--mods`，影子层）

样例矩阵（`build/plugin-mod-current/mods.log`、`combined.log`）：

- `discovered=5 skipped=1 loaded=4 initialized=4 failed=0 jar-errors=0 mixin-targets=1`；
- clientmod 因 `environment=client` 跳过；mymod(Fabric)、forgeexample/forgeruntime(Forge)、neomod(NeoForge) 加载并初始化；
- Forge/NeoForge runtime：`api-classes=85 minimal-api=38 lifecycle=FMLCommonSetupEvent,FMLDedicatedServerSetupEvent,FMLLoadCompleteEvent buses=mod+game`；
- Fabric：`surface=42 classes events=19 generated=13`，`fabric-hooks bound=10`；
- 样例 Fabric Mixin 真实应用：`MixinTreeNodePosition -> net/minecraft/advancements/TreeNodePosition`，`handlers=1 targets=1`，
  `[mymod] target TreeNodePosition.getX() -> 0`；入口 `onInitialize()`/`onInitializeServer()` 被调用。
- 与 3 个 Bukkit 插件组合加载/退出无冲突（`combined.log`：`plugin-requested shutdown complete`）。

**结论（样例级）**：影子层能让简单 Fabric/Forge/Neo 模组的发现、依赖解析、入口调用、Mixin 目标转换/回调、Forge 生命周期总线
跑起来；但它是兼容层/API 子集，不是完整 Fabric/Forge 运行时。样例 `lifecycle-fired=0` 表示样例模组未注册 Fabric API 生命周期回调，
不代表 Fabric API 全量可用。

### 3.3 真实重型 Fabric 模组包（收尾实测；32 个真实制品 / 19 个根模组）

`build/heavy-pack/screened.json` 的 32 个制品（19 个根模组 + 13 依赖）。收尾构建了**真实 1.21.11 Fabric intermediary 影子树**（6,831 类，4,376 服务端源全量 javac 0 error）与配套 38,054 项 C++ 分发表（`TABLE_FINGERPRINT=0x55807477F5213032`，curated 686 = C++ 233 + Java-native 453），并用最终宿主 `check62-fabric`（1 GiB / 4 核限额）重跑：

| 模式 | 根模组 load | 根模组 init | large loaded / init / failed | Mixin targets | 峰值 RSS |
| --- | ---: | ---: | --- | ---: | ---: |
| 旧派生树（check52/旧表 2,758，严格） | 19/19 | 0/19 | 95 / 43 / 52 | 25 | ~125 MiB |
| **新真实树 + 38,054 表（严格，默认）** | **19/19** | **0/19** | **95 / 51 / 44** | **118** | ~225 MiB |
| 新真实树 + init-safe（`--init-stubs`，非真实语义） | 19/19 | 1/19（roguelike） | 95 / 54 / 41 | 118 | ~235 MiB |

（子集：big-globe 39 loaded/27 init/12 failed、cc-tweaked 43/31/12、farmers-delight 38/26/12、roguelike 38/26/12、biomes-o-plenty 43/30/13；严格模式数字。证据：`build/heavy-pack/screen-kz2hotao/`、`screen-xi7i_h5b/`、`build/lead-heavy-final-strict2.log`、`build/lead-heavy-final-initsafe2.log`、`build/mod-finish/screen-{saip0mry,gfw2sk13,5xux7gjp}/`。）

**真实修复**（详见 `2026-12-15-fabric-intermediary.md`、`2026-12-15-heavy-mod-compat.md`）：
- 根因修复：官方 Fabric intermediary 映射错位（旧树 6,830 类中仅 156/595 引用命中）、嵌套 `_1._1` JLS 命名导致的大面积缺类级联、影子字段 private 无法 `getstatic`、宿主 JNI `FindClass(ShadowDispatch)` 触发 `<clinit>` 早于 `RegisterNatives` 导致 `NATIVE_READY=false` 固化（`RealShadowRuntime.repairDispatchBinding()` 仅在指纹一致时修复）、Access Widener、Fabric API child-first/真实模块加载、`Class::method` 入口点、Sponge 配置等。
- 真实值语义（strict+init-safe 共用，404 方法/7 类）：Identifier 全构造/parse/equals/toString + 真实 DFU Codec、Component/MutableComponent（literal/translatable/append/style/getString...）、Registry.register 真实内存注册表写入/查询/重复 key 报错、ResourceKey/Registries/BuiltInRegistries 惰性真实值、class_151 真 RuntimeException。
- init-safe（显式 `MCCHAJIAN_COMPAT_INITSTUBS=1`，默认关闭）：带参构造器调用点改写、静态字段/Codec 占位、直接 `ShadowDispatch` 方法体安全替换；日志明确 `init-only`。**不是真实 Minecraft 语义**，只用于评估“模组初始化代码能执行到哪一步”。

**仍不可玩（阻塞明确）**：19 根模组全部能 load、Mixin 可应用（118 目标），但 strict 下 **0/19 根 onInitialize 完成**。根失败分类：未实现 C++ handler 9（如 `TagKey.create`、`SoundEvent.createVariableRangeEvent`、`DataComponentType.builder`、`Item.Properties.setId`）、缺带参构造器 5（`Item`/`Block`/`Vec3` 等生成器未生成）、Codec 静态常量 null 2（`BlockPos.CODEC` 等）、BigGlobe AutoCodec 泛型 `TypeReificationException` 1、GlitchCore 空 message UOE 1、streamsreflowing NPE 1；全部 44 项失败中 cannotDispatch 15 / native-handler 11 / missing-ctor 10 / codec 2 / unsupported 2 / missing-class 1 / NPE 1 / other 1 / ClassCast 1。init-safe 也只让 roguelike 1 根完成（其余 11 根 NPE、3 根 UOE、2 根 missing-ctor、1 根 ClassCast、1 根 null-codec）。
**结论**：重型模组从“0 加载/指纹不匹配”推进到“全部加载 + Mixin 118 + 语义层 404 方法”，但**没有达到“可玩/可进服”**；`100 个大模组` 仍不可宣称。ARM64 1GiB 盒子、64GB 存储、20 真人玩家同样未实测。

### 3.4 自有生态

**Astrium 原生插件（C ABI `.dll`，`--astrium-plugins`）**：

- SDK 样例矩阵（`build/sdk-matrix/`）：good 加载 2 个（hello + tick_stats），`loaded=2 failed=0 total=2`；
  mixed 1 good + 4 bad（bad-abi/noexports/init/dll 等）隔离，`loaded=1 failed=4 total=1`；
  demo 插件放块事件 `BlockPlaceEvent cancelled=1`、取消/回滚、破坏事件；batch API、reload、bench 全部 exit 0。
- 玩家事件：修复 clean worktree 影子表问题后 `run-player-events.ps1` **7/7 PASS**（`bound=... layout_bytes=1216` 动态容量断言）。
- 性能（样例）：dispatch empty 1.86 ns、dll 3.08 ns、marginal 2.65 ns；batch AVX2 连续 0.711 ns；commit 57.775 ns（样例微基准，非全链路）。
- 结论：自有原生插件 SDK 在样例/接口矩阵层面健康；坏插件拒绝/隔离、热重载、事件/批处理均有实测；仍属小规模样例生态。

**AstriumClient 模组（`astrium.mod.json` + Java agent）**：

- `scripts/test-astrium-mods.py`：**14/14 PASS**（`build/astrium-mods-test.log`）：callback-scopes、two-real-jars、
  nested-real-mod-and-library、ready-mods-ordered-by-id、missing-dependency、version-mismatch、cycle、entrypoint-failure、
  invalid-entrypoint、duplicate-id、invalid-nested-jar、no-external-config、example-explicitly-disabled、explicit-empty-directory。
- 结论：自有客户端模组加载器/依赖/嵌套/隔离/清理路径完备；本轮不启动官方客户端，未做“进服后客户端内模组行为”的实时验证。

---

## 4. 本轮修复与新增

| 项目 | 问题（实测） | 修复 | 验证 |
| --- | --- | --- | --- |
| clean worktree 影子派发表 | `host.cpp` 仅 `__has_include("../../../tools/.../shadow_dispatch_table.h")`；干净工作树即使传 `-ShadowDispatchTableDir` 也编不进去，`shadow_position` 不可用（`snapshot_errors=3`） | include 改为遵循 `MC_SHADOW_DISPATCH_TABLE_OVERRIDE`（`#include "shadow_dispatch_table.h"`） | 重新构建 check39；`run-player-events.ps1` 7/7 PASS |
| `run-player-events.ps1` 容量断言 | 硬编码 `bound=.../64`，与新动态容量/新布局不一致 | 改为 `bound=[1-9][0-9]*/[0-9]+ layout_bytes=1216` 动态断言 | 7/7 PASS |
| `PermissionSelfTest` 夹具 | `mapper` 组写 `default: false`，但用例要求未分组玩家自动获得其负权限；与 `PermissionsYml` 文档契约（default:false 仅供 `getGroup` 查询）矛盾，53/54 FAIL | 夹具改为 `default: true` 以真实覆盖“映射写法负权限注入 Permissible”路径，并注释原因 | 54/54 PASS |
| 缺口门禁 allowlist | 5 个新命令 `aliases()` 返回 `List.of()` 未登记，`verify-gap.ps1` FAIL（静默假值未登记=5） | allowlist 增补 5 条（无别名是 Bukkit `getAliases` 契约真实值） | 门禁 **PASS**：FAIL 0 / WARN 5 / INFO 3；未登记静默假值 0 |
| 新增协议探针 | 缺无客户端功能实测 | `tools/server-bench/functional_probe.py`（OP 45 项 / 非 OP 36 项检查，含容器 GUI、战斗、权限、插件事件、命令） | 两轮均 PASS |
| 新增持久化探针 | 缺玩家/世界写回与重连实测 | `tools/server-bench/persistence_probe.py`（NBT 解包、WorldHashProbe、重连） | 9/9 PASS |
| 新增插件夹具 | 样例插件无监听器，无法证明“加载后事件可用” | `tools/server-bench/bukkit-listener-probe/`（join/chat/place/break + config + 命令/权限） | ListenerProbe 日志 + `/lp-probe` 实测 PASS |

> 注：本轮**没有**改 `FABRIC_LOADER_VERSION`、没有放宽依赖校验、没有伪造重型模组加载结果；没有实现新的原版玩法子系统。
> 所有测试世界都在 `build/**` 一次性副本；主仓库 `fixtures/world-20261209` 的 `level.dat` 已核对恢复（`git -C J:/MC-chajian status` clean）。

---

## 5. 可用性判定与建议优先级

**可以宣称**：

- 原版核心联机链路（状态/登录/配置/区块/双人可见/聊天/私聊/基础命令/权限/加密压缩/KeepAlive）在协议 774 headless 客户端下实测可用；
- 玩家存档、世界方块写回、背包/位置/游戏模式重连恢复实测可用；
- 箱子/工作台/熔炉完整容器链路：熔炉真实烧炼与重启恢复、工作台 2x2/3x3 合成、箱子光标事务与跨重启持久化均实测可用；
- 红石元件级完整：中继器/比较器/观察者/活塞/粘性活塞/QC/支撑掉落/右键交互/容器读数，与 Paper 1.21.11 oracle 对拍并通过 24 项协议探针；
- 38 个内置命令真实执行器（setblock/fill/effect/xp/enchant/kick/ban/op/save-all/stop/reload/tellraw 等），244 项协议探针通过；
- 样例 Bukkit 插件（含监听器/配置/命令/权限）与样例 Fabric/Forge/NeoForge 模组（含 1 个 Mixin target）加载后可用；
- Astrium 原生插件 SDK 与 AstriumClient 模组加载器样例矩阵通过。

**不能宣称**：

- 完整原版生存（世界生成/流体/生物 AI/剩余 48 个命令/红石动画与事件/更多 analog 源）；
- 100 个真实重型模组可玩（新树+38k 表下 19/19 根加载、Mixin 118，但 strict 0/19、init-safe 1/19 根完成初始化，均未进服验证玩法）；
- ARM64 1GiB 设备、64GB 存储、20 真人玩家下的最终性能/稳定性（仅 Windows x64 代理数据与限额验证）；
- 真实 Minecraft 客户端画面/UI 渲染体验（本轮无 GUI 客户端）。

**建议优先级**：

1. **P0 模组兼容性**：对齐 Fabric Loader 0.19.x / Fabric API 0.141.x（或明确只支持某子集并给出可验证清单）；补齐 Mixin/AW/
   注册表同步/网络/资源加载后再跑重型包；目标先用 5 个真实主模组（cc-tweaked、farmers-delight、biomes-o-plenty、
   big-globe、artifacts）做到“加载 + 进服 + 核心玩法”可验证，再谈 100 模组。
2. **P1 原版生存内容**：动态区块生成/流式加载、流体 tick、自然刷怪与生物 AI、完整红石元件（中继器/比较器/观察者/活塞）、
   命令补齐（setblock/summon/fill/effect/gamerule 等）。
3. **P1 容器**：熔炉 block-entity/烧炼/进度同步；工作台合成端到端；箱子内容物持久化与点击事务；容器反作弊/回滚验证。
4. **P2 插件 API**：按真实插件调用频次收敛 `McWorld`/`McPlayer`/`McServer`/`McEntity` UOE；补 Bukkit 事件全集与常见插件依赖场景。
5. **P2 目标平台验证**：ARM64 1GiB/64GB eMMC 真机、20 真人玩家、100 模组组合压力；当前不能以 x64 回环数据替代。

---

## 6. 复现命令（PowerShell，仓库根）

```powershell
# 1) 协议级功能探针（OP：45 项；非 OP：36 项；使用一次性世界副本）
python -B tools/server-bench/functional_probe.py `
  --host build/lite-host/check39/final/mcchajian_host.exe `
  --region J:/MC-chajian/fixtures/world-20261209/region `
  --plugins build/listener-plugin/plugins --out build/functional-probe-listener --mode op --seconds 65
python -B tools/server-bench/functional_probe.py `
  --host build/lite-host/check39/final/mcchajian_host.exe `
  --region J:/MC-chajian/fixtures/world-20261209/region `
  --plugins build/listener-plugin/plugins --out build/functional-probe-nonop --mode nonop --seconds 65

# 2) 持久化/重连（9 项）
python -B tools/server-bench/persistence_probe.py `
  --host build/lite-host/check39/final/mcchajian_host.exe `
  --region J:/MC-chajian/fixtures/world-20261209/region `
  --plugins build/probe-plugins `
  --world-probe-jar build/plugin-mod-current/plugins/WorldHashProbe.jar `
  --out build/persistence-probe --seconds 12

# 3) 样例插件/模组矩阵：见 build/plugin-mod-current 与 build/sdk-matrix；重型包：
python -B tools/server-bench/screen_heavy.py `
  J:/MC-chajian/tools/codegen/gen-nms/classes-real-named `
  build/lite-host/check39/final/mcchajian_host.exe --pinned

# 4) 静态缺口门禁
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-gap.ps1
```

内置自测的逐项命令见 `build/selftest-matrix/*.log` 头部注释；`ListenerProbe` 构建见
`tools/server-bench/bukkit-listener-probe/README.md`。

---

## 7. 证据清单（本机 `build/`，未入库）

- `build/functional-probe-listener/result.json`、`host.log`（OP 45/45；插件事件/命令/容器/战斗/额外命令）
- `build/functional-probe-nonop/result.json`、`host.log`（非 OP 36/36；权限拒绝与地面放拆块）
- `build/persistence-probe/result.json`、`host1.log`、`host2.log`、`world-hash/host.log`
- `build/selftest-matrix/*.log`（net/inventory/itemmeta/blockbehavior/recipe/command/boss/scoreboard/chat/message/scheduler/resourcepack/namespacedkey/permission/tabtrim/mixin）
- `build/astrium-mods-test.log`（14/14）
- `build/sdk-matrix/`（Astrium 原生插件矩阵）、`build/sdk-player-events3.log`（7/7）
- `build/plugin-mod-current/`（plugins/mods/combined 日志）
- `build/heavy-screen-current.log`、`build/heavy-pack/screen-csde1d84/`（heavy large/各子集 screen.log）
- `build/gap-audit/gap-report.md`（UOE/静默假值/空实现/债务；门禁 PASS）

---

## 8. 收尾统一回归（check62-fabric，2026-12-15 15:45）

统一交付宿主 `build/lite-host/check62-fabric/final/mcchajian_host.exe`（新 Fabric 38,054 项分发表 + 最终红石/合成/命令/模组修复；Java 构建 15:36:48）上的最终重跑：

| 项目 | 结果 | 证据 |
| --- | --- | --- |
| `functional_probe` OP | **45/45 PASS** | `build/final-func-op/`、`build/final-func-op.stdout` |
| `functional_probe` 非 OP | **36/36 PASS** | `build/final-func-nonop/` |
| `command_probe`（/setblock /fill /effect /xp /enchant /ban /op /save-all /stop 等） | **244/244 PASS** | `build/final-cmd-probe/`、`build/final-cmd-probe.stdout` |
| `crafting_probe`（2x2 + 3x3 铁镐） | **15/15 PASS** | `build/final-crafting/` |
| `furnace_probe` | **10/10 PASS** | `build/final-furnace/` |
| `furnace_persistence_probe`（跨重启计时器/输入/输出） | **5/5 PASS** | `build/final-furnace-persist/` |
| `container_cursor_probe`（光标 + 箱子重启持久化） | **7/7 PASS** | `build/final-cursor/` |
| `persistence_probe`（玩家 NBT/世界 hash/重连） | **9/9 PASS** | `build/final-persistence/` |
| `redstone_probe`（协议：中继器/比较器/观察者/活塞/支撑/交互） | **24/24 PASS** | `build/final-redstone-probe/` |
| C++ 红石内建探针（`MCCHAJIAN_REDSTONE_PROBE=1`） | 242 行 probe、**G1-OK / 无 FAIL** | `build/redstone-native/host-final.log` |
| Paper 1.21.11 oracle 对拍 | 新元件 **59/59**、旧 golden **72/72** | `build/redstone-oracle/compare-report.json` |
| 命令自测 `CommandExecutionSelfTest` / `CommandSelfTest` / `TabTrimSelfTest` | **152/152、35/35、12/12** | `build/selftest-matrix/` |
| Boss/Scoreboard/Chat/Message/Scheduler/ResourcePack/NamespacedKey/Permission 自测 | 34/34、70/70、93/93、57/57、18/18、23/23、19/19、54/54 | `build/selftest-matrix/` |
| 缺口门禁 `scripts/verify-gap.ps1` | **PASS（FAIL 0 / WARN 4 / INFO 3）**；静默假值未登记 0、空实现未登记 0 | `build/gap-audit-final.log` |
| heavy 严格（新表，check62-fabric） | 19/19 根 load、**0/19 根 init**；large 95/51/44，mixin 118 | `build/lead-heavy-final-strict2.log`、`build/heavy-pack/screen-kz2hotao/` |
| heavy init-safe（check62-fabric） | 19/19 根 load、**1/19 根 init**（roguelike，init-only）；large 95/54/41，mixin 118 | `build/lead-heavy-final-initsafe2.log`、`build/heavy-pack/screen-xi7i_h5b/` |

复现命令：

```powershell
# 协议/容器/红石/命令探针（示例；均使用 build/** 一次性世界副本）
python -B tools/server-bench/functional_probe.py --host build/lite-host/check62-fabric/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --plugins build/functional-probe-op/plugins --out build/final-func-op --mode op --seconds 65
python -B tools/server-bench/command_probe.py --host build/lite-host/check62-fabric/final/mcchajian_host.exe --world-dir build/functional-probe-listener/world --plugins build/cmd-probe/plugins --out build/final-cmd-probe --seconds 60
python -B tools/server-bench/redstone_probe.py --host build/lite-host/check62-fabric/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --plugins build/cmd-probe/plugins --out build/final-redstone-probe --seconds 55
python -B tools/server-bench/crafting_probe.py --host build/lite-host/check62-fabric/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/final-crafting --seconds 55
python -B tools/server-bench/furnace_probe.py --host build/lite-host/check62-fabric/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/final-furnace --seconds 30
python -B tools/server-bench/furnace_persistence_probe.py --host build/lite-host/check62-fabric/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/final-furnace-persist --seconds 10
python -B tools/server-bench/container_cursor_probe.py --host build/lite-host/check62-fabric/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/final-cursor --seconds 22
python -B tools/server-bench/persistence_probe.py --host build/lite-host/check62-fabric/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --plugins build/probe-plugins --world-probe-jar build/plugin-mod-current/plugins/WorldHashProbe.jar --out build/final-persistence --seconds 12

# heavy（新真实树 + 新表；严格/init-safe）
python -B tools/server-bench/screen_heavy.py build/fabric-intermediary/classes-real-intermediary build/lite-host/check62-fabric/final/mcchajian_host.exe --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
python -B tools/server-bench/screen_heavy.py build/fabric-intermediary/classes-real-intermediary build/lite-host/check62-fabric/final/mcchajian_host.exe --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named --init-stubs

# 缺口门禁
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-gap.ps1
```

**重新构建收尾宿主**：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -ShadowDispatchTableDir build/fabric-intermediary/cpp -ShadowDispatchBuildDir build/lite-host/check62-fabric`（先按 `tools/server-bench/fabric-mapping/run_fabric_shadow.sh` 生成新树/表；旧表宿主只需 `-ShadowDispatchTableDir J:/MC-chajian/tools/codegen/gen-nms/out/cpp`）。**注意**：新 38,054 表只配新 intermediary 树；旧 `classes-real-named` 样例模组需旧表宿主（`check61`）或在同一 JVM 中仅作纯库使用（C 派发指纹不一致会如实 `not-repaired`/UOE）。`build/gap-audit/allowlist.json` 已登记 18 个新命令空别名、FabricLoader 桥已知默认与 record 规范构造器（均附理由）；`verify-gap.ps1` 4 个 WARN 为基线/allowlist 哈希/新增债务标记（非 FAIL）。

## 9. 第二轮补齐（2026-12-15 21:00，基线 check62 之后）

> 详细证据与逐项命令见 `2026-12-15-gameplay-round2.md`；分项文档：`2026-12-15-mobs.md`、
> `2026-12-15-worldsim.md`、`2026-12-15-redstone-round2.md`、`2026-12-15-commands-round2.md`、
> `2026-12-15-heavy-init-round2.md`。

- **新增玩法**：生物子系统（157 类型表、`/summon`、自然刷怪、追踪/游荡 AI、玩家↔mob 近战、武器伤害、
  掉落、Add/Move/Hurt/Remove 网络同步；`mob_probe.py` 13/13）；世界模拟（水/重力/作物/树苗/树叶/火/草蔓延；
  `worldsim_probe.py` 10/10）；红石第二轮（火把反相/烧毁、阳光传感器、16 种压力板；ctypes 50/50、协议 24/24）；
  命令 38→48 真实执行器（`CommandExecutionSelfTest` 164/164、`command_probe.py` 244/244）。
- **回归**：功能 OP 41/41、非 OP 32/32；持久化 9/9；合成 15/15；熔炉 10/10 + 持久化 5/5；光标/箱子 7/7；
  缺口门禁 PASS（FAIL 0 / WARN 5 / INFO 2）。
- **重型模组（第四轮更新，见 `2026-12-16-heavy-init-round4.md`）**：静态注册表/常量播种
  （Blocks 1147/ToolMaterial/GameRuleCategory/Attributes/SoundEvents/MobEffects/Potions/Enchantments/
  Instruments/JukeboxSongs/Items/EntityType/ParticleTypes/*Tags 640 TagKey/RegistryDataLoader）+
  StateDefinition/CompoundTag/Registry/Attribute/IntProvider/Item.Properties 等 java_native
  （curated 987）+ 真实根注册表 + extra-src 具体实现后，**strict 根 init 2/19 → 6/19**
  （roadweaver、decocraft、roguelikedungeons、the-graveyard-fabric、streams-reflowing、prefab；
  friends-and-foes 单模组可 init，全量包受 repurposed-structures @Inject 失败连带）；large 95 loaded /
  68 init / 27 failed、mixin-targets 189（@Accessor 生效；基线 51/44、mixin 118）。剩余 13 根：
  UOE 7、NPE 3、other 1、依赖缺类 1、ClassCast 1（另 @Unique/FireBlockMixin、ArgumentTypeInfos map 待补）。**仍不可宣称"重型模组可玩"**；未进服验证；
  100 模组/ARM64 1GiB/20 真人未实测。
- **命令/红石第三轮（`2026-12-16-gameplay-round3.md`）**：命令 48→58（bossbar/scoreboard/team/damage/
  clone/execute/random/locate/spreadplayers/item；自测 218/218、协议探针 380/380）；红石绊线/绊线钩、
  moving_piston 中间态、trapped_chest analog（48/48 ctypes + 24/24 协议 + 26/26 --piston-anim +
  oracle 逐状态一致）。
- **第四轮（`2026-12-16-gameplay-round4.md` + `2026-12-16-heavy-init-round5.md`）**：
  - 容器扩展第一轮：漏斗 hopper（5 槽/8gt/push→pull/物品实体/充能停止/持久化）+ dispenser/dropper
    （9 槽/红石沿/4gt/放置或丢出）；`container_hopper_probe` 24/24；回归红石 48/48、50/50、functional 41/41、
    mob 13/13（GUI 未接线等边界见文档）。
  - 命令 58→60：`/execute` 扩展（if/unless block|blocks|score|entity|biome|dimension、rotated/facing/
    anchored/positioned as/^ ^ ^）、`/playsound`(0x73)、`/ride`(0x69)；自测 245/245、协议探针 422/422。
  - 重型第五轮：strict 根 init 6/19→**8/19**（新增 magic-vibe-decorations、repurposed-structures-fabric），
    large 95/73/22、mixin 193；`@Accessor` 后 mixin 逐注入点容错、异常类 Throwable 化、EnumCodec/
    RegistryFileCodec Codec 接口、Enchantments ResourceKey、ArgumentTypeInfos/DefaultAttributes/
    EntityDataSerializers/WRITABLE_REGISTRY 播种等。
  - 重型进服探针：7/7 进服成功、6/7 根 init；**模组内容 0 进入运行时**（方块/物品/实体/命令全 Unknown；
    0x07/0x0D/0x10 无 mod 项；C++ 静态原版表 + 无 Java→C++ 注册桥 + CommandRegistrationCallback 未派发）；
    heavy-content 运行时桥 WIP 未合入（`build/tmp/heavy-content-wip/`），下轮合并。
  - 仍缺：容器 GUI/酿造/附魔/铁砧/切石/锻造、动态世界生成、下界/末地、剩余 26 命令、重型真实内容进运行时。
- **第三轮续（`2026-12-16-fluids-round2.md`、`2026-12-16-heavy-init-round6.md`、`2026-12-15-heavy-content-round3.md`、`2026-12-16-heavy-join.md` §9）**：
  - 流体/火第二轮：岩浆-水反应（岩浆源邻水→黑曜石、流动岩浆邻水→圆石、岩浆下方灵魂土+邻蓝冰→玄武岩、岩浆从上方流入水→石头、新流动岩浆邻水硬化）；草遮光 fade（`sky_bright<9`→泥土）；`fluids_round2_probe` 12/12、worldsim_probe/p0_verify/review3/functional 回归全过。
  - 重型内容/命令桥（heavy-content）：`ModContentBridge` 真实派发 Fabric `CommandRegistrationCallback` → Brigadier → SimpleCommandMap；`/roguelike config reload` 真实返回 `Configurations reloaded`（content_state=usable）；graveyard/roadweaver/streams 命令进 0x10 并真实执行；`/mod-content` 可查询 Java 注册内容（graveyard 554/prefab 150/decocraft 39/streams 8/roadweaver 6/rogue 1）；`/setblock|give|summon` 对已注册模组 id 三态回执（Java 注册/世界层仅原版）；`heavy_join_probe` round2：7/7 进服、6/7 根 init、bridge ok 3、java_only 5、usable 1；**世界层模组方块/物品/实体真可用=0**（C++ 原版静态表、0x07/0x0D 仅原版，诚实边界）。
  - 重型初始化第六/七轮：单参 `(int)/(long)` 真实 ctor 通用修复、`StringRepresentable.keys`、`LerpFunction`、`Consumable$Builder`、`RegistryFixedCodec` Codec、`commonFields` 真 DFU P1、`AttributeType`、`ItemAttributeModifiers`、`CustomData`、`SoundEvent` plain+slot、`Registries.*` 140 个 ResourceKey 种子、`DispenserBlock.DISPENSER_REGISTRY` Map+registerBehavior、TagKey plain+slot（修 fabric-convention-tags duplicate TagKey）等；strict 根 init 8/19（large 95/73/22、mixin 193）；fish/cc-tweaked/thermoo/oh-biomes/artifacts 各越过 1–3 层，fabric-convention-tags 解锁，fish 新阻断=FireBlockHooks/@Unique（与 farmers 同源，@Unique 进行中）。
  - 命令第五轮（cmd3，`2026-12-16-commands-round5.md`）：60→**62** 命令——`/stopsound`（0x75 真源：ids_result.txt:120 + ClientboundStopSoundPacket#write；flags/source/sound 严格编码，ProbeA/ProbeB 解包断言）、`/particle`（0x2E + 97 简单粒子真实编码；18 带参明确拒绝）；`/playsound` 声音表 10→1838（sound_ids.tsv 全等）；selftest **280/280**、`command_probe` **466/466**、verify-gap PASS；剩余 21 个未实现（attribute/data/datapack/debug/fillbiome/forceload/function/jfr/loot/perf/place/publish/recipe/return/schedule/setidletimeout/setworldspawn/spectate/tick/timings/transfer）。
  - 动态世界生成 P0（worldgen，`2026-12-16-worldgen-p0.md`）：`native/src/world/worldgen.{h,cpp}` 确定性噪声高度（海平面 63）/基岩/石-矿簇（coal/iron/copper）/3D 隧道洞穴/表层（草土/沙滩/海洋沙砾）/水/橡树/6 群系（ocean/deep_ocean/beach/plains/forest/windswept_hills）；`store.cpp` 缺失区块生成（存档块绝不覆盖；flat 世界永不生成；非-flat 默认开、`MCCHAJIAN_WORLDGEN=0` 关、seed 取 level.dat/env）；`chunk_packet.cpp` 生成块 0x2C 真实群系 cells + 光照邻区 transient 生成；`worldgen_probe` **59/59 PASS**（含 bot 进服 49 块=16 存档+33 生成、0x2C biomes 全等、确定性与 fixture 未变）；回归 worldsim/p0/flat_completion/functional/light 全过。**诚实边界**：非 vanilla 逐 seed 复刻；无结构/气候/其余群系/下界末地；生成块不主动写回；群系单元中心列取样。
  - 仍缺：世界层动态注册 mod 内容（0x07/0x0D mod 命名空间）、@Unique/FireBlockMixin（fish/farmers 同源阻断）、容器第二轮（hopper/dispenser 窗口+酿造，进行中）、维度（下界/末地）、容器其余 GUI（酿造/附魔/铁砧/切石/锻造）、命令剩余 21 个。
- **仍未补齐**：噪声地形生成/结构/维度、岩浆与流体完整语义、漏斗/发射器/酿造/附魔/铁砧/切石/锻造等容器、
  部分红石（绊线/标靶/避雷针/moving_piston/事件）、剩余 38 个命令名、mob 寻路/远程/持久化等；清单见
  `2026-12-15-gameplay-round2.md` §4。
