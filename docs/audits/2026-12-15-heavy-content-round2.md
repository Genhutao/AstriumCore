# 重型模组真实内容注册与进服/世界内可用（round2，task-183）

工作树：`J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier`（分支 `protocol-393-play-verifier`）。
本文件记录 task-183 的审计、设计、WIP 交接与诚实边界。**本轮最终未把内容语义层合入 `java/rt`**：为保住 lead 的最终全量/进服验证与提交，`RealShadowRuntime.java` / `RealShadowSemantics.java` 已由 lead 接手恢复为可编译状态；本任务的完整设计与代码保存在 `build/tmp/heavy-content-wip/`（见 §3.3 / §6），下一轮可直接续做。

---

## 0. 结论摘要（先看这里）

| 项 | 状态 | 证据 |
| --- | --- | --- |
| 19 根重型模组 onInitialize 真实调用面审计（含闭包依赖、嵌套 jar 常量池） | ✅ 完成 | `build/heavy-content/audit/init-surface.json`、`build/heavy-content/audit/init-surface.txt`、`build/heavy-content/audit/per-root-calls.json`、脚本 `build/heavy-content/audit_init_surface.py`、`build/heavy-content/per_root_calls.py` |
| 已 strict 初始化根模组的进服/内容可见性现状 | ✅ 已实证（heavyjoin task-191） | `build/heavy-join/<slug>/result.json`、`docs/audits/2026-12-16-heavy-join.md`：7 根中 6 根 `init + Join Game + /setblock /give /summon 原版命令` 可跑；**模组命令/方块/物品/实体全部不可见**（`Unknown command` / `Unknown block` / `Unknown item` / `Unknown entity`；`command_tree.mod_tokens` 全 false；`registry_data.mod_namespace_entries=0`） |
| 真实内容/注册/命令语义层（`RealShadowRuntime` + `RealShadowSemantics`） | ⚠️ **代码完成但未合入共享文件**（编译未收尾，存在 4 个 helper 缺口 + glue；见 §3/HANDOVER） | `build/tmp/heavy-content-wip/RealShadowRuntime.java.wip2`、`RealShadowSemantics.final.java`、`HANDOVER-glue.md`、`heavy-content-wip.patch` |
| `ModContentBridge`（命令注册表接入、`/mod-content`、`/give` `/setblock` 识别） | ❌ 未实现（设计已完成；接入点见 §4） | 本文件 §4 |
| `tools/server-bench/heavy_join_probe.py` | ✅ 由 heavyjoin（task-191）交付，本轮**未覆盖**（避免写域冲突） | `tools/server-bench/heavy_join_probe.py`、`docs/audits/2026-12-16-heavy-join.md` |
| 可宣称"可玩"？ | **否**。本轮的诚实结论：已 init 根模组进服可跑、原版命令可用；**模组注册内容尚未进入任何客户端/世界可见表**（命令表、配置注册表数据、C++ 方块/物品表、mob 池都未接）。 | 见 §2、§5 |

**本轮 WIP 的可复现价值**：把「注册表索引 + 真实对象值语义（Item/ItemStack/Block/TagKey/SoundEvent/FeatureFlagSet/Holder/DataComponentType）+ 真实 Brigadier `CommandRegistrationCallback` → 进程命令表 + CommandSourceStack/Permission 桥」的**完整实现**保存为可直接合并的源码/补丁，并列出精确接入点；下一轮预计 0.5–1 天可合入并跑通 `/roguelike config reload` 等真实命令。

---

## 1. 审计：重型模组 onInitialize 真实调用面

脚本：`build/heavy-content/audit_init_surface.py`（常量池扫描 19 根 + 依赖闭包 + 嵌套 `META-INF/jars/*.jar`，经 merged tiny 映射到 named 名）与 `build/heavy-content/per_root_calls.py`（逐根注册/命令/事件调用点）。原始数据：`build/heavy-content/audit/init-surface.{json,txt}`、`per-root-calls.json`。

### 1.1 特性热度（19 根聚合引用数 / 出现的根数）

