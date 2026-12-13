package org.bukkit;

import org.bukkit.plugin.PluginManager;

/** 服务器最小接口（v1）。实现由运行时动态代理提供。 */
public interface Server extends net.kyori.adventure.audience.ForwardingAudience,
        org.bukkit.plugin.messaging.PluginMessageRecipient {

    PluginManager getPluginManager();

    /**
     * Adventure 广播受众 = 控制台 + 所有在线玩家（P1-05）。
     *
     * <p>为什么继承 {@link net.kyori.adventure.audience.ForwardingAudience}：Paper 的
     * {@code Server} 就是 ForwardingAudience，插件会调用
     * {@code Bukkit.getServer().sendMessage(Component)/sendActionBar/showTitle(...)}
     * （Fabric/Paper 常见写法）。本实现把这些 Adventure 入口全部扇出到"控制台 + 在线玩家"：
     * 玩家走 774 真实包、控制台走 stdout —— 与 {@link #broadcast(Component)} 同一语义，
     * 但覆盖 Adventure 的全部入口（不再因缺接口方法而 {@code NoSuchMethodError}/静默 no-op）。
     */
    @Override
    default java.lang.Iterable<? extends net.kyori.adventure.audience.Audience> audiences() {
        final java.util.List<net.kyori.adventure.audience.Audience> out =
                new java.util.ArrayList<net.kyori.adventure.audience.Audience>();
        final org.bukkit.command.CommandSender console = getConsoleSender();
        if (console != null) {
            out.add(console);
        }
        for (final org.bukkit.entity.Player player : getOnlinePlayers()) {
            if (player != null) {
                out.add(player);
            }
        }
        return out;
    }









    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    java.io.File getPluginsFolder();
    java.lang.String getName();
    java.lang.String getVersion();
    java.lang.String getBukkitVersion();
    java.lang.String getMinecraftVersion();
    java.util.Collection<? extends org.bukkit.entity.Player> getOnlinePlayers();
    int getMaxPlayers();
    void setMaxPlayers(int p0);
    int getPort();
    int getViewDistance();
    int getSimulationDistance();
    java.lang.String getIp();
    java.lang.String getWorldType();
    boolean getGenerateStructures();
    int getMaxWorldSize();
    boolean getAllowEnd();
    boolean getAllowNether();
    boolean isLoggingIPs();
    java.util.List<java.lang.String> getInitialEnabledPacks();
    java.util.List<java.lang.String> getInitialDisabledPacks();
    org.bukkit.ServerTickManager getServerTickManager();
    org.bukkit.packs.ResourcePack getServerResourcePack();
    java.lang.String getResourcePack();
    java.lang.String getResourcePackHash();
    java.lang.String getResourcePackPrompt();
    boolean isResourcePackRequired();
    boolean hasWhitelist();
    void setWhitelist(boolean p0);
    boolean isWhitelistEnforced();
    void setWhitelistEnforced(boolean p0);
    java.util.Set<org.bukkit.OfflinePlayer> getWhitelistedPlayers();
    void reloadWhitelist();
    /**
     * 向所有在线玩家 + 控制台广播文本（P1-05：真实投递，走各收件人的
     * {@code sendMessage(String)}：玩家 → 774 System Chat；控制台 → stdout）。
     *
     * @since Paper 的 {@code broadcastMessage(String)} 返回投递玩家数
     */
    default int broadcastMessage(java.lang.String p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("message cannot be null");
        }
        return broadcast(p0, null);
    }

    /** Bungee {@code BaseComponent} 广播：按 legacy § 文本降级后投递（控制台 + 玩家）。 */
    default void broadcast(net.md_5.bungee.api.chat.BaseComponent p0) {
        if (p0 == null) {
            return;
        }
        broadcast(p0.toLegacyText(), null);
    }

    /** Bungee {@code BaseComponent...} 广播：拼接为一条 legacy 文本后投递。 */
    default void broadcast(net.md_5.bungee.api.chat.BaseComponent... p0) {
        if (p0 == null || p0.length == 0) {
            return;
        }
        final StringBuilder sb = new StringBuilder();
        for (final net.md_5.bungee.api.chat.BaseComponent component : p0) {
            if (component != null) {
                sb.append(component.toLegacyText());
            }
        }
        broadcast(sb.toString(), null);
    }

    /** MiniMessage 富文本广播（P1-05：解析成 Component 后按富文本投递）。 */
    default void sendRichMessage(java.lang.String p0) {
        if (p0 == null) {
            return;
        }
        broadcast(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize(p0));
    }

    /** MiniMessage 富文本广播（带 TagResolver）。 */
    default void sendRichMessage(java.lang.String p0,
                                 net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... p1) {
        if (p0 == null) {
            return;
        }
        broadcast(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                .deserialize(p0, p1));
    }

    /** 纯文本广播（按字面发送，不解析 MiniMessage/§）。 */
    default void sendPlainMessage(java.lang.String p0) {
        if (p0 == null) {
            return;
        }
        broadcast(net.kyori.adventure.text.Component.text(p0));
    }
    java.lang.String getUpdateFolder();
    java.io.File getUpdateFolderFile();
    long getConnectionThrottle();
    default int getTicksPerAnimalSpawns() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getTicksPerAnimalSpawns（缺按生成类别配置的 spawn 间隔（server.properties / paper 配置源未接））");
    }
    default int getTicksPerMonsterSpawns() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getTicksPerMonsterSpawns（缺按生成类别配置的 spawn 间隔（server.properties / paper 配置源未接））");
    }
    default int getTicksPerWaterSpawns() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getTicksPerWaterSpawns（缺按生成类别配置的 spawn 间隔（server.properties / paper 配置源未接））");
    }
    default int getTicksPerWaterAmbientSpawns() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getTicksPerWaterAmbientSpawns（缺按生成类别配置的 spawn 间隔（server.properties / paper 配置源未接））");
    }
    default int getTicksPerWaterUndergroundCreatureSpawns() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getTicksPerWaterUndergroundCreatureSpawns（缺按生成类别配置的 spawn 间隔（server.properties / paper 配置源未接））");
    }
    default int getTicksPerAmbientSpawns() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getTicksPerAmbientSpawns（缺按生成类别配置的 spawn 间隔（server.properties / paper 配置源未接））");
    }
    int getTicksPerSpawns(org.bukkit.entity.SpawnCategory p0);
    org.bukkit.entity.Player getPlayer(java.lang.String p0);
    org.bukkit.entity.Player getPlayerExact(java.lang.String p0);
    java.util.List<org.bukkit.entity.Player> matchPlayer(java.lang.String p0);
    org.bukkit.entity.Player getPlayer(java.util.UUID p0);
    java.util.UUID getPlayerUniqueId(java.lang.String p0);
    org.bukkit.scheduler.BukkitScheduler getScheduler();
    org.bukkit.plugin.ServicesManager getServicesManager();
    java.util.List<org.bukkit.World> getWorlds();
    boolean isTickingWorlds();
    org.bukkit.World createWorld(org.bukkit.WorldCreator p0);
    boolean unloadWorld(java.lang.String p0, boolean p1);
    boolean unloadWorld(org.bukkit.World p0, boolean p1);
    org.bukkit.World getRespawnWorld();
    void setRespawnWorld(org.bukkit.World p0);
    org.bukkit.World getWorld(java.lang.String p0);
    org.bukkit.World getWorld(java.util.UUID p0);
    default org.bukkit.World getWorld(org.bukkit.NamespacedKey p0) {
        throw new UnsupportedOperationException(
                "not implemented: Server.getWorld（缺该 API 的运行期数据源/实现）");
    }
    org.bukkit.World getWorld(net.kyori.adventure.key.Key p0);
    org.bukkit.WorldBorder createWorldBorder();
    org.bukkit.map.MapView getMap(int p0);
    org.bukkit.map.MapView createMap(org.bukkit.World p0);
    default org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.StructureType p2) {
        throw new UnsupportedOperationException(
                "not implemented: Server.createExplorerMap（缺地图系统实现）");
    }
    org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.StructureType p2, int p3, boolean p4);
    default org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.generator.structure.StructureType p2, org.bukkit.map.MapCursor.Type p3) {
        throw new UnsupportedOperationException(
                "not implemented: Server.createExplorerMap（缺地图系统实现）");
    }
    org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.generator.structure.StructureType p2, org.bukkit.map.MapCursor.Type p3, int p4, boolean p5);
    void reload();
    void reloadData();
    void updateResources();
    void updateRecipes();
    java.util.logging.Logger getLogger();
    org.bukkit.command.PluginCommand getPluginCommand(java.lang.String p0);
    void savePlayers();
    boolean dispatchCommand(org.bukkit.command.CommandSender p0, java.lang.String p1) throws org.bukkit.command.CommandException;
    default boolean addRecipe(org.bukkit.inventory.Recipe p0) {
        throw new UnsupportedOperationException(
                "not implemented: Server.addRecipe（缺配方系统实现）");
    }
    boolean addRecipe(org.bukkit.inventory.Recipe p0, boolean p1);
    java.util.List<org.bukkit.inventory.Recipe> getRecipesFor(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.Recipe getRecipe(org.bukkit.NamespacedKey p0);
    org.bukkit.inventory.Recipe getCraftingRecipe(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1);
    default org.bukkit.inventory.ItemStack craftItem(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1, org.bukkit.entity.Player p2) {
        throw new UnsupportedOperationException(
                "not implemented: Server.craftItem（缺 ItemStack 实现）");
    }
    default org.bukkit.inventory.ItemStack craftItem(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1) {
        throw new UnsupportedOperationException(
                "not implemented: Server.craftItem（缺 ItemStack 实现）");
    }
    org.bukkit.inventory.ItemCraftResult craftItemResult(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1, org.bukkit.entity.Player p2);
    org.bukkit.inventory.ItemCraftResult craftItemResult(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1);
    java.util.Iterator<org.bukkit.inventory.Recipe> recipeIterator();
    void clearRecipes();
    void resetRecipes();
    default boolean removeRecipe(org.bukkit.NamespacedKey p0) {
        throw new UnsupportedOperationException(
                "not implemented: Server.removeRecipe（缺配方系统实现）");
    }
    boolean removeRecipe(org.bukkit.NamespacedKey p0, boolean p1);
    java.util.Map<java.lang.String, java.lang.String[]> getCommandAliases();
    int getSpawnRadius();
    void setSpawnRadius(int p0);
    default boolean shouldSendChatPreviews() {
        throw new UnsupportedOperationException(
                "not implemented: Server.shouldSendChatPreviews（缺该 API 的运行期数据源/实现）");
    }
    boolean isEnforcingSecureProfiles();
    boolean isAcceptingTransfers();
    boolean getHideOnlinePlayers();
    boolean getOnlineMode();
    io.papermc.paper.configuration.ServerConfiguration getServerConfig();
    boolean getAllowFlight();
    boolean isHardcore();
    void shutdown();
    /**
     * 向有权限的在线玩家 + 控制台广播文本；返回成功投递的玩家数。
     *
     * <p>P1-05：真实投递。{@code permission == null} = 不过滤；控制台按 Bukkit 语义
     * 恒参与（{@code hasPermission} 为 true 时）。
     */
    default int broadcast(java.lang.String p0, java.lang.String p1) {
        if (p0 == null) {
            throw new IllegalArgumentException("message cannot be null");
        }
        final org.bukkit.command.CommandSender console = getConsoleSender();
        if (console != null && (p1 == null || console.hasPermission(p1))) {
            console.sendMessage(p0);
        }
        int delivered = 0;
        for (final org.bukkit.entity.Player player : getOnlinePlayers()) {
            if (player != null && (p1 == null || player.hasPermission(p1))) {
                player.sendMessage(p0);
                delivered++;
            }
        }
        return delivered;
    }

    /**
     * 向所有在线玩家 + 控制台广播 {@link net.kyori.adventure.text.Component}
     * （富文本：颜色/装饰/extra 真实下发）；返回投递玩家数。
     */
    default int broadcast(net.kyori.adventure.text.Component p0) {
        return broadcast(p0, null);
    }

    /**
     * 向有权限的在线玩家 + 控制台广播 Component（玩家走富文本线缆，控制台走 legacy 文本）。
     *
     * <p>P1-05 接线：玩家 {@code sendMessage(Component)} → {@code MessageBridge} →
     * 774 System Chat；控制台 → {@code McConsoleCommandSender}（stdout）。
     */
    default int broadcast(net.kyori.adventure.text.Component p0, java.lang.String p1) {
        if (p0 == null) {
            throw new IllegalArgumentException("message cannot be null");
        }
        final org.bukkit.command.CommandSender console = getConsoleSender();
        if (console != null && (p1 == null || console.hasPermission(p1))) {
            console.sendMessage(p0);
        }
        int delivered = 0;
        for (final org.bukkit.entity.Player player : getOnlinePlayers()) {
            if (player != null && (p1 == null || player.hasPermission(p1))) {
                player.sendMessage(p0);
                delivered++;
            }
        }
        return delivered;
    }
    org.bukkit.OfflinePlayer getOfflinePlayer(java.lang.String p0);
    org.bukkit.OfflinePlayer getOfflinePlayerIfCached(java.lang.String p0);
    org.bukkit.OfflinePlayer getOfflinePlayer(java.util.UUID p0);
    org.bukkit.profile.PlayerProfile createPlayerProfile(java.util.UUID p0, java.lang.String p1);
    org.bukkit.profile.PlayerProfile createPlayerProfile(java.util.UUID p0);
    org.bukkit.profile.PlayerProfile createPlayerProfile(java.lang.String p0);
    java.util.Set<java.lang.String> getIPBans();
    void banIP(java.lang.String p0);
    void unbanIP(java.lang.String p0);
    void banIP(java.net.InetAddress p0);
    void unbanIP(java.net.InetAddress p0);
    java.util.Set<org.bukkit.OfflinePlayer> getBannedPlayers();
    <T extends org.bukkit.BanList<?>> T getBanList(org.bukkit.BanList.Type p0);
    <B extends org.bukkit.BanList<E>, E> B getBanList(io.papermc.paper.ban.BanListType<B> p0);
    java.util.Set<org.bukkit.OfflinePlayer> getOperators();
    org.bukkit.GameMode getDefaultGameMode();
    void setDefaultGameMode(org.bukkit.GameMode p0);
    boolean forcesDefaultGameMode();
    org.bukkit.command.ConsoleCommandSender getConsoleSender();
    org.bukkit.command.CommandSender createCommandSender(java.util.function.Consumer<? super net.kyori.adventure.text.Component> p0);
    java.io.File getWorldContainer();
    org.bukkit.OfflinePlayer[] getOfflinePlayers();
    org.bukkit.plugin.messaging.Messenger getMessenger();
    org.bukkit.help.HelpMap getHelpMap();
    org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, org.bukkit.event.inventory.InventoryType p1);
    org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, org.bukkit.event.inventory.InventoryType p1, net.kyori.adventure.text.Component p2);
    org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, org.bukkit.event.inventory.InventoryType p1, java.lang.String p2);
    org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, int p1) throws java.lang.IllegalArgumentException;
    org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, int p1, net.kyori.adventure.text.Component p2) throws java.lang.IllegalArgumentException;
    org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, int p1, java.lang.String p2) throws java.lang.IllegalArgumentException;
    org.bukkit.inventory.Merchant createMerchant(net.kyori.adventure.text.Component p0);
    org.bukkit.inventory.Merchant createMerchant(java.lang.String p0);
    int getMaxChainedNeighborUpdates();
    org.bukkit.inventory.Merchant createMerchant();
    default int getMonsterSpawnLimit() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getMonsterSpawnLimit（缺生成上限配置）");
    }
    default int getAnimalSpawnLimit() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getAnimalSpawnLimit（缺生成上限配置）");
    }
    default int getWaterAnimalSpawnLimit() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getWaterAnimalSpawnLimit（缺生成上限配置）");
    }
    default int getWaterAmbientSpawnLimit() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getWaterAmbientSpawnLimit（缺生成上限配置）");
    }
    default int getWaterUndergroundCreatureSpawnLimit() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getWaterUndergroundCreatureSpawnLimit（缺生成上限配置）");
    }
    default int getAmbientSpawnLimit() {
        throw new UnsupportedOperationException(
                "not implemented: Server.getAmbientSpawnLimit（缺生成上限配置）");
    }
    int getSpawnLimit(org.bukkit.entity.SpawnCategory p0);
    boolean isPrimaryThread();
    net.kyori.adventure.text.Component motd();
    void motd(net.kyori.adventure.text.Component p0);
    net.kyori.adventure.text.Component shutdownMessage();
    java.lang.String getMotd();
    void setMotd(java.lang.String p0);
    org.bukkit.ServerLinks getServerLinks();
    java.lang.String getShutdownMessage();
    org.bukkit.Warning.WarningState getWarningState();
    org.bukkit.inventory.ItemFactory getItemFactory();
    org.bukkit.entity.EntityFactory getEntityFactory();
    org.bukkit.scoreboard.ScoreboardManager getScoreboardManager();
    org.bukkit.scoreboard.Criteria getScoreboardCriteria(java.lang.String p0);
    org.bukkit.util.CachedServerIcon getServerIcon();
    org.bukkit.util.CachedServerIcon loadServerIcon(java.io.File p0) throws java.lang.IllegalArgumentException, java.lang.Exception;
    org.bukkit.util.CachedServerIcon loadServerIcon(java.awt.image.BufferedImage p0) throws java.lang.IllegalArgumentException, java.lang.Exception;
    void setIdleTimeout(int p0);
    int getIdleTimeout();
    int getPauseWhenEmptyTime();
    void setPauseWhenEmptyTime(int p0);
    org.bukkit.generator.ChunkGenerator.ChunkData createChunkData(org.bukkit.World p0);
    org.bukkit.boss.BossBar createBossBar(java.lang.String p0, org.bukkit.boss.BarColor p1, org.bukkit.boss.BarStyle p2, org.bukkit.boss.BarFlag... p3);
    org.bukkit.boss.KeyedBossBar createBossBar(org.bukkit.NamespacedKey p0, java.lang.String p1, org.bukkit.boss.BarColor p2, org.bukkit.boss.BarStyle p3, org.bukkit.boss.BarFlag... p4);
    java.util.Iterator<org.bukkit.boss.KeyedBossBar> getBossBars();
    org.bukkit.boss.KeyedBossBar getBossBar(org.bukkit.NamespacedKey p0);
    boolean removeBossBar(org.bukkit.NamespacedKey p0);
    org.bukkit.entity.Entity getEntity(java.util.UUID p0);
    double[] getTPS();
    long[] getTickTimes();
    double getAverageTickTime();
    org.bukkit.command.CommandMap getCommandMap();
    org.bukkit.advancement.Advancement getAdvancement(org.bukkit.NamespacedKey p0);
    java.util.Iterator<org.bukkit.advancement.Advancement> advancementIterator();
    org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material p0);
    org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material p0, java.util.function.Consumer<? super org.bukkit.block.data.BlockData> p1);
    org.bukkit.block.data.BlockData createBlockData(java.lang.String p0) throws java.lang.IllegalArgumentException;
    org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material p0, java.lang.String p1) throws java.lang.IllegalArgumentException;
    <T extends org.bukkit.Keyed> org.bukkit.Tag<T> getTag(java.lang.String p0, org.bukkit.NamespacedKey p1, java.lang.Class<T> p2);
    <T extends org.bukkit.Keyed> java.lang.Iterable<org.bukkit.Tag<T>> getTags(java.lang.String p0, java.lang.Class<T> p1);
    org.bukkit.loot.LootTable getLootTable(org.bukkit.NamespacedKey p0);
    java.util.List<org.bukkit.entity.Entity> selectEntities(org.bukkit.command.CommandSender p0, java.lang.String p1) throws java.lang.IllegalArgumentException;
    org.bukkit.structure.StructureManager getStructureManager();
    <T extends org.bukkit.Keyed> org.bukkit.Registry<T> getRegistry(java.lang.Class<T> p0);
    org.bukkit.UnsafeValues getUnsafe();
    org.bukkit.Server.Spigot spigot();
    void restart();
    void reloadPermissions();
    boolean reloadCommandAliases();
    boolean suggestPlayerNamesWhenNullTabCompletions();
    java.lang.String getPermissionMessage();
    net.kyori.adventure.text.Component permissionMessage();
    com.destroystokyo.paper.profile.PlayerProfile createProfile(java.util.UUID p0);
    com.destroystokyo.paper.profile.PlayerProfile createProfile(java.lang.String p0);
    com.destroystokyo.paper.profile.PlayerProfile createProfile(java.util.UUID p0, java.lang.String p1);
    com.destroystokyo.paper.profile.PlayerProfile createProfileExact(java.util.UUID p0, java.lang.String p1);
    int getCurrentTick();
    boolean isStopping();
    com.destroystokyo.paper.entity.ai.MobGoals getMobGoals();
    io.papermc.paper.datapack.DatapackManager getDatapackManager();
    org.bukkit.potion.PotionBrewer getPotionBrewer();
    io.papermc.paper.threadedregions.scheduler.RegionScheduler getRegionScheduler();
    io.papermc.paper.threadedregions.scheduler.AsyncScheduler getAsyncScheduler();
    io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler getGlobalRegionScheduler();
    boolean isOwnedByCurrentRegion(org.bukkit.World p0, io.papermc.paper.math.Position p1);
    boolean isOwnedByCurrentRegion(org.bukkit.World p0, io.papermc.paper.math.Position p1, int p2);
    boolean isOwnedByCurrentRegion(org.bukkit.Location p0);
    boolean isOwnedByCurrentRegion(org.bukkit.Location p0, int p1);
    default boolean isOwnedByCurrentRegion(org.bukkit.block.Block p0) {
        throw new UnsupportedOperationException(
                "not implemented: Server.isOwnedByCurrentRegion（缺 region 线程归属数据源）");
    }
    boolean isOwnedByCurrentRegion(org.bukkit.World p0, int p1, int p2);
    boolean isOwnedByCurrentRegion(org.bukkit.World p0, int p1, int p2, int p3);
    boolean isOwnedByCurrentRegion(org.bukkit.World p0, int p1, int p2, int p3, int p4);
    boolean isOwnedByCurrentRegion(org.bukkit.entity.Entity p0);
    boolean isGlobalTickThread();
    boolean isPaused();
    void allowPausing(org.bukkit.plugin.Plugin p0, boolean p1);

    /** 广播频道：管理员（真实 Bukkit 常量值）。 */
    String BROADCAST_CHANNEL_ADMINISTRATIVE = "bukkit.broadcast.admin";

    /** 广播频道：普通用户（真实 Bukkit 常量值）。 */
    String BROADCAST_CHANNEL_USERS = "bukkit.broadcast.user";

    /**
     * Spigot 专属配置入口（{@link #spigot()} 的返回类型）。
     *
     * <p>真实 API 里是 {@code org.bukkit.Server$Spigot} 嵌套类；这里补齐同名嵌套类，
     * 使按 paper-api 编译的插件在运行期能解析 {@code Server.spigot()} 的描述符与类型。
     */
    public static class Spigot {

        public Spigot() {
        }

        public org.bukkit.configuration.file.YamlConfiguration getConfig() {
            throw new UnsupportedOperationException(
                    "not implemented: Server.Spigot.getConfig（缺 spigot.yml 配置实现）");
        }

        public org.bukkit.configuration.file.YamlConfiguration getBukkitConfig() {
            throw new UnsupportedOperationException(
                    "not implemented: Server.Spigot.getBukkitConfig（缺 bukkit.yml 配置实现）");
        }

        public org.bukkit.configuration.file.YamlConfiguration getSpigotConfig() {
            throw new UnsupportedOperationException(
                    "not implemented: Server.Spigot.getSpigotConfig（缺 spigot.yml 配置实现）");
        }

        public org.bukkit.configuration.file.YamlConfiguration getPaperConfig() {
            throw new UnsupportedOperationException(
                    "not implemented: Server.Spigot.getPaperConfig（缺 paper 配置实现）");
        }

        /** Bungee {@code BaseComponent} 广播：转 Server 的真实广播实现（P1-05）。 */
        public void broadcast(net.md_5.bungee.api.chat.BaseComponent p0) {
            final Server server = org.bukkit.Bukkit.getServer();
            if (server != null && p0 != null) {
                server.broadcast(p0);
            }
        }

        /** Bungee {@code BaseComponent...} 广播：转 Server 的真实广播实现（P1-05）。 */
        public void broadcast(net.md_5.bungee.api.chat.BaseComponent... p0) {
            final Server server = org.bukkit.Bukkit.getServer();
            if (server != null && p0 != null && p0.length > 0) {
                server.broadcast(p0);
            }
        }

        public void restart() {
            throw new UnsupportedOperationException(
                    "not implemented: Server.Spigot.restart（缺服务端重启实现）");
        }
    }

}
