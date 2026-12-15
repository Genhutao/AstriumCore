package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.playerdata.PlayerBans;

/**
 * {@code /pardon-ip <ip>} —— 从真实 IP 封禁名单移除（{@code banned-ips.json}）。
 *
 * <p>数据源：{@link PlayerBans}。先做严格 IP 字面量校验（{@code Invalid IP address}），
 * 不在名单中报 {@code Nothing changed. That IP isn't banned}。
 *
 * <p>权限：{@code minecraft.command.pardon-ip}（默认 OP；vanilla 权限等级 3）。
 */
public final class PardonIpCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "pardon-ip";
    }

    @Override
    public String permission() {
        return "minecraft.command.pardon-ip";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/pardon-ip <ip>";
    }

    @Override
    public String description() {
        return "解除 IP 封禁（写回 banned-ips.json）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 1) {
            return CommandSupport.usage(sender, this);
        }
        final String ip = args[0];
        if (!AdminSupport.isIpLiteral(ip)) {
            return CommandSupport.error(sender, "Invalid IP address");
        }
        if (!AdminSupport.ensurePlayerData(sender, "Ban data source")) {
            return false;
        }
        try {
            if (!PlayerBans.removeIpBan(ip)) {
                return CommandSupport.error(sender, "Nothing changed. That IP isn't banned");
            }
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Could not pardon IP " + ip + ": "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Unbanned IP " + ip);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        try {
            for (final PlayerBans.Record record : PlayerBans.listIpBans()) {
                out.add(record.getTarget());
            }
        } catch (RuntimeException unavailable) {
            return List.of();
        }
        out.sort(String::compareTo);
        return out;
    }
}