| 特性 | 引用数 | 根数 | 说明 |
| --- | ---: | ---: | --- |
| block（Block/BlockState/BlockBehaviour/Properties/Blocks/StateDefinition/BlockEntity） | 21,103 | 19 | 最高频：`BlockState` 4,198、`Block` 2,918、`Blocks` 811、`BlockBehaviour` 598 |
| registry（Registry/BuiltInRegistries/Registries/MappedRegistry/RegistryAccess/DefaultedRegistry） | 13,245 | 19 | `Registry` 2,064、`BuiltInRegistries` 1,322、`Registries` 1,061、`RegistryAccess` 1,060、`DefaultedRegistry` 662 |
| item（Item/Item$Properties/ItemStack/Items/CreativeModeTab） | 12,882 | 19 | `ItemStack` 2,777、`Item` 2,259、`Item.Properties` 高频链式构造、`Items` 415、`CreativeModeTab` 342 |
| fabric_event（Event/EventFactory/各类 Fabric API 事件回调） | 9,074 | 19 | `Event.invoker` 1,548、`EventFactory.createArrayBacked` 1,397、`Event.register` 698 |
| holder（Holder/Holder$Reference/HolderLookup） | 5,510 | 19 | `Holder` 2,502、`HolderLookup` 1,351、`Holder$Reference.key` 211 |
| entity（EntityType/Entity/EntityType$Builder） | 5,375 | 19 | `Entity` 2,050、`EntityType` 1,201、`EntityType.Builder` 常见 |
| tag（TagKey/TagLoader） | 2,489 | 19 | `TagKey` 1,744；`TagKey.create` 240 次引用 |
| data_component（DataComponentType/Builder/DataComponentPatch/PatchedDataComponentMap） | 1,696 | 19 | `DataComponentType` 630、`DataComponentPatch` 434 |
| sound（SoundEvent/SoundEvents） | 1,646 | 19 | `SoundEvent` 589、`SoundEvents` 303 |
| command（Commands/CommandSourceStack/CommandRegistrationCallback/Brigadier） | 1,617 | 19 | `CommandSourceStack` 314、`Commands` 201、`CommandBuildContext` 121 |
| feature_flag（FeatureFlagSet/FeatureFlag/FeatureFlags/Registry） | 1,220 | 19 | `FeatureFlagSet` 554、`FeatureFlags` 160 |
| mod_loader（FabricLoader/ModContainer/ModInitializer） | 1,401 | 19 | `FabricLoader.getInstance` 488、`ModContainer.getMetadata` 172 |

### 1.2 逐根注册/命令/事件调用点（`per-root-calls.json` 摘要）

| 根模组 | Registry.register | registerForHolder | new Block | new Item | new ItemStack | TagKey.create | Event.register | 命令注册（源码调用） |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| big-globe | 16 | 2 | 12 | 6 | 14 | 9 | 19 | `CommandRegistrationCallback.EVENT`、`Commands.literal/argument`、`CommandDispatcher.register`（`builderb0y.bigglobe.commands.*`；`dump_registries` 等控制台可用） |
| roadweaver | 3 | – | – | – | 15 | 1 | 9 | `CommandRegistrationCallback.EVENT`（`net.shiroha233.roadweaver.command.MapAccessCommand`） |
| cc-tweaked | 1 | – | 2 | 3 | 14 | 3 | 2 | `CommandRegistrationCallback.EVENT`（`CommandComputerCraft` → `/computercraft`） |
| moderner-beta | 1 | – | – | – | – | 8 | 1 | `CommandRegistrationCallback.EVENT`（`DebugProviderSettingsCommand`） |
| fish-of-thieves | 31 | 2 | 9 | 5 | 38 | 8 | 2 | – |
| streams-reflowing | 3 | – | – | – | 1 | 6 | 2 | `CommandRegistrationCallback.EVENT`（`streamsreflowing.proprietary.AllRightsReservedNiceJohn_001`） |
| farmers-delight | 1 | 1 | 9 | 6 | 34 | 5 | 12 | – |
| friends-and-foes | 1 | 1 | 2 | 2 | 8 | 4 | 1 | – |
| the-graveyard | 2 | – | 13 | 5 | 17 | 4 | 3 | `CommandRegistrationCallback.EVENT`（`ChronicleCommand` `/chronicle`、`SpawnHordeCommand` `/horde`） |
| roguelikedungeons | – | – | – | – | 23 | – | 1 | `CommandRegistrationCallback.EVENT`（`RoguelikeCommand` `/roguelike config reload|dungeon`） |
| biomes-o-plenty | – | – | 17 | 1 | 8 | 3 | – | – |
| oh-the-biomes-weve-gone | 1 | 1 | 7 | 3 | 8 | 9 | 2 | `CommandRegistrationCallback.EVENT` |
| decocraft | 8 | – | 2 | 2 | 4 | 2 | 5 | – |
| artifacts | – | 1 | – | 2 | 3 | 2 | 8 | – |
| frostiful | 15 | 4 | 3 | 3 | 7 | 10 | 16 | `CommandRegistrationCallback.EVENT`（`RootCommand`/`WindCommand`） |
| repurposed-structures | 1 | – | – | – | 5 | 3 | 1 | – |
| critters-and-companions | – | 1 | 1 | 8 | 8 | 4 | 3 | – |
| magic-vibe-decorations | – | – | 144 | 15 | 20 | – | 16 | – |
| prefab | – | – | – | – | – | – | – | – |

