# 第 100 轮（B4-43）：真实 Fabric API 事件派发 + MinecraftServer 门面 + ComputerCraft 命令可用（11/13 → 13/13 重型干净）

基线：`a02ea2c`（B4-42；`screen-u3p2k_25`：19/19 root init、95/95 初始化、abstract/interface 0、
applied 878、targets 469、RSS 654；`join-r99-final.log`：13/13 JOIN_OK、11/13 干净；
`rel-r99` 全绿）。本轮目标：清零重型内容桥的 2 个既有失败
（cc-tweaked `/computercraft dump` 不可用；streams-reflowing 方块识别）。

**结果**：ComputerCraft `/computercraft dump` 在真实 ServerContext 上执行并返回真实表格
（`Computer | On | Position | ========================`），cc-tweaked 单根 **failed=[]、
bridge_ok=true**；streams `stream` 经查证是**流体**而非方块（旧探针目标错误），修正后
**failed=[]、bridge_ok=true**；同时修掉真实 Fabric API `ArrayBackedEvent` 生命周期事件
完全不派发、生命周期/tick/命令源 server 参数为 null、`registryAccess`/`nameAndId`/
`BlockPos.containing` 等真实语义缺口，以及宿主事件监听器一异常就拖垮 tick 的脆弱点。

## 1. 根因链（真实日志逐步定位）

### 1.1 生命周期事件根本没派发：真实 `ArrayBackedEvent` 没有 listenerCount
- cc-tweaked `host.log`（r99）：
  `ERROR fabric-api event SERVER_STARTING 派发失败: NoSuchMethodException:
  net.fabricmc.fabric.impl.base.event.ArrayBackedEvent.listenerCount()`；
  `fabric-api surface=... lifecycle-fired=0`；
  `fabric-hooks bound=10 state=named(events=10),intermediary(events=0,error=tick-start:
  NoSuchMethodException ArrayBackedEvent.listenerCount())`。
- 真实 Fabric API 的事件对象是 `ArrayBackedEvent`（私有 `handlers` 数组 + 模组
  `invokerFactory` 生成的 handler lambda），**没有**本运行时最小面 `FabricEvent.listenerCount()`；
  `FabricApiEvents.fire` 和 `FabricEventHooks.bind` 都假设了后者 → 所有注册在真实事件上的监听器
  （ComputerCraft 的 SERVER_STARTING/STARTED/TICK/BlockBreak 等）从未被调用。
- `/computercraft dump` 失败：`Command failed: NullPointerException: Server cannot be null`
  （`ServerContext.create(null)` 未执行 + `CommandSourceStack.getServer()` 返回 null）。

### 1.2 MinecraftServer 门面/语义缺失
- 生命周期与 tick 事件参数、`CommandSourceStack.getServer()` 全部传 null；cc
  `ServerContext` 构造期还需要：
  - `MinecraftServer.method_27050(LevelResource) -> Path`（getWorldPath）：shadow dispatch
    不能承载外部返回类型 `java.nio.file.Path`；
  - `MinecraftServer.method_30611() -> RegistryAccess.Frozen`（getRegistryAccess）：shadow
    `class_5455$class_6890` 是接口，C++ dispatch 拒绝非 concrete 返回类型；
  - `Player.method_72498() -> NameAndId`（nameAndId）：同样外部返回类型，被 cc
    `UserLevel.isOwner` 权限判定调用；
  - `BlockPos.method_49638(Position) -> BlockPos`（containing）：参数是接口 Position（非
    concrete 影子类），dispatch 拒绝；cc `dump` 用命令源位置换算 BlockPos；
  - `MinecraftServer.method_19466(NameAndId) -> boolean`（isSingleplayerOwner）。

### 1.3 log4j-core 依赖缺失
- cc `ConfigSpec`（配置同步）直接引用 `org.apache.logging.log4j.core.Filter`、
  `Filter$Result`、`filter.MarkerFilter`、`LoggerContext`（真实 MC 服务端自带 log4j-core）；
  本宿主 classpath 只有 log4j-api → `ClassNotFoundException: org.apache.logging.log4j.core.Filter`。
