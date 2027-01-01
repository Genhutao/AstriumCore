package com.mcchajian.rt.bukkit;

import org.bukkit.Server;
import org.bukkit.plugin.PluginManager;

/**
 * P6a：{@link Server} 的<b>真实类</b>实现（取代 P5b 的动态代理）。
 *
 * <p>契约：{@code docs/contracts/bukkit-event-subset-v2.md}。仅持有 {@link PluginManager}
 * 并在 {@link #getPluginManager()} 中返回它。
 *
 * <p>P5：补三个高频查询方法。注意——运行期 {@code org/bukkit/Server.java} 是本仓手写的
 * <b>1 方法最小接口</b>（只有 {@code getPluginManager()}），因此这三项无法成为
 * {@code @Override}，只能作为 {@link McServer} 的<b>具体方法</b>提供；插件若按上游
 * Paper API 编译并直接经 {@code Server} 类型调用，会在运行期因接口缺方法而链接失败
 * （这不是本任务能绕过的，见交付说明"表面缺失"）。
 */
public final class McServer implements Server {
    /** P5：{@link #setMaxPlayers(int)} 设置的覆盖值；{@code null} = 未设置。 */
    private volatile Integer maxPlayersOverride = null;
    /** {@code setWhitelist(boolean)} 的进程内覆盖值；{@code null} = 未覆盖。 */
    private volatile Boolean whitelistOverride = null;
    /** {@code setWhitelistEnforced(boolean)} 的进程内覆盖值；{@code null} = 未覆盖。 */
    private volatile Boolean whitelistEnforcedOverride = null;
    /** {@code setDefaultGameMode(GameMode)} 的进程内覆盖值；{@code null} = 未覆盖。 */
    private volatile org.bukkit.GameMode defaultGameModeOverride = null;


    private final PluginManager pluginManager;
    private final String serverName;

    public McServer(final PluginManager pluginManager, final String serverName) {
        this.pluginManager = pluginManager;
        this.serverName = serverName;
        // 配方系统自检：默认零行为（无 MCCHAJIAN_RECIPE_SELFTEST=1 时立即返回、不建表、不打印）。
        // 配方数据本身懒加载：首次 getRecipesFor/getRecipe 等调用时才从 C++ 表建索引。
        com.mcchajian.rt.recipe.RecipeSelfTest.runIfRequested(this);
    }

    @Override
    public PluginManager getPluginManager() {
        return pluginManager;
    }

    /** 服务器名（诊断用）。 */
    public String getName() {
        return serverName;
    }

    /**
     * P5：在线玩家快照（Bukkit {@code Server#getOnlinePlayers()} 的语义）。
     *
     * <p>语义来源：当前进程唯一 {@link com.mcchajian.rt.bukkit.McWorld}（
     * {@code BukkitBridge.world()}）的活实体表中 {@code Player} 句柄——即真实
     * {@code McPlayer} 实例，<b>不新造玩家、不编造玩家数</b>；世界未注入时为空集合。
     *
     * @return 在线玩家句柄快照（只读；可能为空集合）
     */
    public java.util.Collection<? extends org.bukkit.entity.Player> getOnlinePlayers() {
        // L-P2-04：真实在线玩家 = 每连接一个独立 McPlayer（PlayerRegistry，进服顺序）。
        // 无真实连接时回退到旧的活实体快照（合成玩家）—— 单连接/无连接行为逐字不变。
        final java.util.List<com.mcchajian.rt.bukkit.McPlayer> registered =
                com.mcchajian.rt.player.PlayerRegistry.online();
        if (!registered.isEmpty()) {
            return java.util.Collections.unmodifiableList(registered);
        }
        // implemented: 活实体句柄快照中筛 Player（与 World.getPlayers 同源，0 新对象造玩家）
        final com.mcchajian.rt.bukkit.McWorld world = com.mcchajian.rt.bukkit.BukkitBridge.world();
        if (world == null) {
            return java.util.Collections.emptyList();
        }
        return world.getPlayers();
    }

    /**
     * P5：按<b>精确名字</b>查在线玩家（Bukkit {@code Server#getPlayer(String)} 的语义）。
     *
     * <p>语义来源：{@link #getOnlinePlayers()} 中 {@code getName().equals(name)} 的第一个。
     * 查不到返回 {@code null}——这是 Bukkit 契约本身的行为（"没有这个在线玩家"），
     * 不是未实现的占位。
     *
     * @param name 玩家名（null / 不存在 → null）
     * @return 在线玩家句柄或 {@code null}
     */
    public org.bukkit.entity.Player getPlayer(final String name) {
        // implemented: 在线玩家快照 + 精确名字匹配（Bukkit 语义：无此人 = null）
        if (name == null) {
            return null;
        }
        // L-P2-04：先查真实连接注册表（O(1)）；未命中再走快照线性匹配（含合成回退）。
        final com.mcchajian.rt.bukkit.McPlayer registered =
                com.mcchajian.rt.player.PlayerRegistry.byName(name);
        if (registered != null) {
            return registered;
        }
        for (final org.bukkit.entity.Player p : getOnlinePlayers()) {
            if (name.equals(p.getName())) {
                return p;
            }
        }
        return null;
    }

