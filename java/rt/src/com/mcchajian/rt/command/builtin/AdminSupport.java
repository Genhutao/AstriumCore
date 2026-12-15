package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.playerdata.NativePlayerData;
import com.mcchajian.rt.playerdata.PlayerBans;

/**
 * 管理类命令（ban / ban-ip / pardon / pardon-ip / banlist / whitelist / kick / op / deop）
 * 的共用工具。
 *
 * <p>数据源全部是运行时真实对象：
 * <ul>
 *   <li>封禁/白名单 = {@link PlayerBans}（native 唯一权威实现，与 C++ 登录拦截同一快照、
 *       同一份 JSON 文件；无 native 绑定（纯 JVM）时明确报"数据源不可用"，不伪造成功）；</li>
 *   <li>玩家身份 = {@link Server#getOnlinePlayers()} / {@link Server#getOfflinePlayer(String)}
 *       （在线优先；离线经 usercache 或离线模式 UUID 派生）；</li>
 *   <li>OP 名单 = {@code PermissionService/OpsJsonSource}（{@code ops.json} 原子写回 +
 *       在线玩家立即重算权限，见 {@link com.mcchajian.rt.permission.OpsOperator}）。</li>
 * </ul>
 */
final class AdminSupport {

    private AdminSupport() {
    }

    /** 参数从 {@code from} 起按单个空格拼接（vanilla MessageArgument 的 greedy 语义）。 */
    static String joinFrom(final String[] args, final int from) {
        if (args == null || from >= args.length) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(args[i] == null ? "" : args[i]);
        }
        return sb.toString();
    }

    /** 原生封禁/白名单数据源是否可用；不可用时发送明确错误并返回 false。 */
    static boolean ensurePlayerData(final CommandSender sender, final String what) {
        if (NativePlayerData.available()) {
            return true;
        }
        return CommandSupport.error(sender, what
                + " unavailable: native player-data bridge is not bound "
                + "(pure JVM / not running inside the AstriumCore host); not faking success");
    }

    /** 在线玩家名列表（踢出/封禁/白名单补全用；真实在线表）。 */
    static List<String> onlineNames(final CommandSender sender) {
        final Server server = CommandSupport.server(sender);
        if (server == null) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        for (final Player player : server.getOnlinePlayers()) {
            if (player != null && player.getName() != null && !player.getName().isEmpty()) {
                out.add(player.getName());
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /**
     * 解析玩家身份（在线优先；离线经 usercache / 离线 UUID 派生）。
     *
     * @return 玩家句柄；名字非法（空/含空白）返回 null
     */
    static OfflinePlayer resolvePlayer(final CommandSender sender, final String name) {
        if (name == null || name.trim().isEmpty()) {
            return null;
        }
        final Server server = CommandSupport.server(sender);
        if (server == null) {
            return null;
        }
        final Player online = server.getPlayer(name);
        if (online != null) {
            return online;
        }
        try {
            return server.getOfflinePlayer(name);
        } catch (RuntimeException noPlayerData) {
            // 纯 JVM（native player-data 未绑定）时 usercache 不可读：按离线模式 UUID
            // 派生（与登录拦截/离线服务器同算法），仍给出真实身份，不中断命令参数校验。
            return new com.mcchajian.rt.bukkit.McOfflinePlayer(
                    PlayerBans.offlineUuid(name), name);
        }
    }

    /** 解析在线玩家（大小写不敏感精确名）；不存在返回 null。 */
    static Player onlinePlayer(final CommandSender sender, final String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        final Server server = CommandSupport.server(sender);
        return (server == null) ? null : server.getPlayer(name);
    }

    /** 规范化 UUID 文本（null 安全）。 */
    static String canonicalUuid(final UUID uuid) {
        return uuid == null ? "" : uuid.toString().toLowerCase(Locale.ROOT);
    }

    /**
     * 严格的 IP 字面量判定（IPv4 / IPv6；不做 DNS 解析、不接受主机名 —— 与 vanilla
     * {@code InetAddresses.isInetAddress} 的"只接受字面量"语义一致）。
     */
    static boolean isIpLiteral(final String text) {
        if (text == null || text.isEmpty() || text.length() > 45) {
            return false;
        }
        if (text.indexOf(':') >= 0) {
            return isIpv6Literal(text);
        }
        return isIpv4Literal(text);
    }

    private static boolean isIpv4Literal(final String text) {
        final String[] parts = text.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (final String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            int value = 0;
            for (int i = 0; i < part.length(); i++) {
                final char c = part.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
                value = value * 10 + (c - '0');
            }
            if (value > 255) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIpv6Literal(final String text) {
        if (text.startsWith(":") && !text.startsWith("::")) {
            return false;
        }
        if (text.endsWith(":") && !text.endsWith("::")) {
            return false;
        }
        final int compress = text.indexOf("::");
        if (compress >= 0 && text.indexOf("::", compress + 1) >= 0) {
            return false; // 只允许一个 ::
        }
        final String[] halves;
        if (compress >= 0) {
            halves = new String[] {text.substring(0, compress), text.substring(compress + 2)};
        } else {
            halves = new String[] {text};
        }
        int groups = 0;
        for (int h = 0; h < halves.length; h++) {
            final String half = halves[h];
            if (half.isEmpty()) {
                continue;
            }
            final String[] parts = half.split(":", -1);
            for (int i = 0; i < parts.length; i++) {
                final String part = parts[i];
                if (part.isEmpty()) {
                    return false;
                }
                // 允许末尾嵌入 IPv4（占 2 组）
                if (h == halves.length - 1 && i == parts.length - 1 && part.indexOf('.') >= 0) {
                    if (!isIpv4Literal(part)) {
                        return false;
                    }
                    groups += 2;
                    continue;
                }
                if (part.length() > 4) {
                    return false;
                }
                for (int k = 0; k < part.length(); k++) {
                    final char c = part.charAt(k);
                    final boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                            || (c >= 'A' && c <= 'F');
                    if (!hex) {
                        return false;
                    }
                }
                groups++;
            }
        }
        if (compress >= 0) {
            return groups < 8;
        }
        return groups == 8;
    }
}