- 补最小兼容面后先暴露 `VerifyError: Bad type on operand stack: MarkerFilter is not assignable
  to Filter`（真实 log4j-core 中 `MarkerFilter extends Filter`）；让 `MarkerFilter extends Filter`
  后 `ConfigSpec.<clinit>` 通过，走真实分支：`LogManager.getContext(false)` 返回非 core
  LoggerContext → `instanceof core.LoggerContext` 为 false → 跳过 core 专属日志过滤器挂载。

### 1.4 宿主事件参数 null 导致模组监听器崩 tick
- 接通真实事件后，cc 在 `PlayerBlockBreakEvents.BEFORE` 的回调
  `FabricCommonHooks.onBlockDestroy` 直接访问 `state.method_26204()`；
  `FabricEventHooks` 破块事件一直按"诚实边界"传 null 参数 → NPE 从 `Bootstrap.onTick` 冒出，
  整机在第 1 tick 退出（`Exception in thread "main"`）。
- 同理 cc `SERVER_STARTED` 的 `CommonHooks.onServerStarted` 调用
  `CreativeModeTabs.tryRebuildTabContents`（`class_7706.method_47330`，未建模，依赖
  HolderLookup.Provider 等）会 NPE；这是非关键创意标签重建，不应阻断其它模组/命令。

### 1.5 streams-reflowing 是探针目标错误（假失败）
- jar 内 `assets/streamsreflowing/blockstates/stream.json` 只是**流体渲染模型**；
  `data/minecraft/tags/fluid/water.json` 注册的是 `streamsreflowing:stream` /
  `flowing_stream`（`minecraft:fluid`）；`/mod-content` 仅列出 8 个
  `worldgen/feature`，无 `minecraft:block` 条目。
- 旧 target 把 `streamsreflowing:stream` 当 block 测 `/setblock` → `Unknown block type`
  是**预期正确行为**，属探针规格错误。修正为 `blocks: []`（N/A），保留命令/世界生成特征证据。

## 2. 实现

### 2.1 RealShadowSemantics 新增真实语义
- `MINECRAFT_SERVER = net/minecraft/server/MinecraftServer`：
  - `method_27050(LevelResource) -> Path` → `RealShadowRuntime.serverWorldPath`；
  - `method_30611() -> class_5455$class_6890` → `serverRegistryAccess`；
  - `method_19466(NameAndId) -> Z` → `serverIsSingleplayerOwner`（dedicated-style 宿主返回 false）；
- `PLAYER = net/minecraft/class_1657`：`method_72498() -> class_11560` → `playerNameAndId`
  （绑定宿主 Bukkit Player 时按真实 UUID+name 构造 NameAndId；无绑定返回 null）。
- `BLOCK_POS = net/minecraft/class_2338`：`method_49638(Position) -> class_2338` →
  `blockPosContaining`（读取 Vec3/BlockPos 字段或 Position.x/y/z，floor 后构造真实 BlockPos）。
- `toHelper` 仍只替换匹配方法；其余未建模方法保持原 dispatch 失败行为，不伪造。

### 2.2 RealShadowRuntime 门面/帮助方法
- `serverFacade()`：单例，通过 `shadowClass("net/minecraft/server/MinecraftServer")` 无参构造
  真实 shadow 实例（类初始化/无参构造只建 shadow 存储；未建模方法仍明确失败）。
- `serverWorldPath`：读取 `LevelResource.field_24189`（如 `computercraft`/`serverconfig`），
  返回宿主工作目录下 `world/<name>` 并确保目录存在（重型进服 cwd 即世界根）。
- `serverRegistryAccess`：动态代理实现 `class_5455$class_6890`（RegistryAccess.Frozen）：
  lookup 查询返回 `Optional.empty()/Stream.empty()`，写/未建模操作抛
  `UnsupportedOperationException`；语义是"空注册表访问"，不是伪造条目。
- `playerNameAndId` / `blockPosContaining` / `positionCoordinates`（Vec3 字段
  `field_1352/1351/1350`、BlockPos 字段 `field_11175/11174/11173`，兜底 Position 方法）。
