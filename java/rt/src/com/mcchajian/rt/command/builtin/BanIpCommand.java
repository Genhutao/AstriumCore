package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.playerdata.PlayerBans;

/**
 * {@code /ban-ip <ip> [reason]} —— 写入真实 IP 封禁名单（{@code banned-ips.json}）。
 *
 * <p>数据源：{@link PlayerBans}（native 唯一权威实现，登录拦截读同一快照）。
 *
 * <p><b>诚实边界</b>：本运行时的玩家句柄没有对端 IP 数据源（{@code McPlayer.getAddress}
 * 为明确 UOE，acceptor 只把 peer IP 用于登录检查、未导出给 Java），因此 {@code <ip>}
 * 只接受 IP 字面量；对在线玩家名做 IP 封禁会明确报"No player-IP mapping"，不编造 IP。
 *
 * <p>权限：{@code minecraft.command.ban-ip}（默认 OP；vanilla 权限等级 3）。
 */
public final class BanIpCommand implements BuiltinCommand {

    private static final String DEFAULT_REASON = "Banned by an operator.";

    @Override
    public String name() {
        return "ban-ip";
    }

    @Override
    public String permission() {
        return "minecraft.command.ban-ip";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/ban-ip <ip> [reason]";
    }

    @Override
    public String description() {
        return "封禁 IP 地址（写入 banned-ips.json；仅接受 IP 字面量）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        final String target = args[0];
        if (!AdminSupport.isIpLiteral(target)) {
            if (AdminSupport.onlinePlayer(sender, target) != null) {
                return CommandSupport.error(sender, "Invalid IP address or unknown player "
                        + "(this runtime has no player-IP mapping; ban the IP literal instead)");
            }
            return CommandSupport.error(sender, "Invalid IP address or unknown player");
        }
        if (!AdminSupport.ensurePlayerData(sender, "Ban data source")) {
            return false;
        }
        final String reason = (args.length > 1) ? AdminSupport.joinFrom(args, 1) : DEFAULT_REASON;
        try {
            if (PlayerBans.isIpBanned(target)) {
                return CommandSupport.error(sender, "Nothing changed. That IP is already banned");
            }
            PlayerBans.addIpBan(target, reason, sender.getName(), 0L);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Could not ban IP " + target + ": "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Banned IP " + target + ": " + reason);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayers(sender);
        }
        return List.of();
    }
}
