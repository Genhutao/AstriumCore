package com.mcchajian.rt.bukkit;

import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

import com.mcchajian.rt.playerdata.PlayerAccounts;
import com.mcchajian.rt.playerdata.PlayerBans;
import com.mcchajian.rt.playerdata.PlayerStatistics;

/**
 * L-P1-04：{@link org.bukkit.OfflinePlayer} 的<b>真实实现</b>。
 *
 * <p>数据源（全部磁盘真实数据，native 唯一解析实现）：
 * <ul>
 *   <li>{@code usercache.json} ↔ 名字/UUID；</li>
 *   <li>{@code world/playerdata/<uuid>.dat} → 首末登录、床重生点、位置、血量、名字；</li>
 *   <li>{@code whitelist.json} / {@code banned-players.json} → 白名单/封禁；</li>
 *   <li>{@code world/stats/<uuid>.json} → 统计/成就。</li>
 * </ul>
 *
 * <p>返回策略遵守铁律：有数据返回真实值；没有数据返回 Bukkit 契约的"无"值
 * （0 / false / null，例如从未进服 getFirstPlayed()=0、没有床 getBedSpawnLocation()=null），
 * 不能真实实现的方法明确抛 {@link UnsupportedOperationException}（不返回编造值）。
 */
public final class McOfflinePlayer implements org.bukkit.OfflinePlayer {

    private final UUID uuid;
    private volatile String cachedName;

    public McOfflinePlayer(final UUID uuid, final String knownName) {
        if (uuid == null) {
            throw new IllegalArgumentException("uuid 不能为 null");
        }
        this.uuid = uuid;
        this.cachedName = knownName;
    }

    // ------------------------------------------------------------------ 身份
    @Override
    public UUID getUniqueId() {
        return uuid;
    }

    @Override
    public String getName() {
        final String cached = cachedName;
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        final org.bukkit.entity.Player online = onlinePlayer();
        if (online != null && online.getName() != null) {
            cachedName = online.getName();
            return cachedName;
        }
        final String resolved = PlayerAccounts.resolveName(uuid);
        if (resolved != null) {
            cachedName = resolved;
            return resolved;
        }
        return null;
    }

    @Override
    public boolean isOnline() {
        return onlinePlayer() != null;
    }

    @Override
    public org.bukkit.entity.Player getPlayer() {
        return onlinePlayer();
    }

    private org.bukkit.entity.Player onlinePlayer() {
        final org.bukkit.Server server = org.bukkit.Bukkit.getServer();
        if (server == null) {
            return null;
        }
        try {
            final org.bukkit.entity.Player player = server.getPlayer(uuid);
            return player != null && player.isOnline() ? player : null;
        } catch (final UnsupportedOperationException notWired) {
            return null;  // 无在线玩家表（独立模式）：没有在线玩家是真实答案
        }
    }

    // ------------------------------------------------------------------ 封禁 / 白名单
    @Override
    public boolean isBanned() {
        return PlayerBans.isPlayerBanned(uuid, getName());
    }

    @Override
    public boolean isWhitelisted() {
        return PlayerBans.isWhitelisted(uuid, getName());
    }

    @Override
    public void setWhitelisted(final boolean value) {
        PlayerBans.setWhitelisted(uuid, getName(), value);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            final String reason, final Date expires, final String source) {
        final com.mcchajian.rt.playerdata.McBanEntry entry = PlayerBans.addPlayerBan(
                uuid, getName(), reason, source, expires == null ? 0L : expires.getTime());
        return (E) entry;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            final String reason, final java.time.Instant expires, final String source) {
        return (E) ban(reason, expires == null ? null : Date.from(expires), source);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            final String reason, final java.time.Duration duration, final String source) {
        return (E) ban(reason,
                       duration == null ? null
                                        : new Date(System.currentTimeMillis()
                                                   + duration.toMillis()),
                       source);
    }

    // ------------------------------------------------------------------ 时间 / 存档
    @Override
    public long getFirstPlayed() {
        return PlayerAccounts.profile(uuid).getFirstPlayed();
    }