    /**
     * P5：服务器玩家上限（Bukkit {@code Server#getMaxPlayers()}）。
     *
     * <p><b>数据源（优先级从高到低）</b>：
     * <ol>
     *   <li>{@link #setMaxPlayers(int)} 的进程内覆盖值；</li>
     *   <li>系统属性 {@code mcchajian.maxPlayers}；</li>
     *   <li>宿主解析 {@code server.properties} 后经 {@code MCCHAJIAN_MAX_PLAYERS} 发布的值
     *       （C++ 解析器 {@code native/src/world/serverprops.cpp}；{@code 0} 合法 = 无人可进）。</li>
     * </ol>
     * 三者都没有 → 按铁律<b>不编造上限</b>，抛 {@link UnsupportedOperationException} 并说明缺什么。
     *
     * @return 配置的玩家上限（仅当运维显式配置）
     * @throws UnsupportedOperationException 未配置上限（无数据源，恒不返回编造值）
     */
    public int getMaxPlayers() {
        // B1：优先返回 setMaxPlayers(int) 的进程内覆盖值（真实 Bukkit 的 setter 语义）。
        final Integer override = maxPlayersOverride;
        if (override != null) {
            return override.intValue();
        }
        // A 类接线（P1-02）：宿主用 native/src/world/serverprops.cpp 解析
        // server.properties，经 MCCHAJIAN_MAX_PLAYERS 发布（0 合法 = 无人可进）。
        final String prop = System.getProperty("mcchajian.maxPlayers");
        if (prop != null && !prop.trim().isEmpty()) {
            return parseConfiguredInt(prop.trim(), "mcchajian.maxPlayers", 0, 1000000);
        }
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasMaxPlayers()) {
            return props.maxPlayers();
        }
        // 铁律：无数据源 -> 明确未实现，不返回编造的上限
        throw new UnsupportedOperationException(
                "not implemented: Server.getMaxPlayers（缺 max-players 配置源：宿主未以"
                        + " --server-properties 启动、未导出 MCCHAJIAN_MAX_PLAYERS，且未设置"
                        + " -Dmcchajian.maxPlayers；不编造上限）");
    }

    @Override
    public String toString() {
        return "Server{" + serverName + "}";
    }









    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    public  java.io.File getPluginsFolder() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getPluginsFolder（缺插件目录配置）");
    }
    public  java.lang.String getVersion() {
        // A 类接线（task-120）：宿主在 JVM 创建前导出 MCCHAJIAN_API_VERSION
        // （native/src/host/main.cpp）。Bukkit 语义：getVersion() = API/服务端版本串
        // （如 "1.21.11-R0.1-SNAPSHOT"）。缺失时明确 UOE，不编造版本。
        return requireEnv("MCCHAJIAN_API_VERSION", "Server.getVersion");
    }
    public  java.lang.String getBukkitVersion() {
        // A 类接线（task-120）：getBukkitVersion() = MCCHAJIAN_API_VERSION（同源）。
        return requireEnv("MCCHAJIAN_API_VERSION", "Server.getBukkitVersion");
    }
    public  java.lang.String getMinecraftVersion() {
        // A 类接线（task-120）：getMinecraftVersion() = MCCHAJIAN_MC_VERSION（如 "1.21.11"）。
        return requireEnv("MCCHAJIAN_MC_VERSION", "Server.getMinecraftVersion");
    }
    public  void setMaxPlayers(int p0) {
        if (p0 < 0) { throw new IllegalArgumentException("maxPlayers must be >= 0"); }
        maxPlayersOverride = p0;
    }
    public  int getPort() {
        // A 类接线（task-120）：宿主在 SLP 监听成功后导出 MCCHAJIAN_PORT
        // （native/src/host/main.cpp，十进制实际端口；--net-port 0 时是系统分配端口）。
        // P1-02：未启用监听时回退 server.properties 的 server-port（配置意图值）。
        final String raw = System.getenv("MCCHAJIAN_PORT");
        if (raw != null && !raw.trim().isEmpty()) {
            return parseConfiguredInt(raw.trim(), "MCCHAJIAN_PORT", 0, 65535);
        }
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasServerPort()) {
            return props.serverPort();
        }
        throw new UnsupportedOperationException(
                "not implemented: Server.getPort（未启用网络监听且未配置 server-port：宿主未导出"
                + " MCCHAJIAN_PORT，server.properties 也未写 server-port；不编造端口）");
    }
    public  int getViewDistance() {
        // P1-02：server.properties view-distance（宿主经 MCCHAJIAN_VIEW_DISTANCE 发布）。
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasViewDistance()) {
            return props.viewDistance();
        }
        if (com.mcchajian.rt.store.StoreView.isAttached()) {
            return com.mcchajian.rt.NativeBridge.serverViewDistance(false);
        }
        throw new UnsupportedOperationException(
                "not implemented: McServer.getViewDistance（server.properties 未配置"
                + " view-distance：宿主未以 --server-properties 启动，或文件里没写该键；"
                + "不套用 vanilla 默认 10）");
    }
    public  int getSimulationDistance() {
        // P1-02：server.properties simulation-distance（MCCHAJIAN_SIMULATION_DISTANCE）。
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasSimulationDistance()) {
            return props.simulationDistance();
        }
        if (com.mcchajian.rt.store.StoreView.isAttached()) {
            return com.mcchajian.rt.NativeBridge.serverViewDistance(true);
        }
        throw new UnsupportedOperationException(
                "not implemented: McServer.getSimulationDistance（server.properties 未配置"
                + " simulation-distance：宿主未以 --server-properties 启动，或文件里没写该键；"
                + "不套用 vanilla 默认 10）");
    }
    public  java.lang.String getIp() {
        // A 类接线（task-120）：MCCHAJIAN_BIND_IP = acceptor 的 bind 地址
        // （native/src/host/main.cpp 默认 0.0.0.0，对应 acceptor.cpp bind INADDR_ANY）。
        final String bind = System.getenv("MCCHAJIAN_BIND_IP");
        if (bind != null && !bind.trim().isEmpty()) {
            return bind;
        }
        // P1-02：未启用监听时回退 server.properties 的 server-ip（空串 = 监听全部）。
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasServerIp()) {
            return props.serverIp().isEmpty() ? "0.0.0.0" : props.serverIp();
        }
        throw new UnsupportedOperationException(
                "not implemented: Server.getIp（宿主未导出 MCCHAJIAN_BIND_IP，且 server.properties"
                + " 未配置 server-ip；不编造绑定地址）");
    }
    public  java.lang.String getWorldType() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getWorldType（缺服务器配置）");
    }
    public  boolean getGenerateStructures() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getGenerateStructures（缺结构系统实现）");
    }
    public  int getMaxWorldSize() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getMaxWorldSize（缺服务器配置）");
    }
    public  boolean getAllowEnd() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getAllowEnd（缺服务器配置）");
    }
    public  boolean getAllowNether() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getAllowNether（缺服务器配置）");
    }
    public  boolean isLoggingIPs() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isLoggingIPs（缺服务器配置）");
    }
    public  java.util.List<java.lang.String> getInitialEnabledPacks() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getInitialEnabledPacks（缺数据包配置）");
    }
    public  java.util.List<java.lang.String> getInitialDisabledPacks() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getInitialDisabledPacks（缺数据包配置）");
    }
    public  org.bukkit.ServerTickManager getServerTickManager() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getServerTickManager（缺 tick 管理器实现）");
    }
    public  org.bukkit.packs.ResourcePack getServerResourcePack() {
        // P1-09：server.properties 的 resource-pack 系列键（未配置 url → null）。
        // 语义对齐 CraftServer.getServerResourcePack()（Optional.orElse(null)）。
        return com.mcchajian.rt.plugin.ResourcePackConfig.serverResourcePack();
    }
    public  java.lang.String getResourcePack() {
        // CraftServer.getResourcePack() = url.orElse("")（未配置 = 空串，不是 null）。
        return com.mcchajian.rt.plugin.ResourcePackConfig.effective().url;
    }
    public  java.lang.String getResourcePackHash() {
        // CraftServer.getResourcePackHash() = hash.orElse("").toUpperCase(ROOT)。
        return com.mcchajian.rt.plugin.ResourcePackConfig.effective().hash
                .toUpperCase(java.util.Locale.ROOT);
    }
    public  java.lang.String getResourcePackPrompt() {
        // CraftServer：prompt 组件 → legacy 文本；未配置 = 空串。
        return com.mcchajian.rt.plugin.ResourcePackConfig.effective().promptLegacy();
    }
    public  boolean isResourcePackRequired() {
        return com.mcchajian.rt.plugin.ResourcePackConfig.effective().required;
    }

    // ==================================================================
    // P1-09：Server 级资源包 setter（1.21.11 paper-api 已删除 Server#setResourcePack）
    //
    // 诚实的 API 面说明：paper-api 1.21.11 的 org.bukkit.Server 只有
    //   getServerResourcePack/getResourcePack/getResourcePackHash/
    //   getResourcePackPrompt/isResourcePackRequired 五个 getter，
    //   **没有** setResourcePack（Bukkit 历史上曾有，Paper 已移除/迁移到配置）。
    // 因此这里作为 McServer 的具体方法提供与旧 Bukkit 同签名的进程内 setter：
    //   · 立即更新进程内快照（ResourcePackConfig.setOverride；不写回 server.properties，
    //     重启丢失——与 Bukkit setter 的「运行期生效」语义一致）；
    //   · 向当前所有在线玩家下发 resource_pack_push（真实 0x4F 包）。
    // 通过 Server 接口引用调用不到它（接口没有该方法）；插件可用
    // `((McServer) Bukkit.getServer()).setResourcePack(...)` 或直接用 Player API。
    // ==================================================================

    /** 旧 Bukkit 签名：url（无 hash → 客户端不校验；非强制）。 */
    public void setResourcePack(final java.lang.String url) {
        setResourcePack(url, (byte[]) null, (java.lang.String) null, false);
    }

    /** 旧 Bukkit 签名：url + SHA-1 字节（null/空 = 不校验；必须 20 字节）。 */
    public void setResourcePack(final java.lang.String url, final byte[] hash) {
        setResourcePack(url, hash, (java.lang.String) null, false);
    }

    /** 旧 Bukkit 签名：url + SHA-1 + 提示文本（§ legacy）+ 是否强制。 */
    public void setResourcePack(final java.lang.String url, final byte[] hash,
                                final java.lang.String prompt, final boolean force) {
        final String hashHex = com.mcchajian.rt.plugin.ResourcePackWire.sha1Hex(hash);
        final net.kyori.adventure.text.Component promptComponent =
                (prompt == null || prompt.isEmpty())
                        ? null : com.mcchajian.rt.chat.MessageBridge.legacyComponent(prompt);
        applyServerResourcePack(url, hashHex, promptComponent, force);
    }

    /** Paper 签名：url + SHA-1 + Adventure 提示组件 + 是否强制。 */
    public void setResourcePack(final java.lang.String url, final byte[] hash,
                                final net.kyori.adventure.text.Component prompt,
                                final boolean force) {
        applyServerResourcePack(url, com.mcchajian.rt.plugin.ResourcePackWire.sha1Hex(hash),
                prompt, force);
    }

    /** 生效点：更新快照 + 向所有在线玩家下发 push。 */
    private void applyServerResourcePack(final java.lang.String url, final java.lang.String hashHex,
                                         final net.kyori.adventure.text.Component prompt,
                                         final boolean force) {
        if (url == null) {
            throw new IllegalArgumentException("Resource pack URL cannot be null");
        }
        com.mcchajian.rt.plugin.ResourcePackConfig.setOverride(
                url, hashHex, prompt, force);
        if (url.isEmpty()) {
            return; // 空 url = 清除服务端配置（已下发过的包由玩家侧 remove 管理）
        }
        final byte[] hash = com.mcchajian.rt.plugin.ResourcePackWire.sha1Bytes(hashHex);
        final java.util.UUID id = java.util.UUID.nameUUIDFromBytes(
                url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (final org.bukkit.entity.Player player : getOnlinePlayers()) {
            if (player instanceof McPlayer) {
                ((McPlayer) player).setResourcePack(id, url, hash, prompt, force);
            } else {
                // 非 McPlayer 的 Player 实现（目前不存在）：走接口抽象入口，
                // 明确让它自己决定；绝不因为"大多是 McPlayer"就静默跳过。
                player.setResourcePack(id, url, hash, prompt, force);
            }
        }
    }

    public  boolean hasWhitelist() {
        // P1-02：server.properties white-list（MCCHAJIAN_WHITE_LIST）。
        final Boolean override = whitelistOverride;
        if (override != null) {
            return override.booleanValue();
        }
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasWhiteList()) {
            return props.whiteList();
        }
        // L-P1-04：server.properties 未配置时回退 native 快照的开关（默认 false = 不受限）。
        return com.mcchajian.rt.playerdata.PlayerBans.whiteListEnabled();
    }
    public  void setWhitelist(boolean p0) {
        // L-P1-04：进程内覆盖 + 同步 native 快照（C++ 登录拦截立即按新开关判定）。
        // 诚实标注：不写回 server.properties（vanilla 的 /whitelist on 会写，宿主配置
        // 写回属于 P1-02 之外的范围）。
        whitelistOverride = Boolean.valueOf(p0);
        try {
            com.mcchajian.rt.playerdata.PlayerBans.setWhiteListEnabled(p0);
        } catch (final IllegalStateException nativeFailed) {
            getLogger().warning("[whitelist] native 白名单开关同步失败：" + nativeFailed);
        }
        warnWhitelistRuntimeOnly();
    }
    public  boolean isWhitelistEnforced() {
        // Bukkit 语义：online-mode 且 white-list 开启才"强制"（离线模式不强制）。
        // 诚实标注：这是配置语义值；网络层登录拦截尚未接线（见 L-P1-04）。
        final Boolean override = whitelistEnforcedOverride;
        if (override != null) {
            return override.booleanValue();
        }
        return getOnlineMode() && hasWhitelist();
    }
    public  void setWhitelistEnforced(boolean p0) {
        whitelistEnforcedOverride = Boolean.valueOf(p0);
        warnWhitelistRuntimeOnly();
    }
    public  java.util.Set<org.bukkit.OfflinePlayer> getWhitelistedPlayers() {
        // L-P1-04：真实白名单（native 唯一数据源，与 C++ 登录拦截同一份快照）。
        final java.util.Set<org.bukkit.OfflinePlayer> out = new java.util.LinkedHashSet<>();
        for (final String[] entry : com.mcchajian.rt.playerdata.PlayerBans
                                            .whitelistEntries()) {
            final java.util.UUID uuid =
                    com.mcchajian.rt.playerdata.PlayerBans.parseUuid(entry[0]);
            if (uuid != null) {
                out.add(new McOfflinePlayer(uuid, entry[1]));
            }
        }
        return java.util.Collections.unmodifiableSet(out);
    }
    public  void reloadWhitelist() {
        // P1-02：放弃缓存、重新读 whitelist.json（/whitelist reload 语义）。
        final com.mcchajian.rt.config.WhitelistSource.Snapshot snapshot =
                com.mcchajian.rt.config.WhitelistSource.reload();
        // L-P1-04：C++ 登录拦截读 native 快照，必须一起重载，否则 /whitelist reload
        // 只影响 Java 视图、不影响真实拦截。
        try {
            com.mcchajian.rt.playerdata.PlayerBans.reload();
        } catch (final IllegalStateException nativeFailed) {
            getLogger().warning("[whitelist] native 白名单重载失败：" + nativeFailed);
        }
        getLogger().info("[config] whitelist reload: " + snapshot);
    }

    /**
     * P1-02：白名单原始条目（{@code whitelist.json} 的真实内容）。
     *
     * <p>数据源：{@link com.mcchajian.rt.config.WhitelistSource}（路径优先级
     * {@code -Dmcchajian.whitelist.json} &gt; {@code MCCHAJIAN_WHITELIST_JSON} &gt;
     * {@code <工作目录>/whitelist.json}）。文件不存在 = <b>未配置</b> → 明确 UOE；
     * 解析失败抛带 {@code 路径:行:列} 的异常，绝不返回编造的空名单。
     *
     * @return 真实白名单条目（只读；空列表 = 文件里确实是空数组）
     * @throws UnsupportedOperationException whitelist.json 未配置
     */
    public java.util.List<com.mcchajian.rt.config.WhitelistSource.Entry> getWhitelist() {
        final com.mcchajian.rt.config.WhitelistSource.Snapshot snapshot =
                com.mcchajian.rt.config.WhitelistSource.get();
        if (!snapshot.isLoaded()) {
            throw new UnsupportedOperationException(
                    "not implemented: Server.getWhitelist（" + snapshot.reason()
                    + "；不返回编造的空名单）");
        }
        return snapshot.entries();
    }

    /** 运行时白名单开关的告警（每次进程只打一次）。 */
    private static volatile boolean whitelistRuntimeWarned = false;

    private static void warnWhitelistRuntimeOnly() {
        if (whitelistRuntimeWarned) {
            return;
        }
        whitelistRuntimeWarned = true;
        // L-P1-04 起：开关已同步到 native 快照（C++ 登录拦截立即生效）；
        // 仍未做的是 server.properties 持久化（重启后恢复文件里的值）。
        getLoggerStatic().warning(
                "[config] setWhitelist/setWhitelistEnforced 仅进程内生效（已同步 native 登录"
                + "拦截）：不写回 server.properties，重启后恢复文件配置");
    }

    private static java.util.logging.Logger getLoggerStatic() {
        return java.util.logging.Logger.getLogger("mcchajian");
    }
    public  java.lang.String getUpdateFolder() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getUpdateFolder（缺服务器配置）");
    }
    public  java.io.File getUpdateFolderFile() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getUpdateFolderFile（缺服务器配置）");
    }
    public  long getConnectionThrottle() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getConnectionThrottle（缺服务器配置）");
    }
    public  int getTicksPerSpawns(org.bukkit.entity.SpawnCategory p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getTicksPerSpawns（缺按生成类别配置的 spawn 间隔（server.properties / paper 配置源未接））");
    }
    public  org.bukkit.entity.Player getPlayerExact(java.lang.String p0) {
        return getPlayer(p0);
    }
    public  java.util.List<org.bukkit.entity.Player> matchPlayer(java.lang.String p0) {
        final java.util.List<org.bukkit.entity.Player> out = new java.util.ArrayList<>();
        if (p0 == null) { return out; }
        for (final org.bukkit.entity.Player p : getOnlinePlayers()) {
            if (p.getName() != null && p.getName().startsWith(p0)) { out.add(p); }
        }
        return out;
    }
    public  org.bukkit.entity.Player getPlayer(java.util.UUID p0) {
        if (p0 == null) { return null; }
        // L-P2-04：先查真实连接注册表（O(1)），未命中再走快照线性匹配。
        final com.mcchajian.rt.bukkit.McPlayer registered =
                com.mcchajian.rt.player.PlayerRegistry.byUuid(p0);
        if (registered != null) {
            return registered;
        }
        for (final org.bukkit.entity.Player p : getOnlinePlayers()) {
            if (p0.equals(p.getUniqueId())) { return p; }
        }
        return null;
    }
    public  java.util.UUID getPlayerUniqueId(java.lang.String p0) {
        final org.bukkit.entity.Player p = getPlayer(p0);
        return (p == null) ? null : p.getUniqueId();
    }
    public  org.bukkit.scheduler.BukkitScheduler getScheduler() {
        // 真实调度器：进程级单例（Bootstrap.start 每轮 reset）。同步任务由
        // Bootstrap.onTick → McScheduler.tick 驱动；异步任务走有界线程池。
        // 未启动（未经 Bootstrap）时也可用：实例化不发线程、不打印。
        return com.mcchajian.rt.scheduler.McScheduler.instance();
    }
    public  org.bukkit.plugin.ServicesManager getServicesManager() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getServicesManager（缺服务管理器实现）");
    }
    public java.util.List<org.bukkit.World> getWorlds() {
        return BukkitBridge.worlds();
    }
    public  boolean isTickingWorlds() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isTickingWorlds（缺世界 tick 状态数据源）");
    }
    public  org.bukkit.World createWorld(org.bukkit.WorldCreator p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createWorld（缺多世界管理系统实现）");
    }
    public  boolean unloadWorld(java.lang.String p0, boolean p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.unloadWorld（缺多世界管理系统实现）");
    }
    public  boolean unloadWorld(org.bukkit.World p0, boolean p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.unloadWorld（缺多世界管理系统实现）");
    }
    public  org.bukkit.World getRespawnWorld() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getRespawnWorld（缺该 API 的运行期数据源/实现）");
    }
    public  void setRespawnWorld(org.bukkit.World p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.setRespawnWorld（缺该 API 的运行期数据源/实现）");
    }
    public org.bukkit.World getWorld(String name) {
        if (name != null) for (var world : getWorlds()) {
            if (name.equalsIgnoreCase(world.getName())) return world;
        }
        return null;
    }
    public org.bukkit.World getWorld(java.util.UUID id) {
        if (id != null) for (var world : getWorlds()) {
            if (id.equals(world.getUID())) return world;
        }
        return null;
    }
    public org.bukkit.World getWorld(org.bukkit.NamespacedKey key) {
        return getWorld((net.kyori.adventure.key.Key) key);
    }
    public org.bukkit.World getWorld(net.kyori.adventure.key.Key key) {
        if (key != null) for (var world : getWorlds()) {
            if (world instanceof McWorld handle && handle.matchesKey(key)) return world;
        }
        return null;
    }
    public  org.bukkit.WorldBorder createWorldBorder() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createWorldBorder（缺世界边界系统实现）");
    }
    public  org.bukkit.map.MapView getMap(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getMap（缺地图系统实现）");
    }
    public  org.bukkit.map.MapView createMap(org.bukkit.World p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createMap（缺地图系统实现）");
    }
    public  org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.StructureType p2, int p3, boolean p4) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createExplorerMap（缺地图系统实现）");
    }
    public  org.bukkit.inventory.ItemStack createExplorerMap(org.bukkit.World p0, org.bukkit.Location p1, org.bukkit.generator.structure.StructureType p2, org.bukkit.map.MapCursor.Type p3, int p4, boolean p5) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createExplorerMap（缺地图系统实现）");
    }
    public  void reload() {
        // ==================================================================
        // P1-09：Server.reload() —— **实现为插件级重载，并明确文档化"不安全"**
        //
        // 与真实 Bukkit 一样不安全的诚实结论（Paper 官方也建议不要用）：
        //   · 真实 Bukkit 的 reload() 重载插件 + 重新读配置，但**不重置世界/区块/
        //     实体状态、不重开连接**，插件静态状态与已注册监听器残留是出了名的坑；
        //   · 本运行时的世界真值在 C++（store 段 / 区块缓存 / tick 线程独占），
        //     "重载世界"根本无法在 Java 侧安全表达；native/** 也不在本任务写域。
        // 因此这里的语义是**可判定的最小安全子集**（不做假的"全量重载"）：
        //   1) 逆序 disable 全部已加载插件（onDisable → 取消调度任务 → 注销监听器，
        //      见 com.mcchajian.rt.plugin.PluginLoader.disableAll/disable）；
        //   2) 从磁盘 jar 重新 classload + onLoad + 注册监听器 + onEnable（覆盖更新的
        //      同名 jar 内容会生效；**新加入**的 jar 文件不会被发现——那需要 C++ 重扫，
        //      native/** 不在写域，必须重启宿主）；
        //   3) 重新读 server.properties 快照（ServerProperties + 资源包配置）。
        // **不重载**：世界/区块/实体/连接/玩家数据（理由见上）。
        // 插件可安全调用；但请在文档/日志里把它当成"重载插件"而非"重载服务器"。
        // ==================================================================
        com.mcchajian.rt.plugin.PluginLoader.reload(getPluginManager(), this);
        com.mcchajian.rt.config.ServerProperties.reload();
        com.mcchajian.rt.plugin.ResourcePackConfig.reload();
    }
    public  void reloadData() {
        // Bukkit reloadData()：只重载"配置文件数据"，不碰插件与生命周期。
        // 本运行时：server.properties 快照 + 白名单/封禁快照（真实数据源）。
        com.mcchajian.rt.config.ServerProperties.reload();
        com.mcchajian.rt.plugin.ResourcePackConfig.reload();
        reloadWhitelist();
    }
    public  void updateResources() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.updateResources（缺资源更新实现：数据包/资源包"
                        + "服务端资源索引的唯一真值在 C++ datapack 扁平表（宿主启动时冻结），"
                        + "native/** 不在 Java 任务写域，无法安全重扫）；"
                        + "仅资源包推送请用 Player#setResourcePack") ;
    }
    public  void updateRecipes() {
        // 配方真源 = C++ datapack 扁平表（native/src/datapack/recipe_export.cpp）：
        // 重新读取表并重建 Java 索引（Bukkit reload 语义）。
        com.mcchajian.rt.recipe.RecipeRegistry.updateRecipes();
    }
    public  java.util.logging.Logger getLogger() {
        return java.util.logging.Logger.getLogger("mcchajian");
    }
    public  org.bukkit.command.PluginCommand getPluginCommand(java.lang.String p0) {
        // task-124：真实数据源 = 进程命令表（由 PluginLoader→JavaPlugin.init 注册的命令）。
        // 非插件命令 / 不存在 → null（Bukkit 语义，不是未实现）。
        return com.mcchajian.rt.command.CommandRegistry.getPluginCommand(p0);
    }
    public  void savePlayers() {
        if (!isPrimaryThread()) throw new IllegalStateException("Player saves require the primary thread");
        IllegalStateException errors = null;
        // Bound the entire batch's wait for concurrent disconnects, not each player.
        final long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
        for (var player : com.mcchajian.rt.player.PlayerRegistry.online()) {
            try {
                player.saveForServer(deadline);
            } catch (RuntimeException failure) {
                if (errors == null) errors = new IllegalStateException("Failed to save " + player.getName(), failure);
                else errors.addSuppressed(failure);
            }
        }
        if (errors != null) throw errors;
    }
    public  boolean dispatchCommand(org.bukkit.command.CommandSender p0, java.lang.String p1) throws org.bukkit.command.CommandException {
        // task-124：真实分发入口——解析 "/label args" 并交给进程命令表（未知命令 → 明确消息 + false）。
        return com.mcchajian.rt.command.CommandRegistry.dispatch(p0, p1);
    }
    public  boolean addRecipe(org.bukkit.inventory.Recipe p0) {
        // 单参版本：覆盖 Server 接口的 default（否则接口 default 会抛 UOE）。
        return com.mcchajian.rt.recipe.RecipeRegistry.addRecipe(p0);
    }
    public  boolean addRecipe(org.bukkit.inventory.Recipe p0, boolean p1) {
        return com.mcchajian.rt.recipe.RecipeRegistry.addRecipe(p0, p1);
    }
    public  java.util.List<org.bukkit.inventory.Recipe> getRecipesFor(org.bukkit.inventory.ItemStack p0) {
        // 真实数据源：C++ 解析的 datapack 配方扁平表（0 拷贝直读，见 RecipeTable）。
        return com.mcchajian.rt.recipe.RecipeRegistry.getRecipesFor(p0);
    }
    public  org.bukkit.inventory.Recipe getRecipe(org.bukkit.NamespacedKey p0) {
        // null 键 → IllegalArgumentException（Bukkit 语义）；否则按真实键查运行期配方表。
        return com.mcchajian.rt.recipe.RecipeRegistry.getRecipe(p0);
    }
    public  org.bukkit.inventory.Recipe getCraftingRecipe(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getCraftingRecipe（缺配方系统实现）");
    }
    public  org.bukkit.inventory.ItemCraftResult craftItemResult(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1, org.bukkit.entity.Player p2) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.craftItemResult（缺 ItemStack 实现）");
    }
    public  org.bukkit.inventory.ItemCraftResult craftItemResult(org.bukkit.inventory.ItemStack[] p0, org.bukkit.World p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.craftItemResult（缺 ItemStack 实现）");
    }
    public  java.util.Iterator<org.bukkit.inventory.Recipe> recipeIterator() {
        return com.mcchajian.rt.recipe.RecipeRegistry.iterator();
    }
    public  void clearRecipes() {
        com.mcchajian.rt.recipe.RecipeRegistry.clearRecipes();
    }
    public  void resetRecipes() {
        com.mcchajian.rt.recipe.RecipeRegistry.resetRecipes();
    }
    public  boolean removeRecipe(org.bukkit.NamespacedKey p0) {
        // 单参版本：覆盖 Server 接口的 default。
        return com.mcchajian.rt.recipe.RecipeRegistry.removeRecipe(p0);
    }
    public  boolean removeRecipe(org.bukkit.NamespacedKey p0, boolean p1) {
        return com.mcchajian.rt.recipe.RecipeRegistry.removeRecipe(p0);
    }
    public  java.util.Map<java.lang.String, java.lang.String[]> getCommandAliases() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getCommandAliases（缺命令系统实现）");
    }
    public  int getSpawnRadius() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getSpawnRadius（缺服务器生成配置）");
    }
    public  void setSpawnRadius(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.setSpawnRadius（缺服务器生成配置）");
    }
    public  boolean isEnforcingSecureProfiles() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isEnforcingSecureProfiles（缺玩家档案数据源）");
    }
    public  boolean isAcceptingTransfers() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isAcceptingTransfers（缺服务器配置）");
    }
    public  boolean getHideOnlinePlayers() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getHideOnlinePlayers（缺服务器配置）");
    }
    public  boolean getOnlineMode() {
        // P1-02：server.properties online-mode（MCCHAJIAN_ONLINE_MODE）。
        // 诚实标注：online-mode=true 时本运行时**尚不能**做正版加密/会话校验
        // （AES/RSA + Mojang 会话 = P2-01）；宿主补丁对 true 会打印明确 WARN 并保持
        // 离线登录，绝不静默冒充正版。
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasOnlineMode()) {
            return props.onlineMode();
        }
        throw new UnsupportedOperationException(
                "not implemented: McServer.getOnlineMode（server.properties 未配置 online-mode："
                + "宿主未以 --server-properties 启动，或文件里没写该键；不套用 vanilla 默认 true）");
    }
    public  io.papermc.paper.configuration.ServerConfiguration getServerConfig() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getServerConfig（缺 Paper 服务端配置对象）");
    }
    public  boolean getAllowFlight() {
        // P1-02：server.properties allow-flight（MCCHAJIAN_ALLOW_FLIGHT）。
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasAllowFlight()) {
            return props.allowFlight();
        }
        throw new UnsupportedOperationException(
                "not implemented: McServer.getAllowFlight（server.properties 未配置 allow-flight："
                + "宿主未以 --server-properties 启动，或文件里没写该键）");
    }
    public  boolean isHardcore() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isHardcore（缺服务器配置）");
    }
    @Override
    public void shutdown() {
        com.mcchajian.rt.NativeBridge.requestShutdown();
    }
    @Override
    public  int broadcast(net.kyori.adventure.text.Component p0, java.lang.String p1) {
        // P1-05：继承 org.bukkit.Server 的真实默认广播实现（控制台 + 在线玩家，
        // 玩家走 774 System Chat 富文本、控制台走 stdout）；不再 UOE。
        return org.bukkit.Server.super.broadcast(p0, p1);
    }
    public  org.bukkit.OfflinePlayer getOfflinePlayer(java.lang.String p0) {
        // L-P1-04：Bukkit 语义 —— 在线玩家优先；否则 usercache 查 UUID；再否则按
        // 离线模式派生 UUID（本服务端 offline-mode，与 vanilla/Spigot 行为一致）。
        if (p0 == null || p0.isEmpty()) {
            throw new IllegalArgumentException("玩家名不能为空");
        }
        final org.bukkit.entity.Player online = getPlayer(p0);
        if (online != null) {
            return online;
        }
        java.util.UUID uuid =
                com.mcchajian.rt.playerdata.PlayerAccounts.resolveUuid(p0);
        if (uuid == null) {
            uuid = com.mcchajian.rt.playerdata.PlayerBans.offlineUuid(p0);
        }
        return new McOfflinePlayer(uuid, p0);
    }
    public  org.bukkit.OfflinePlayer getOfflinePlayerIfCached(java.lang.String p0) {
        // Paper 语义：只查缓存（usercache.json），查不到返回 null。
        if (p0 == null || p0.isEmpty()) {
            return null;
        }
        final java.util.UUID uuid =
                com.mcchajian.rt.playerdata.PlayerAccounts.resolveUuid(p0);
        return uuid == null ? null : new McOfflinePlayer(uuid, p0);
    }
    public  org.bukkit.OfflinePlayer getOfflinePlayer(java.util.UUID p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("uuid 不能为 null");
        }
        final org.bukkit.entity.Player online = getPlayer(p0);
        if (online != null) {
            return online;
        }
        return new McOfflinePlayer(
                p0, com.mcchajian.rt.playerdata.PlayerAccounts.resolveName(p0));
    }
    public  org.bukkit.profile.PlayerProfile createPlayerProfile(java.util.UUID p0, java.lang.String p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createPlayerProfile（缺玩家档案数据源）");
    }
    public  org.bukkit.profile.PlayerProfile createPlayerProfile(java.util.UUID p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createPlayerProfile（缺玩家档案数据源）");
    }
    public  org.bukkit.profile.PlayerProfile createPlayerProfile(java.lang.String p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createPlayerProfile（缺玩家档案数据源）");
    }
    public  java.util.Set<java.lang.String> getIPBans() {
        // L-P1-04：真实 banned-ips.json（native 唯一数据源，已过滤过期条目）。
        final java.util.Set<java.lang.String> out = new java.util.LinkedHashSet<>();
        for (final com.mcchajian.rt.playerdata.PlayerBans.Record record
                : com.mcchajian.rt.playerdata.PlayerBans.listIpBans()) {
            out.add(record.getTarget());
        }
        return java.util.Collections.unmodifiableSet(out);
    }
    public  void banIP(java.lang.String p0) {
        if (p0 == null || p0.isEmpty()) {
            throw new IllegalArgumentException("ip 不能为空");
        }
        com.mcchajian.rt.playerdata.PlayerBans.addIpBan(p0, "Banned by an operator",
                                                       "Console", 0L);
    }
    public  void unbanIP(java.lang.String p0) {
        if (p0 == null || p0.isEmpty()) {
            return;
        }
        com.mcchajian.rt.playerdata.PlayerBans.removeIpBan(p0);
    }
    public  void banIP(java.net.InetAddress p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("address 不能为 null");
        }
        banIP(p0.getHostAddress());
    }
    public  void unbanIP(java.net.InetAddress p0) {
        if (p0 == null) {
            return;
        }
        unbanIP(p0.getHostAddress());
    }
    public  java.util.Set<org.bukkit.OfflinePlayer> getBannedPlayers() {
        // L-P1-04：真实 banned-players.json（已过滤过期条目）。
        final java.util.Set<org.bukkit.OfflinePlayer> out = new java.util.LinkedHashSet<>();
        for (final com.mcchajian.rt.playerdata.PlayerBans.Record record
                : com.mcchajian.rt.playerdata.PlayerBans.listPlayerBans()) {
            final java.util.UUID uuid =
                    com.mcchajian.rt.playerdata.PlayerBans.parseUuid(record.getTarget());
            if (uuid != null) {
                out.add(new McOfflinePlayer(uuid, record.getName()));
            }
        }
        return java.util.Collections.unmodifiableSet(out);
    }
    public  <T extends org.bukkit.BanList<?>> T getBanList(org.bukkit.BanList.Type p0) {
        // L-P1-04：NAME/PROFILE 都映射到 banned-players.json（同一张表，带 uuid+name）；
        // IP 映射到 banned-ips.json。写操作立即原子落盘，登录拦截共享同一快照。
        @SuppressWarnings("unchecked")
        final T list = (T) new com.mcchajian.rt.playerdata.McBanList(p0);
        return list;
    }
    public  <B extends org.bukkit.BanList<E>, E> B getBanList(io.papermc.paper.ban.BanListType<B> p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getBanList(BanListType)（Paper 类型化列表需要 "
                        + "profile 身份；请用 getBanList(BanList.Type.NAME/IP)）");
    }
    public  java.util.Set<org.bukkit.OfflinePlayer> getOperators() {
        // L-P2-06：真实 ops.json 管理员名单（level > 0 才算 OP；与 isOp() 同一数据源）。
        final java.util.Set<org.bukkit.OfflinePlayer> out = new java.util.LinkedHashSet<>();
        for (final com.mcchajian.rt.permission.OpsJsonSource.Entry entry
                : com.mcchajian.rt.permission.PermissionService.getOpEntries()) {
            if (entry.isOp()) {
                out.add(new McOfflinePlayer(entry.getUuid(), entry.getName()));
            }
        }
        return java.util.Collections.unmodifiableSet(out);
    }
    public  org.bukkit.GameMode getDefaultGameMode() {
        // P1-02：server.properties gamemode（MCCHAJIAN_GAMEMODE，规范小写名）。
        final org.bukkit.GameMode override = defaultGameModeOverride;
        if (override != null) {
            return override;
        }
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasGameMode()) {
            try {
                return org.bukkit.GameMode.valueOf(
                        props.gameMode().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalStateException(
                        "宿主发布的 gamemode 非法：" + props.gameMode(), ex);
            }
        }
        throw new UnsupportedOperationException(
                "not implemented: McServer.getDefaultGameMode（server.properties 未配置 gamemode："
                + "宿主未以 --server-properties 启动，或文件里没写该键；不套用 vanilla 默认 survival）");
    }
    public  void setDefaultGameMode(org.bukkit.GameMode p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("gameMode == null");
        }
        // 进程内覆盖（Bukkit setter 语义）；诚实标注：不持久化回 server.properties，
        // 也尚未应用到 C++ Join Game（play_state 的 gamemode 仍是固定值，见残余）。
        defaultGameModeOverride = p0;
    }

    /**
     * P1-02：server.properties difficulty 的真实值（Bukkit {@code Server#getDifficulty}
     * 的等价入口；运行期 {@code Server} 接口尚未收录该方法，故作为具体方法提供）。
     *
     * @return 配置的难度
     * @throws UnsupportedOperationException 未配置 difficulty（不套用 vanilla 默认 easy）
     */
    public org.bukkit.Difficulty getDifficulty() {
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasDifficulty()) {
            try {
                return org.bukkit.Difficulty.valueOf(
                        props.difficulty().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalStateException(
                        "宿主发布的 difficulty 非法：" + props.difficulty(), ex);
            }
        }
        throw new UnsupportedOperationException(
                "not implemented: McServer.getDifficulty（server.properties 未配置 difficulty："
                + "宿主未以 --server-properties 启动，或文件里没写该键）");
    }
    public  boolean forcesDefaultGameMode() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.forcesDefaultGameMode（缺默认游戏模式配置）");
    }
    public  org.bukkit.command.ConsoleCommandSender getConsoleSender() {
        // task-124：真实控制台发送者（输出到宿主 stdout；控制台=OP 固定语义，见实现类注释）。
        return com.mcchajian.rt.command.CommandRegistry.consoleSender();
    }
    public  org.bukkit.command.CommandSender createCommandSender(java.util.function.Consumer<? super net.kyori.adventure.text.Component> p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createCommandSender（缺命令发送者实现）");
    }
    public  java.io.File getWorldContainer() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getWorldContainer（缺世界目录配置）");
    }
    public  org.bukkit.OfflinePlayer[] getOfflinePlayers() {
        // L-P1-04：playerdata 存档 ∪ whitelist 的真实玩家集合（文件列表，不编造）。
        final java.util.List<java.util.UUID> ids =
                com.mcchajian.rt.playerdata.PlayerAccounts.knownPlayers();
        final org.bukkit.OfflinePlayer[] out = new org.bukkit.OfflinePlayer[ids.size()];
        for (int i = 0; i < ids.size(); ++i) {
            final java.util.UUID uuid = ids.get(i);
            out[i] = new McOfflinePlayer(
                    uuid, com.mcchajian.rt.playerdata.PlayerAccounts.resolveName(uuid));
        }
        return out;
    }
    private volatile com.mcchajian.rt.messaging.PlayPluginMessaging messenger;

    @Override
    public org.bukkit.plugin.messaging.Messenger getMessenger() {
        var current = messenger;
        if (current != null) return current;
        synchronized (this) {
            if (messenger == null) messenger = new com.mcchajian.rt.messaging.PlayPluginMessaging();
            return messenger;
        }
    }

    public void unregisterPluginMessages(org.bukkit.plugin.Plugin plugin) {
        var current = messenger;
        if (current != null) {
            current.unregisterIncomingPluginChannel(plugin);
            current.unregisterOutgoingPluginChannel(plugin);
        }
    }

    @Override
    public void sendPluginMessage(org.bukkit.plugin.Plugin plugin, String channel, byte[] message) {
        org.bukkit.plugin.messaging.StandardMessenger.validatePluginMessage(getMessenger(), plugin, channel, message);
        for (McPlayer player : com.mcchajian.rt.player.PlayerRegistry.online()) {
            com.mcchajian.rt.messaging.PlayPluginMessaging.send(player, channel, message);
        }
    }

    @Override
    public java.util.Set<String> getListeningPluginChannels() {
        java.util.Set<String> channels = new java.util.HashSet<>();
        for (McPlayer player : com.mcchajian.rt.player.PlayerRegistry.online()) {
            channels.addAll(player.getListeningPluginChannels());
        }
        return java.util.Set.copyOf(channels);
    }
    public  org.bukkit.help.HelpMap getHelpMap() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getHelpMap（缺地图系统实现）");
    }
    public  org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, org.bukkit.event.inventory.InventoryType p1) {
        return com.mcchajian.rt.inventory.VirtualInventory.create(p0, p1, null);
    }
    public  org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, org.bukkit.event.inventory.InventoryType p1, net.kyori.adventure.text.Component p2) {
        return com.mcchajian.rt.inventory.VirtualInventory.create(p0, p1, p2);
    }
    public  org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, org.bukkit.event.inventory.InventoryType p1, java.lang.String p2) {
        return com.mcchajian.rt.inventory.VirtualInventory.create(p0, p1, com.mcchajian.rt.inventory.VirtualInventory.legacy(p2));
    }
    public  org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, int p1) throws java.lang.IllegalArgumentException {
        return com.mcchajian.rt.inventory.VirtualInventory.create(p0, p1, null);
    }
    public  org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, int p1, net.kyori.adventure.text.Component p2) throws java.lang.IllegalArgumentException {
        return com.mcchajian.rt.inventory.VirtualInventory.create(p0, p1, p2);
    }
    public  org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder p0, int p1, java.lang.String p2) throws java.lang.IllegalArgumentException {
        return com.mcchajian.rt.inventory.VirtualInventory.create(p0, p1, com.mcchajian.rt.inventory.VirtualInventory.legacy(p2));
    }
    public  org.bukkit.inventory.Merchant createMerchant(net.kyori.adventure.text.Component p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createMerchant（缺交易系统实现）");
    }
    public  org.bukkit.inventory.Merchant createMerchant(java.lang.String p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createMerchant（缺交易系统实现）");
    }
    public  int getMaxChainedNeighborUpdates() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getMaxChainedNeighborUpdates（缺服务器配置）");
    }
    public  org.bukkit.inventory.Merchant createMerchant() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createMerchant（缺交易系统实现）");
    }
    public  int getSpawnLimit(org.bukkit.entity.SpawnCategory p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getSpawnLimit（缺生成上限配置）");
    }
    private final Thread primaryThread = Thread.currentThread();

    @Override
    public boolean isPrimaryThread() {
        return Thread.currentThread() == primaryThread;
    }
    /** A 类接线（task-120）：{@code setMotd} 的进程内覆盖值（null = 未覆盖，回退 env）。 */
    private volatile String motdOverride = null;

    public  net.kyori.adventure.text.Component motd() {
        // A 类接线（task-120）：MOTD 的 Adventure 视图 = Component.text(当前 MOTD)。
        return net.kyori.adventure.text.Component.text(getMotd());
    }
    public  void motd(net.kyori.adventure.text.Component p0) {
        // A 类接线（task-120）：Component → 纯文本后存 Java 侧覆盖值（同 setMotd）。
        if (p0 == null) {
            throw new IllegalArgumentException("motd component == null");
        }
        setMotd(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                .plainText().serialize(p0));
    }
    public  net.kyori.adventure.text.Component shutdownMessage() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.shutdownMessage（缺关服文案配置）");
    }
    public  java.lang.String getMotd() {
        // A 类接线（task-120）：MOTD 真源 = native/net/status.h 的 description（SLP
        // 正在用）；宿主已把它经 MCCHAJIAN_MOTD 交给 Java（default "AstriumCore"）。
        // P1-02：按 --server-properties 启动时，该 env 来自 server.properties 的 motd
        // （C++ 解析，尾随空白保留）。
        // 先返回 setMotd(Java 侧覆盖值)，否则回退 env；两者都无 -> 明确 UOE。
        final String override = motdOverride;
        if (override != null) {
            return override;
        }
        final com.mcchajian.rt.config.ServerProperties.Snapshot props =
                com.mcchajian.rt.config.ServerProperties.get();
        if (props.hasMotd()) {
            return props.motd();
        }
        throw new UnsupportedOperationException(
                "not implemented: Server.getMotd（宿主未导出 MCCHAJIAN_MOTD，且 Java 侧未 setMotd；"
                + "不编造 MOTD）");
    }
    public  void setMotd(java.lang.String p0) {
        // A 类接线（task-120）：只改 Java 侧值（诚实标注：不回写 C++ StatusConfig，
        // 因此对端 SLP ping 看到的 description 不变；回写通道属未实现的配置热更新）。
        motdOverride = p0;
    }
    public  org.bukkit.ServerLinks getServerLinks() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getServerLinks（缺服务器链接数据源）");
    }
    public  java.lang.String getShutdownMessage() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getShutdownMessage（缺关服文案配置）");
    }
    public  org.bukkit.Warning.WarningState getWarningState() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getWarningState（缺告警配置）");
    }
    public  org.bukkit.inventory.ItemFactory getItemFactory() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getItemFactory（缺物品工厂实现）");
    }
    public  org.bukkit.entity.EntityFactory getEntityFactory() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getEntityFactory（缺实体工厂实现）");
    }
    public  org.bukkit.scoreboard.ScoreboardManager getScoreboardManager() {
        // P1-08：真实计分板管理器（进程级单例；主计分板懒创建、getNewScoreboard 独立新建）。
        // 下发走 0x68/0x60/0x6C/0x4D/0x6B 真实 774 包（见 com.mcchajian.rt.scoreboard）。
        return com.mcchajian.rt.scoreboard.McScoreboardManager.instance();
    }
    public  org.bukkit.scoreboard.Criteria getScoreboardCriteria(java.lang.String p0) {
        // P1-08：真实准则解析（内置名返回同一实例；自定义名按 Criteria.create 语义创建）。
        // 准则名不进线缆包（0x68 只带 objective 名/displayName/renderType），故本地真源即可。
        return com.mcchajian.rt.scoreboard.McCriteria.byName(p0);
    }
    public  org.bukkit.util.CachedServerIcon getServerIcon() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getServerIcon（缺服务器图标实现）");
    }
    public  org.bukkit.util.CachedServerIcon loadServerIcon(java.io.File p0) throws java.lang.IllegalArgumentException, java.lang.Exception {
        throw new UnsupportedOperationException(
                "not implemented: McServer.loadServerIcon（缺服务器图标实现）");
    }
    public  org.bukkit.util.CachedServerIcon loadServerIcon(java.awt.image.BufferedImage p0) throws java.lang.IllegalArgumentException, java.lang.Exception {
        throw new UnsupportedOperationException(
                "not implemented: McServer.loadServerIcon（缺服务器图标实现）");
    }
    public  void setIdleTimeout(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.setIdleTimeout（缺服务器配置）");
    }
    public  int getIdleTimeout() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getIdleTimeout（缺服务器配置）");
    }
    public  int getPauseWhenEmptyTime() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getPauseWhenEmptyTime（缺服务器配置）");
    }
    public  void setPauseWhenEmptyTime(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.setPauseWhenEmptyTime（缺服务器配置）");
    }
    public  org.bukkit.generator.ChunkGenerator.ChunkData createChunkData(org.bukkit.World p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createChunkData（缺 Chunk 实现）");
    }
    public  org.bukkit.boss.BossBar createBossBar(java.lang.String p0, org.bukkit.boss.BarColor p1, org.bukkit.boss.BarStyle p2, org.bukkit.boss.BarFlag... p3) {
        // P1-08：真实 BossBar（Java 侧状态 + 0x09 boss_event 真实下发，见 com.mcchajian.rt.boss）。
        // 语义对齐 CraftBossBar：progress 默认 1.0、visible=false、addPlayer 仅在 visible 时下发。
        return com.mcchajian.rt.boss.BossRegistry.instance().create(p0, p1, p2, p3);
    }
    public  org.bukkit.boss.KeyedBossBar createBossBar(org.bukkit.NamespacedKey p0, java.lang.String p1, org.bukkit.boss.BarColor p2, org.bukkit.boss.BarStyle p3, org.bukkit.boss.BarFlag... p4) {
        // P1-08：注册表语义对齐 vanilla CustomBossEvents：同 key 重复创建 = 明确拒绝（不覆盖）。
        return com.mcchajian.rt.boss.BossRegistry.instance().createKeyed(p0, p1, p2, p3, p4);
    }
    public  java.util.Iterator<org.bukkit.boss.KeyedBossBar> getBossBars() {
        return com.mcchajian.rt.boss.BossRegistry.instance().bossBars();
    }
    public  org.bukkit.boss.KeyedBossBar getBossBar(org.bukkit.NamespacedKey p0) {
        return com.mcchajian.rt.boss.BossRegistry.instance().bossBar(p0);
    }
    public  boolean removeBossBar(org.bukkit.NamespacedKey p0) {
        // 删到 = true；删除时向当前玩家发 REMOVE（见 McBossBar#release）。
        return com.mcchajian.rt.boss.BossRegistry.instance().removeBossBar(p0);
    }
    public org.bukkit.entity.Entity getEntity(java.util.UUID id) {
        if (id == null) return null;
        McWorld.requireEntityThread();
        for (org.bukkit.World world : getWorlds()) {
            var entity = world.getEntity(id);
            if (entity != null) return entity;
        }
        return null;
    }
    public  double[] getTPS() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getTPS（缺 TPS 计量数据源）");
    }
    public  long[] getTickTimes() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getTickTimes（缺 tick 耗时数据源）");
    }
    public  double getAverageTickTime() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getAverageTickTime（缺 tick 耗时数据源）");
    }
    public  org.bukkit.command.CommandMap getCommandMap() {
        // task-124：真实命令表（SimpleCommandMap，进程唯一）。
        return com.mcchajian.rt.command.CommandRegistry.commandMap();
    }
    public org.bukkit.advancement.Advancement getAdvancement(org.bukkit.NamespacedKey key) {
        return com.mcchajian.rt.advancement.AdvancementService.getAdvancement(key);
    }
    public java.util.Iterator<org.bukkit.advancement.Advancement> advancementIterator() {
        return com.mcchajian.rt.advancement.AdvancementService.advancementIterator();
    }
    public  org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material p0) {
        return RegistryBlockData.create(p0, null);
    }
    public  org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material p0, java.util.function.Consumer<? super org.bukkit.block.data.BlockData> p1) {
        org.bukkit.block.data.BlockData data = createBlockData(p0);
        if (p1 != null) p1.accept(data);
        return data;
    }
    public  org.bukkit.block.data.BlockData createBlockData(java.lang.String p0) throws java.lang.IllegalArgumentException {
        return RegistryBlockData.create(null, p0);
    }
    public  org.bukkit.block.data.BlockData createBlockData(org.bukkit.Material p0, java.lang.String p1) throws java.lang.IllegalArgumentException {
        return RegistryBlockData.create(p0, p1);
    }
    public  <T extends org.bukkit.Keyed> org.bukkit.Tag<T> getTag(java.lang.String p0, org.bukkit.NamespacedKey p1, java.lang.Class<T> p2) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getTag（缺标签数据）");
    }
    public  <T extends org.bukkit.Keyed> java.lang.Iterable<org.bukkit.Tag<T>> getTags(java.lang.String p0, java.lang.Class<T> p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getTags（缺标签数据）");
    }
    public  org.bukkit.loot.LootTable getLootTable(org.bukkit.NamespacedKey p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getLootTable（缺战利品表数据）");
    }
    public  java.util.List<org.bukkit.entity.Entity> selectEntities(org.bukkit.command.CommandSender p0, java.lang.String p1) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: McServer.selectEntities（缺命令发送者实现）");
    }
    public  org.bukkit.structure.StructureManager getStructureManager() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getStructureManager（缺结构系统实现）");
    }
    public  <T extends org.bukkit.Keyed> org.bukkit.Registry<T> getRegistry(java.lang.Class<T> p0) {
        return McRegistries.INSTANCE.getRegistry(p0);
    }
    public  org.bukkit.UnsafeValues getUnsafe() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getUnsafe（缺 UnsafeValues 实现）");
    }
    public  org.bukkit.Server.Spigot spigot() {
        // P1-02：真实 spigot/bukkit/paper 配置入口（文件懒加载、同实例缓存、缺失=空配置
        // + 一次性日志；见 com.mcchajian.rt.config.ServerSpigot）。
        return com.mcchajian.rt.config.ServerSpigot.get();
    }
    public  void restart() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.restart（缺服务端重启实现）");
    }
    public  void reloadPermissions() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.reloadPermissions（缺权限系统实现）");
    }
    public  boolean reloadCommandAliases() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.reloadCommandAliases（缺命令系统实现）");
    }
    public  boolean suggestPlayerNamesWhenNullTabCompletions() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.suggestPlayerNamesWhenNullTabCompletions（缺补全系统实现）");
    }
    public  java.lang.String getPermissionMessage() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getPermissionMessage（缺权限系统实现）");
    }
    public  net.kyori.adventure.text.Component permissionMessage() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.permissionMessage（缺权限提示配置）");
    }
    public  com.destroystokyo.paper.profile.PlayerProfile createProfile(java.util.UUID p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createProfile（缺玩家档案数据源）");
    }
    public  com.destroystokyo.paper.profile.PlayerProfile createProfile(java.lang.String p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createProfile（缺玩家档案数据源）");
    }
    public  com.destroystokyo.paper.profile.PlayerProfile createProfile(java.util.UUID p0, java.lang.String p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createProfile（缺玩家档案数据源）");
    }
    public  com.destroystokyo.paper.profile.PlayerProfile createProfileExact(java.util.UUID p0, java.lang.String p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.createProfileExact（缺玩家档案数据源）");
    }
    public  int getCurrentTick() {
        // A 类接线（task-120）：转发 NativeBridge.readTicks()（JNI 下行 header.tick_index）。
        // 语义：宿主在每 tick 顶部 begin_tick(i) 推进 tick_index，故插件在 onTick(tick)
        // 内读到的是同一个 0 起 tick 号（与 McPlugin.onTick 参数同源，递增）。
        // 注：JNI 调用每 tick 至多一次，不在热路径批量调用；0 JNI 快路径可用
        // NativeBridge.unsafeTicks()（同值），此处按冻结契约走 readTicks。
        return (int) com.mcchajian.rt.NativeBridge.readTicks();
    }
    public  boolean isStopping() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isStopping（缺服务端状态数据源）");
    }
    public  com.destroystokyo.paper.entity.ai.MobGoals getMobGoals() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getMobGoals（缺怪物 AI 系统实现）");
    }
    public  io.papermc.paper.datapack.DatapackManager getDatapackManager() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getDatapackManager（缺数据包系统实现）");
    }
    public  org.bukkit.potion.PotionBrewer getPotionBrewer() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getPotionBrewer（缺药水酿造系统实现）");
    }
    public  io.papermc.paper.threadedregions.scheduler.RegionScheduler getRegionScheduler() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getRegionScheduler（缺调度器实现）");
    }
    public  io.papermc.paper.threadedregions.scheduler.AsyncScheduler getAsyncScheduler() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getAsyncScheduler（缺调度器实现）");
    }
    public  io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler getGlobalRegionScheduler() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.getGlobalRegionScheduler（缺调度器实现）");
    }
    public  boolean isOwnedByCurrentRegion(org.bukkit.World p0, io.papermc.paper.math.Position p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isOwnedByCurrentRegion（缺 region 线程归属数据源）");
    }
    public  boolean isOwnedByCurrentRegion(org.bukkit.World p0, io.papermc.paper.math.Position p1, int p2) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isOwnedByCurrentRegion（缺 region 线程归属数据源）");
    }
    public  boolean isOwnedByCurrentRegion(org.bukkit.Location p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isOwnedByCurrentRegion（缺 region 线程归属数据源）");
    }
    public  boolean isOwnedByCurrentRegion(org.bukkit.Location p0, int p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isOwnedByCurrentRegion（缺 region 线程归属数据源）");
    }
    public  boolean isOwnedByCurrentRegion(org.bukkit.World p0, int p1, int p2) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isOwnedByCurrentRegion（缺 region 线程归属数据源）");
    }
    public  boolean isOwnedByCurrentRegion(org.bukkit.World p0, int p1, int p2, int p3) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isOwnedByCurrentRegion（缺 region 线程归属数据源）");
    }
    public  boolean isOwnedByCurrentRegion(org.bukkit.World p0, int p1, int p2, int p3, int p4) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isOwnedByCurrentRegion（缺 region 线程归属数据源）");
    }
    public  boolean isOwnedByCurrentRegion(org.bukkit.entity.Entity p0) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isOwnedByCurrentRegion（缺 region 线程归属数据源）");
    }
    public  boolean isGlobalTickThread() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isGlobalTickThread（缺 tick 线程标识数据源）");
    }
    public  boolean isPaused() {
        throw new UnsupportedOperationException(
                "not implemented: McServer.isPaused（缺服务端暂停状态实现）");
    }
    public  void allowPausing(org.bukkit.plugin.Plugin p0, boolean p1) {
        throw new UnsupportedOperationException(
                "not implemented: McServer.allowPausing（缺服务端暂停状态实现）");
    }

    // ------------------------------------------------------------------
    // A 类接线（task-120）：env 读取小工具
    // ------------------------------------------------------------------

    /**
     * 读宿主在 JVM 创建前导出的环境变量（{@code native/src/host/main.cpp}）。
     *
     * <p>缺失/空白 -> 明确 {@link UnsupportedOperationException}（可判定降级），
     * 绝不编造值。宿主侧 env 导出是 A 类接线（版本/MOTD/端口）的数据通路。
     */
    /** 解析宿主/系统属性发布的十进制整数；非法值明确抛错（不猜默认值）。 */
    private static int parseConfiguredInt(final String raw, final String source, final int min,
                                          final int max) {
        final int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new UnsupportedOperationException(
                    "not implemented: " + source + " 非法（" + raw + "）：宿主导出的配置不是整数", ex);
        }
        if (value < min || value > max) {
            throw new UnsupportedOperationException(
                    "not implemented: " + source + " 超出范围 " + min + ".." + max + "（" + raw + "）");
        }
        return value;
    }

    private static String requireEnv(final String var, final String api) {
        final String raw = System.getenv(var);
        if (raw == null || raw.trim().isEmpty()) {
            throw new UnsupportedOperationException(
                    "not implemented: " + api + "（宿主未导出 " + var
                    + "：缺该 API 的运行期数据源，不编造值）");
        }
        return raw;
    }

}
