package org.bukkit;

/**
 * L-P1-04：手写真实 {@code OfflinePlayer} 接口（替换 codegen 生成壳）。
 *
 * <p>签名与真实 paper-api 1.21.11 完全一致（二进制兼容）。真实实现类是
 * {@code com.mcchajian.rt.bukkit.McOfflinePlayer}，数据源全部来自磁盘真实数据：
 * <ul>
 *   <li>{@code usercache.json} → 名字/UUID 反查；</li>
 *   <li>{@code world/playerdata/<uuid>.dat} → 首末登录时间、床重生点、位置、血量；</li>
 *   <li>{@code whitelist.json} → 白名单；</li>
 *   <li>{@code banned-players.json} / {@code banned-ips.json} → 封禁；</li>
 *   <li>{@code world/stats/<uuid>.json} → 统计/成就（vanilla 格式）。</li>
 * </ul>
 * 没有数据的方法明确抛 {@link UnsupportedOperationException}（绝不返回编造值）。
 *
 * <p>接口层能给出的真实默认实现直接写在接口里：
 * {@link #isConnected()}（无独立连接概念时等价于 {@link #isOnline()}）、
 * {@link #getRespawnLocation()}（等价于 {@code getRespawnLocation(true)}）。
 *
 * <p>本接口登记在 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public interface OfflinePlayer extends org.bukkit.permissions.ServerOperator,
        org.bukkit.entity.AnimalTamer,
        org.bukkit.configuration.serialization.ConfigurationSerializable,
        io.papermc.paper.persistence.PersistentDataViewHolder,
        net.kyori.adventure.text.object.PlayerHeadObjectContents.SkinSource {

    /** 是否在线（真实实现：服务端在线玩家表里是否有同 UUID 玩家）。 */
    boolean isOnline();

    /** 是否连接中；无独立连接概念时与 {@link #isOnline()} 等价（接口级真实默认）。 */
    default boolean isConnected() {
        return isOnline();
    }

    /** 玩家名（优先 usercache / 存档 lastKnownName；都未知时返回离线 UUID 派生名）。 */
    String getName();

    java.util.UUID getUniqueId();

    com.destroystokyo.paper.profile.PlayerProfile getPlayerProfile();

    /** 是否在封禁列表中（已过期 = false）。 */
    boolean isBanned();

    default BanEntry banPlayer(String reason) {
        throw new UnsupportedOperationException(
                "not implemented: OfflinePlayer#banPlayer(String)（Paper profile 封禁需要 "
                        + "PlayerProfile 构造；本运行时无 profile 数据源，请用 Server#getBanList）");
    }

    default BanEntry banPlayer(String reason, String source) {
        throw new UnsupportedOperationException(
                "not implemented: OfflinePlayer#banPlayer(String, String)（见 banPlayer(String)）");
    }

    default BanEntry banPlayer(String reason, java.util.Date expires) {
        throw new UnsupportedOperationException(
                "not implemented: OfflinePlayer#banPlayer(String, Date)（见 banPlayer(String)）");
    }

    default BanEntry banPlayer(String reason, java.util.Date expires, String source) {
        throw new UnsupportedOperationException(
                "not implemented: OfflinePlayer#banPlayer(String, Date, String)（见 banPlayer(String)）");
    }

    default BanEntry banPlayer(String reason, java.util.Date expires, String source,
                               boolean kickIfOnline) {
        throw new UnsupportedOperationException(
                "not implemented: OfflinePlayer#banPlayer(String, Date, String, boolean)（见 banPlayer(String)）");
    }

    <E extends BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.util.Date expires, String source);

    <E extends BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.time.Instant expires, String source);

    <E extends BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.time.Duration duration, String source);

    /** 是否在白名单中。 */
    boolean isWhitelisted();

    /** 加入/移出白名单（立即写回 whitelist.json）。 */
    void setWhitelisted(boolean value);

    /** 在线玩家句柄；离线返回 {@code null}。 */
    org.bukkit.entity.Player getPlayer();

    /** 首次进服时间（UTC epoch ms）；从未进服返回 0。 */
    long getFirstPlayed();

    /** 最近一次退服时间（UTC epoch ms）；从未进服返回 0。 */
    long getLastPlayed();

    /** 是否进服过（有 playerdata 存档）。 */
    boolean hasPlayedBefore();

    /** 床重生点；没有床返回 {@code null}。 */
    default Location getBedSpawnLocation() {
        return getRespawnLocation(true);
    }

    /** Paper：最近登录时间（UTC epoch ms；无记录 0）。 */
    long getLastLogin();

    /** Paper：最近在线时间（UTC epoch ms；无记录 0）。 */
    long getLastSeen();

    /** Paper：重生点（{@code true} = 只取床重生点）。 */
    default Location getRespawnLocation() {
        return getRespawnLocation(true);
    }

    Location getRespawnLocation(boolean bedSpawn);

    void incrementStatistic(Statistic statistic) throws IllegalArgumentException;

    void decrementStatistic(Statistic statistic) throws IllegalArgumentException;

    void incrementStatistic(Statistic statistic, int amount) throws IllegalArgumentException;

    void decrementStatistic(Statistic statistic, int amount) throws IllegalArgumentException;

    void setStatistic(Statistic statistic, int newValue) throws IllegalArgumentException;

    int getStatistic(Statistic statistic) throws IllegalArgumentException;

    void incrementStatistic(Statistic statistic, Material material)
            throws IllegalArgumentException;

    void decrementStatistic(Statistic statistic, Material material)
            throws IllegalArgumentException;

    int getStatistic(Statistic statistic, Material material) throws IllegalArgumentException;

    void incrementStatistic(Statistic statistic, Material material, int amount)
            throws IllegalArgumentException;

    void decrementStatistic(Statistic statistic, Material material, int amount)
            throws IllegalArgumentException;

    void setStatistic(Statistic statistic, Material material, int newValue)
            throws IllegalArgumentException;

    void incrementStatistic(Statistic statistic, org.bukkit.entity.EntityType entityType)
            throws IllegalArgumentException;

    void decrementStatistic(Statistic statistic, org.bukkit.entity.EntityType entityType)
            throws IllegalArgumentException;

    int getStatistic(Statistic statistic, org.bukkit.entity.EntityType entityType)
            throws IllegalArgumentException;

    void incrementStatistic(Statistic statistic, org.bukkit.entity.EntityType entityType,
                            int amount) throws IllegalArgumentException;

    void decrementStatistic(Statistic statistic, org.bukkit.entity.EntityType entityType,
                            int amount);

    void setStatistic(Statistic statistic, org.bukkit.entity.EntityType entityType,
                      int newValue);

    /** 最近死亡地点；没有记录返回 {@code null}。 */
    Location getLastDeathLocation();

    /** 在线坐标；离线返回 {@code null}。 */
    Location getLocation();

    io.papermc.paper.persistence.PersistentDataContainerView getPersistentDataContainer();

    default void applySkinToPlayerHeadContents(
            net.kyori.adventure.text.object.PlayerHeadObjectContents.Builder builder) {
        throw new UnsupportedOperationException(
                "not implemented: OfflinePlayer#applySkinToPlayerHeadContents（缺玩家皮肤属性"
                        + "数据源：本运行时无 profile property 存储）");
    }
}
