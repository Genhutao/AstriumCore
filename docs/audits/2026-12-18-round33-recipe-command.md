# 第 33 轮审计：`/recipe`（Paper 1.21.11 真实抓包 display 元数据 + 全量 1470 配方解锁/移除）

日期：2026-12-18
基线：`7d3e115`（第 32 轮；执行器 81，占位 2；`/recipe` 仍是"缺 recipe 显示元数据"占位）。
目标：用**真实 Paper 1.21.11 抓包**补齐 `RecipeBookWire` 一直缺失的 display 元数据（display id、
shapeless/shaped/furnace/stonecutter/smithing display 负载、group、category、requirements、flags），
实现原版 `/recipe <give|take> <targets> <recipe|*>` 全量 1470 配方，并移除 `recipe` 占位。

## 抓包与数据来源（真实 Paper 1.21.11）

- 测试服：`J:/MC-chajian/_testserver`（Paper 1.21.11，`online-mode=false`，flat 世界，port 25565）。
  临时把 `RecipeProbe`（离线 UUID `b5c66585-...`）加入 `ops.json`（level 4），抓包后恢复 `[]`。
- 抓包工具（已入库）：`tools/codegen/capture_recipe_displays.py`。真实协议 bot（`HeavyBot`）
  登录 Paper；对 `reference/mcdata/recipes/*.json` 的 1470 个配方按 id 排序逐个执行
  `recipe give @s minecraft:<id>`，收集 `ClientboundRecipeBookAdd(0x48)`（count=1）帧：
  - 1458 个配方有显示：从帧中取出**原始 entry 字节**（displayId + display 负载 + group +
    category + requirements + flags）；`display id` 取 entry 首 VarInt；
  - 12 个自定义/特殊配方（`armor_dye`、`banner_duplicate`、`book_cloning`、`decorated_pot`、
    `firework_rocket`、`firework_star`、`firework_star_fade`、`map_cloning`、`map_extending`、
    `repair_item`、`shield_decoration`、`tipped_arrow`）不产生 0x48（无 display）；
  - 另抓 `/recipe give|take @s *` 回复与帧：`Unlocked 1470 recipe(s) for RecipeProbe` /
    `Took 1470 recipe(s) from RecipeProbe`（文案计数 = 配方数 1470，不是显示数 1458）；
    `give *` 0x48 = 1458 entry；`take *` 0x49 = 1458 个 display id（`0..1458` 缺 `770`；
    与 Paper `RecipeManager.unpackRecipeInfo` 的 id 分配/一项跳过一致，抓包逐配方验证
    `map=769`、`melon=771`、`yellow_terracotta=1458`、`crafting_table=284`）；
  - 单配方：`give melon` → 0x48 count=1、displayId=771、entry 末尾 flags=3（notification+highlight）、
    replace=0；`take melon` → 0x49 count=1、id=771；重复 give/take 与 special 配方 →
    `No new recipes were learned` / `No recipes could be forgotten`；未知配方 → `Unknown recipe: <id>`；
    默认进服：0x48 replace=true 空包 + 0x48 1 条（crafting_table display 284、flags=2）。
- 产物：`tools/codegen/data/recipe_displays_capture.bin`（`MCRD1` 紧凑二进制，153,716 字节；
  1470 配方 + 1458 原始 entry + 12 无显示标记，入库）→ `tools/codegen/gen-recipe-displays.py`
  （校验计数/排序/entry 首 VarInt 与 display id 一致/关键 id 后）生成
  `java/rt/src/com/mcchajian/rt/recipe/RecipeBookDisplaysData.java`（base64 分块，~206KB）。

## 实现

