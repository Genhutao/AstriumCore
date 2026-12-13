package com.mcchajian.rt.playerdata;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * L-P1-04：封禁 / IP 封禁 / 白名单的 Java 门面（数据源 = native 唯一权威实现）。
 *
 * <p>Bukkit 侧 {@code BanList} / {@code OfflinePlayer#isBanned()} /
 * {@code Server#getWhitelistedPlayers()} 与 C++ 登录拦截（acceptor）读同一份
 * native 快照；{@code addBan/pardon} 走 native 修改 API，落盘成功后才发布，
 * 因此"改完立即生效、重启仍在"。
 *
 * <p>过期语义：{@code expires} 已过的条目 {@link #isPlayerBanned}/{@link #listPlayerBans}
 * 视为不存在（登录同样放行），但文件里的条目仍保留到 pardon。
 */
public final class PlayerBans {

    /** 登录判定码（与 native {@code MC_BANS_*} 一致）。 */
    public static final int ALLOW = 0;
    public static final int DENY_PLAYER_BANNED = 1;
    public static final int DENY_IP_BANNED = 2;
    public static final int DENY_NOT_WHITELISTED = 3;
    public static final int DENY_NO_DATA = 4;

    private PlayerBans() {
    }

    /** 一条封禁记录（不可变值对象；列表查询结果）。 */
    public static final class Record {
        private final boolean ipBan;
        private final String target;
        private final String name;
        private final long createdMs;
        private final long expiresMs;
        private final String source;
        private final String reason;

        Record(final boolean ipBan, final String target, final String name,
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

        public boolean isIpBan() {
            return ipBan;
        }

        /** 玩家封禁 = 规范 UUID 文本；IP 封禁 = IP 文本。 */
        public String getTarget() {
            return target;
        }

        public String getName() {
            return name;
        }

        public long getCreatedMs() {
            return createdMs;
        }

        /** 0 = forever。 */
        public long getExpiresMs() {
            return expiresMs;
        }

        public String getSource() {
            return source;
        }

        public String getReason() {
            return reason;
        }
    }

    // ------------------------------------------------------------------ 登录检查
    /** 登录判定（纯内存；0 = 放行，1/2/3/4 = 拒绝原因）。 */
    public static int loginCheck(final UUID uuid, final String name, final String ip) {
        return NativePlayerData.loginCheck(uuidText(uuid), name == null ? "" : name,
                                           ip == null ? "" : ip);
    }

    /** 拒绝文案（vanilla 风格；登录 Disconnect 用）。 */
    public static String describeDenial(final int code, final UUID uuid, final String name,
                                        final String ip) {
        return NativePlayerData.describeDenial(code, uuidText(uuid),
                                               name == null ? "" : name,
                                               ip == null ? "" : ip);
    }

    // ------------------------------------------------------------------ 查询
    public static boolean isPlayerBanned(final UUID uuid, final String name) {
        return NativePlayerData.isPlayerBanned(uuidText(uuid), name == null ? "" : name);
    }

    public static boolean isIpBanned(final String ip) {
        return NativePlayerData.isIpBanned(ip == null ? "" : ip);
    }

    /** {玩家封禁数, IP 封禁数, 白名单数}（不含已过期条目）。 */
    public static int[] counts() {
        return NativePlayerData.counts();
    }

    /** 未过期的玩家封禁列表。 */
    public static List<Record> listPlayerBans() {
        final String[] flat = NativePlayerData.listPlayerBans();
        if (flat == null) {
            return Collections.emptyList();
        }
        final List<Record> out = new ArrayList<>(flat.length / 6);
        for (int i = 0; i + 5 < flat.length; i += 6) {
            out.add(new Record(false, flat[i], flat[i + 1], parseLong(flat[i + 2]),
                               parseLong(flat[i + 3]), flat[i + 4], flat[i + 5]));
        }
        return out;
    }

    /** 未过期的 IP 封禁列表。 */
    public static List<Record> listIpBans() {
        final String[] flat = NativePlayerData.listIpBans();
        if (flat == null) {
            return Collections.emptyList();
        }
        final List<Record> out = new ArrayList<>(flat.length / 6);
        for (int i = 0; i + 5 < flat.length; i += 6) {
            out.add(new Record(true, flat[i], "", parseLong(flat[i + 1]),
                               parseLong(flat[i + 2]), flat[i + 3], flat[i + 4]));
        }
        return out;
    }

    // ------------------------------------------------------------------ 修改
    /**
     * 添加玩家封禁（立即落盘）。
     *
     * @param uuid     规范 UUID（不可为 null）
     * @param name     玩家名（可空）
     * @param reason   原因（可空 → native 默认 "Banned by an operator."）
     * @param source   操作者（可空 → "Console"）
     * @param expiresMs 过期 UTC 毫秒；0 = forever
     * @return 新条目；失败抛 {@link IllegalStateException}（带 native 错误）
     */
    public static McBanEntry addPlayerBan(final UUID uuid, final String name,
                                          final String reason, final String source,
                                          final long expiresMs) {
        return addPlayerBanFull(uuid, name, reason, source, 0L, expiresMs);
    }

    public static McBanEntry addPlayerBanFull(final UUID uuid, final String name,
                                              final String reason, final String source,
                                              final long createdMs, final long expiresMs) {
        final String uuidText = uuidText(uuid);
        if (uuidText == null) {
            throw new IllegalArgumentException("uuid 不能为 null");
        }
        final String nameText = name == null ? "" : name;
        final String sourceText = source == null ? "Console" : source;
        final String reasonText = reason == null ? "" : reason;
        final int rc = NativePlayerData.addPlayerBanFull(uuidText, nameText, sourceText,
                                                         reasonText, createdMs, expiresMs);
        if (rc != 0) {
            throw new IllegalStateException("添加玩家封禁失败（native rc=" + rc + "）："
                                                    + NativePlayerData.bansLastError());
        }
        return new McBanEntry(false, uuidText, nameText, createdMs, expiresMs, sourceText,
                              reasonText);
    }

    public static boolean removePlayerBan(final UUID uuid) {
        final String uuidText = uuidText(uuid);
        if (uuidText == null) {
            return false;
        }
        final int rc = NativePlayerData.removePlayerBan(uuidText);
        if (rc != 0 && !"该玩家不在封禁列表中".equals(NativePlayerData.bansLastError())) {
            throw new IllegalStateException("移除玩家封禁失败（native rc=" + rc + "）："
                                                    + NativePlayerData.bansLastError());
        }
        return rc == 0;
    }

    public static McBanEntry addIpBan(final String ip, final String reason,
                                      final String source, final long expiresMs) {
        return addIpBanFull(ip, reason, source, 0L, expiresMs);
    }

    public static McBanEntry addIpBanFull(final String ip, final String reason,
                                          final String source, final long createdMs,
                                          final long expiresMs) {
        if (ip == null || ip.isEmpty()) {
            throw new IllegalArgumentException("ip 不能为空");
        }
        final String sourceText = source == null ? "Console" : source;
        final String reasonText = reason == null ? "" : reason;
        final int rc = NativePlayerData.addIpBanFull(ip, sourceText, reasonText, createdMs,
                                                     expiresMs);
        if (rc != 0) {
            throw new IllegalStateException("添加 IP 封禁失败（native rc=" + rc + "）："
                                                    + NativePlayerData.bansLastError());
        }
        return new McBanEntry(true, ip, "", createdMs, expiresMs, sourceText, reasonText);
    }

    public static boolean removeIpBan(final String ip) {
        if (ip == null || ip.isEmpty()) {
            return false;
        }
        final int rc = NativePlayerData.removeIpBan(ip);
        if (rc != 0 && !"该 IP 不在封禁列表中".equals(NativePlayerData.bansLastError())) {
            throw new IllegalStateException("移除 IP 封禁失败（native rc=" + rc + "）："
                                                    + NativePlayerData.bansLastError());
        }
        return rc == 0;
    }

    // ------------------------------------------------------------------ 白名单
    public static boolean isWhitelisted(final UUID uuid, final String name) {
        return NativePlayerData.whitelistContains(uuidText(uuid), name == null ? "" : name);
    }

    /** 加入白名单（立即写回 whitelist.json）。 */
    public static void setWhitelisted(final UUID uuid, final String name, final boolean value) {
        final String uuidText = uuidText(uuid);
        if (uuidText == null) {
            throw new IllegalArgumentException("uuid 不能为 null");
        }
        final int rc = value
                ? NativePlayerData.whitelistAdd(uuidText, name == null ? "" : name)
                : NativePlayerData.whitelistRemove(uuidText);
        // 移出不在名单里的玩家 = 幂等 no-op（Bukkit 语义），不是失败；
        // 加入失败 / 其它错误必须明确报错（绝不假装写成功）。
        if (rc != 0 && value) {
            throw new IllegalStateException("加入白名单失败（native rc=" + rc + "）："
                                                    + NativePlayerData.bansLastError());
        }
    }

    /** 白名单条目（uuid,name 成对扁平返回）。 */
    public static List<String[]> whitelistEntries() {
        final String[] flat = NativePlayerData.listWhitelist();
        if (flat == null) {
            return Collections.emptyList();
        }
        final List<String[]> out = new ArrayList<>(flat.length / 2);
        for (int i = 0; i + 1 < flat.length; i += 2) {
            out.add(new String[] {flat[i], flat[i + 1]});
        }
        return out;
    }

    /** white-list 是否启用（server.properties 或运行期覆盖）。 */
    public static boolean whiteListEnabled() {
        return NativePlayerData.whiteListEnabled();
    }

    /** 运行期覆盖白名单开关（立即重载快照；不写 server.properties）。 */
    public static void setWhiteListEnabled(final boolean enabled) {
        final int rc = NativePlayerData.setWhiteList(enabled);
        if (rc != 0) {
            throw new IllegalStateException("设置白名单开关失败（native rc=" + rc + "）："
                                                    + NativePlayerData.bansLastError());
        }
    }

    /** 重新读盘（外部编辑器改文件后的显式刷新；login 热路径不做文件 stat）。 */
    public static void reload() {
        NativePlayerData.bansReload();
    }

    public static String lastError() {
        return NativePlayerData.bansLastError();
    }

    // ------------------------------------------------------------------ 工具
    /** UUID → 规范小写连字符文本；null 安全（返回 null）。 */
    public static String uuidText(final UUID uuid) {
        return uuid == null ? null : uuid.toString().toLowerCase(Locale.ROOT);
    }

    /** 解析 UUID 文本（大小写/无连字符均可）；非法返回 null。 */
    public static UUID parseUuid(final String text) {
        if (text == null) {
            return null;
        }
        final String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(trimmed);
        } catch (final IllegalArgumentException withDashes) {
            // 无连字符写法（32 hex）也接受
            final String hex = trimmed.replace("-", "");
            if (hex.length() != 32) {
                return null;
            }
            try {
                return new UUID(Long.parseUnsignedLong(hex.substring(0, 16), 16),
                                Long.parseUnsignedLong(hex.substring(16), 16));
            } catch (final NumberFormatException invalid) {
                return null;
            }
        }
    }

    /** 离线模式 UUID 派生（与 real Bukkit / vanilla 同算法）。 */
    public static UUID offlineUuid(final String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static long parseLong(final String text) {
        try {
            return Long.parseLong(text);
        } catch (final RuntimeException invalid) {
            return 0L;
        }
    }
}