**关键发现**：
1. 19 根全部直接调用 `Registry.register` 或经 architectury `DeferredRegister`（roadweaver/critters）间接注册；`BuiltInRegistries.*`/`Registries.*` 字段读取贯穿所有根。
2. **命令注册全部走真实 Fabric API `CommandRegistrationCallback.EVENT`**（真实 `fabric-command-api-v2` 模块，`Event`/`ArrayBackedEvent`/`EventFactoryImpl` 是纯 Java + lambda，无 ASM；`Event.DEFAULT_PHASE` 依赖 `Identifier.fromNamespaceAndPath`，当前真实语义已可支撑）。当前 `ModLoader` 只在启动后派发 lifecycle/tick/join 等 10 个事件，**从未派发 `CommandRegistrationCallback`**，因此所有模组命令从未进入进程命令表 → `heavy_join_probe` 的 `command_tree.mod_tokens` 全 false。
3. 命令处理器的真实依赖分布（决定"哪些命令能真实执行"）：
   - `roguelikedungeons` `/roguelike config reload`：只需 `CommandSourceStack.sendSuccess(Supplier, boolean)` + **`requires(PermissionCheck)`**（`Commands.LEVEL_GAMEMASTERS` → `PermissionProviderCheck` 实现 `Predicate`）。**最合适的首个真实命令验证目标**（`ConfigSettings.read()` + 文本 "Configurations reloaded"）。
   - `roadweaver` `/roadweaver ...`：`sendSuccess` + `getServer()` + `getPlayer().getGameProfile()`。
   - `graveyard` `/chronicle reset`、`/horde trigger`：需要 `getPlayer()`（`ServerPlayer` 壳）+ `ServerLevel`/`MinecraftServer`（`ChronicleState`、实体生成）→ 无真实世界对象，只能推进到明确失败。
   - `streams-reflowing` 命令：需要 `getLevel()`、`getBlockState` 等世界读写 → 同样受限。
4. 真实对象构造面：round4 生成器已为 `Block`/`Item`/`ItemStack`/`BlockBehaviour$Properties`/`Item$Properties`/`Blocks` 等生成带参构造器，但**构造器体只做 `super(字节数)`**（未把参数写入字段/未记录 Properties）；`ItemStack(ItemLike)` 后 `item/count` 均为空。当前 `heavy-init` 的 java_native 覆盖了 `Item.Properties.setId`、`BlockBehaviour.Properties.setId`、`TagKey.create`、`SoundEvent.createVariableRangeEvent`、`DataComponentType.builder/build`、`FeatureFlagSet.of`、`Block.getStateDefinition/registerDefaultState/defaultBlockState` 等，但 `Item`/`ItemStack` 的绝大多数方法仍是 dispatch/UOE，`Registry` 只改写了 3 个 `register` 静态方法（查询类 `getValue/getKey/keySet/stream` 在非 Proxy 句柄上仍是 dispatch），`Holder`/`Commands`/`CommandSourceStack`/`Permission*` 基本未实现。

---

## 2. 现状实证：已 init 根模组进服后「模组内容不可见」

来源：`build/heavy-join/_snapshots/final/<slug>/result.json`（heavyjoin/task-191 **最终跑批**：shadow tree 02:42:08 round5p + `java/rt/build/classes` 02:40:16，与 lead `final6` 全量同快照；`docs/audits/2026-12-16-heavy-join.md` §6/§6.1）。`heavy_join_probe.py` 已把结果分成三态：`Unknown`（未注册）/ `Java-only registered`（Java 已注册但运行时表不可用）/ 真正可用；本快照下全部目标仍为 `Unknown`。

**最终跑批：6/7 根 init + 进服 OK**（decocraft、prefab、roadweaver、roguelikedungeons、streams-reflowing、the-graveyard-fabric）；`friends-and-foes` 根 **FAILED**（`Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`，上游 `fabric-registry-sync-v0` `VarInt#getByteSize` UOE；class_7923/accessor 级联已解除）。6 根进服根均 `verdict.content_visible_in_runtime=false`、`join_ok=true`。

| 根模组（final 快照） | init | 进服 | 模组命令 | 模组方块 `/setblock` | 模组物品 `/give` | 命令树 mod token | 0x07 mod 项 | 0x0D mod 令牌 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| roguelikedungeons | ✅ | ✅ | ❌ `/roguelike config reload` → `Unknown command` | n/a（未注册方块） | n/a | `roguelike=false`（0x10 2660B 无 mod 令牌） | 0（23 帧/371 条仅 minecraft） | 0（613 minecraft 令牌） |
| streams-reflowing | ✅ | ✅ | ❌ `/streams reflow cancel` → `Unknown command`（根 literal `/streams`） | ❌ `Unknown block type 'streamsreflowing:stream'` | n/a | `streams=false` | 0 | 0 |
| prefab | ✅ | ✅ | n/a | ❌ `Unknown block type 'prefab:block_boundary'` 等 | ❌ `Unknown item: prefab:item_basic_structure` 等 | 全 false | 0 | 0 |
| the-graveyard-fabric | ✅ | ✅ | ❌ `/chronicle`、`/horde` → `Unknown command` | ❌ `Unknown block type 'graveyard:altar'` | ❌ `Unknown item: graveyard:bone_dagger` | `chronicle/horde=false` | 0 | 0 |
| roadweaver | ✅ | ✅ | ❌ `/roadweaver mapaccess info` → `Unknown command` | n/a | n/a | `roadweaver=false` | 0 | 0 |
| decocraft | ✅ | ✅ | –（无目标命令） | –（无目标方块） | –（无目标物品） | 全 false | 0 | 0 |
| friends-and-foes | ❌（`Unsupported registry: fabric-object-builder-api-v1:tracked_data_handler`） | ✅ | – | – | – | 全 false | 0 | 0 |

