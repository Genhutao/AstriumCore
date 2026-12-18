# 第 55 轮（B5-2）审计：heavy_join 全 13 目标回归（11 绿 + 2 真实缺口）

日期：2026-12-19
基线：`52a4846`（B5-1 100 模组 + 20 并发）。B5 缺口清单 §4.3：`heavy_join_probe` 有 13 个
join 目标，但 round39–42 之后只复跑过 5 个（big-globe / fish / graveyard / artifacts /
friends-and-foes），其余 8 个（cc-tweaked、farmers-delight、magic-vibe、streams-reflowing、
prefab、decocraft、roadweaver、roguelikedungeons）长期未复测。本轮在 heavy-r33 宿主 + 当前
Java/探针下逐一跑完 13 个目标（每次单独进程、1 GiB/4 核限额、100–230 s），并修正两处探针
元数据/口径错误。

## 1. 全 13 目标结果（最终）
| 目标 | 结果 | 耗时 | 备注 |
|---|---|---|---|
| big-globe | PASS `failed_checks=[]` | 226.0 s | r52（B3-6 楼梯形状）后 |
| the-graveyard-fabric | PASS | 154.2 s | r51b（B3-5 实体属性）后 |
| fish-of-thieves | PASS | 220.9 s | r51 后 |
| artifacts | PASS | 119.7 s | r51b 后（mimic 60 HP→9 击） |
| friends-and-foes | PASS | 121.0 s | r55（首次在 B3-5 实体属性后复测） |
| farmers-delight-refabricated | PASS | 105.0 s | r55（模组配方加载后首次复测） |
| roadweaver | PASS | 101.9 s | r55 |
| magic-vibe-decorations | PASS（修探针后） | 103.8 s | r55b；原失败 `update_tags` 口径 |
| decocraft | PASS（修探针后） | 119.3 s | r55b；原失败 `update_tags` 口径 |
| roguelikedungeons | PASS（修探针后） | 101.2 s | r55b；原失败 `update_tags` 口径 |
| prefab | PASS（修元数据后） | 103.2 s | r55b；原失败为过期物品 id |
| **cc-tweaked** | **FAIL（真实缺口）** | 104.8 s | `content.command_expectations_met` / `mod_commands_usable` |
| **streams-reflowing** | **FAIL（真实缺口）** | 101.8 s | `content.mod_blocks_visible` / `mod_blocks_recognized` |

**最终：11/13 绿；2 个真实重型模组兼容缺口**（见 §3），不通过改断言掩盖。

## 2. 本轮修正（探针口径/元数据，非服务器行为）
1. **`content.update_tags_has_mod_namespace` 口径错误**（magic-vibe / decocraft / roguelike）：
   - 旧断言要求 Update Tags 原始字节里出现 13 个目标 modid 之一；但 `token_namespaces` 的
     ID 正则要求命名空间至少 2 字符，`c:`（Fabric 通用约定标签）永远匹配不到；且
     decocraft / roguelikedungeons 的 jar **没有任何 tag 文件**（0 个），magic-vibe 只有
     `data/fabric/tags/blocks/mineable/...` 旧式标签。
   - 实际 Update Tags（0x0D）帧含 **405 个非 minecraft 标签**，全部是 `c:` 通用标签
     （`c:animal_foods`、`c:armors`、`c:barrels` …）；prefab 为 427 个（`c:` + `prefab:`
     自有标签）。即非原版标签同步本身正常。
   - 新断言：解析 `update_tags_map`，要求存在任意**非 minecraft 命名空间**标签，并记录
     `non_minecraft_tag_namespaces` / `non_minecraft_tags_sample` / `target_mod_tag_namespaces`；
     目标自有标签仍由 `content.update_tags_mod_tag_sync`（`sync_expect.tags`）精确校验。
   - 复测：magic-vibe / decocraft / roguelike 均 `failed_checks=[]`（`c:` 405 个；prefab
     `c:` + `prefab` 427 个，`tag_checks` 通过）。
2. **prefab 过期物品元数据**：
   - TARGETS `items` 原为 `prefab:item_basic_structure`、`prefab:item_bulldozer`；
     prefab 6.3.0 中 `item_basic_structure` 仅剩 lang 键（无 `assets/prefab/items/...json`，
     `/give` → `Unknown item`），且 `server_loot_command` 的 `loot_mod` 表取 `items[0]` →
     整段失败；`item_bulldozer` 实际已注册（wire id 1542）。
   - 改为两个真实注册物品：`prefab:item_bulldozer`（1542）、`prefab:item_logo`（1567）；
     复测 `/give`、0x14/0x6A 同步、`/loot give ... r19probe:loot_mod` 全部通过。

