# G2 自动验收报告

- 生成时间：2026-12-10 19:32:53
- 仓库根：`J:\MC-chajian`
- 输入 jar：`reference/api/paper-api-1.21.11-R0.1-20260511.115010-91.jar`
- 依赖 classpath：`tools/codegen/deps-cp.txt`（56 个 jar）
- JDK：openjdk version "21.0.3" 2024-04-16 LTS
- 工作目录：`C:\Users\PC\AppData\Local\Temp\mcchajian-g2-20261210-193217`
- 复现：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g2.ps1`

## 汇总

| # | 断言 | 结果 | 说明 |
|---|---|---|---|
| 1 | 可编译 | PASS | javac exit=0, error=0, 源文件=1772 |
| 2 | 可重复 | PASS | gen-a=1772 文件, gen-b=1772 文件, 差异=0 |
| 3 | 签名一致 | PASS | 50/50 PASS（抽样范围 5749 个接口方法） |
| 4 | 规模统计 | PASS | classes=2236 interfaces=1005 methods=12654 fields=19348 files=1772 lines=35741 |

**总结果：PASS**

## 规模统计

| 指标 | 数值 |
|---|---|
| 总类数 | 2236 |
| 接口数 | 1005 |
| 方法数 | 12654 |
| 字段数 | 19348 |
| 生成文件数 | 1772 |
| 生成代码总行数 | 35741 |

## 断言 3：签名一致抽样明细

| # | 接口 | 方法 | descriptor | 结果 |
|---|---|---|---|---|
| 1 | co.aikar.timings.Timing | startTiming | `()Lco/aikar/timings/Timing;` | PASS |
| 2 | com.destroystokyo.paper.profile.PlayerProfile | removeProperty | `(Lcom/destroystokyo/paper/profile/ProfileProperty;)Z` | PASS |
| 3 | io.papermc.paper.command.brigadier.argument.position.ColumnFinePosition | z | `()D` | PASS |
| 4 | io.papermc.paper.datacomponent.item.ItemContainerContents | containerContents | `()Lio/papermc/paper/datacomponent/item/ItemContainerContents$Builder;` | PASS |
| 5 | io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction | base | `()F` | PASS |
| 6 | io.papermc.paper.math.Rotations | withZ | `(D)Lio/papermc/paper/math/Rotations;` | PASS |
| 7 | io.papermc.paper.registry.TypedKey | key | `()Lnet/kyori/adventure/key/Key;` | PASS |
| 8 | io.papermc.paper.registry.data.dialog.input.BooleanDialogInput | initial | `()Z` | PASS |
| 9 | io.papermc.paper.threadedregions.scheduler.AsyncScheduler | runDelayed | `(Lorg/bukkit/plugin/Plugin;Ljava/util/function/Consumer;JLjava/util/concurrent/TimeUnit;)Lio/papermc/paper/threadedregions/scheduler/ScheduledTask;` | PASS |
| 10 | org.bukkit.Chunk | getInhabitedTime | `()J` | PASS |
| 11 | org.bukkit.RegionAccessor | setBiome | `(IIILorg/bukkit/block/Biome;)V` | PASS |
| 12 | org.bukkit.Server | getWorlds | `()Ljava/util/List;` | PASS |
| 13 | org.bukkit.Server | setPauseWhenEmptyTime | `(I)V` | PASS |
| 14 | org.bukkit.UnsafeValues | getTranslationKey | `(Lorg/bukkit/entity/EntityType;)Ljava/lang/String;` | PASS |
| 15 | org.bukkit.World | getNearbyPlayers | `(Lorg/bukkit/Location;DDLjava/util/function/Predicate;)Ljava/util/Collection;` | PASS |
| 16 | org.bukkit.World | hasCeiling | `()Z` | PASS |
| 17 | org.bukkit.WorldBorder | changeSize | `(DJ)V` | PASS |
| 18 | org.bukkit.block.Block | getWorld | `()Lorg/bukkit/World;` | PASS |
| 19 | org.bukkit.block.BlockType | getTranslationKey | `()Ljava/lang/String;` | PASS |
| 20 | org.bukkit.block.SculkCatalyst | bloom | `(Lorg/bukkit/block/Block;I)V` | PASS |
| 21 | org.bukkit.block.Vault | addRewardedPlayer | `(Ljava/util/UUID;)Z` | PASS |
| 22 | org.bukkit.block.data.type.Cake | setBites | `(I)V` | PASS |
| 23 | org.bukkit.block.data.type.SculkSensor | setSculkSensorPhase | `(Lorg/bukkit/block/data/type/SculkSensor$Phase;)V` | PASS |
| 24 | org.bukkit.command.CommandSender | sendMessage | `(Lnet/md_5/bungee/api/chat/BaseComponent;)V` | PASS |
| 25 | org.bukkit.conversations.Conversable | abandonConversation | `(Lorg/bukkit/conversations/Conversation;Lorg/bukkit/conversations/ConversationAbandonedEvent;)V` | PASS |
| 26 | org.bukkit.entity.AreaEffectCloud | setReapplicationDelay | `(I)V` | PASS |
| 27 | org.bukkit.entity.Bee | setHasNectar | `(Z)V` | PASS |
| 28 | org.bukkit.entity.Display | setInterpolationDelay | `(I)V` | PASS |
| 29 | org.bukkit.entity.Entity | getSwimHighSpeedSplashSound | `()Lorg/bukkit/Sound;` | PASS |
| 30 | org.bukkit.entity.Firework | getFireworkMeta | `()Lorg/bukkit/inventory/meta/FireworkMeta;` | PASS |
| 31 | org.bukkit.entity.HumanEntity | getMainHand | `()Lorg/bukkit/inventory/MainHand;` | PASS |
| 32 | org.bukkit.entity.Item | setHealth | `(I)V` | PASS |
| 33 | org.bukkit.entity.LivingEntity | getMemory | `(Lorg/bukkit/entity/memory/MemoryKey;)Ljava/lang/Object;` | PASS |
| 34 | org.bukkit.entity.Mob | isLeftHanded | `()Z` | PASS |
| 35 | org.bukkit.entity.Player | retrieveCookie | `(Lorg/bukkit/NamespacedKey;)Ljava/util/concurrent/CompletableFuture;` | PASS |
| 36 | org.bukkit.entity.Player | updateInventory | `()V` | PASS |
| 37 | org.bukkit.entity.Player | openSign | `(Lorg/bukkit/block/Sign;Lorg/bukkit/block/sign/Side;)V` | PASS |
| 38 | org.bukkit.entity.Slime | getSize | `()I` | PASS |
| 39 | org.bukkit.entity.Villager | setRestocksToday | `(I)V` | PASS |
| 40 | org.bukkit.event.Cancellable | isCancelled | `()Z` | PASS |
| 41 | org.bukkit.inventory.EntityEquipment | getChestplate | `()Lorg/bukkit/inventory/ItemStack;` | PASS |
| 42 | org.bukkit.inventory.ItemFactory | asHoverEvent | `(Lorg/bukkit/inventory/ItemStack;Ljava/util/function/UnaryOperator;)Lnet/kyori/adventure/text/event/HoverEvent;` | PASS |
| 43 | org.bukkit.inventory.meta.AxolotlBucketMeta | hasVariant | `()Z` | PASS |
| 44 | org.bukkit.inventory.meta.ItemMeta | setLoreComponents | `(Ljava/util/List;)V` | PASS |
| 45 | org.bukkit.inventory.meta.MusicInstrumentMeta | getInstrument | `()Lorg/bukkit/MusicInstrument;` | PASS |
| 46 | org.bukkit.inventory.meta.components.JukeboxPlayableComponent | getSongKey | `()Lorg/bukkit/NamespacedKey;` | PASS |
| 47 | org.bukkit.map.MapCanvas | getBasePixelColor | `(II)Ljava/awt/Color;` | PASS |
| 48 | org.bukkit.plugin.PluginLoader | getPluginDescription | `(Ljava/io/File;)Lorg/bukkit/plugin/PluginDescriptionFile;` | PASS |
| 49 | org.bukkit.scheduler.BukkitScheduler | runTask | `(Lorg/bukkit/plugin/Plugin;Ljava/util/function/Consumer;)V` | PASS |
| 50 | org.bukkit.scoreboard.Team | getColor | `()Lorg/bukkit/ChatColor;` | PASS |

## 失败项

无（四类断言全部 PASS）。

## 未能生成的类清单

生成器仅输出「public、非注解、非内部（非 `$`）、非 synthetic」的顶层接口。以下为未单独生成的原因分类：

| 类别 | 数量 | 原因 | 示例 |
|---|---|---|---|
| 注解类型 | 9 | 注解类型（本阶段不生成） | io.papermc.paper.annotation.DoNotUse, io.papermc.paper.annotation.GeneratedClass, org.bukkit.MinecraftExperimental, org.bukkit.UndefinedNullability, org.bukkit.Utility, org.bukkit.Warning, org.bukkit.configuration.serialization.DelegateDeserialization, org.bukkit.configuration.serialization.SerializableAs |
| 内部/嵌套接口 | 129 | 内联进外层接口，不单独成文件 | com.destroystokyo.paper.SkinParts$Mutable, com.destroystokyo.paper.entity.Pathfinder$PathResult, com.destroystokyo.paper.event.server.AsyncTabCompleteEvent$Completion, io.papermc.paper.block.BlockPredicate$Builder, io.papermc.paper.chat.ChatRenderer$Default, io.papermc.paper.chat.ChatRenderer$ViewerUnaware, io.papermc.paper.command.brigadier.argument.CustomArgumentType$Converted, io.papermc.paper.datacomponent.DataComponentType$NonValued |
| 非 public 接口 | 9 | 非 public，跳过 | io.papermc.paper.block.bed.BedEnterActionBridge, io.papermc.paper.command.brigadier.argument.VanillaArgumentProvider, io.papermc.paper.datacomponent.item.ItemComponentTypesBridge, io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplayBridge, io.papermc.paper.datacomponent.item.blocksattacks.BlocksAttacksBridge, io.papermc.paper.datacomponent.item.consumable.ConsumableTypesBridge, io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventTypeProvider, io.papermc.paper.registry.event.RegistryEventTypeProvider |
| synthetic 接口 | 0 | synthetic，跳过 | — |
| 应生成但缺失 | 0 | 生成器签名解析失败/跳过 | — |

注解类型全量：

- `io.papermc.paper.annotation.DoNotUse`
- `io.papermc.paper.annotation.GeneratedClass`
- `org.bukkit.MinecraftExperimental`
- `org.bukkit.UndefinedNullability`
- `org.bukkit.Utility`
- `org.bukkit.Warning`
- `org.bukkit.configuration.serialization.DelegateDeserialization`
- `org.bukkit.configuration.serialization.SerializableAs`
- `org.bukkit.event.EventHandler`