    @Override
    public long getLastPlayed() {
        return PlayerAccounts.profile(uuid).getLastPlayed();
    }

    @Override
    public boolean hasPlayedBefore() {
        return PlayerAccounts.hasPlayedBefore(uuid);
    }

    @Override
    public long getLastLogin() {
        return PlayerAccounts.profile(uuid).getLastLogin();
    }

    @Override
    public long getLastSeen() {
        return PlayerAccounts.profile(uuid).getLastSeen();
    }

    @Override
    public org.bukkit.Location getRespawnLocation(final boolean bedSpawn) {
        final PlayerAccounts.Profile profile = PlayerAccounts.profile(uuid);
        if (!profile.hasSpawn()) {
            return null;
        }
        final org.bukkit.World world = resolveWorld(profile.getSpawnWorld());
        return new org.bukkit.Location(world, profile.getSpawnX() + 0.5,
                                       profile.getSpawnY() + 0.5,
                                       profile.getSpawnZ() + 0.5);
    }

    private static org.bukkit.World resolveWorld(final String worldName) {
        if (worldName == null || worldName.isEmpty()) {
            return null;
        }
        final org.bukkit.Server server = org.bukkit.Bukkit.getServer();
        if (server == null) {
            return null;
        }
        // 存档里是世界标识符（如 minecraft:overworld）：先按原样、再去命名空间查
        try {
            org.bukkit.World world = server.getWorld(worldName);
            if (world != null) {
                return world;
            }
            final int colon = worldName.indexOf(':');
            final String key = colon >= 0 ? worldName.substring(colon + 1) : worldName;
            world = server.getWorld(key);
            if (world != null) {
                return world;
            }
            // 默认主世界：Bukkit 约定世界名 = level-name（MCCHAJIAN_LEVEL_NAME）
            return server.getWorld(com.mcchajian.rt.playerdata.NativePlayerData.levelName());
        } catch (final UnsupportedOperationException notWired) {
            return null;
        }
    }

    @Override
    public org.bukkit.Location getLastDeathLocation() {
        // 存档里没有死亡地点字段（vanilla 1.21 的 LastDeathLocation 未写入 playerdata）：
        // null 是 Bukkit 契约的"没有记录"，不是编造。
        return null;
    }

    @Override
    public org.bukkit.Location getLocation() {
        final org.bukkit.entity.Player online = onlinePlayer();
        return online == null ? null : online.getLocation();
    }

    // ------------------------------------------------------------------ 统计
    @Override
    public void incrementStatistic(final org.bukkit.Statistic statistic) {
        PlayerStatistics.increment(uuid, statistic, 1);
    }

    @Override
    public void decrementStatistic(final org.bukkit.Statistic statistic) {
        PlayerStatistics.decrement(uuid, statistic, 1);
    }

    @Override
    public void incrementStatistic(final org.bukkit.Statistic statistic, final int amount) {
        PlayerStatistics.increment(uuid, statistic, amount);
    }

    @Override
    public void decrementStatistic(final org.bukkit.Statistic statistic, final int amount) {
        PlayerStatistics.decrement(uuid, statistic, amount);
    }

    @Override
    public void setStatistic(final org.bukkit.Statistic statistic, final int newValue) {
        PlayerStatistics.set(uuid, statistic, newValue);
    }

    @Override
    public int getStatistic(final org.bukkit.Statistic statistic) {
        return PlayerStatistics.get(uuid, statistic);
    }

    @Override
    public void incrementStatistic(final org.bukkit.Statistic statistic,
                                   final org.bukkit.Material material) {
        PlayerStatistics.increment(uuid, statistic, material, 1);
    }

    @Override
    public void decrementStatistic(final org.bukkit.Statistic statistic,
                                   final org.bukkit.Material material) {
        PlayerStatistics.decrement(uuid, statistic, material, 1);
    }

    @Override
    public int getStatistic(final org.bukkit.Statistic statistic,
                            final org.bukkit.Material material) {
        return PlayerStatistics.get(uuid, statistic, material);
    }