> 与 02:15 初步结果（旧快照）差异：仅 `friends-and-foes` 失败原因由 mixin 级联变为 `tracked_data_handler` 注册失败；模组内容可见性结论不变——**全部 `Unknown`、命令树无 mod 令牌、0x07/0x0D 无 mod 条目**。合入 heavy-content WIP 后的预期断言见 `docs/audits/2026-12-16-heavy-join.md` §6.1（当前均未观测到）。

即：**Java `Registry.register` 目前只写入 `RealShadowRuntime` 的内存 `RegistryData`（`getValue` 等查询可用），没有任何出口进入协议/世界层**：
- 命令：`ModLoader` 未派发 `CommandRegistrationCallback` → 未写 `SimpleCommandMap` → `NetworkCommandTree`/`CommandBridge` 看不到；
- 配置注册表数据（0x07 Registry Data）与 `Update Tags`：由 `native/src/net/acceptor.cpp`（`append_config_registry_data`，约 16171/17385 行）从 C++ 静态表构造，Java 侧无注入点；
- 方块：`BlockRegistry`/C++ `mc_reg_*` 是编译期 1166 原版方块/29671 state；`/setblock` 经 `BlockStates` → `Material.matchMaterial` → `BlockRegistry.blockIndexOfDirect`；模组方块无 Material/blockIndex；
- 物品：`GiveCommand` 经 `Material.matchMaterial`（原版 1505 物品，`ItemRegistryIds`）；`PlayerInventoryImpl` 只接受 `Material`；
- 实体：`SummonCommand` 经 `Bukkit EntityType.fromName` + `NativeBridge.worldSummon`（C++ `mobs.cpp` 静态 `mob_types.gen.cpp`，原版生物表）；
- 客户端 `<->` 服务端：1.21.11 的 `minecraft:block`/`item` 属静态注册表，不在配置阶段 Registry Data 同步；客户端没有模组内容定义，即便服务端能写 mod state 也无法正确渲染。

**结论：在 C++ 世界层/协议层不做动态注册的前提下，"模组方块/物品/实体真正可放置/给予/生成"不可达；可达且诚实的目标是**：
1. 模组命令真实注册进进程命令表 + 协议命令树 + 可执行（真实 Brigadier 语义）；✅ 可做
2. 模组内容在 Java 注册表真实登记，并可在运行时查询/列举（`/mod-content` 命令）；✅ 可做
3. `/give`、`/setblock`、`/summon` 对已注册模组 id 给出**"已由模组注册但世界层不可用"**的明确区分性回复（不再是 `Unknown item/block/entity`）；✅ 可做（小改 `GiveCommand`/`BlockStates`/`SummonCommand` + `ModContentBridge`）
4. 模组事件（`ServerPlayConnectionEvents.JOIN` 等）已由既有 `FabricEventHooks` 接线（7 根进服不崩）；本轮不扩展。
5. C++ 动态注册（方块/物品/实体池）→ 需 native/协议/客户端协同，**列为下一轮需要 lead/native 决策的阻断**（§5）。

---

## 3. 真实语义层设计（已写代码，保存在 WIP，未合入）

### 3.1 `RealShadowRuntime` 新增（`build/tmp/heavy-content-wip/RealShadowRuntime.java.wip2`，+~1900 行，位于文件 `// 9. 重型模组真实内容…` 段）

