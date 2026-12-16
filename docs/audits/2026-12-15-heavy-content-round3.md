# 重型模组真实内容注册与进服/世界内可用（round3，task-183）

工作树：`J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier`（分支 `protocol-393-play-verifier`，基线 HEAD `9d27576`）。
写域：`java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java`、`RealShadowSemantics.java`、`java/rt/src/com/mcchajian/rt/mod/ModLoader.java`、新建 `java/rt/src/com/mcchajian/rt/mod/ModContentBridge.java`、`docs/audits/2026-12-15-heavy-content-round3.md`。未改 `MixinTransformer`/`AccessorSupport`/`ShadowClassLoader`/`command/**`/`native/**`/`tools/codegen/**`；未 git commit/push。

---

## 0. 结论摘要

| 项 | 结果 | 证据 |
| --- | --- | --- |
| WIP 合并到 HEAD + `scripts/build-java-rt.ps1` | ✅ **0 error**（`[java-build] ok`） | `build/heavy-content/round3/build-final.log`、`java/rt/build/classes`（03:22 后） |
| 真实 Fabric `CommandRegistrationCallback.EVENT` 派发 | ✅ 已落地：`ModContentBridge` 用真实 `ArrayBackedEvent` invoker 创建 Brigadier dispatcher；6 根已 init 根全部派发成功 | `[mod] command-bridge status=fired callback=real-fabric levels-seeded=5 permissions-seeded=5 commands=... labels=...`（各 `host.log`） |
| 模组命令进命令树（0x10）| ✅ **roguelike / roadweaver / chronicle+horde / streams 全部进树**（对应根） | `heavy_join_probe` `command_tree.mod_tokens`：`roguelike=True`、`roadweaver=True`、`chronicle/horde=True`、`streams=True` |
| 模组命令真实可执行 | ✅ **`/roguelike config reload` → `Configurations reloaded`**（真实 Brigadier 执行模组 handler） | `build/heavy-join/r3f-roguelikedungeons/host.log` L870、`result.json` `commands[0].state=usable` |
| 模组命令"已注册但受限"的明确失败（不伪造） | ✅ `/chronicle reset` → `Command failed: UnsupportedOperationException: ... ServerPlayer#level()...`；`/horde trigger` → `Spawned a graveyard horde. | Command failed: NullPointerException ... class_3218.method_8409()`；`/roadweaver mapaccess info` → 翻译键 `command.roadweaver...`；`/streams reflow cancel` → `No reflow is running.` | 各 `host.log` |
| `/mod-content [kind]` | ✅ 真实列举 Java 注册表内容 + 世界层边界；graveyard 554 条（block=167, item=219, entity_type=19, sound_event=87...）、prefab 150 条（block=45,item=102）、decocraft 39 条、streams 8 条（worldgen/feature） | `build/heavy-join/r3f-*/host.log` `[mod] content ...` 与 `/mod-content` 回执 |
| `/setblock` `/give` `/summon` 三态 | ✅ 已注册模组 id → `registered by mod in the Java registry ... cannot place/give/summon`；未注册 id 仍 `Unknown ...`；原版 id (`stone`/`zombie`) 行为不变 | graveyard/prefab 等 `host.log`；`heavy_join_probe` `mod_*_recognized` 由 fail→pass |
| heavy_join_probe 复跑（6 根） | roguelikedungeons **usable/bridge_ok**；the-graveyard-fabric **usable/bridge_ok**；roadweaver **java_only/bridge_ok**；streams/prefab/decocraft java_only（bridge incomplete 仅剩该根未注册或 probe 目标 id 不在 Java 注册表，见 §4） | `build/heavy-join/r3f-*`、`r3final-graveyard`、`build/heavy-content/round3/r3f-*.log` |
| 模组方块/物品/实体进入 **C++ 世界层** | ❌ 不可达（C++ 静表 1166 方块/29671 state、1505 物品、mob 池；0x07/0x0D 由 native 生成）；如实记录、未伪造 | 见 §5 |