- `commandSourceServer(stack)` 从 `null` 改为返回 `serverFacade()`。

### 2.3 Fabric 事件引擎兼容真实事件（FabricApiEvents）
- `listenerArray(event)`：读取 `listeners`（生成 `FabricEvent`）或 `handlers`（真实
  `ArrayBackedEvent`）数组；`listenerCount` 优先公开 `listenerCount()`，否则数组长度。
- `samMethod(invokerClass, argc)`：从 invoker 实现的接口里找唯一抽象 handler 方法（真实
  lambda 与生成 invoker 都实现 handler 接口），不再依赖生成 invoker 类作为 receiver。
- 生命周期 `fire`：按监听器数组逐个调用；handler 参数为 `MinecraftServer` 且调用方传
  null 时注入 `serverFor(paramType)`（共享 `serverFacade`，类型不匹配时按参数类型直接构造）；
  单个监听器失败**记录真实异常并继续**其它监听器/事件（WARN，不伪造成功）。
- 保留 `FabricEventHooks` 装配：可选 `listenerCount`；SAM MethodHandle 直接取 handler 接口
  的抽象方法；tick 事件 `dispatchServer()` 传 `serverFacade` 而不是 null；破块/聊天/伤害/
  join/quit 的 `allow*` 与 void 事件在顶层 `FabricEventHooks` 派发点按派发点隔离异常
  （首次打印 `[mod] WARN fabric-hook <event> listener failed: ...`，后续不刷屏；allow 事件
  失败按允许处理，避免宿主 tick 崩溃）。

### 2.4 log4j-core 最小兼容面
- 新增（`java/rt/src/org/apache/logging/log4j/core/`）：
  - `Filter`（含 `Result` 枚举 ACCEPT/DENY/NEUTRAL）；
  - `filter/MarkerFilter extends Filter`（`createFilter(String,Result,Result)`、字段 getter、
    equals/hashCode/toString；不挂载真实日志过滤）；
  - `LoggerContext`（类型占位；`instanceof` 对真实 log4j-api 上下文为 false，模组自动跳过
    core 专属 LoggerContext 过滤器挂载，与真实 core 缺失时语义一致且不伪造过滤行为）。

### 2.5 探针修正（heavy_join_probe.py）
- streams target：`blocks: []`，注释说明 `stream` 为流体（fluid registry），`blockstates`
  只是渲染模型；删除错误 `/setblock` 期望。
- `classify_mod_command`：加入 cc dump 成功表格头 `computer | on | position` 作为 usable 判定
  的明确成功文本（与 `configurations reloaded`、`spawned a graveyard horde` 同级）。
- verdict 组装前对 content 变量做 `if 'usable_blocks' not in locals()` 守卫，避免早期崩溃时
  再抛 `UnboundLocalError`（本轮调试中真实遇到）。

## 3. 调试历程（真实失败 → 修复）

1. 首次接入真实事件：`SERVER_STARTING` 监听器 `ClassNotFoundException:
   org.apache.logging.log4j.core.Filter`（cc ConfigSpec）→ §2.4。
2. 补 log4j stub 后：`VerifyError: Bad type on operand stack ... MarkerFilter not assignable to
   Filter` → `MarkerFilter extends Filter`。
3. 再跑：`UnsupportedOperationException: shadow: C++ dispatch cannot carry
   MinecraftServer#registryAccess ...`（cc InventoryMethods 构造）→ §2.2 动态代理。
4. 再跑：`NullPointerException` 于 `MinecraftServer.method_27728()`（cc onServerStarted 的
   CreativeModeTabs 重建）→ 生命周期单监听器容错（WARN）；`ServerContext` 已在
   SERVER_STARTING 成功创建，tick 正常。
5. 再跑：`PlayerBlockBreakEvents.BEFORE` 监听器 NPE 崩 tick → `FabricEventHooks` 顶层容错。
6. 再跑：`/computercraft dump` 进入 dump 后首先 `Player#nameAndId()` uncurated →
   Player.nameAndId 真实语义；随后 `BlockPos#containing(Position)` dispatch 无法承载接口
   参数 → BlockPos.containing 真实语义。