| 子段 | 内容 |
| --- | --- |
| `ContentEntry` + `CONTENT*` | `Registry.register` / `registerForHolder` 时自动记录 `(registryId, kind, id, value, seq)`；`contentEntries()/contentByRegistry()/contentByKind()/contentFind()/contentSummary()/contentReportLines()`；每条带 `worldBoundary()` 明确世界层边界（block/item/entity_type: "java-registry-only: C++ table not dynamically extended"） |
| `Registry` 默认方法真实语义 | `registryGetValue/GetKey/GetId/ContainsKey/GetOptional/GetResourceKey/KeySet/EntrySet/RegistryKeySet/Stream/Key/Freeze/GetValueOrThrow/GetOrThrowHolder/GetRandom` → 对任意 managed registry（含 `BuiltInRegistries.*` Proxy 与非 Proxy 句柄）真实读写内存 `RegistryData` |
| `RegistryHandler`（Proxy）补强 | `getOrThrow/ wrapAsHolder` → 返回真实 `Holder.Reference`（key+value 绑定）；`getRandom` 非空时确定性取首条；`registerForHolder` 走静态登记 + 记录内容 |
| `Holder` | `newHolderReference(key,value)` / `holderForValue(value)`（从内容索引反查真实 `ResourceKey`，key 形如 `minecraft:root`/`minecraft:<content id>`）/ `holderDirect` / `holderValue` / `holderKey` / `holderIs/isKey/isTag/isPredicate` / `holderIsBound` / `holderUnwrapKey` / `holderUnwrap`（DFU `Either` 反射，编译期不依赖 DFU）/ `holderKind` / `holderRegisteredName` / `holderTags`（空 stream，不伪造 tag 成员）/ `holderHash/holderEquals/holderToString` |
| `Block` / `Item` / `BlockItem` / `ItemStack` | `blockInit/itemInit/itemStackInit`（构造器桥：记录 Properties、ItemStack item/count/components 真实字段镜像 + identity 状态表）；`blockItemInit`（Block↔BlockItem 关联）；`itemAsItem/itemDefaultInstance/itemBuiltInHolder/itemDescriptionId/itemToString/itemDefaultMaxStackSize/itemCraftingRemainder`、`blockAsItem/blockToString`、`itemStackGetItem/GetCount/SetCount/IsEmpty/Grow/Shrink/Copy/CopyWithCount/CopyAndClear/ItemHolder/IsItem/IsHolder/IsTag/MaxStackSize/IsStackable/HoverName/ToString/Tags` |
| `TagKey` / `SoundEvent` / `FeatureFlagSet` / `DataComponentType` | `tagKeyCreate`（真实 TagKey + 记录 tag 索引 `TAGS_BY_REGISTRY`）、`tagKeys()`、`tagKeyRegistry/Location`；`soundEventCreate/CreateFixed/Location/FixedRange/GetRange/ToString`；`featureFlagEmptySet/SetCreate/ComputeMask/Contains/Empty/Subset/Intersects/Join/Subtract/Equals/Hash`；`dataComponentIgnoreSwapAnimation/IsTransient/Codec/StreamCodec/ToString` |
| 命令/权限桥 | `newCommandSourceStack(sender,x,y,z)` + `bindCommandSource`（stack↔Bukkit sender 绑定、位置侧表）；`commandSourceSendSuccess`（调 Supplier.get() → `RealShadowRuntime.componentString` → `CommandSender.sendMessage`，真实走协议 `system_chat`）；`commandSourceSendFailure/SendSystemMessage`；`commandSourcePlayer/PlayerOrThrow/Entity/IsPlayer/TextName/Server/Level/Permissions/Position`；`commandsLiteral/commandsArgument/commandsHasPermission`（真实 Brigadier builder）；`newPermissionLevelCheck`（`class_12091` AlwaysPass / `class_12092` 权限等级，映射：LEVEL_ALL→恒真、其余→OP 或宿主 `minecraft.command.gamemaster`，不伪造等级）；`permissionCheckCheck/Test`、`permissionSetHasPermission/Union`（`PermissionSet.hasPermission` → 真实 `CommandSender.hasPermission`）；`newVec3/vec3X/Y/Z`；`registeredModCommands()` |

### 3.2 `RealShadowSemantics` 新增（`build/tmp/heavy-content-wip/RealShadowSemantics.final.java`，末尾 `// 真实内容/命令语义（round2）` 段，+~450 行）

- 新增目标类（`TARGETS`/`TRACKED`）：`class_1792`(Item)、`class_1792$class_1793`(Item.Properties)、`class_1799`(ItemStack)、`class_2248`(Block)、`class_1747`(BlockItem)、`class_3414`(SoundEvent)、`class_6862`(TagKey)、`class_7699`(FeatureFlagSet)、`class_9331`+`class_9331$class_9333`(DataComponentType)、`class_6880`+`$class_6881`+`$class_6883`(Holder)、`class_2170`(Commands)、`class_2168`(CommandSourceStack)、`class_12095`(PermissionProviderCheck)、`class_12096`(PermissionSet)、`class_12090`+`$class_12091`+`$class_12092`(PermissionCheck)。
- 新改写原语：`helperDesc`、`toVoidHelper`（void helper）、`replaceConstantBoolean`、`shadowSize`（从无参构造器提取影子字节数）、`replaceCtor`（把生成构造器改写为 `this(shadowSize); invokestatic RT.<helper>(this,args...)` —— 用于 `Item(Properties)`、`Block(Properties)`、`BlockItem(Block,Properties)`、`ItemStack` 7 个构造器）。
- 20 个 `rewrite*`：`rewriteItem`（asItem/getDefaultInstance/builtInRegistryHolder/getDescriptionId/toString/getDefaultMaxStackSize/getCraftingRemainder/requiredFeatures）、`rewriteItemProperties`（effectiveDescriptionId/effectiveModel）、`rewriteItemStack`（7 构造器 + getItem/getCount/setCount/isEmpty/grow/shrink/copy/copyWithCount/copyAndClear/getItemHolder/is(Item/Holder/TagKey)/getMaxStackSize/isStackable/getHoverName/getDisplayName/getItemName/toString/getTags）、`rewriteBlock`（asItem/toString）、`rewriteBlockItem`（构造器）、`rewriteSoundEvent`（create/createFixedRangeEvent/location/fixedRange/getRange/toString）、`rewriteTagKey`（create + registry/location）、`rewriteFeatureFlagSet`（contains/isEmpty/subset/intersects/join/subtract/equals/hashCode/create/computeMask）、`rewriteDataComponentType/Simple`、`rewriteHolder/Direct/Reference`、`rewriteCommands`（literal/argument/hasPermission）、`rewriteCommandSource`（sendSuccess/sendFailure/sendSystemMessage/getPosition/getPlayer/getPlayerOrException/getEntity/getServer/permissions/isPlayer/getTextName/getLevel）、`rewritePermissionProviderCheck`（**补 `implements java/util/function/Predicate` + 注入 `test(Object)Z`**，修复生成器丢失 JDK 接口导致 `requires(PermissionCheck)` ClassCastException 的真实缺口）、`rewritePermissionSet`、`rewritePermissionCheck`。
- 与 `heavy-init` java_native 规则的重叠处理：`TagKey#create`、`SoundEvent#create/createFixedRangeEvent`、`ItemStack/Item/Block` 这些方法的 java_native 由本层改写覆盖（改名/记录更完整）；`FeatureFlagSet#of` 保留对方；`TagKey` 构造器**不**改写（避免 640 个原版 `Tags.*` 种子被记成模组 tag）。
- 与 `class_12095` 生成类现状的衔接：当前生成类 `PermissionProviderCheck extends ShadowBase`（丢了 `implements Predicate`），本层在 `interfaces` 补 `java/util/function/Predicate` 并注入 `test(Object)`；`class_2168` 无需实现 `PermissionSetSupplier`（Brigadier `requires` 直接以 stack 调 `test(Object)`，本层统一接受 stack 或 set）。