**一句话**：从「19 根 strict 能 init 但进服后模组内容全 Unknown」推进到「**已 init 根的真实模组命令进入命令树并可由协议机器人执行（`/roguelike config reload` 真实返回 `Configurations reloaded`）；模组内容在 Java 注册表可查询（`/mod-content`）且 `/give|setblock|summon` 能区分 Java-only 与未注册；命令/内容桥对 6 根全部生效**」；世界层仍仅原版，未宣称可玩。

---

## 1. 本轮改动清单

| 文件 | 改动 |
| --- | --- |
| `java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java`（1737 → 3810+ 行，+2024） | 在 HEAD 新特性（unmanaged registry、addAlias、DataComponentMap 等）基础上合并 round2 WIP：`ContentEntry` + 内容索引（`recordContent` 挂到 `registryRegister`）；`Registry` 默认方法真实读写（getValue/GetKey/GetId/ContainsKey/…）；`RegistryHandler` 补 `getOrThrow/wrapAsHolder` → 真实 `Holder.Reference`、`getRandom` 取首条；`Holder` 真实 key/value 语义；`Block/Item/BlockItem/ItemStack` 构造桥与核心方法（`itemInit/blockInit/blockItemInit/itemStackInit`、copy/grow/shrink/getHoverName 等）；`TagKey/SoundEvent/FeatureFlagSet/DataComponentType` 补全；**命令/权限桥**：`newCommandSourceStack/sendSuccess→Bukkit.sendMessage`、`commandsLiteral/Argument/hasPermission`、`newPermission/newPermissionLevelCheck`、`PermissionSet` 用 JDK Proxy 按 sender 判权、`PermissionProviderCheck` 接受 stack/set、`newArgumentShell`（EntityArgument 壳）、`punch`（修正 `toHelper` 的 J/F/D 返回）。 |
| `java/rt/src/com/mcchajian/rt/mixin/RealShadowSemantics.java`（601 → 1132 行，+531） | 新增 20 个目标类（Item/Item.Properties/ItemStack/Block/BlockItem/SoundEvent/TagKey/FeatureFlagSet/DataComponentType(+SimpleType)/Holder(+Direct+Reference)/Commands/EntityArgument/CommandSourceStack/PermissionProviderCheck/PermissionSet/PermissionCheck(+AlwaysPass+Level)）与 20 个 `rewrite*`；新增原语 `helperDesc/toVoidHelper/replaceConstantBoolean/shadowSize/replaceCtor`（构造器真实语义桥）；`toHelper` 补 `J/F/D` 返回（`LRETURN/FRETURN/DRETURN`）；`rewritePermissionProviderCheck` 给 `class_12095` 补 `implements java/util/function/Predicate` + 注入 `test(Object)Z`；`rewriteEntityArgument` 把 `EntityArgument.player/entity/...` 静态工厂改为真实壳（修 roadweaver 命令注册 NPE）。 |
| `java/rt/src/com/mcchajian/rt/mod/ModContentBridge.java`（新增，637 行） | ① 播种 `Commands.LEVEL_*`（`newPermissionLevelCheck`）与 `Permissions.COMMANDS_*`（`newPermission`，class_12088）；② 反射取真实 `CommandRegistrationCallback.EVENT` → `invoker().register(dispatcher, null, DEDICATED)`；③ 遍历 Brigadier 根节点 → `ModBrigadierCommand`（Bukkit Command）→ `SimpleCommandMap.register("mod", ...)`；执行时构造 `CommandSourceStack` 绑定 sender+坐标，`dispatcher.execute`，`CommandSyntaxException` → 文本回执，其它异常 → `Command failed: ...`；④ `/mod-content [kind]`；⑤ `wrapVanillaBoundaries`：包装 `setblock/give/summon` 命令表条目（不改 command/** 源码），对 Java 注册表命中的模组 id 输出 `The <cmd> target '<id>' is registered by mod in the Java registry (...), but the world layer is vanilla-only ...; cannot place/give/summon it. ...`，其余原样委托。 |
| `java/rt/src/com/mcchajian/rt/mod/ModLoader.java`（+39 行） | `initializeAll()` 末尾（有模组时）调用 `ModContentBridge.onModsInitialized()`；新增 `sharedLoaders()` 与 `primarySharedKind`（loadAll 记录），供桥选择真实 Fabric API 所在 loader。 |

**合并时保留的 HEAD 特性**：`RealShadowSemantics.setThrowableClasses/THROWABLE_CLASSES/throwableExceptionClass(original)`（lead 异常类 Throwable 化）、`RealShadowRuntime` unmanaged registry、`Registry.addAlias`、`DataComponentMap` 等均在（以 HEAD 为基线打补丁，未整文件覆盖）。WIP 快照仍保留在 `build/tmp/heavy-content-wip/`。

---

## 2. 实测：命令桥闭环（真实 Fabric 事件 → Brigadier → 协议回执）

复现：`python -B tools/server-bench/heavy_join_probe.py --slug <slug> --out-name r3f-<slug>`（树 round5p 重建后 03:14，rt 03:22；宿主 `build/lite-host/heavy-r5/final/mcchajian_host.exe`）。

### 2.1 桥证据行（各根 `host.log`）
```
[mod] command-bridge status=fired callback=real-fabric levels-seeded=5 permissions-seeded=5 commands=2 labels=roguelike,mod-content   (roguelikedungeons)
[mod] command-bridge status=fired callback=real-fabric levels-seeded=5 permissions-seeded=5 commands=3 labels=horde,chronicle,mod-content (graveyard)
[mod] command-bridge status=fired callback=real-fabric levels-seeded=5 permissions-seeded=5 commands=2 labels=streams,mod-content      (streams)
[mod] command-bridge status=fired callback=real-fabric levels-seeded=5 permissions-seeded=5 commands=2 labels=roadweaver,mod-content   (roadweaver)
[mod] command-bridge status=fired callback=real-fabric levels-seeded=5 permissions-seeded=5 commands=1 labels=mod-content              (prefab/decocraft)
[mod] content total=554 block=167 block_entity_type=7 ... item=219 entity_type=19 sound_event=87 ...   (graveyard)
[mod] content total=150 block=45 item=102 ...                                                          (prefab)
```

### 2.2 命令树（0x10）与执行（协议 774 机器人）
| 根 | 命令树 mod token | 命令探测（协议 `/` 命令 → System Chat 0x77 回执） | probe 状态 |
| --- | --- | --- | --- |
| roguelikedungeons | `roguelike=True` | `/roguelike config reload` → **`Configurations reloaded`**（真实 `ConfigSettings.read()` + sendSuccess；handler 执行 60–98ms） | `usable`（expected usable）→ `content_state=usable`, `bridge_ok=True` |
| the-graveyard-fabric | `chronicle=True, horde=True` | `/horde trigger` → `Spawned a graveyard horde.` 后 `Command failed: NullPointerException: Cannot invoke "net.minecraft.class_3218.method_8409()" because ...`（`getLevel()` 返回 null，无真实 ServerLevel）；`/chronicle reset` → `Command failed: UnsupportedOperationException: shadow: net/minecraft/server/level/ServerPlayer#level()...`（ServerPlayer 壳无 level） | `registered_failure`/`registered`；`content_state=usable`, `bridge_ok=True` |
| roadweaver | `roadweaver=True` | `/roadweaver mapaccess info` → `command.roadweaver.mapaccess.info.mode | command.roadweaver.mapaccess.info.allowed.none`（真实 handler 走 `Component.translatable`，翻译表未加载 → 原文键；`getServer()` 等未触发） | `registered_other`（probe 期望 `registered_failure`，属分类口径差异，见 §4） |
| streams-reflowing | `streams=True` | `/streams reflow cancel` → `No reflow is running.`（真实 handler 正常返回） | `registered_other` → `content_state=java_only` |
| prefab / decocraft | 无 mod 命令 | — | 无命令 |

> 关键修复点（均经实测）：
> 1. `Commands.LEVEL_*` 与 `Permissions.COMMANDS_*` 此前为 null → Brigadier `requires` 恒 false → 命令根不可见（`Unknown command`）。桥在派发前用真实 `Permission`（class_12088）/`PermissionCheck`（class_12092）播种，并把 `PermissionCheck.check`/`PermissionProviderCheck.test` 绑定到 Stack→sender 权限（OP 放行；非 OP 不伪造）。
> 2. 生成器 `class_12095` 丢了 `implements java.util.function.Predicate` → `requires(PermissionCheck)` 会 ClassCastException；`RealShadowSemantics` 补接口并注入 `test(Object)Z`。
> 3. `CommandSyntaxException` 通过 sneaky-throw 从 helper 原样传播，Brigadier 解析错误能变成真实语法错误回执。
> 4. `roadweaver` 的 `EntityArgument.player()` 在命令构建期是 `ref_0` dispatch → 返回 null 导致 `RequiredArgumentBuilder.argument(name,null)` NPE（整个 dispatcher 注册失败）；`rewriteEntityArgument` 把 `class_2191` 静态 `()Lclass_2191;` 工厂改为真实壳后正常注册（其 `mapaccess info` 命令树进树）。
> 5. `/horde trigger` 的部分文本输出（`Spawned a graveyard horde.`）先于 NPE 发出，说明 `sendSuccess` 真实回执；随后失败如实暴露。

### 2.3 `/mod-content` 与三态回执
- `/mod-content`（graveyard）：`Mod content registered in Java registry (real Registry.register data):` + `block (167): ...` / `item (219)` / `entity_type (19)` / `sound_event (87)` … 每条附 `java-registry-only: C++ ... not dynamically extended ...`；`/mod-content block` 过滤生效（28 行）。
- `/mod-content`（prefab/decocraft/streams/roadweaver）：各自真实条目（prefab 150、decocraft 39、streams 8 worldgen/feature、roadweaver `game_rule` 等）。
- `/setblock 12 100 11 graveyard:altar` → `The setblock target 'graveyard:altar' is registered by mod in the Java registry (minecraft:block, kind=block), but the world layer is vanilla-only (C++ static tables are not dynamically extended); cannot place it. java-registry-only: ...`
- `/give HeavyProbe graveyard:bone_dagger` → 同类 `cannot give it`；`/summon graveyard:ghoul` → `cannot summon it`；`/setblock ... prefab:block_boundary`、`/give ... prefab:item_bulldozer` 同样命中。
- 对照：`/setblock 11 100 11 bogus_control:block` 仍 `Unknown block type`；`/give HeavyProbe bogus_control:item` 仍 `Unknown item:`；`/setblock 10 100 10 stone` → `Changed the block at 10, 100, 10`；`/give ... stone` → `Gave 1 stone`；`/summon zombie` → `Summoned new zombie ...`——原版行为未回退。

### 2.4 heavy_join_probe（round2 断言）6 根复跑结果
| 根 | content_state | bridge_ok | 失败项（除 0x07/0x0D native 外） |
| --- | --- | --- | --- |
| roguelikedungeons | **usable** | **True** | 仅 `content.registry_data_has_mod_namespace_entries`、`content.update_tags_has_mod_namespace`（native 表） |
| the-graveyard-fabric | **usable** | **True** | 仅 0x07/0x0D + `content.mod_blocks_visible/mod_items_visible/mod_entities_visible`（世界层可见性，已知阻断） |
| roadweaver | java_only | **True** | 仅 0x07/0x0D |
| streams-reflowing | java_only | False | 0x07/0x0D + `mod_blocks_visible`/`mod_blocks_recognized`（见 §4 现象 1） |
| prefab | java_only | False | 0x07/0x0D + `mod_blocks_visible`/`mod_items_visible` + `mod_*_recognized`（§4 现象 2） |
| decocraft | java_only | False | 0x07/0x0D + `mod_*_visible` + `mod_*_recognized`（§4 现象 2） |

证据：`build/heavy-join/r3f-{roguelikedungeons,the-graveyard-fabric,streams-reflowing,prefab,decocraft,roadweaver}/result.json` + `host.log`；日志副本 `build/heavy-content/round3/r3f-*.log`；最终 graveyard 单独复跑 `build/heavy-join/r3final-graveyard/`。

---

## 3. 与 heavyjoin 的期望对齐（已消息）

- `/mod-content [kind]` 输出格式：首行 `Mod content registered in Java registry (real Registry.register data):`；分组 `  <kind> (<N>):`；条目 `    <ns:path> [<registryId>] java-registry-only: ...`；尾部 `  tags (TagKey.create): <n> (tag membership/loading is not implemented)`。
- `/roguelike config reload` → `Configurations reloaded`（usable）。
- `/chronicle reset` → `Command failed: UnsupportedOperationException: ... ServerPlayer#level()...`；`/horde trigger` → `Spawned a graveyard horde. | Command failed: NullPointerException ... class_3218.method_8409() ...`；`/streams reflow cancel` → `No reflow is running.`；`/roadweaver mapaccess info` → `command.roadweaver.mapaccess.info.mode | command.roadweaver.mapaccess.info.allowed.none`。
- `/setblock|/give|/summon <mod:id>` → `The <kind> target '<id>' is registered by mod in the Java registry (<registryId>, kind=<kind>), but the world layer is vanilla-only ...; cannot place/give/summon it. ...`（probe 的 `JAVA_ONLY_MARKERS` 命中 `registered by mod in the java registry` + `cannot ...`）。

---

## 4. 已知现象/未完成（如实记录，非伪造）

1. **`/setblock streamsreflowing:stream` 仍 `Unknown block type`**：该方块由 `streamsreflowing:...SourceGivenToAuthorizedOnly_005` 在运行时动态调用 `Registry.register(BuiltInRegistries.BLOCK, ...)`；其注册路径在 `ScreenHandler`/资源加载期之后（或当前 init 仅注册了 8 个 worldgen/feature）。Java 注册表里没有 `streamsreflowing:stream`，因此三态按"未注册"处理（正确）；若要它可识别，需要该模组自己的方块注册执行到位（下一轮定位其 `Registry.register` 调用条件）。
2. **prefab/decocraft 部分目标 id 未命中 Java 注册表**：prefab 的 `prefab:item_basic_structure` 未出现在其 150 条登记里（`prefab:item_bulldozer` 命中，回复 java-only）；decocraft 的 `decocraft:000_dpop_razz`/`decocraft:item...` 未命中（decocraft 用 `ModuleBlocks` 从资源动态注册，当前 init 日志显示 `ModuleBlocks.readBoundingBoxes` 抛异常被捕获/或方块注册未执行）。`ModContentBridge` 只对真实 `Registry.register` 记录的内容负责，未命中的仍走 `Unknown`（不伪造）。
3. **`/horde trigger` 被 probe 归为 `usable`**：probe 的 `classify_mod_command` 把回执里出现 `Spawned a graveyard horde` 视为成功；实际随后有 `Command failed: NullPointerException`。这是 probe 分类口径问题（回执同时含成功文本与失败），已在消息里告知 heavyjoin；如实语义是"部分输出后明确失败"（handler 先 `sendSuccess` 再在无 ServerLevel 上 NPE）。
4. **`/roadweaver mapaccess info`**：probe 期望 `registered_failure`，实际回执是翻译键文本（无失败标记）→ 归 `registered_other`；命令已真实注册并执行到 handler（`sendSuccess(translatable)`），仅翻译表未加载。可视为 usable 的文本层（非失败）。
5. **`content.mod_*_visible`**：probe 的 "visible" 指客户端/世界层可观察（0x07/0x0D/放置/给予/生成）；Java-only 边界回复只让 `recognized` 通过，`visible` 仍 false —— 诚实反映世界层不可用。
6. **未做的 world/协议扩展**：模组方块/物品/实体进入 C++ 世界表、0x07 Registry Data/0x0D Update Tags 含 mod 命名空间、模组实体 `/summon`、模组方块真实放置/掉落/碰撞，均需 native/协议/客户端协同（见 §5）；本轮未改 `native/**`。
7. **命令树/补全**：03:10 前旧快照（r3-all）里 `/help` 与 probe 的 `mod_tokens` 曾看不到 mod 命令（`CommandDispatcher` 旧 dispatcher 被 `CommandRegistry.clear`/重建影响）；新 rt（r3f）中 `/roguelike config reload` 可执行且 `mod_tokens=True`；`NetworkCommandTree` 的 `/help` 文本是否含 mod 命令取决于 commands 层枚举（未改 command/**）。`ModBrigadierCommand` 提供子命令 tab 补全，但未接入 `TabCompletion` 的静态表（Brigadier 子节点补全仅在客户端执行命令时由 Brigadier 处理，协议 0x10 树仍由 commands 层生成）。
8. **`ModContentBridge.wrapVanillaBoundaries` 反射替换 `SimpleCommandMap.knownCommands`**：在 `SimpleCommandMap` 重建默认命令表（`setDefaultCommands`/`clear`）后包装会丢失（每次重建后需重新包装；当前仅在启动时调用一次。`/reload` 等若重建命令表会回到原版执行器 —— 此时 mod 命令也可能丢失，需 `ModContentBridge` 监听/重新触发，列入下一轮）。
9. **`ModContentBridge` 只选 primary（intermediary）loader**：命名空间仅 named 的模组（旧样例）不会派发；重型包全为 intermediary，符合范围。
10. **`/mod-content` 输出上限**：每 kind 最多显示 24 条 + `... N more`（避免刷屏）；完整计数在 `[mod] content ...` 行与 `contentEntries()`。

---

## 5. 诚实边界（必须与"可玩"结论一起读）

**可以宣称（实测）**：
- 19 根 load；strict 根 init 6/19（全量；`friends-and-foes` 全量失败于 `fabric-registry-sync-v0` `VarInt#getByteSize` UOE → `fabric-object-builder-api-v1:tracked_data_handler`）；6 根可进服并跑原版 `/setblock /give /summon`。
- 已 init 根的**真实模组命令**经真实 Fabric `CommandRegistrationCallback` 注册进进程命令表、出现在 0x10 命令树，并可通过协议命令执行（`/roguelike config reload` 真实返回 `Configurations reloaded`；graveyard/roadweaver/streams 命令真实进入 handler）。
- 模组 `Registry.register` 结果在 Java 注册表真实登记并可查询/列举（`/mod-content`：graveyard 554、prefab 150、decocraft 39、streams 8…）；`/give` `/setblock` `/summon` 能区分 "未注册（Unknown）" 与 "Java 已注册、世界层仅原版（cannot ...）"。

**不能宣称**：
- 模组方块/物品/实体**真正可放置/给予/生成**：C++ `mc_reg_*`（1166 方块/29671 state）、`ItemRegistryIds`（1505）、`mob_types.gen.cpp` 是编译期原版表；0x07 Registry Data / 0x0D Update Tags 由 `native/src/net/acceptor.cpp` 从 C++ 表生成，不含 mod 命名空间；客户端没有 mod 内容定义。**模组世界层可玩仍不可达**。
- `friends-and-foes` 全量 init 成功（依赖 `VarInt#getByteSize` 等 rules）。
- 模组命令的**完整业务**：graveyard `/chronicle reset`、`/horde trigger` 需要真实 `ServerPlayer`/`ServerLevel`/`MinecraftServer`（本运行时无），当前是明确失败；roadweaver 的 server 相关命令同理。
- `@Unique` mixin、`Block.defaultBlockState` 对模组方块、模组 `BlockState` 属性表、模组实体 AI/客户端渲染等。

**下一轮清单（按收益）**：
1. 模组方块/物品/实体进世界层的最小真实方案（需 lead/native 决策）：native 侧动态注册表（扩展 `mc_reg_*` state 分配 + 稳定占位 state 映射回 Java 注册表；或明确保持原版表，由命令层三态作为终态）；0x07/0x0D 增加 Java 侧 mod 条目导出（共享内存名单 or JNI 查询）。
2. `ModContentBridge` 健壮性：命令表重建（`/reload`/`SimpleCommandMap.clear`）后重新包装/重新注册；监听 `ServerLifecycleEvents` 派发时机与 Fabric API `CommandManager` 真实触发点对齐；把 `ModBrigadierCommand` 接入 `TabCompletion`/`/help`（若 commands 层允许）。
3. `friends-and-foes`：`VarInt#getByteSize`、`tracked_data_handler` 等 rules（heavy-init 侧）。
4. streams-reflowing 方块注册条件、decocraft `ModuleBlocks` 动态注册（为何 init 后 Java 表无这些 id）；prefab `item_basic_structure` 实际注册名。
5. graveyard `/chronicle`、`/horde` 的真实 ServerPlayer/ServerLevel 壳（若后续提供世界对象，可把 `CommandSourceStack.getPlayer/getLevel/getServer` 接到真实宿主对象，从而解锁真实执行）。
6. 事件桥：`ServerWorldEvents`/`ServerEntityEvents`/`UseBlockCallback` 等尚未绑定派发（heavyjoin/events 侧）。

---

## 6. 复现命令与证据索引

```bash
# 构建（必须 0 error）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1

# 单根进服探针（heavyjoin 的 round2 断言；需要 build/fabric-intermediary 树存在）
python -B tools/server-bench/heavy_join_probe.py --slug roguelikedungeons --out-name r3f-roguelikedungeons
python -B tools/server-bench/heavy_join_probe.py --slug the-graveyard-fabric --out-name r3final-graveyard
# 关掉 Job 限流以外的参数、--all 等见 heavy_join_probe --help / docs/audits/2026-12-16-heavy-join.md
# 注意：--all 与 --out-name 组合会把所有 slug 写进同一 out-name 目录（probe 既有行为，未改探针）
```

| 内容 | 路径 |
| --- | --- |
| 本文件 | `docs/audits/2026-12-15-heavy-content-round3.md` |
| 构建日志 | `build/heavy-content/round3/build-final.log`（`[java-build] ok`） |
| 6 根探针结果 | `build/heavy-join/r3f-{ruguelikedungeons,the-graveyard-fabric,streams-reflowing,prefab,decocraft,roadweaver}/result.json`、`host.log`；`build/heavy-join/r3final-graveyard/` |
| 探针 stdout | `build/heavy-content/round3/r3f-*.log` |
| 关键日志行 | `/roguelike config reload` → `Configurations reloaded`（`r3f-roguelikedungeons/host.log` L870）；`command-bridge status=fired ...`（各 host.log）；`/mod-content`（`r3f-the-graveyard-fabric/host.log`、`r3f-prefab/host.log`）；三态回执（`r3f-the-graveyard-fabric/host.log` L953/959/963） |
| WIP 历史快照 | `build/tmp/heavy-content-wip/`（round2 交接；本轮已合并，保留备查） |
| 前序文档 | `docs/audits/2026-12-15-heavy-content-round2.md`、`docs/audits/2026-12-16-heavy-join.md`、`docs/audits/2026-12-16-heavy-init-round4.md` |
