package com.mcchajian.rt.playerdata;

import java.util.Date;

/**
 * L-P1-04：{@link org.bukkit.BanEntry} 的真实实现（数据源 = native 封禁快照）。
 *
 * <p>一条记录对应 {@code banned-players.json}（{@code ipBan=false}）或
 * {@code banned-ips.json}（{@code ipBan=true}）里的一项：
 * {@link #save()} 走 native "带 created 的 add"（先内存后文件，写盘失败抛异常不假装成功），
 * {@link #remove()} 等同 pardon。
 */
public final class McBanEntry implements org.bukkit.BanEntry<Object> {

    private final boolean ipBan;
    private final String target;
    private String name;
    private long createdMs;
    private long expiresMs;
    private String source;
    private String reason;

    McBanEntry(final boolean ipBan, final String target, final String name,
               final long createdMs, final long expiresMs, final String source,
               final String reason) {
        this.ipBan = ipBan;
        this.target = target;
        this.name = name;
        this.createdMs = createdMs;
        this.expiresMs = expiresMs;
        this.source = source;
        this.reason = reason;
    }

    McBanEntry(final PlayerBans.Record record) {
        this(record.isIpBan(), record.getTarget(), record.getName(), record.getCreatedMs(),
             record.getExpiresMs(), record.getSource(), record.getReason());
    }

    @Override
    public String getTarget() {
        return target;
    }

    @Override
    public Object getBanTarget() {
        return ipBan ? target : (name.isEmpty() ? target : name);
    }

    @Override
    public Date getCreated() {
        return createdMs > 0 ? new Date(createdMs) : new Date(0L);
    }

    @Override
    public void setCreated(final Date date) {
        this.createdMs = date == null ? 0L : date.getTime();
    }

    @Override
    public String getSource() {
        return source;
    }

    @Override
    public void setSource(final String newSource) {
        this.source = newSource == null ? "" : newSource;
    }

    /** {@code null} = 永久（与 Bukkit 语义一致）。 */
    @Override
    public Date getExpiration() {
        return expiresMs == 0L ? null : new Date(expiresMs);
    }

    @Override
    public void setExpiration(final Date expiration) {
        this.expiresMs = expiration == null ? 0L : expiration.getTime();
    }

    @Override
    public String getReason() {
        return reason;
    }

    @Override
    public void setReason(final String newReason) {
        this.reason = newReason == null ? "" : newReason;
    }

    /** 写回封禁文件（native 原子替换；失败抛 {@link IllegalStateException}）。 */
    @Override
    public void save() {
        if (ipBan) {
            PlayerBans.addIpBanFull(target, reason, source, createdMs, expiresMs);
        } else {
            final java.util.UUID uuid = PlayerBans.parseUuid(target);
            if (uuid == null) {
                throw new IllegalStateException("封禁目标不是合法 UUID：" + target);
            }
            PlayerBans.addPlayerBanFull(uuid, name, reason, source, createdMs, expiresMs);
        }
    }

    /** 解除封禁（立即落盘）。 */
    @Override
    public void remove() {
        if (ipBan) {
            PlayerBans.removeIpBan(target);
        } else {
            final java.util.UUID uuid = PlayerBans.parseUuid(target);
            if (uuid != null) {
                PlayerBans.removePlayerBan(uuid);
            }
        }
    }

    @Override
    public boolean equals(final Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof org.bukkit.BanEntry)) {
            return false;
        }
        final org.bukkit.BanEntry<?> entry = (org.bukkit.BanEntry<?>) other;
        return target.equals(String.valueOf(entry.getTarget()));
    }

    @Override
    public int hashCode() {
        return target.hashCode() * 31 + (ipBan ? 1 : 0);
    }

    @Override
    public String toString() {
        return "McBanEntry{" + (ipBan ? "ip=" : "uuid=") + target + ", name=" + name
                + ", expiresMs=" + expiresMs + ", reason=" + reason + "}";
    }
}