## 3. 两个真实缺口（阻塞证据）
### 3.1 cc-tweaked：`/computercraft dump` 需要真实 `MinecraftServer` 单例
- 方块/物品可用：`computercraft:computer_normal` `/setblock` 成功；`computercraft:disk`
  `/give` 成功（运行时 id 1509，0x14/0x6A 同步）；`/computercraft` 命令在命令树中注册。
- 命令执行：`/computercraft dump` → `Command failed: NullPointerException: Server cannot be
  null`（ComputerCraft 命令实现调用 `MinecraftServer.getServer()` 类静态单例；本运行时
  Java 侧通过 CommandBridge 执行命令，没有真实 MC server 实例，该单例为 null）。
- `bridge_ok=False`（`content_state=world_command_only`），`content.command_expectations_met`
  与 `content.mod_commands_usable` 失败。
- 修复方向：为影子层提供 `MinecraftServer` 单例/最小服务器上下文（`getServer()`、玩家列表、
  server level 访问），或命令桥注入 server 代理；需评估 ComputerCraft `dump` 及同类命令实际
  访问面。属真实缺口，保留失败。

### 3.2 streams-reflowing：`streamsreflowing:stream` 方块未注册（模组内部授权/反篡改门控）
- 现象：`/setblock 12 100 11 streamsreflowing:stream` → `Unknown block type`；`/mod-content`
  仅列出 8 个 `worldgen/feature`（`river_carver`、`stream_vegetation`…），**无 block 段**；
  `/streams reflow cancel` 可用（`No reflow is running.`）；`mod_blocks_visible=0`。
- 字节码证据（StreamsReflowing 2.17.5）：
  - 主入口 `StreamsReflowingFabric.onInitialize()` 只注册 `worldgen/feature`；
  - 方块 `streamsreflowing:stream` + `flowing_stream` + 物品的注册在
    `streamsreflowing.proprietary.SourceGivenToAuthorizedOnly_005.proprietary1()`（静态初始化
    构造 `LicensedCodeNotForAnalysis_005` 方块并 `Registry.register(BLOCK, ...)`）；
  - 该注册只在 `StreamsReflowingFabric.proprietary1(boolean)` 里调用：`SourceGivenToAuthorizedOnly_003.y()`
    为 false 时才执行；`y()` 读取混淆静态标志（`cy`/`cv`/`Y()`/`SeeAiNoticeConstant_003`），
    命名与结构表明是模组自身的授权/反篡改检查；
  - 服务器入口 `StreamsReflowingFabricServer.onInitializeServer()` 确实被调用（host log
    `init id=streamsreflowing entry=...FabricServer method=onInitializeServer()`），主入口也执行，
    但方块未注册 → 该门控在影子运行时下判定为跳过注册。
  - 该模组 `assets/streamsreflowing/blockstates/stream.json`、`models/block/stream.json` 存在，
    但 `data/` 下无对应 loot table / block tag（大量世界行为由 mixin/worldgen 驱动）。
- 处理：**不绕过**模组授权/反篡改门控；`streamsreflowing:stream` 留作真实兼容缺口（TARGETS
  保留该方块期望，失败如实保留）。`/streams` 命令与 8 个 worldgen feature 注册已可验证。

## 4. 边界
- 13 个目标逐个独立进程运行（heavy-r33 宿主 + 当前 Java/探针）；big-globe/graveyard/fish/
  artifacts 分别来自 r52/r51b/r51/r51b（B3-6/B3-5 之后）；B4-1 Mixin TAIL 仅影响
  `CreativeModeTabsMixin`，已由 screen（19/19 root init）覆盖；cc-tweaked / streams 的
  2 个失败在 r55 与复跑中一致（非偶发）。
- 本次未重跑 `screen_heavy` 全 19 根（B4-1 时已 19/19）；未运行 8 个目标以外的 100 模组扩展。
- 重型目标耗时 100–230 s/个，仅单连接 bot；不代表 20 人下各模组玩法全部验证。
- 其它未纳入的失败候选（如 arts_and_crafts 缺 jinxedlib、bygonenether VerifyError 等）见
  round54 审计；仍为真实重型兼容缺口清单。