| 组件 | 说明 |
|---|---|
| `RecipeBookDisplays`（新） | 解析抓包：`entry(id)`（normalize、displayId、原始 entry 副本）、`isKnownRecipe`、`rawEntry(id, flagsOverride)`（-1 保留抓包 flags；否则替换末尾 flags 字节）、`recipeForDisplay(displayId)`、`allIds()`（1470，排序）、`displayCount()`（1458）、`recipeCount()`（1470）。 |
| `RecipeBookWire`（重写） | `addRaw(rawEntries, replace)`：`0x48` = count + 原始 entry 字节 + replace bool；`remove(displayIds)`：`0x49` = count + display id VarInts。不再手工重编码 display 负载。 |
| `RecipeBook` | `learn(ids, sendAdd)`：`/recipe give`——仅对未 known 且有显示的配方回放抓包 entry（flags=通知+高亮），一次性 0x48；返回新增显示数（0=无新增，-1=发送失败）；`forget(ids, sendRemove)`：`/recipe take`——移除 known 并发送 0x49 被移除 display id；返回移除显示数（0/-1）；`discover`/`initialPacket` 改为回放抓包 entry（初始包 flags=highlight?2:0；advancement 奖励 flags=2 保持既有高亮语义）；`markSeen(displayId)` 通过 display id 反查配方并清高亮；`knownIds/highlightIds` 诊断；playerdata 持久化格式不变。 |
| `PlayerProgression` | 类与 `recipeGive(entityId, ids)` / `recipeTake(entityId, ids)` 公开；Session 内 `bookSent && !sealed` 守卫，经 `sendPlayPacket` 发 0x48/0x49；返回 0/1/-1/-2（未就绪）。 |
| `RecipeCommand`（新） | `/recipe <give|take> <targets> <recipe|*>`；目标经玩家选择器层（可多玩家 → `... for N players` / `... from N players`）；`*` = 全部 1470 配方；单配方 = 规范化 id（未知 → `Unknown recipe: <id>`）；原版 en_us 文案与计数（配方数 1 / 1470）；失败 `No new recipes were learned` / `No recipes could be forgotten`；补全动作/玩家/配方 id（前缀匹配，≤40）与 `*`。权限 `minecraft.command.recipe`。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 81→82；删除 `recipe` 占位（剩余 1：`place`）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 82；13k：抓包数据完整性（1470/1458/12、关键 display id 与 770 未用）、`RecipeBook` 状态机（初始空包、learn melon→0x48 count=1/display 771/flags=3、重复/special→0、forget→0x49 [771]、discover→crafting_table 高亮、initialPacket 逐字节回放抓包 entry、markSeen、learn *→1457 entries 87KB+、forget *→1458 ids 0..1458 缺 770、save/load 往返）、命令错误路径（usage/未知动作/玩家不存在/`@e`）；`gap` 测试改查 `/place`。 |
| `heavy_join_probe` | 4b-quindecies：`/recipe` 全流程（melons 0x48/0x49、重复/special/未知错误、`take *` 清场、`give *` 1458-entry 0x48、`take *` 1458 ids 0..1458 缺 770、再 `give *` 留持久化状态）；5b 重启后校验初始 0x48 共 1458 entries 且 `take melon` 得 0x49 [771]（`server.recipe_persist`）。 |

## 实测证据（fish-of-thieves，`evidence.server_recipe`，16/16 子条件全真）

| 命令 / 观测 | 实际结果 |
|---|---|
| `/recipe give HeavyProbe minecraft:melon` | 回复 `Unlocked 1 recipe(s) for HeavyProbe`；0x48 `{count:1, first_display:771, replace:0, flags:3, bytes:92}`（与 Paper 单配方抓包 frame 长度 92 一致） |
| 再次 `/recipe give HeavyProbe minecraft:melon` | `No new recipes were learned` |
| `/recipe give HeavyProbe minecraft:armor_dye`（无显示特殊配方） | `No new recipes were learned` |
| `/recipe take HeavyProbe minecraft:melon` | `Took 1 recipe(s) from HeavyProbe`；0x49 `{count:1, ids:[771]}` |
| 再次 `/recipe take HeavyProbe minecraft:melon` | `No recipes could be forgotten` |
| `/recipe give HeavyProbe minecraft:nope` | `Unknown recipe: minecraft:nope` |
| `take *` 清场后 `/recipe give HeavyProbe *` | `Unlocked 1470 recipe(s) for HeavyProbe`；0x48 `{count:1458, first_display:0, replace:0, bytes:87444}`（与 Paper `give *` 空书抓包 frame 87444 字节一致；entry 字节逐条回放） |
| `/recipe take HeavyProbe *` | `Took 1470 recipe(s) from HeavyProbe`；0x49 `count=1458`，ids = `0..1458` 缺 `770`（`[0,1,2,3,4,5] … [1455,1456,1457,1458]`，集合与抓包完全一致） |
| 再次 `/recipe take HeavyProbe *` | `No recipes could be forgotten` |
| 再 `/recipe give HeavyProbe *`（留作持久化） | `Unlocked 1470 recipe(s) for HeavyProbe`；0x48 `{count:1458, bytes:87444}` |
| 重启后重连（`5b`，`evidence.restart_persist.recipe`） | 初始 0x48：`count=1458`、`replace=1`（仅一帧；持久化配方书全量重放，`initial_entries_total=1458`）；`/recipe take HeavyProbe minecraft:melon` → `Took 1 recipe(s) from HeavyProbe`，0x49 `[771]`（`take_id_ok=true`） |