7. 再跑：dump 返回真实表格，但探针把它归为 `registered_other`（旧 classifier 只认两个成功
   文本）→ 加 cc 表格头成功签名；再跑 **failed=[]、bridge_ok=true**。
8. streams 单独跑：修正 target 后 `failed=[]、bridge_ok=true、content_state=wire_only`。

## 4. 验证

### 4.1 自测
- 重建 `scripts/build-java-rt.ps1` 成功；`MixinSelfTest`：**PASS 153 / FAIL 0**。

### 4.2 cc-tweaked 单根（`build/heavy-join/cc-tweaked`，`join-r100-cc10.log`）
- `JOIN_OK; root init; at least one world command succeeded`，**failed=[]、bridge_ok=true、
  content_state=world_command_only**；
- `/computercraft dump`：`state=usable`、`expect_met=true`，回复
  `Computer | On | Position | ========================`；
- 事件接线行：`fabric-hooks bound=20 state=named(events=10),intermediary(events=10)`；
- 仅 2 条如实 WARN：`SERVER_STARTED` 的 `CommonHooks.onServerStarted` NPE（未建模的
  CreativeModeTabs 重建）、`allow-block-break` 监听器 NPE（破块事件 args 仍为 null）；
  均不影响进服/命令/tick（`/computercraft dump` 前后 tick 正常）。

### 4.3 streams-reflowing 单根（`join-r100-streams.log`）
- `JOIN_OK; root init; MOD WIRE DATA ONLY`，**failed=[]、bridge_ok=true**；
- 证据：8 个 `worldgen/feature` + `/streams reflow cancel` 命令（回复 `No reflow is running.`）；
  无方块注册（stream 是流体）→ `content_state=wire_only` 如实保留，不冒充世界方块内容。

### 4.4 全量屏幕（`screen-e3vo9z2q/large/screen.log`）

- 摘要：`large 19 32 0 650`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **650 MiB**。
- 与 B4-42（`screen-u3p2k_25`）对比：targets 469、applied 878、interface-woven 170/0、
  abstract/interface 0、VerifyError 2、direct unavailable 1、inject skipped 244、modifyArg
  skipped 34、MRV skipped 24、spec 45、shadow 2、mixin skipped 33 **全部保持不变**，无新增
  初始化失败；RSS 654→650。
- 本轮改动只在真实服务器生命周期/tick/命令执行路径生效，屏幕根初始化阶段现在会真实调用
  SERVER_STARTING/STARTED 监听器：共 11 条 `WARN fabric-api event` + 1 条 `WARN fabric-hook
  tick-end`（均为单个监听器真实失败，已隔离、不阻断初始化/其它监听器）：
  - `templatePoolRegistry is null`（farmersdelight / friends&foes / biomeswevegone 的
    SERVER_STARTING 用 server.registryAccess 查 template pool；当前 registryAccess 是空代理）；
  - `MinecraftServer#registries() LayeredRegistryAccess`（moderner_beta，未建模）；
  - `MinecraftServer#getLevel(ResourceKey)` 空引用 / `ServerLevel` 列表为 null
    （roadweaver SERVER_STARTED/STOPPING）；
  - `SaveProperties.method_45560` 因 `method_27728` 为 null（cc SERVER_STARTED）；
  - `biomeRegistry is null`（thermoo）、`ComponentProvider.getComponentContainer` 因
    `MinecraftServer.method_3845()` 为 null（cca scoreboard）、`method_3738()` 为 null
    （moderner_beta）、`method_3760()` 玩家列表为 null（tick-end 监听器）。
  - 这些 WARN 真实暴露了"门面只有极简方法"的边界：事件派发已通，但依赖真实玩家列表/
    世界/注册表/保存属性的监听器仍需后续建模。