    @Override
    public void incrementStatistic(final org.bukkit.Statistic statistic,
                                   final org.bukkit.Material material, final int amount) {
        PlayerStatistics.increment(uuid, statistic, material, amount);
    }

    @Override
    public void decrementStatistic(final org.bukkit.Statistic statistic,
                                   final org.bukkit.Material material, final int amount) {
        PlayerStatistics.decrement(uuid, statistic, material, amount);
    }

    @Override
    public void setStatistic(final org.bukkit.Statistic statistic,
                             final org.bukkit.Material material, final int newValue) {
        PlayerStatistics.set(uuid, statistic, material, newValue);
    }

    @Override
    public void incrementStatistic(final org.bukkit.Statistic statistic,
                                   final org.bukkit.entity.EntityType entityType) {
        PlayerStatistics.increment(uuid, statistic, entityType, 1);
    }

    @Override
    public void decrementStatistic(final org.bukkit.Statistic statistic,
                                   final org.bukkit.entity.EntityType entityType) {
        PlayerStatistics.decrement(uuid, statistic, entityType, 1);
    }

    @Override
    public int getStatistic(final org.bukkit.Statistic statistic,
                            final org.bukkit.entity.EntityType entityType) {
        return PlayerStatistics.get(uuid, statistic, entityType);
    }

    @Override
    public void incrementStatistic(final org.bukkit.Statistic statistic,
                                   final org.bukkit.entity.EntityType entityType,
                                   final int amount) {
        PlayerStatistics.increment(uuid, statistic, entityType, amount);
    }

    @Override
    public void decrementStatistic(final org.bukkit.Statistic statistic,
                                   final org.bukkit.entity.EntityType entityType,
                                   final int amount) {
        PlayerStatistics.decrement(uuid, statistic, entityType, amount);
    }

    @Override
    public void setStatistic(final org.bukkit.Statistic statistic,
                             final org.bukkit.entity.EntityType entityType,
                             final int newValue) {
        PlayerStatistics.set(uuid, statistic, entityType, newValue);
    }

    // ------------------------------------------------------------------ OP / 配置序列化
    @Override
    public boolean isOp() {
        return com.mcchajian.rt.permission.PermissionService.isOp(getName(), uuid);
    }

    @Override
    public void setOp(final boolean value) {
        com.mcchajian.rt.permission.PermissionService.setOp(getName(), uuid, value);
    }

    @Override
    public Map<String, Object> serialize() {
        final java.util.LinkedHashMap<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("UUID", uuid);
        final String name = getName();
        if (name != null) {
            map.put("name", name);
        }
        return map;
    }

    // ------------------------------------------------------------------ 未实现（明确报）
    @Override
    public com.destroystokyo.paper.profile.PlayerProfile getPlayerProfile() {
        throw new UnsupportedOperationException(
                "not implemented: OfflinePlayer#getPlayerProfile（缺玩家 profile 子系统："
                        + "本运行时无皮肤/属性存储；请用 getName()/getUniqueId()）");
    }

    @Override
    public io.papermc.paper.persistence.PersistentDataContainerView getPersistentDataContainer() {
        var player = onlinePlayer();
        if (player != null) return new com.mcchajian.rt.inventory.PdcView(player::getPersistentDataContainer);
        return PlayerAccounts.savedData(uuid);
    }

    @Override
    public boolean equals(final Object other) {
        if (this == other) {
            return true;
        }
        return other instanceof org.bukkit.OfflinePlayer
                && uuid.equals(((org.bukkit.OfflinePlayer) other).getUniqueId());
    }

    @Override
    public int hashCode() {
        return uuid.hashCode();
    }

    @Override
    public String toString() {
        final String name = getName();
        return "McOfflinePlayer{uuid=" + uuid
                + (name == null ? "" : ", name=" + name)
                + ", online=" + isOnline() + "}";
    }

    /** 时区辅助（诊断：把 UTC 毫秒格式化为本地时间）。 */
    static String formatLocal(final long epochMs) {
        final java.text.SimpleDateFormat format =
                new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        format.setTimeZone(TimeZone.getDefault());
        return format.format(new Date(epochMs));
    }
}
