package org.bukkit;

import java.io.File;
import java.util.logging.Logger;

import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;

/**
 * task-123：<b>最小功能版</b> {@code org.bukkit.Bukkit} 门面（替代 codegen 生成壳）。
 *
 * <p>生成壳的每个静态方法都 {@code athrow "stub"}，因此判据
 * {@code Bukkit.getPluginManager().getPlugin("DemoGradle") != null} 在改前无法成立。
 * 本类只提供真实加载接线必需的门面：
 * <ul>
 *   <li>{@link #getServer()} / {@link #setServer(Server)}</li>
 *   <li>{@link #getPluginManager()} / {@link #setPluginManager(PluginManager)}</li>
 *   <li>{@link #getPluginsFolder()}（来自 {@code MCCHAJIAN_PLUGINS_DIR} /
 *       {@code -Dmcchajian.plugins.dir}）</li>
 * </ul>
 * <p><b>task bukkit-facade（2026-12）</b>：本类已补齐 paper-api 1.21.11 的
 * <b>全部 223 个</b>公有静态方法（此前只有 35 个，缺 191 个 → 插件调用即
 * {@link NoSuchMethodError}）。补齐部分全部是<b>精确签名的机械转发</b>：
 * {@code return requireServer("x").x(...)} —— 数据源是已注入的真实宿主
 * {@link Server}（{@code McServer}）。转发目标抛"缺什么"的
 * {@link UnsupportedOperationException}；<b>本层绝不返回 null/false/0 假成功</b>。
 *
 * <p>本类已登记在 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public final class Bukkit {

    private static final Logger LOGGER = Logger.getLogger("mcchajian");

    private static volatile Server server;
    private static volatile PluginManager pluginManager;

    private Bukkit() {
    }

    /** 当前宿主 {@link Server}（未启动时 null）。 */
    public static Server getServer() {
        return server;
    }

    /** 注入宿主 Server；若已有 PluginManager 则保留，否则取 server 的。 */
    public static void setServer(final Server newServer) {
        server = newServer;
        if (pluginManager == null && newServer != null) {
            pluginManager = newServer.getPluginManager();
        }
    }

    /**
     * 当前插件管理器（真实数据源，供插件 {@code Bukkit.getPluginManager()} 使用）。
     *
     * @return 已注入的 {@link PluginManager}；Server 尚未就绪时 null
     */
    public static PluginManager getPluginManager() {
        PluginManager pm = pluginManager;
        if (pm == null) {
            final Server s = server;
            if (s != null) {
                pm = s.getPluginManager();
                pluginManager = pm;
            }
        }
        return pm;
    }

    /** 注入插件管理器（{@code Bootstrap.start} 在创建 SimplePluginManager 后调用）。 */
    public static void setPluginManager(final PluginManager manager) {
        pluginManager = manager;
    }

    /**
     * 插件目录：`MCCHAJIAN_PLUGINS_DIR` 环境变量或 `-Dmcchajian.plugins.dir`；
     * 两者都没有时退回相对目录 {@code plugins}（仅用于路径展示，不触发扫描）。
     */
    public static File getPluginsFolder() {
        final String prop = System.getProperty("mcchajian.plugins.dir");
        if (prop != null && !prop.trim().isEmpty()) {
            return new File(prop.trim());
        }
        final String env = System.getenv("MCCHAJIAN_PLUGINS_DIR");
        if (env != null && !env.trim().isEmpty()) {
            return new File(env.trim());
        }
        return new File("plugins");
    }

    /** 服务端名（诊断用）。 */
    public static String getName() {
        return "Astrium";
    }

    /** API/服务端版本串：与 McServer.getVersion 同源（env MCCHAJIAN_API_VERSION）。 */
    public static String getVersion() {
        final String v = System.getenv("MCCHAJIAN_API_VERSION");
        return (v != null && !v.trim().isEmpty()) ? v.trim() : "unknown";
    }

    /** 启动横幅用的版本描述。 */
    public static String getVersionMessage() {
        return getName() + " " + getVersion();
    }

    /** 运行时 logger（插件侧一般用自己的 Plugin#getLogger）。 */
    public static Logger getLogger() {
        return LOGGER;
    }

    // ==================================================================
    // bukkit-uoe（task uoe-clean）：插件高频静态门面真实化。
    // 数据源全部是已注入的真实 Server（McServer）；未启动时抛清晰 IllegalStateException，
    // 绝不返回编造值。
    // ==================================================================

    /** 所有世界（真实数据源：{@link Server#getWorlds()}）。 */
    public static java.util.List<World> getWorlds() {
        return requireServer("getWorlds").getWorlds();
    }

    /** 按名字取世界（{@link Server#getWorld(String)}）；无此世界返回 null（Bukkit 语义）。 */
    public static World getWorld(final String name) {
        if (name == null) {
            throw new IllegalArgumentException("name cannot be null");
        }
        return requireServer("getWorld").getWorld(name);
    }

    /** 按 UUID 取世界（{@link Server#getWorld(java.util.UUID)}）；无此世界返回 null。 */
    public static World getWorld(final java.util.UUID uid) {
        if (uid == null) {
            throw new IllegalArgumentException("uid cannot be null");
        }
        return requireServer("getWorld").getWorld(uid);
    }

    /** 在线玩家（真实数据源：{@link Server#getOnlinePlayers()}）。 */
    public static java.util.Collection<? extends Player> getOnlinePlayers() {
        return requireServer("getOnlinePlayers").getOnlinePlayers();
    }

    /** 按名字取在线玩家；无则 null（Bukkit 语义）。 */
    public static Player getPlayer(final String name) {
        if (name == null) {
            throw new IllegalArgumentException("name cannot be null");
        }
        return requireServer("getPlayer").getPlayer(name);
    }

    /** 按 UUID 取在线玩家；无则 null（Bukkit 语义）。 */
    public static Player getPlayer(final java.util.UUID uid) {
        if (uid == null) {
            throw new IllegalArgumentException("uid cannot be null");
        }
        return requireServer("getPlayer").getPlayer(uid);
    }

    /**
     * 按名字取离线玩家（L-P1-04；真实数据源 = usercache + playerdata 存档）。
     *
     * <p>语义与 Bukkit 一致：在线玩家优先；否则查 usercache；再否则按离线模式派生
     * UUID（{@code UUID.nameUUIDFromBytes("OfflinePlayer:" + name)}）。永不返回 null。
     */
    public static OfflinePlayer getOfflinePlayer(final String name) {
        if (name == null) {
            throw new IllegalArgumentException("name cannot be null");
        }
        return requireServer("getOfflinePlayer").getOfflinePlayer(name);
    }

    /** 按 UUID 取离线玩家（L-P1-04；在线优先，其次读存档）。永不返回 null。 */
    public static OfflinePlayer getOfflinePlayer(final java.util.UUID uuid) {
        if (uuid == null) {
            throw new IllegalArgumentException("uuid cannot be null");
        }
        return requireServer("getOfflinePlayer").getOfflinePlayer(uuid);
    }

    /** 全部已知离线玩家（L-P1-04；playerdata 存档 ∪ 白名单，真实文件列表）。 */
    public static OfflinePlayer[] getOfflinePlayers() {
        return requireServer("getOfflinePlayers").getOfflinePlayers();
    }

    /** 封禁列表（L-P1-04；NAME/IP 均真实读盘并写回）。 */
    public static BanList getBanList(final BanList.Type type) {
        if (type == null) {
            throw new IllegalArgumentException("type cannot be null");
        }
        return requireServer("getBanList").getBanList(type);
    }

    /** 控制台命令发送者（真实数据源：{@link Server#getConsoleSender()}）。 */
    public static org.bukkit.command.ConsoleCommandSender getConsoleSender() {
        return requireServer("getConsoleSender").getConsoleSender();
    }

    /** 服务端 Bukkit 版本串（真实数据源：{@link Server#getBukkitVersion()}）。 */
    public static String getBukkitVersion() {
        return requireServer("getBukkitVersion").getBukkitVersion();
    }

    /**
     * 向所有在线玩家 + 控制台广播消息（真实投递给每个收件人）。
     *
     * <p><b>P1-05</b>：签名与 Paper 一致 —— 返回投递玩家数（历史实现错误地返回
     * {@code void}，会让按 paper-api 编译的插件在运行期 {@code NoSuchMethodError}）。
     */
    public static int broadcastMessage(final String message) {
        return broadcast(message, null);
    }

    /** 向有权限的在线玩家 + 控制台广播消息；返回投递人数。 */
    public static int broadcastMessage(final String message, final String permission) {
        return broadcast(message, permission);
    }

    /** Bungee {@code BaseComponent} 广播（legacy § 文本降级后投递）。 */
    public static void broadcast(final net.md_5.bungee.api.chat.BaseComponent component) {
        if (component == null) {
            return;
        }
        broadcast(component.toLegacyText(), null);
    }

    /** Bungee {@code BaseComponent...} 广播（拼接为一条 legacy 文本后投递）。 */
    public static void broadcast(final net.md_5.bungee.api.chat.BaseComponent... components) {
        if (components == null || components.length == 0) {
            return;
        }
        final StringBuilder sb = new StringBuilder();
        for (final net.md_5.bungee.api.chat.BaseComponent component : components) {
            if (component != null) {
                sb.append(component.toLegacyText());
            }
        }
        broadcast(sb.toString(), null);
    }

    /**
     * 向所有在线玩家 + 控制台广播 Adventure {@link net.kyori.adventure.text.Component}
     * （富文本：颜色/装饰/extra 真实下发）；返回投递玩家数。
     */
    public static int broadcast(final net.kyori.adventure.text.Component message) {
        return broadcast(message, null);
    }

    /** 向有权限的在线玩家 + 控制台广播 Component；返回投递玩家数。 */
    public static int broadcast(final net.kyori.adventure.text.Component message,
                                final String permission) {
        if (message == null) {
            throw new IllegalArgumentException("message cannot be null");
        }
        final Server s = requireServer("broadcast");
        int delivered = 0;
        final org.bukkit.command.CommandSender console = s.getConsoleSender();
        if (console != null && (permission == null || console.hasPermission(permission))) {
            console.sendMessage(message);
        }
        for (final Player player : s.getOnlinePlayers()) {
            if (player != null && (permission == null || player.hasPermission(permission))) {
                player.sendMessage(message);
                delivered++;
            }
        }
        return delivered;
    }

    /**
     * 向在线玩家广播（权限为 null 时不过滤）+ 控制台；返回成功投递的玩家数。
     *
     * <p>投递真实走 {@link org.bukkit.command.CommandSender#sendMessage(String)}；
     * 控制台用 {@link Server#getConsoleSender()}。无网络层，控制台输出即本地日志。
     */
    public static int broadcast(final String message, final String permission) {
        final Server s = requireServer("broadcast");
        int delivered = 0;
        final org.bukkit.command.CommandSender console = s.getConsoleSender();
        if (console != null && (permission == null || console.hasPermission(permission))) {
            console.sendMessage(message);
        }
        for (final Player player : s.getOnlinePlayers()) {
            if (permission == null || player.hasPermission(permission)) {
                player.sendMessage(message);
                delivered++;
            }
        }
        return delivered;
    }

    /**
     * 调度器：真实实现（{@code com.mcchajian.rt.scheduler.McScheduler}）。
     *
     * <p>数据源 = 已注入的 {@link Server#getScheduler()}（进程级单例）；未启动时抛
     * {@link IllegalStateException}，绝不返回假调度器。同步任务由宿主 tick 驱动，
     * 异步任务走有界线程池。
     */
    public static org.bukkit.scheduler.BukkitScheduler getScheduler() {
        return requireServer("getScheduler").getScheduler();
    }

    /** 服务管理器：本运行时无 ServicesManager 子系统（诚实 UOE）。 */
    public static org.bukkit.plugin.ServicesManager getServicesManager() {
        throw new UnsupportedOperationException(
                "not implemented: Bukkit.getServicesManager（缺服务注册子系统：无 ServicesManager 实现）");
    }

    /**
     * 计分板管理器（P1-08）：委托 {@link Server#getScoreboardManager()}。
     *
     * <p>真实实现为 {@code com.mcchajian.rt.scoreboard.McScoreboardManager}（进程级单例，
     * 主计分板懒创建）；objective/分数/队伍变更走 774 真实包
     * （0x68/0x60/0x6C/0x4D/0x6B）。
     */
    public static org.bukkit.scoreboard.ScoreboardManager getScoreboardManager() {
        return requireServer("getScoreboardManager").getScoreboardManager();
    }

    /**
     * 创建 BossBar（P1-08）：委托 {@link Server#createBossBar(String, BarColor, BarStyle,
     * BarFlag...)}。真实实现为 {@code com.mcchajian.rt.boss.McBossBar}，下线走
     * 774 {@code boss_event}(0x09)。
     */
    public static org.bukkit.boss.BossBar createBossBar(final String title,
                                                        final org.bukkit.boss.BarColor color,
                                                        final org.bukkit.boss.BarStyle style,
                                                        final org.bukkit.boss.BarFlag... flags) {
        return requireServer("createBossBar").createBossBar(title, color, style, flags);
    }

    /**
     * 创建带 key 的 BossBar（P1-08）：进服务端 BossBar 注册表（{@code Server#getBossBars}
     * 可枚举），同 key 重复创建抛 {@link IllegalArgumentException}（vanilla 语义）。
     */
    public static org.bukkit.boss.KeyedBossBar createBossBar(final NamespacedKey key,
                                                             final String title,
                                                             final org.bukkit.boss.BarColor color,
                                                             final org.bukkit.boss.BarStyle style,
                                                             final org.bukkit.boss.BarFlag... flags) {
        return requireServer("createBossBar").createBossBar(key, title, color, style, flags);
    }

    /** 请求关停服务端：委托 {@link Server#shutdown()}（后者若未实现则抛出带原因的 UOE）。 */
    public static void shutdown() {
        requireServer("shutdown").shutdown();
    }

    // ==================================================================
    // Paper 1.21.11 门面补齐（task bukkit-facade）：191 个静态转发。
    // 全部来自 paper-api javap 精确签名；运行时数据源 = 已注入的真实 Server
    //（McServer）。目标抛"缺什么"的 UOE 时原样透传 —— 本层绝不返回假值。
    // ==================================================================

    /**
     * 转发到 {@link Server#getMinecraftVersion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getMinecraftVersion() {
        return requireServer("getMinecraftVersion").getMinecraftVersion();
    }

    /**
     * 转发到 {@link Server#getMaxPlayers}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getMaxPlayers() {
        return requireServer("getMaxPlayers").getMaxPlayers();
    }

    /**
     * 转发到 {@link Server#setMaxPlayers}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void setMaxPlayers(int p0) {
        requireServer("setMaxPlayers").setMaxPlayers(p0);
    }

    /**
     * 转发到 {@link Server#getPort}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getPort() {
        return requireServer("getPort").getPort();
    }

    /**
     * 转发到 {@link Server#getViewDistance}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getViewDistance() {
        return requireServer("getViewDistance").getViewDistance();
    }

    /**
     * 转发到 {@link Server#getSimulationDistance}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getSimulationDistance() {
        return requireServer("getSimulationDistance").getSimulationDistance();
    }

    /**
     * 转发到 {@link Server#getIp}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getIp() {
        return requireServer("getIp").getIp();
    }

    /**
     * 转发到 {@link Server#getWorldType}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getWorldType() {
        return requireServer("getWorldType").getWorldType();
    }

    /**
     * 转发到 {@link Server#getGenerateStructures}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean getGenerateStructures() {
        return requireServer("getGenerateStructures").getGenerateStructures();
    }

    /**
     * 转发到 {@link Server#getMaxWorldSize}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getMaxWorldSize() {
        return requireServer("getMaxWorldSize").getMaxWorldSize();
    }

    /**
     * 转发到 {@link Server#getAllowEnd}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean getAllowEnd() {
        return requireServer("getAllowEnd").getAllowEnd();
    }

    /**
     * 转发到 {@link Server#getAllowNether}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean getAllowNether() {
        return requireServer("getAllowNether").getAllowNether();
    }

    /**
     * 转发到 {@link Server#isLoggingIPs}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isLoggingIPs() {
        return requireServer("isLoggingIPs").isLoggingIPs();
    }

    /**
     * 转发到 {@link Server#getInitialEnabledPacks}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.List<java.lang.String> getInitialEnabledPacks() {
        return requireServer("getInitialEnabledPacks").getInitialEnabledPacks();
    }

    /**
     * 转发到 {@link Server#getInitialDisabledPacks}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.List<java.lang.String> getInitialDisabledPacks() {
        return requireServer("getInitialDisabledPacks").getInitialDisabledPacks();
    }

    /**
     * 转发到 {@link Server#getServerResourcePack}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.packs.ResourcePack getServerResourcePack() {
        return requireServer("getServerResourcePack").getServerResourcePack();
    }

    /**
     * 转发到 {@link Server#getServerTickManager}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.ServerTickManager getServerTickManager() {
        return requireServer("getServerTickManager").getServerTickManager();
    }

    /**
     * 转发到 {@link Server#getResourcePack}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getResourcePack() {
        return requireServer("getResourcePack").getResourcePack();
    }

    /**
     * 转发到 {@link Server#getResourcePackHash}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getResourcePackHash() {
        return requireServer("getResourcePackHash").getResourcePackHash();
    }

    /**
     * 转发到 {@link Server#getResourcePackPrompt}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getResourcePackPrompt() {
        return requireServer("getResourcePackPrompt").getResourcePackPrompt();
    }

    /**
     * 转发到 {@link Server#isResourcePackRequired}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isResourcePackRequired() {
        return requireServer("isResourcePackRequired").isResourcePackRequired();
    }

    /**
     * 转发到 {@link Server#hasWhitelist}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean hasWhitelist() {
        return requireServer("hasWhitelist").hasWhitelist();
    }

    /**
     * 转发到 {@link Server#setWhitelist}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void setWhitelist(boolean p0) {
        requireServer("setWhitelist").setWhitelist(p0);
    }

    /**
     * 转发到 {@link Server#isWhitelistEnforced}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isWhitelistEnforced() {
        return requireServer("isWhitelistEnforced").isWhitelistEnforced();
    }

    /**
     * 转发到 {@link Server#setWhitelistEnforced}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void setWhitelistEnforced(boolean p0) {
        requireServer("setWhitelistEnforced").setWhitelistEnforced(p0);
    }

    /**
     * 转发到 {@link Server#getWhitelistedPlayers}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.Set<org.bukkit.OfflinePlayer> getWhitelistedPlayers() {
        return requireServer("getWhitelistedPlayers").getWhitelistedPlayers();
    }

    /**
     * 转发到 {@link Server#reloadWhitelist}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void reloadWhitelist() {
        requireServer("reloadWhitelist").reloadWhitelist();
    }

    /**
     * 转发到 {@link Server#getUpdateFolder}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getUpdateFolder() {
        return requireServer("getUpdateFolder").getUpdateFolder();
    }

    /**
     * 转发到 {@link Server#getUpdateFolderFile}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.io.File getUpdateFolderFile() {
        return requireServer("getUpdateFolderFile").getUpdateFolderFile();
    }

    /**
     * 转发到 {@link Server#getConnectionThrottle}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static long getConnectionThrottle() {
        return requireServer("getConnectionThrottle").getConnectionThrottle();
    }

    /**
     * 转发到 {@link Server#getTicksPerAnimalSpawns}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getTicksPerAnimalSpawns() {
        return requireServer("getTicksPerAnimalSpawns").getTicksPerAnimalSpawns();
    }

    /**
     * 转发到 {@link Server#getTicksPerMonsterSpawns}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getTicksPerMonsterSpawns() {
        return requireServer("getTicksPerMonsterSpawns").getTicksPerMonsterSpawns();
    }

    /**
     * 转发到 {@link Server#getTicksPerWaterSpawns}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getTicksPerWaterSpawns() {
        return requireServer("getTicksPerWaterSpawns").getTicksPerWaterSpawns();
    }

    /**
     * 转发到 {@link Server#getTicksPerAmbientSpawns}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getTicksPerAmbientSpawns() {
        return requireServer("getTicksPerAmbientSpawns").getTicksPerAmbientSpawns();
    }

    /**
     * 转发到 {@link Server#getTicksPerWaterAmbientSpawns}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getTicksPerWaterAmbientSpawns() {
        return requireServer("getTicksPerWaterAmbientSpawns").getTicksPerWaterAmbientSpawns();
    }

    /**
     * 转发到 {@link Server#getTicksPerWaterUndergroundCreatureSpawns}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getTicksPerWaterUndergroundCreatureSpawns() {
        return requireServer("getTicksPerWaterUndergroundCreatureSpawns").getTicksPerWaterUndergroundCreatureSpawns();
    }

    /**
     * 转发到 {@link Server#getTicksPerSpawns}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getTicksPerSpawns(org.bukkit.entity.SpawnCategory p0) {
        return requireServer("getTicksPerSpawns").getTicksPerSpawns(p0);
    }

    /**
     * 转发到 {@link Server#getPlayerExact}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.entity.Player getPlayerExact(java.lang.String p0) {
        return requireServer("getPlayerExact").getPlayerExact(p0);
    }

    /**
     * 转发到 {@link Server#matchPlayer}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.List<org.bukkit.entity.Player> matchPlayer(java.lang.String p0) {
        return requireServer("matchPlayer").matchPlayer(p0);
    }

    /**
     * 转发到 {@link Server#getPlayerUniqueId}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.UUID getPlayerUniqueId(java.lang.String p0) {
        return requireServer("getPlayerUniqueId").getPlayerUniqueId(p0);
    }

    /**
     * 转发到 {@link Server#isTickingWorlds}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isTickingWorlds() {
        return requireServer("isTickingWorlds").isTickingWorlds();
    }

    /**
     * 转发到 {@link Server#createWorld}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.World createWorld(org.bukkit.WorldCreator p0) {
        return requireServer("createWorld").createWorld(p0);
    }

    /**
     * 转发到 {@link Server#unloadWorld}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean unloadWorld(java.lang.String p0, boolean p1) {
        return requireServer("unloadWorld").unloadWorld(p0, p1);
    }

    /**
     * 转发到 {@link Server#unloadWorld}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean unloadWorld(org.bukkit.World p0, boolean p1) {
        return requireServer("unloadWorld").unloadWorld(p0, p1);
    }

    /**
     * 转发到 {@link Server#getWorld}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.World getWorld(org.bukkit.NamespacedKey p0) {
        return requireServer("getWorld").getWorld(p0);
    }

    /**
     * 转发到 {@link Server#getWorld}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.World getWorld(net.kyori.adventure.key.Key p0) {
        return requireServer("getWorld").getWorld(p0);
    }

    /**
     * 转发到 {@link Server#createWorldBorder}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.WorldBorder createWorldBorder() {
        return requireServer("createWorldBorder").createWorldBorder();
    }

    /**
     * 转发到 {@link Server#getMap}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.map.MapView getMap(int p0) {
        return requireServer("getMap").getMap(p0);
    }

    /**
     * 转发到 {@link Server#createMap}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.map.MapView createMap(org.bukkit.World p0) {
        return requireServer("createMap").createMap(p0);
    }

    /**
     * 转发到 {@link Server#createExplorerMap}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.StructureType p2) {
        return requireServer("createExplorerMap").createExplorerMap(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#createExplorerMap}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.StructureType p2, int p3, boolean p4) {
        return requireServer("createExplorerMap").createExplorerMap(p0, p1, p2, p3, p4);
    }

    /**
     * 转发到 {@link Server#createExplorerMap}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.generator.structure.StructureType p2, org.bukkit.map.MapCursor.Type p3) {
        return requireServer("createExplorerMap").createExplorerMap(p0, p1, p2, p3);
    }

    /**
     * 转发到 {@link Server#createExplorerMap}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.generator.structure.StructureType p2, org.bukkit.map.MapCursor.Type p3, int p4, boolean p5) {
        return requireServer("createExplorerMap").createExplorerMap(p0, p1, p2, p3, p4, p5);
    }

    /**
     * 转发到 {@link Server#reload}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void reload() {
        requireServer("reload").reload();
    }

    /**
     * 转发到 {@link Server#reloadData}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void reloadData() {
        requireServer("reloadData").reloadData();
    }

    /**
     * 转发到 {@link Server#updateResources}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void updateResources() {
        requireServer("updateResources").updateResources();
    }

    /**
     * 转发到 {@link Server#updateRecipes}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void updateRecipes() {
        requireServer("updateRecipes").updateRecipes();
    }

    /**
     * 转发到 {@link Server#getPluginCommand}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.command.PluginCommand getPluginCommand(java.lang.String p0) {
        return requireServer("getPluginCommand").getPluginCommand(p0);
    }

    /**
     * 转发到 {@link Server#savePlayers}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void savePlayers() {
        requireServer("savePlayers").savePlayers();
    }

    /**
     * 转发到 {@link Server#dispatchCommand}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean dispatchCommand(org.bukkit.command.CommandSender p0, java.lang.String p1) throws org.bukkit.command.CommandException {
        return requireServer("dispatchCommand").dispatchCommand(p0, p1);
    }

    /**
     * 转发到 {@link Server#addRecipe}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean addRecipe(org.bukkit.inventory.Recipe p0) {
        return requireServer("addRecipe").addRecipe(p0);
    }

    /**
     * 转发到 {@link Server#addRecipe}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean addRecipe(org.bukkit.inventory.Recipe p0, boolean p1) {
        return requireServer("addRecipe").addRecipe(p0, p1);
    }

    /**
     * 转发到 {@link Server#getRecipesFor}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.List<org.bukkit.inventory.Recipe> getRecipesFor(org.bukkit.inventory.ItemStack p0) {
        return requireServer("getRecipesFor").getRecipesFor(p0);
    }

    /**
     * 转发到 {@link Server#getRecipe}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Recipe getRecipe(org.bukkit.NamespacedKey p0) {
        return requireServer("getRecipe").getRecipe(p0);
    }

    /**
     * 转发到 {@link Server#getCraftingRecipe}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Recipe getCraftingRecipe(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1) {
        return requireServer("getCraftingRecipe").getCraftingRecipe(p0, p1);
    }

    /**
     * 转发到 {@link Server#craftItemResult}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.ItemCraftResult craftItemResult(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1, org.bukkit.entity.Player p2) {
        return requireServer("craftItemResult").craftItemResult(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#craftItemResult}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.ItemCraftResult craftItemResult(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1) {
        return requireServer("craftItemResult").craftItemResult(p0, p1);
    }

    /**
     * 转发到 {@link Server#craftItem}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.ItemStack craftItem(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1, org.bukkit.entity.Player p2) {
        return requireServer("craftItem").craftItem(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#craftItem}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.ItemStack craftItem(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1) {
        return requireServer("craftItem").craftItem(p0, p1);
    }

    /**
     * 转发到 {@link Server#recipeIterator}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.Iterator<org.bukkit.inventory.Recipe> recipeIterator() {
        return requireServer("recipeIterator").recipeIterator();
    }

    /**
     * 转发到 {@link Server#clearRecipes}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void clearRecipes() {
        requireServer("clearRecipes").clearRecipes();
    }

    /**
     * 转发到 {@link Server#resetRecipes}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void resetRecipes() {
        requireServer("resetRecipes").resetRecipes();
    }

    /**
     * 转发到 {@link Server#removeRecipe}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean removeRecipe(org.bukkit.NamespacedKey p0) {
        return requireServer("removeRecipe").removeRecipe(p0);
    }

    /**
     * 转发到 {@link Server#removeRecipe}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean removeRecipe(org.bukkit.NamespacedKey p0, boolean p1) {
        return requireServer("removeRecipe").removeRecipe(p0, p1);
    }

    /**
     * 转发到 {@link Server#getCommandAliases}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.Map<java.lang.String, java.lang.String[]> getCommandAliases() {
        return requireServer("getCommandAliases").getCommandAliases();
    }

    /**
     * 转发到 {@link Server#getSpawnRadius}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getSpawnRadius() {
        return requireServer("getSpawnRadius").getSpawnRadius();
    }

    /**
     * 转发到 {@link Server#setSpawnRadius}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void setSpawnRadius(int p0) {
        requireServer("setSpawnRadius").setSpawnRadius(p0);
    }

    /**
     * 转发到 {@link Server#shouldSendChatPreviews}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean shouldSendChatPreviews() {
        return requireServer("shouldSendChatPreviews").shouldSendChatPreviews();
    }

    /**
     * 转发到 {@link Server#isEnforcingSecureProfiles}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isEnforcingSecureProfiles() {
        return requireServer("isEnforcingSecureProfiles").isEnforcingSecureProfiles();
    }

    /**
     * 转发到 {@link Server#isAcceptingTransfers}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isAcceptingTransfers() {
        return requireServer("isAcceptingTransfers").isAcceptingTransfers();
    }

    /**
     * 转发到 {@link Server#getHideOnlinePlayers}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean getHideOnlinePlayers() {
        return requireServer("getHideOnlinePlayers").getHideOnlinePlayers();
    }

    /**
     * 转发到 {@link Server#getOnlineMode}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean getOnlineMode() {
        return requireServer("getOnlineMode").getOnlineMode();
    }

    /**
     * 转发到 {@link Server#getServerConfig}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static io.papermc.paper.configuration.ServerConfiguration getServerConfig() {
        return requireServer("getServerConfig").getServerConfig();
    }

    /**
     * 转发到 {@link Server#getAllowFlight}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean getAllowFlight() {
        return requireServer("getAllowFlight").getAllowFlight();
    }

    /**
     * 转发到 {@link Server#isHardcore}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isHardcore() {
        return requireServer("isHardcore").isHardcore();
    }

    /**
     * 转发到 {@link Server#getOfflinePlayerIfCached}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.OfflinePlayer getOfflinePlayerIfCached(java.lang.String p0) {
        return requireServer("getOfflinePlayerIfCached").getOfflinePlayerIfCached(p0);
    }

    /**
     * 转发到 {@link Server#createPlayerProfile}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.profile.PlayerProfile createPlayerProfile(java.util.UUID p0, java.lang.String p1) {
        return requireServer("createPlayerProfile").createPlayerProfile(p0, p1);
    }

    /**
     * 转发到 {@link Server#createPlayerProfile}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.profile.PlayerProfile createPlayerProfile(java.util.UUID p0) {
        return requireServer("createPlayerProfile").createPlayerProfile(p0);
    }

    /**
     * 转发到 {@link Server#createPlayerProfile}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.profile.PlayerProfile createPlayerProfile(java.lang.String p0) {
        return requireServer("createPlayerProfile").createPlayerProfile(p0);
    }

    /**
     * 转发到 {@link Server#getIPBans}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.Set<java.lang.String> getIPBans() {
        return requireServer("getIPBans").getIPBans();
    }

    /**
     * 转发到 {@link Server#banIP}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void banIP(java.lang.String p0) {
        requireServer("banIP").banIP(p0);
    }

    /**
     * 转发到 {@link Server#unbanIP}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void unbanIP(java.lang.String p0) {
        requireServer("unbanIP").unbanIP(p0);
    }

    /**
     * 转发到 {@link Server#banIP}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void banIP(java.net.InetAddress p0) {
        requireServer("banIP").banIP(p0);
    }

    /**
     * 转发到 {@link Server#unbanIP}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void unbanIP(java.net.InetAddress p0) {
        requireServer("unbanIP").unbanIP(p0);
    }

    /**
     * 转发到 {@link Server#getBannedPlayers}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.Set<org.bukkit.OfflinePlayer> getBannedPlayers() {
        return requireServer("getBannedPlayers").getBannedPlayers();
    }

    /**
     * 转发到 {@link Server#getBanList}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static <B extends org.bukkit.BanList<E>, E> B getBanList(io.papermc.paper.ban.BanListType<B> p0) {
        return requireServer("getBanList").getBanList(p0);
    }

    /**
     * 转发到 {@link Server#getOperators}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.Set<org.bukkit.OfflinePlayer> getOperators() {
        return requireServer("getOperators").getOperators();
    }

    /**
     * 转发到 {@link Server#getDefaultGameMode}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.GameMode getDefaultGameMode() {
        return requireServer("getDefaultGameMode").getDefaultGameMode();
    }

    /**
     * 转发到 {@link Server#setDefaultGameMode}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void setDefaultGameMode(org.bukkit.GameMode p0) {
        requireServer("setDefaultGameMode").setDefaultGameMode(p0);
    }

    /**
     * 转发到 {@link Server#forcesDefaultGameMode}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean forcesDefaultGameMode() {
        return requireServer("forcesDefaultGameMode").forcesDefaultGameMode();
    }

    /**
     * 转发到 {@link Server#createCommandSender}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.command.CommandSender createCommandSender(java.util.function.Consumer<? super net.kyori.adventure.text.Component> p0) {
        return requireServer("createCommandSender").createCommandSender(p0);
    }

    /**
     * 转发到 {@link Server#getWorldContainer}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.io.File getWorldContainer() {
        return requireServer("getWorldContainer").getWorldContainer();
    }

    /**
     * 转发到 {@link Server#getMessenger}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.plugin.messaging.Messenger getMessenger() {
        return requireServer("getMessenger").getMessenger();
    }

    /**
     * 转发到 {@link Server#getHelpMap}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.help.HelpMap getHelpMap() {
        return requireServer("getHelpMap").getHelpMap();
    }

    /**
     * 转发到 {@link Server#createInventory}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, org.bukkit.event.inventory.InventoryType p1) {
        return requireServer("createInventory").createInventory(p0, p1);
    }

    /**
     * 转发到 {@link Server#createInventory}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, org.bukkit.event.inventory.InventoryType p1, net.kyori.adventure.text.Component p2) {
        return requireServer("createInventory").createInventory(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#createInventory}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, org.bukkit.event.inventory.InventoryType p1, java.lang.String p2) {
        return requireServer("createInventory").createInventory(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#createInventory}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, int p1) throws java.lang.IllegalArgumentException {
        return requireServer("createInventory").createInventory(p0, p1);
    }

    /**
     * 转发到 {@link Server#createInventory}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, int p1, net.kyori.adventure.text.Component p2) throws java.lang.IllegalArgumentException {
        return requireServer("createInventory").createInventory(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#createInventory}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, int p1, java.lang.String p2) throws java.lang.IllegalArgumentException {
        return requireServer("createInventory").createInventory(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#createMerchant}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Merchant createMerchant(net.kyori.adventure.text.Component p0) {
        return requireServer("createMerchant").createMerchant(p0);
    }

    /**
     * 转发到 {@link Server#createMerchant}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Merchant createMerchant(java.lang.String p0) {
        return requireServer("createMerchant").createMerchant(p0);
    }

    /**
     * 转发到 {@link Server#createMerchant}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.Merchant createMerchant() {
        return requireServer("createMerchant").createMerchant();
    }

    /**
     * 转发到 {@link Server#getMaxChainedNeighborUpdates}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getMaxChainedNeighborUpdates() {
        return requireServer("getMaxChainedNeighborUpdates").getMaxChainedNeighborUpdates();
    }

    /**
     * 转发到 {@link Server#getMonsterSpawnLimit}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getMonsterSpawnLimit() {
        return requireServer("getMonsterSpawnLimit").getMonsterSpawnLimit();
    }

    /**
     * 转发到 {@link Server#getAnimalSpawnLimit}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getAnimalSpawnLimit() {
        return requireServer("getAnimalSpawnLimit").getAnimalSpawnLimit();
    }

    /**
     * 转发到 {@link Server#getWaterAnimalSpawnLimit}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getWaterAnimalSpawnLimit() {
        return requireServer("getWaterAnimalSpawnLimit").getWaterAnimalSpawnLimit();
    }

    /**
     * 转发到 {@link Server#getWaterAmbientSpawnLimit}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getWaterAmbientSpawnLimit() {
        return requireServer("getWaterAmbientSpawnLimit").getWaterAmbientSpawnLimit();
    }

    /**
     * 转发到 {@link Server#getWaterUndergroundCreatureSpawnLimit}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getWaterUndergroundCreatureSpawnLimit() {
        return requireServer("getWaterUndergroundCreatureSpawnLimit").getWaterUndergroundCreatureSpawnLimit();
    }

    /**
     * 转发到 {@link Server#getAmbientSpawnLimit}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getAmbientSpawnLimit() {
        return requireServer("getAmbientSpawnLimit").getAmbientSpawnLimit();
    }

    /**
     * 转发到 {@link Server#getSpawnLimit}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getSpawnLimit(org.bukkit.entity.SpawnCategory p0) {
        return requireServer("getSpawnLimit").getSpawnLimit(p0);
    }

    /**
     * 转发到 {@link Server#isPrimaryThread}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isPrimaryThread() {
        return requireServer("isPrimaryThread").isPrimaryThread();
    }

    /**
     * 转发到 {@link Server#motd}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static net.kyori.adventure.text.Component motd() {
        return requireServer("motd").motd();
    }

    /**
     * 转发到 {@link Server#motd}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void motd(net.kyori.adventure.text.Component p0) {
        requireServer("motd").motd(p0);
    }

    /**
     * 转发到 {@link Server#shutdownMessage}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static net.kyori.adventure.text.Component shutdownMessage() {
        return requireServer("shutdownMessage").shutdownMessage();
    }

    /**
     * 转发到 {@link Server#getMotd}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getMotd() {
        return requireServer("getMotd").getMotd();
    }

    /**
     * 转发到 {@link Server#setMotd}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void setMotd(java.lang.String p0) {
        requireServer("setMotd").setMotd(p0);
    }

    /**
     * 转发到 {@link Server#getServerLinks}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.ServerLinks getServerLinks() {
        return requireServer("getServerLinks").getServerLinks();
    }

    /**
     * 转发到 {@link Server#getShutdownMessage}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getShutdownMessage() {
        return requireServer("getShutdownMessage").getShutdownMessage();
    }

    /**
     * 转发到 {@link Server#getWarningState}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.Warning.WarningState getWarningState() {
        return requireServer("getWarningState").getWarningState();
    }

    /**
     * 转发到 {@link Server#getItemFactory}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.inventory.ItemFactory getItemFactory() {
        return requireServer("getItemFactory").getItemFactory();
    }

    /**
     * 转发到 {@link Server#getEntityFactory}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.entity.EntityFactory getEntityFactory() {
        return requireServer("getEntityFactory").getEntityFactory();
    }

    /**
     * 转发到 {@link Server#getScoreboardCriteria}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.scoreboard.Criteria getScoreboardCriteria(java.lang.String p0) {
        return requireServer("getScoreboardCriteria").getScoreboardCriteria(p0);
    }

    /**
     * 转发到 {@link Server#getServerIcon}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.util.CachedServerIcon getServerIcon() {
        return requireServer("getServerIcon").getServerIcon();
    }

    /**
     * 转发到 {@link Server#loadServerIcon}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.util.CachedServerIcon loadServerIcon(java.io.File p0) throws java.lang.IllegalArgumentException, java.lang.Exception {
        return requireServer("loadServerIcon").loadServerIcon(p0);
    }

    /**
     * 转发到 {@link Server#loadServerIcon}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.util.CachedServerIcon loadServerIcon(java.awt.image.BufferedImage p0) throws java.lang.IllegalArgumentException, java.lang.Exception {
        return requireServer("loadServerIcon").loadServerIcon(p0);
    }

    /**
     * 转发到 {@link Server#setIdleTimeout}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void setIdleTimeout(int p0) {
        requireServer("setIdleTimeout").setIdleTimeout(p0);
    }

    /**
     * 转发到 {@link Server#getIdleTimeout}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getIdleTimeout() {
        return requireServer("getIdleTimeout").getIdleTimeout();
    }

    /**
     * 转发到 {@link Server#getPauseWhenEmptyTime}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getPauseWhenEmptyTime() {
        return requireServer("getPauseWhenEmptyTime").getPauseWhenEmptyTime();
    }

    /**
     * 转发到 {@link Server#setPauseWhenEmptyTime}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void setPauseWhenEmptyTime(int p0) {
        requireServer("setPauseWhenEmptyTime").setPauseWhenEmptyTime(p0);
    }

    /**
     * 转发到 {@link Server#createChunkData}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.generator.ChunkGenerator.ChunkData createChunkData(org.bukkit.World p0) {
        return requireServer("createChunkData").createChunkData(p0);
    }

    /**
     * 转发到 {@link Server#getBossBars}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.Iterator<org.bukkit.boss.KeyedBossBar> getBossBars() {
        return requireServer("getBossBars").getBossBars();
    }

    /**
     * 转发到 {@link Server#getBossBar}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.boss.KeyedBossBar getBossBar(org.bukkit.NamespacedKey p0) {
        return requireServer("getBossBar").getBossBar(p0);
    }

    /**
     * 转发到 {@link Server#removeBossBar}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean removeBossBar(org.bukkit.NamespacedKey p0) {
        return requireServer("removeBossBar").removeBossBar(p0);
    }

    /**
     * 转发到 {@link Server#getEntity}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.entity.Entity getEntity(java.util.UUID p0) {
        return requireServer("getEntity").getEntity(p0);
    }

    /**
     * 转发到 {@link Server#getTPS}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static double[] getTPS() {
        return requireServer("getTPS").getTPS();
    }

    /**
     * 转发到 {@link Server#getTickTimes}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static long[] getTickTimes() {
        return requireServer("getTickTimes").getTickTimes();
    }

    /**
     * 转发到 {@link Server#getAverageTickTime}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static double getAverageTickTime() {
        return requireServer("getAverageTickTime").getAverageTickTime();
    }

    /**
     * 转发到 {@link Server#getAdvancement}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.advancement.Advancement getAdvancement(org.bukkit.NamespacedKey p0) {
        return requireServer("getAdvancement").getAdvancement(p0);
    }

    /**
     * 转发到 {@link Server#advancementIterator}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.Iterator<org.bukkit.advancement.Advancement> advancementIterator() {
        return requireServer("advancementIterator").advancementIterator();
    }

    /**
     * 转发到 {@link Server#createBlockData}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material p0) {
        return requireServer("createBlockData").createBlockData(p0);
    }

    /**
     * 转发到 {@link Server#createBlockData}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material p0, java.util.function.Consumer<? super org.bukkit.block.data.BlockData> p1) {
        return requireServer("createBlockData").createBlockData(p0, p1);
    }

    /**
     * 转发到 {@link Server#createBlockData}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.block.data.BlockData createBlockData(java.lang.String p0) throws java.lang.IllegalArgumentException {
        return requireServer("createBlockData").createBlockData(p0);
    }

    /**
     * 转发到 {@link Server#createBlockData}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material p0, java.lang.String p1) throws java.lang.IllegalArgumentException {
        return requireServer("createBlockData").createBlockData(p0, p1);
    }

    /**
     * 转发到 {@link Server#getTag}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static <T extends org.bukkit.Keyed> org.bukkit.Tag<T> getTag(java.lang.String p0, org.bukkit.NamespacedKey p1, java.lang.Class<T> p2) {
        return requireServer("getTag").getTag(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#getTags}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static <T extends org.bukkit.Keyed> java.lang.Iterable<org.bukkit.Tag<T>> getTags(java.lang.String p0, java.lang.Class<T> p1) {
        return requireServer("getTags").getTags(p0, p1);
    }

    /**
     * 转发到 {@link Server#getLootTable}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.loot.LootTable getLootTable(org.bukkit.NamespacedKey p0) {
        return requireServer("getLootTable").getLootTable(p0);
    }

    /**
     * 转发到 {@link Server#selectEntities}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.util.List<org.bukkit.entity.Entity> selectEntities(org.bukkit.command.CommandSender p0, java.lang.String p1) throws java.lang.IllegalArgumentException {
        return requireServer("selectEntities").selectEntities(p0, p1);
    }

    /**
     * 转发到 {@link Server#getStructureManager}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.structure.StructureManager getStructureManager() {
        return requireServer("getStructureManager").getStructureManager();
    }

    /**
     * 转发到 {@link Server#getRegistry}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static <T extends org.bukkit.Keyed> org.bukkit.Registry<T> getRegistry(java.lang.Class<T> p0) {
        return requireServer("getRegistry").getRegistry(p0);
    }

    /**
     * 转发到 {@link Server#getUnsafe}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.UnsafeValues getUnsafe() {
        return requireServer("getUnsafe").getUnsafe();
    }

    /**
     * 转发到 {@link Server#getCommandMap}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.command.CommandMap getCommandMap() {
        return requireServer("getCommandMap").getCommandMap();
    }

    /**
     * 转发到 {@link Server#reloadPermissions}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void reloadPermissions() {
        requireServer("reloadPermissions").reloadPermissions();
    }

    /**
     * 转发到 {@link Server#reloadCommandAliases}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean reloadCommandAliases() {
        return requireServer("reloadCommandAliases").reloadCommandAliases();
    }

    /**
     * 转发到 {@link Server#suggestPlayerNamesWhenNullTabCompletions}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean suggestPlayerNamesWhenNullTabCompletions() {
        return requireServer("suggestPlayerNamesWhenNullTabCompletions").suggestPlayerNamesWhenNullTabCompletions();
    }

    /**
     * 转发到 {@link Server#getPermissionMessage}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static java.lang.String getPermissionMessage() {
        return requireServer("getPermissionMessage").getPermissionMessage();
    }

    /**
     * 转发到 {@link Server#permissionMessage}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static net.kyori.adventure.text.Component permissionMessage() {
        return requireServer("permissionMessage").permissionMessage();
    }

    /**
     * 转发到 {@link Server#createProfile}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static com.destroystokyo.paper.profile.PlayerProfile createProfile(java.util.UUID p0) {
        return requireServer("createProfile").createProfile(p0);
    }

    /**
     * 转发到 {@link Server#createProfile}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static com.destroystokyo.paper.profile.PlayerProfile createProfile(java.lang.String p0) {
        return requireServer("createProfile").createProfile(p0);
    }

    /**
     * 转发到 {@link Server#createProfile}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static com.destroystokyo.paper.profile.PlayerProfile createProfile(java.util.UUID p0, java.lang.String p1) {
        return requireServer("createProfile").createProfile(p0, p1);
    }

    /**
     * 转发到 {@link Server#createProfileExact}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static com.destroystokyo.paper.profile.PlayerProfile createProfileExact(java.util.UUID p0, java.lang.String p1) {
        return requireServer("createProfileExact").createProfileExact(p0, p1);
    }

    /**
     * 转发到 {@link Server#getCurrentTick}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static int getCurrentTick() {
        return requireServer("getCurrentTick").getCurrentTick();
    }

    /**
     * 转发到 {@link Server#isStopping}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isStopping() {
        return requireServer("isStopping").isStopping();
    }

    /**
     * 转发到 {@link Server#getMobGoals}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static com.destroystokyo.paper.entity.ai.MobGoals getMobGoals() {
        return requireServer("getMobGoals").getMobGoals();
    }

    /**
     * 转发到 {@link Server#getDatapackManager}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static io.papermc.paper.datapack.DatapackManager getDatapackManager() {
        return requireServer("getDatapackManager").getDatapackManager();
    }

    /**
     * 转发到 {@link Server#getPotionBrewer}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.potion.PotionBrewer getPotionBrewer() {
        return requireServer("getPotionBrewer").getPotionBrewer();
    }

    /**
     * 转发到 {@link Server#getRegionScheduler}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static io.papermc.paper.threadedregions.scheduler.RegionScheduler getRegionScheduler() {
        return requireServer("getRegionScheduler").getRegionScheduler();
    }

    /**
     * 转发到 {@link Server#getAsyncScheduler}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static io.papermc.paper.threadedregions.scheduler.AsyncScheduler getAsyncScheduler() {
        return requireServer("getAsyncScheduler").getAsyncScheduler();
    }

    /**
     * 转发到 {@link Server#getGlobalRegionScheduler}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler getGlobalRegionScheduler() {
        return requireServer("getGlobalRegionScheduler").getGlobalRegionScheduler();
    }

    /**
     * 转发到 {@link Server#isOwnedByCurrentRegion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isOwnedByCurrentRegion(org.bukkit.World p0, io.papermc.paper.math.Position p1) {
        return requireServer("isOwnedByCurrentRegion").isOwnedByCurrentRegion(p0, p1);
    }

    /**
     * 转发到 {@link Server#isOwnedByCurrentRegion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isOwnedByCurrentRegion(org.bukkit.World p0, io.papermc.paper.math.Position p1, int p2) {
        return requireServer("isOwnedByCurrentRegion").isOwnedByCurrentRegion(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#isOwnedByCurrentRegion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isOwnedByCurrentRegion(org.bukkit.Location p0) {
        return requireServer("isOwnedByCurrentRegion").isOwnedByCurrentRegion(p0);
    }

    /**
     * 转发到 {@link Server#isOwnedByCurrentRegion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isOwnedByCurrentRegion(org.bukkit.Location p0, int p1) {
        return requireServer("isOwnedByCurrentRegion").isOwnedByCurrentRegion(p0, p1);
    }

    /**
     * 转发到 {@link Server#isOwnedByCurrentRegion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isOwnedByCurrentRegion(org.bukkit.block.Block p0) {
        return requireServer("isOwnedByCurrentRegion").isOwnedByCurrentRegion(p0);
    }

    /**
     * 转发到 {@link Server#isOwnedByCurrentRegion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isOwnedByCurrentRegion(org.bukkit.World p0, int p1, int p2) {
        return requireServer("isOwnedByCurrentRegion").isOwnedByCurrentRegion(p0, p1, p2);
    }

    /**
     * 转发到 {@link Server#isOwnedByCurrentRegion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isOwnedByCurrentRegion(org.bukkit.World p0, int p1, int p2, int p3) {
        return requireServer("isOwnedByCurrentRegion").isOwnedByCurrentRegion(p0, p1, p2, p3);
    }

    /**
     * 转发到 {@link Server#isOwnedByCurrentRegion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isOwnedByCurrentRegion(org.bukkit.World p0, int p1, int p2, int p3, int p4) {
        return requireServer("isOwnedByCurrentRegion").isOwnedByCurrentRegion(p0, p1, p2, p3, p4);
    }

    /**
     * 转发到 {@link Server#isOwnedByCurrentRegion}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isOwnedByCurrentRegion(org.bukkit.entity.Entity p0) {
        return requireServer("isOwnedByCurrentRegion").isOwnedByCurrentRegion(p0);
    }

    /**
     * 转发到 {@link Server#isGlobalTickThread}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static boolean isGlobalTickThread() {
        return requireServer("isGlobalTickThread").isGlobalTickThread();
    }

    /**
     * 转发到 {@link Server#spigot}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static org.bukkit.Server.Spigot spigot() {
        return requireServer("spigot").spigot();
    }

    /**
     * 转发到 {@link Server#restart}（Paper 1.21.11 签名对齐；数据源 = 已注入的真实 Server）。
     */
    public static void restart() {
        requireServer("restart").restart();
    }

    private static Server requireServer(final String method) {        final Server s = server;
        if (s == null) {
            throw new IllegalStateException(
                    "not implemented: Bukkit." + method + "（Server 单例尚未注入：宿主未调用 Bukkit.setServer）");
        }
        return s;
    }
}