自测：`CommandExecutionSelfTest` **472/472 PASS**（453 + 19 项 `/recipe` 断言）；`RecipeBook` 状态机与抓包数据校验全部通过。

## 边界与未覆盖（如实）

- **仅原版 1470 配方**：数据来自 Paper 1.21.11 内置配方；数据包/模组新增配方无 display 元数据 → `/recipe` 报 `Unknown recipe`；
  **合成/熔炼等实际配方逻辑仍由既有 `RecipeRegistry`（native 配方 ABI）支持**，`/recipe` 只管理配方书显示/解锁（与原版命令职责一致）。
- **配方书解锁状态持久化**：随 playerdata `recipeBook`（known/highlight id 列表）保存/重连重发；但**不写 `recipes` 之外的
  `recipeBook` 新字段**（如 `toBeDisplayed` 已有语义保持）；跨版本/外部 playerdata 的 `recipes` 中若含未知配方 id，`load`
  仍按既有严格校验处理（未知 id 报错——与原版 `Tried to load unrecognized recipe ... removed now` 不同，属既有边界）。
- **显示 flags**：`/recipe give` 回放抓包 flags（1457 条为 3、crafting_table 为 2，与 Paper 单配方抓包逐字节一致）；
  初始/重连包按 highlight 置 2/0（不发送 notification）；`give *` 与逐条 `give` 使用同一批 entry 字节。
- **目标多玩家**：消息计数按配方数（1470/1）与目标玩家数；未逐个玩家区分部分失败（任一目标发送失败即命令报错并停止，
  之前已发送的玩家不回滚——连接层失败场景，实测未触发）。
- **未验证**：真实图形客户端中配方书 UI 逐项渲染（无客户端）；抓包/回放字节与 Paper 逐字节一致作为客户端可见性依据。
- `recipe` 数据生成需重新抓包时依赖本地 Paper 测试服（工具已入库，非纯离线可复现）；抓包二进制已入库，生成 Java 纯离线可复现。
## 回归

- 三目标 join：`fish-of-thieves` / `artifacts` / `big-globe` 均 `JOIN_OK`；`server.recipe_command`（16/16）与
  `server.recipe_persist` 全部 PASS；既有 `data` / `fillbiome` / `debug` / `publish` / `attribute` /
  `setidletimeout` / `idle_kick` / `modblock_persistence` / `spectate` / `transfer` 等保持 PASS；仅剩 2 项静态
  注册表边界失败。
- 全量严格屏幕（heavy-r12 + r12z）：`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。
- 本轮为 Java-only + 数据/工具脚本（无 native 改动）；native 相关回归沿用第 31 轮同一二进制
  （`worldgen_probe` 59/59、红石 44/44、流体 12/12、`mob_probe` pass、`functional_probe` 41/41 & 32/32、
  `container_round2` 57/57）。
- 自测：`CommandExecutionSelfTest` **472/472**、`CommandSelfTest` 35/35、`TabTrim` 12/12、
  `PermissionSelfTest` 54/54。

- 剩余 1 个占位：`place`。