### 3.3 WIP 状态与精确接入点（`build/tmp/heavy-content-wip/HANDOVER-glue.md`）

| 文件 | 内容 | 合并方式 |
| --- | --- | --- |
| `RealShadowRuntime.java.wip2`（3,642 行） | 02:35 完整运行期（已修：重复 `soundEventCreate` 去重；`holderUnwrap` 改 DFU 反射） | 整体替换 `java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java` |
| `RealShadowRuntime` §2 glue（`HANDOVER-glue.md`） | 4 个 helper：`itemPropertiesDescriptionId`、`itemPropertiesModel`、`tagKeyRegistry`、`tagKeyLocation` | 粘到 `blockToString` 之前 |
| `RealShadowSemantics.final.java`（1,012 行） | 基于 HEAD+worldsim throwable 改动 + 末尾 20 个 `rewrite*` + 6 个原语 | 整体替换 `RealShadowSemantics.java` 后补 §1 glue（常量 19 行 + TARGETS 20 行 + switch 分支 40 行 + `rewriteDataComponentSimple`） |
| `heavy-content-wip.patch` / `runtime-wip.patch` | 历史 diff 快照（含中间态，**勿直接 apply**） | 仅审计留档 |

**编译时已知缺口（02:35 实测）**：`RealShadowSemantics` 缺 §1 glue；`RealShadowRuntime.wip2` 缺 4 个 helper；`com.mojang.datafixers.util.Either` 编译期依赖已改反射。以上按 HANDOVER 合入后应 0 error（未再实测——lead 已接手共享文件回退，按指示停止写入）。

---

## 4. 运行时内容接入设计（未实现，下一轮接入点）

新建 `java/rt/src/com/mcchajian/rt/mod/ModContentBridge.java`（或 `mixin/` 辅助），由 `ModLoader.initializeAll()` 在所有 Fabric 入口点执行完后调用 `ModContentBridge.onModsInitialized()`：

1. **真实命令注册**（最高价值，~1–2 h）：
   - 用 `sharedPrimaryLoader`（`ModLoader` 已有，`Load all` 阶段已设 TCCL）反射取 `net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT`（真实 Fabric API `ArrayBackedEvent`；若缺失则回退 `FabricApiSurface` 合成事件）；
   - 构造真实 `CommandDispatcher<CommandSourceStack>`；`event.invoker().register(dispatcher, null, selection)`（`selection` 取 `class_2170$class_5364` 枚举常量，`DEDICATED`）；异常逐 mod 记录不打断；
   - 遍历 `dispatcher.getRoot().getChildren()`：每个 literal 节点 → `ModBrigadierCommand extends org.bukkit.command.Command`（`execute` → `dispatcher.execute(label + " " + join(args), stack)`；`stack = RealShadowRuntime.newCommandSourceStack(sender, x,y,z)`；捕获 `CommandSyntaxException` → 发 failure 文本；其他异常 → 明确错误）；`SimpleCommandMap.register("mod", cmd)`（`CommandRegistry.commandMap()`；会进 `NetworkCommandTree` 与 `CommandBridge` 执行路径，下轮 `tab` 亦可按 Brigadier 子节点扩展）；记录 `[mod] command id=<mod> label=<label> root=<n>` 证据行。
   - 验证目标：`roguelikedungeons` `/roguelike config reload` → 真实 `ConfigSettings.read()` 执行，客户端收到 `Configurations reloaded`；`/roguelike` 进入命令树（`heavy_join_probe` 的 `mod_tokens.roguelike=true`）。`roadweaver` 的 `/roadweaver` 树节点进入即可（执行需 `getServer()`，预期明确失败）；`graveyard` `/chronicle`/`/horde` 进树，执行时因无 `ServerPlayer/ServerLevel` 明确报"not available"（不伪造）。
