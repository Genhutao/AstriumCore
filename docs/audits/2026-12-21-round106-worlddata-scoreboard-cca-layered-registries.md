# 第 106 轮（B4-49）：WorldData / Scoreboard（CCA 组件）/ LayeredRegistryAccess / WorldOptions

基线：`01898f8`（B4-48；`screen-h3c30779`：`large 19 32 0 661`、19/19、95/95、
targets 469、WARN 6；`rel-r105` 9/9 exit=0；`join-r105-final.log` 13/13 JOIN_OK
failed=[]、事件 WARN 3（cc getWorldData + allow-block-break、streams tick）、
roadweaver 3 × `map_access_sync`、graveyard 4 × `chronicle`）。

本轮针对屏幕剩余 WARN 的服务器/世界对象：
- cc SERVER_STARTED：`MinecraftServer.getWorldData()`（`method_27728`）null →
  `WorldData.enabledFeatures()` 之后 `CreativeModeTabs.tryRebuildTabContents`；
- cca SERVER_STARTED/STOPPED：`MinecraftServer.getScoreboard()`（`method_3845`）null →
  `ComponentProvider.getComponentContainer()`；
- modernerb SERVER_STARTING：`MinecraftServer.registries()`（`method_46221`）未建模
  （`LayeredRegistryAccess`）以及 `WorldData.getWorldOptions()`/`WorldOptions.seed()`；
- 其它残余：thermoo 自定义注册表 `thermoo:environment`、streams tick `<local2>` null。

## 1. 实现

### 1.1 WorldData 接口代理（`class_5219`）
`MinecraftServer.getWorldData()`（`method_27728`）→ `serverWorldData`：
- `enabledFeatures()`（`method_45560`）→ 真实 `class_7699`（FeatureFlagSet）壳
  （allocate + 绑定 24B shadow，`field_40175` mask=0）：表示 Java 侧当前未启用任何特性
  标记（不伪称已启用特性）；`CreativeModeTabs.tryRebuildTabContents` 另由 helper 接管；
- `getLevelName()`（`method_150`）→ 真实世界目录名（`serverWorldPath(null,null)` 文件名，
  回退 `"world"`）；
- `getGameRules()`（`method_146`）→ GameRules 接口代理：按原版常用默认值（多数布尔 true；
  `keepInventory`/`immediateRespawn`/`forgiveDeadPlayers`/`universalAnger`/
  `spectatorsGenerateChunks` false；整型 0）；**不读取 level.dat 实际游戏规则表**；
- `getDifficulty()`（`method_207`）→ `NativeBridge.worldDifficulty()` 真实映射；
- `isHardcore()`/`isDifficultyLocked()` false；未知方法按返回类型安全默认（Optional.empty/
  null/0/false）；
- `getWorldOptions()`（`method_28057`）→ 真实 `class_5285`（WorldOptions）壳：用
  `(seed, generateStructures=true, bonusChest=false)` 构造；seed 取
  `BukkitBridge.world().getSeed()`（真实 level.dat 种子），不可用时回退 0（不伪称）；
  `WorldOptions.seed()`（`method_28028`）重写为读取 `field_24526`。

### 1.2 CreativeModeTabs（`class_7706`）
- `tryRebuildTabContents(FeatureFlagSet, boolean, RegistryAccess)`（`method_47330`）→
  `creativeTabsTryRebuild` 返回 false：Java 侧创造模式标签页重建未建模（不伪造标签页内容）；
  调用方（CC）忽略返回值，仅作为启动期触发器。

### 1.3 Scoreboard（`class_2995`）与 CCA 组件容器
- `MinecraftServer.getScoreboard()`（`method_3845`）→ `serverGetScoreboard`：通过真实构造器
  创建 `class_2995`（CCA `MixinScoreboard`/`MixinServerScoreboard` 已织入）。
- 实测发现：构造器路径未使 `MixinScoreboard` 注入的 `components` 字段落地（
  `getComponentContainer()` 仍返回 null；CCA 监听器在 `ComponentProvider.getComponentContainer`
  NPE）。按 CCA 自身工厂手动初始化：
  - 从线程上下文类加载器取 `org.ladysnake.cca.internal.scoreboard.StaticScoreboardComponentPlugin`，
    读取 `scoreboardComponentsContainerFactory`（必要时调用 `ensureInitialized`）；
  - 通过 `ScoreboardComponentContainerFactory` **接口**方法 `create(Scoreboard, MinecraftServer)`
    调用（lambda 实现类是隐藏类，直接对 lambda 类反射 invoke 会 `IllegalAccessException`；
    改走接口 `Method` + `setAccessible(true)` 后成功）；
  - 把返回的真实 `ComponentContainer` 写入 `class_269` 上 mixin 注入的 `components` 字段，
    并设置 `field_13428 = serverFacade()`。
- 之后 CCA `onServerStarted` 调 `getComponentContainer().onServerLoad()`、
  `onServerStopped` 调 `onServerUnload()` 均在真实容器上执行完成（WARN 消失）。

### 1.4 LayeredRegistryAccess（`class_7780`）
- `MinecraftServer.registries()`（`method_46221`）→ `serverRegistries`：真实 `class_7780`
  壳（allocate + 绑定 24B shadow），`field_40583 = serverRegistryAccess(server)`，
  `field_40581/40582 = emptyList()`。
- `compositeAccess()`（`method_45926`）→ `layeredRegistryComposite` 读 `field_40583`
  （缺省回退 `serverRegistryAccess`）。
- modernerb `initStarting` 链路：`registries().compositeAccess().lookupOrThrow(worldgen 某
  注册表)` 得到动态空注册表 → 遍历为空；`worldData.getWorldOptions().seed()` 得到真实世界
  种子；`SERVER_STARTING` 监听器真实执行完成、WARN 消失。