### 4.5 重型 13 根真实进服（`join-r100-final.log`，05:30–06:00）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**（r99 为 11/13 干净）：
  - `cc-tweaked` 106.9 s（`/computercraft dump` usable；`world_command_only`）；
  - `streams-reflowing` 111.5 s（`wire_only`，failed=[]；8 个 worldgen feature + `/streams` 命令）；
  - `artifacts` 122.7 s、`farmers-delight-refabricated` 109.1 s、`magic-vibe-decorations`
    104.3 s、`the-graveyard-fabric` 159.0 s、`prefab` 106.8 s、`friends-and-foes` 123.8 s、
    `decocraft` 123.1 s、`roadweaver` 101.7 s（`wire_only`）、`roguelikedungeons` 101.5 s
    （`command_only`）、`big-globe` 234.6 s、`fish-of-thieves` 224.3 s。
- 全部 13 根 `root_init=True join=True`；无 `[bridge incomplete]` 标记。
- 最新 16 个 `host*.log` 运行期错误扫描：仅 7 条既有命中（big-globe `BigGlobeConfig_ImplementConfigData`
  NoClassDef + `PlayerManager_InitializeSpawnPoint` sugar 跳过 ×2、cc `DataFixersMixin`
  VerifyError ×1、fish `MixinDataFixers` VerifyError ×2），无新增
  `mcchajian$direct`/`IllegalAccessError`/`NoSuchFieldError` 等错误。
- 事件相关 WARN（如实记录、不阻断）：cc `SERVER_STARTED` 的 CreativeModeTabs 重建 NPE、
  `allow-block-break` 监听器 NPE（破块事件参数为 null）；`fabric-hooks bound=20
  state=named(events=10),intermediary(events=10)`。

### 4.6 REL 9 项顺序回归（`build/rel-r100/`，`rel-r100-*.log`，06:01–06:09）

本轮 REL 一次顺序跑**全部通过、无瞬时失败**：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2850 ms） |
| `crafting_probe.py` | **15/15**，`pass=true` |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0`（`--plugins build/cmd-probe/plugins`） |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true`（含 4 项命令插件检查；r99 无插件核心 41/41） |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true`（含 4 项插件检查；r99 无插件核心 32/32） |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

- 说明：`serverFacade()` 接入 `CommandSourceStack.getServer()` 后，REL 命令/容器/功能/维度
  探针均无回归；`command_probe` 466/466、`container_round2` 66/66 全绿。

## 5. 残余边界（如实）

- **事件参数仍多为 null**：`PlayerBlockBreakEvents.BEFORE/AFTER`、join/quit、chat、
  damage 等事件宿主仍传 null 参数（诚实边界）；cc 的破块监听器因此 NPE（WARN 后跳过），
  cc 破坏方块钩子未生效。接通真实 block state/player 参数是后续工作。
- **SERVER_STARTED 的 CreativeModeTabs 重建未建模**：cc `onServerStarted` 仍失败（WARN），
  不影响 `/computercraft dump`（依赖 SERVER_STARTING 的 ServerContext）；创造模式标签页
  实际重建未发生。
- **MinecraftServer 门面是极简的**：只建模 `getWorldPath`、`registryAccess`（空 lookup 代理）、
  `isSingleplayerOwner`；`SaveProperties`（`method_27728`）、玩家列表、世界时间/天气、
  服务器命令上下文等未建模，调用会得到明确失败，不伪造。
- **registryAccess 代理为空**：ComputerCraft 需要真实物品/方块查表的通用外设方法会得到
  空结果/明确不支持；`/computercraft dump` 的空计算机表不涉及查表。
- **streams 世界生成**：8 个 worldgen feature 仅 Java 注册；无 C++ worldgen 表桥接，
  `wire_only` 如实标注。
- B4-41 遗留：fish `MixinV3439`、fish `MixinDataFixers`、cc `DataFixersMixin` 的 DFU
  外部父类压平/VerifyError 保持；ChunkHolder 3 个 `updateFutures*` 注入点仍缺。
- MappedRegistry 影子字段同步只在 `registerEntry` 路径验证；`remap/unmap` 运行期路径未验。

## 6. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug cc-tweaked \
  --shadow build/fabric-r12z/classes-real-intermediary
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug streams-reflowing \
  --shadow build/fabric-r12z/classes-real-intermediary
python -B -X utf8 tools/server-bench/heavy_join_probe.py --all \
  --shadow build/fabric-r12z/classes-real-intermediary
```