2. **`/mod-content` 命令**（~30 min）：`ModContentBridge` 注册一个 `Command`（`SimpleCommandMap.register("mcchajian", ...)`，不占用原版名）；`/mod-content [kind]` → `RealShadowRuntime.contentReportLines(kind)` 逐行 `sender.sendMessage`；协议机器人可在进服后执行并收到真实 Java 注册表清单；同时在 `ModLoader.initializeAll()` 末尾打印一行 `[mod] content <contentSummary()>`（供 `host.log` 证据/探针断言）。
3. **`/give` `/setblock` `/summon` 诚实识别**（~30 min；需改 `java/rt/src/com/mcchajian/rt/command/builtin/{GiveCommand,BlockStates,SummonCommand}.java` 各 5–10 行，或给 `ModContentBridge` 提供静态钩子）：
   - `GiveCommand`：`Material.matchMaterial` 为 null 时查 `RealShadowRuntime.contentFind("minecraft:item", args[1])`；命中 → 回复 `Item '<id>' is registered by mod in the Java registry, but the item/inventory layer is vanilla-only (1505 items; C++ item registry not dynamically extended); cannot give.`；未命中保持 `Unknown item`。
   - `BlockStates`：同样先查 `contentFind("minecraft:block", raw)`；命中 → `Block '<id>' is registered by mod in the Java registry, but the C++ block registry is vanilla-only (1166 blocks / 29671 states); cannot place.`；未命中保持 `Unknown block type`。
   - `SummonCommand`：`EntityType.fromName` 为 null 时查 `contentFind("minecraft:entity_type", raw)`；命中 → `Entity '<id>' is registered by mod in the Java registry, but the native mob pool is vanilla-only; cannot summon.`。
   - 这些回复让 `heavy_join_probe` 能区分「未注册」与「已注册但世界层不可用」——诚实边界可观察、可断言。
4. **配置注册表数据（0x07）**：数据由 `native/src/net/acceptor.cpp` 的 `append_config_registry_data` 从 C++ 静态表编码；Java 无注入点。模组注册的动态注册表条目（如 `worldgen/biome`）若要进包，需要 native 侧把「客户端同步注册表」条目的构造改为可接受 Java 侧名单（例如新增 JNI 查询 `mc_registry_mod_entries` 或由 Java 写共享内存表）。本轮未做，列为 native 配合项（§5）。
5. **命令树**：`NetworkCommandTree` 已从 `SimpleCommandMap.getKnownCommands()` 动态枚举（每 sender 权限裁剪、带 `commandGeneration` 缓存）；`SimpleCommandMap.register` 之后无需改树代码。注意 `ModLoader` 发布命令需在首个玩家进服/建树之前（`initializeAll()` 末尾满足）。

---

## 5. 诚实边界与阻断（必须与结论一起读）

**本任务结束后（不含 WIP 合并）实际可用**：
- 19 根 load；strict 根 init 6/19（全量）；进服、Join Game/chunks/keepalive、原版 `/setblock /give /summon`、`/stop` 干净退出在 6 根上可用（heavyjoin final 快照：6/7 根 init+进服 OK；`friends-and-foes` 根因 `fabric-object-builder-api-v1:tracked_data_handler` 注册失败）。
- 已有真实值语义：Identifier/Component/Registry(register)/ResourceKey/Registries/BuiltInRegistries 字段惰性值/class_151 等（round1）；round4/round5p 静态种子/构造器/java_native 规则/异常类 Throwable 化。

**不可用（阻断）**：
1. **模组命令**：`CommandRegistrationCallback` 未派发 → 所有模组命令不在命令表/命令树，执行 `Unknown command`。（WIP 已备齐真实语义与桥设计，未合入。）
2. **模组方块/物品/实体**：`/setblock`、`/give`、`/summon` 对模组 id 一律 `Unknown ...`；C++ `mc_reg_*`（1166 方块/29671 state）、物品（`ItemRegistryIds` 1505）、mob 池（`mob_types.gen.cpp`）均为编译期原版表；客户端无模组内容 → **不能宣称模组方块/物品/实体可玩**。可行的小步是「Java 真实登记 + 运行时查询 + 命令明确区分已注册/世界层不可用」。
3. **配置阶段 Registry Data / Update Tags**：由 native `acceptor.cpp` 生成，不含模组命名空间（`non_minecraft_entry_count=0`）；Java 注册表数据无出口。需要 native 配合。
4. **进服后模组事件行为**：`FabricEventHooks` 已接 tick/join/quit/chat/damage/break 10 类；`ServerWorldEvents`/`ServerEntityEvents`/`UseBlockCallback`/`UseItemCallback` 等在 graveyard 等模组中注册但未绑定派发（`FabricEventHooks` 只解析固定清单），且缺少真实 `ServerLevel`/`ServerPlayer` 参数（当前传 null），模组监听器对这些参数调用成员会失败。列入下一轮。
5. **生成器缺口（非本任务写域）**：`PermissionProviderCheck` 丢失 `implements Predicate`（本层用 ASM 补）；`class_1132` 客户端类缺失（critters/architectury）；`@Unique`/多 mixin 合并（task-189 worldsim 处理中）；`Block.defaultBlockState` 对模组方块返回 air state（C++ handler 按 `blockIndex`，模组 blockIndex=0）；`BlockState` 属性表对模组方块为空；`fabric-registry-sync-v0` 的 `VarInt#getByteSize` 未实现（UOE）导致 `friends-and-foes` 在全量包中 `tracked_data_handler` 注册失败（final 快照唯一 init 失败根）；`streams-reflowing` 命令根 literal 为 `/streams`（探针已按此调整）。
6. **BigGlobe/GlitchCore/网络注册**：`CustomPacketPayload`/`PacketHandler`/`AutoCodec` 等仍阻断 13 根 init；与本层无关但决定可玩范围。