## 2. 实测（屏幕逐次收敛）

| 屏幕 | 变更 | WARN | 说明 |
| --- | --- | --- | --- |
| `screen-a_8tbtxe` | WorldData + CreativeModeTabs | **5** （6→5） | cc SERVER_STARTED `getWorldData` 清除；cca 仍 `getComponentContainer` null |
| `screen-4wrlhxqe` | + CCA 手动容器（接口调用修复） | **3** （5→3） | cca SERVER_STARTED/STOPPED 清除；余 modernerb registries()/thermoo/streams tick |
| `screen-x0_jy2zz` | + LayeredRegistryAccess/WorldOptions | **2** （3→2） | modernerb SERVER_STARTING 清除；余 thermoo 自定义注册表、streams tick |

- 最终屏幕 `screen-x0_jy2zz/large/screen.log`：
  - `large 19 32 0 688`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
    jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **688 MiB**；
  - 织入统计与 B4-48（`screen-h3c30779`）同口径对比：applied 469、inject skipped 244、
    modifyArg 34、VerifyError 2、interface 172、transform 461、spec skipped 45、
    direct unavailable 1 —— **全部不变**；新增 `class_7780`/`class_5285`/`class_7706`
    目标未引入新 VerifyError/初始化失败；
  - 剩余 2 条 WARN：
    1. thermoo SERVER_STARTED：`Registry thermoo:environment not found in BuiltInRegistries`
       —— thermoo 用 Fabric `FabricRegistryBuilder.createSimple(...).buildAndRegister()`
       注册自定义注册表；这些自定义注册表不在 native BuiltInRegistries 表中，需 Fabric 自定义
       注册表桥接（本轮未做）；
    2. streams tick-end：`class_3218.method_14178()` 的 `<local2>` 为 null（其噪声/地形 tick
       路径；未臆测修复）。
- 过程故障如实记录：
  - `screen-t9x534lz` 一次 120s 超时（`limited_host` 在 biomeswevegone init 期间，伴随
    block state space exhausted 日志）；发生在一次 javac 失败后使用旧 class 的屏幕尝试，
    重新构建后连续屏幕均正常（~40–60s）。
  - CCA 手动容器前两次失败：`IllegalAccessException ... StaticScoreboardComponentPlugin$$Lambda`
    （隐藏 lambda 类方法不可直接反射）；改走接口 `ScoreboardComponentContainerFactory.create`
    后成功。
  - `serverWorldPath` 初始误用单参调用导致编译失败，改为 `serverWorldPath(null, null)` 后通过。
- 构建成功；`MixinSelfTest` **PASS 153 / FAIL 0**。

### 2.1 REL 9 项顺序回归（`build/rel-r106/`，`rel-r106-*.log`，12:45–12:53）

最终构建全部 9 项一次顺序通过（exit=0，无重试）：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（2911 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

### 2.2 重型 13 根真实进服（最终 `join-r106-final.log`，12:53–13:22）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过；
  11 根 `world_command_only`、`roguelikedungeons` `command_only`、
  `streams-reflowing`/`roadweaver` `wire_only`。
- **逐根 `custom_payloads_received`**：
  - `roadweaver`：3 × `{"channel":"roadweaver:map_access_sync","bytes":1}`（零事件 WARN）；
  - `the-graveyard-fabric`：4 × `{"channel":"graveyard:chronicle","bytes":2}`；
  - 其余 11 根 `[]`。
- **事件 WARN 仅 2 条（B4-48 重型 3 条 → 本轮 2 条）**：
  - `cc-tweaked`：allow-block-break `state` null（需要真实方块状态；cc getWorldData 已清除）；
  - `streams-reflowing`：tick-end `<local2>` null（`class_3218.method_14178`）；
  - 无 SERVER_STARTING/STARTED/STOPPED WARN、无 JOIN WARN、无建壳/初始化/nativePtr 错误。
- thermoo/cca 不在 13 根重型根闭包内（仅合并屏包含）；其 WARN 状态见 §2.4 屏幕。

## 3. 残余边界（本轮实测暴露 / 仍未建模）

- **Fabric 自定义注册表**：thermoo 等模组通过 `FabricRegistryBuilder.createSimple(...)
  .buildAndRegister()` 创建的注册表（`thermoo:environment` 等）尚未接入 RegistryAccess；
  `lookupOrThrow` 仍抛 not found。需要桥接 Fabric registry-sync 的自定义注册表存储。
- **streams tick**：`class_3218.method_14178()` 的 `<local2>` 为 null；依赖区块源/噪声
  生成器的 tick 逻辑仍未完整建模。
- **WorldData 细节**：`enabledFeatures()` 为空掩码；`getGameRules()` 为原版常用默认值而非
  level.dat 实际规则；`isRaining/isThundering` false；`setRaining` 无操作；世界种子不可用时
  `WorldOptions.seed` 回退 0（不伪称）。
- **CreativeModeTabs**：`tryRebuildTabContents` 无操作返回 false；Java 侧创造标签页内容
  未重建（依赖运行时物品/标签页数据）。
- **CCA Scoreboard 构造器注入**：Mixin 的 `initComponents` 未在该构造路径落地，当前由
  runtime 按 CCA 工厂手动初始化容器；后续可查 Mixin 构造器注入对 `class_2995` 的落点。
- 既有：动态注册表为空视图；`DimensionDataStorage` 仅内存；`getGenerator`/区块内容未建模；
  fish 枚举扩展 mixin；Component 流 codec；`PacketSender`；DataFixers VerifyError；
  ChunkHolder `updateFutures*`；ARM64 等不变。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12z/classes-real-intermediary \
  build/lite-host/heavy-r5/final/mcchajian_host.exe --pinned \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only large --require-roots
```
