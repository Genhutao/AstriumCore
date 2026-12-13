package com.mcchajian.rt.playerdata;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * L-P1-04：{@link org.bukkit.BanList} 的真实实现。
 *
 * <p>数据源 = native 封禁快照（{@code banned-players.json} / {@code banned-ips.json}）；
 * {@code addBan/pardon} 立即原子落盘，登录路径（C++ acceptor）与这里共享同一快照，
 * 因此"ban 后立即生效、重启仍在"。
 *
 * <p>{@link Type#NAME} 与 {@link Type#PROFILE} 都映射到玩家封禁（vanilla
 * banned-players.json 同时带 uuid+name，两者本是同一张表）；{@link Type#IP} 映射到
 * banned-ips.json。
 */
public final class McBanList implements org.bukkit.BanList<Object> {

    private final org.bukkit.BanList.Type type;

    public McBanList(final org.bukkit.BanList.Type type) {
        if (type == null) {
            throw new IllegalArgumentException("BanList.Type 不能为 null");
        }
        this.type = type;
    }

    public org.bukkit.BanList.Type getType() {
        return type;
    }

    private boolean ipMode() {
        return type == org.bukkit.BanList.Type.IP;
    }

    private java.util.List<PlayerBans.Record> records() {
        return ipMode() ? PlayerBans.listIpBans() : PlayerBans.listPlayerBans();
    }

    // ------------------------------------------------------------------ 查询
    @Override
    @SuppressWarnings("unchecked")
    public <E extends org.bukkit.BanEntry<? super Object>> E getBanEntry(
            final String target) {
        if (target == null || target.isEmpty()) {
            return null;
        }
        final String wanted = target.trim();
        for (final PlayerBans.Record record : records()) {
            if (matches(record, wanted)) {
                return (E) new McBanEntry(record);
            }
        }
        return null;
    }

    @Override
    public org.bukkit.BanEntry<Object> getBanEntry(final Object target) {
        if (target == null) {
            return null;
        }
        if (target instanceof java.util.UUID) {
            return getBanEntry(((java.util.UUID) target).toString());
        }
        if (target instanceof com.destroystokyo.paper.profile.PlayerProfile) {
            final UUID uuid = ((com.destroystokyo.paper.profile.PlayerProfile) target)
                                      .getUniqueId();
            if (uuid != null) {
                return getBanEntry(uuid.toString());
            }
        }
        if (target instanceof org.bukkit.profile.PlayerProfile) {
            final UUID uuid =
                    ((org.bukkit.profile.PlayerProfile) target).getUniqueId();
            if (uuid != null) {
                return getBanEntry(uuid.toString());
            }
        }
        return getBanEntry(String.valueOf(target));
    }

    private static boolean matches(final PlayerBans.Record record, final String wanted) {
        if (record.isIpBan()) {
            return record.getTarget().equalsIgnoreCase(wanted);
        }
        if (record.getTarget().equalsIgnoreCase(wanted)) {
            return true;
        }
        return !record.getName().isEmpty()
                && record.getName().equalsIgnoreCase(wanted);
    }

    // ------------------------------------------------------------------ 添加
    @Override
    @SuppressWarnings("unchecked")
    public <E extends org.bukkit.BanEntry<? super Object>> E addBan(final String target,
                                                                   final String reason,
                                                                   final Date expires,
                                                                   final String source) {
        final McBanEntry entry = addBanInternal(target, reason, expires, source);
        return (E) entry;
    }

    private McBanEntry addBanInternal(final String target, final String reason,
                                      final Date expires, final String source) {
        if (target == null || target.trim().isEmpty()) {
            throw new IllegalArgumentException("封禁目标不能为空");
        }
        final String trimmed = target.trim();
        final long expiresMs = expires == null ? 0L : expires.getTime();
        if (ipMode()) {
            return PlayerBans.addIpBan(trimmed, reason, source, expiresMs);
        }
        final String name;
        final UUID uuid;
        final UUID parsed = PlayerBans.parseUuid(trimmed);
        if (parsed != null) {
            uuid = parsed;
            final String known = PlayerAccounts.resolveName(parsed);
            name = known == null ? trimmed : known;
        } else {
            // 名字 → 先查 usercache；查不到按离线模式派生（与 vanilla 离线登录一致）
            UUID cached = PlayerAccounts.resolveUuid(trimmed);
            if (cached == null) {
                cached = PlayerBans.offlineUuid(trimmed);
            }
            uuid = cached;
            name = trimmed;
        }
        return PlayerBans.addPlayerBan(uuid, name, reason, source, expiresMs);
    }

    @Override
    public org.bukkit.BanEntry<Object> addBan(final Object target, final String reason,
                                              final Date expires, final String source) {
        return addBanInternal(targetText(target), reason, expires, source);
    }

    @Override
    public org.bukkit.BanEntry<Object> addBan(final Object target, final String reason,
                                              final Instant expires, final String source) {
        return addBanInternal(targetText(target), reason,
                              expires == null ? null : Date.from(expires), source);
    }

    @Override
    public org.bukkit.BanEntry<Object> addBan(final Object target, final String reason,
                                              final Duration duration, final String source) {
        final Date expires = duration == null ? null
                                              : new Date(System.currentTimeMillis()
                                                         + duration.toMillis());
        return addBanInternal(targetText(target), reason, expires, source);
    }

    private static String targetText(final Object target) {
        if (target == null) {
            throw new IllegalArgumentException("封禁目标不能为空");
        }
        if (target instanceof UUID) {
            return target.toString();
        }
        if (target instanceof com.destroystokyo.paper.profile.PlayerProfile) {
            final UUID uuid = ((com.destroystokyo.paper.profile.PlayerProfile) target)
                                      .getUniqueId();
            if (uuid != null) {
                return uuid.toString();
            }
        }
        if (target instanceof org.bukkit.profile.PlayerProfile) {
            final UUID uuid =
                    ((org.bukkit.profile.PlayerProfile) target).getUniqueId();
            if (uuid != null) {
                return uuid.toString();
            }
        }
        return String.valueOf(target);
    }

    // ------------------------------------------------------------------ 列表
    @Override
    public Set<org.bukkit.BanEntry> getBanEntries() {
        final Set<org.bukkit.BanEntry> out = new LinkedHashSet<>();
        for (final PlayerBans.Record record : records()) {
            out.add(new McBanEntry(record));
        }
        return Collections.unmodifiableSet(out);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <E extends org.bukkit.BanEntry<? super Object>> Set<E> getEntries() {
        final Set<E> out = new LinkedHashSet<>();
        for (final PlayerBans.Record record : records()) {
            out.add((E) new McBanEntry(record));
        }
        return Collections.unmodifiableSet(out);
    }

    // ------------------------------------------------------------------ 判定 / 解除
    @Override
    public boolean isBanned(final Object target) {
        return getBanEntry(target) != null;
    }

    @Override
    public boolean isBanned(final String target) {
        return getBanEntry(target) != null;
    }

    @Override
    public void pardon(final Object target) {
        final String text = targetText(target);
        if (ipMode()) {
            PlayerBans.removeIpBan(text);
            return;
        }
        final UUID parsed = PlayerBans.parseUuid(text);
        if (parsed != null) {
            PlayerBans.removePlayerBan(parsed);
        } else {
            // 名字 pardoning：先试 usercache，再试离线派生（与 add 对称）
            UUID cached = PlayerAccounts.resolveUuid(text);
            if (cached == null) {
                cached = PlayerBans.offlineUuid(text);
            }
            PlayerBans.removePlayerBan(cached);
        }
    }

    @Override
    public void pardon(final String target) {
        pardon((Object) target);
    }

    /**
     * 直接按 UUID 解除（内部/诊断用；不经过名字派生）。
     */
    public boolean pardonUuid(final UUID uuid) {
        if (ipMode() || uuid == null) {
            return false;
        }
        return PlayerBans.removePlayerBan(uuid);
    }

    /** 当前列表类型名（诊断）。 */
    public String describe() {
        return "McBanList{" + type.name().toLowerCase(Locale.ROOT) + ", entries="
                + records().size() + "}";
    }
}