**为什么本轮没合入**：02:30–02:37 期间我的 WIP 编辑与 lead/worldsim 对同一共享文件（`ShadowClassLoader`/`RealShadowSemantics` throwable 改动）并发发生；文件被回退后我的后续 edit 未能落盘，lead 定下 02:40 timebox 要求共享文件保持可编译并由 lead 完成最终全量/进服/提交。按指示停止写入，把完整设计与源码留在 `build/tmp/heavy-content-wip/`。

---

## 6. 复现 / 续做清单（下一轮）

**证据/审计复现**：
```bash
python build/heavy-content/audit_init_surface.py > build/heavy-content/audit/init-surface.txt
python build/heavy-content/per_root_calls.py
# 现状（进服 + 内容不可见）：见 docs/audits/2026-12-16-heavy-join.md
```

**WIP 合并步骤（预计 0.5–1 h）**：
1. 备份 `RealShadowRuntime.java`/`RealShadowSemantics.java`；
2. `RealShadowRuntime.java` ← `build/tmp/heavy-content-wip/RealShadowRuntime.java.wip2`，并按 `HANDOVER-glue.md §2` 加 4 个 helper；
3. `RealShadowSemantics.java` ← `build/tmp/heavy-content-wip/RealShadowSemantics.final.java`，并按 `HANDOVER-glue.md §1` 补常量/TARGETS/switch/`rewriteDataComponentSimple`；
4. `powershell -File scripts/build-java-rt.ps1` → 0 error；单根 `roguelikedungeons` 跑 `screen_heavy` 确认 strict init 不回退、`real-semantics rewritten-methods` 明显上升；
5. 写 `ModContentBridge`（§4.1–4.3）+ `ModLoader.initializeAll()` 末尾调用与 `[mod] content ...` 行；重跑 `heavy_join_probe.py`：
   - 断言 `command_tree.mod_tokens.roguelike=true`、`/roguelike config reload` 回复包含 `Configurations reloaded`、`/mod-content` 列出 `minecraft:item` 等已登记条目、`/setblock streamsreflowing:stream` 返回"已注册但世界层不可用"、`/give prefab:item_bulldozer` 同理；
6. 更新 `heavy_join_probe.py` 的 `target`/`mod_tokens`（由 heavyjoin 写域执行）与 `docs/audits/2026-12-16-heavy-join.md`、本文件 §2/§4。
7. 与 native 协调（§5.3/§5.4）：若要把模组动态注册表条目写进 0x07 Registry Data / 模组方块进入 C++ 世界表，需要 native 侧扩展（共享内存或 JNI 名单 + 客户端资源匹配）；在此之前不得宣称方块/物品/实体可玩。

**协作接口（供 heavyjoin/lead）**：
- 合入后 `heavy_join_probe.py` 可新增断言：
  - `command_tree.mod_tokens`: `roguelike`（roguelikedungeons）、`chronicle`/`horde`（graveyard）、`roadweaver`（roadweaver）、`streams`（streams-reflowing）——取决于对应根是否 init；
  - `roguelikedungeons`：`/roguelike config reload` → 期望文本 `Configurations reloaded`（真实命令处理器执行）；
  - `/mod-content` → 期望含 `Mod content registered in Java registry` 与 `item (`/`block (` 等分组（真实 Java 注册表清单）；
  - `/setblock <modblock>`/`/give <moditem>` → 期望 `registered by mod in the Java registry` 且 `cannot place`/`cannot give`（诚实边界断言，不是"可玩"断言）。
- 这些期望值需在 `ModContentBridge` 落地后由 heavyjoin 在探针里实现/更新；本轮未改 `heavy_join_probe.py`。

---

## 7. 证据索引

| 内容 | 路径 |
| --- | --- |
| 本文件 | `docs/audits/2026-12-15-heavy-content-round2.md` |
| onInitialize 调用面审计 | `build/heavy-content/audit/init-surface.json`、`.txt`、`build/heavy-content/audit/per-root-calls.json` |
| 审计脚本 | `build/heavy-content/audit_init_surface.py`、`build/heavy-content/per_root_calls.py` |
| 进服探针与结果（task-191） | `tools/server-bench/heavy_join_probe.py`、`build/heavy-join/_snapshots/final/<slug>/result.json`（最终快照）、`build/heavy-join/<slug>/result.json`、`docs/audits/2026-12-16-heavy-join.md`（§6 前后对比 / §6.1 合入后期望断言） |
| WIP 源码/补丁/交接 | `build/tmp/heavy-content-wip/RealShadowRuntime.java.wip2`、`RealShadowSemantics.final.java`、`HANDOVER-glue.md`、`heavy-content-wip.patch`、`runtime-wip.patch` |
| 前序文档 | `docs/audits/2026-12-15-heavy-mod-compat.md`、`2026-12-15-fabric-intermediary.md`、`2026-12-16-heavy-init-round4.md`、`2026-12-15-functional-audit.md` §3.3/§8 |
