package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;

import com.mcchajian.rt.playerdata.PlayerBans;

/**
 * {@code /banlist [ips|players]} —— 读取真实封禁名单（{@code banned-players.json} /
 * {@code banned-ips.json}）。
 *
 * <p>数据源：{@link PlayerBans}（native 唯一权威快照，已过滤过期条目）。默认列出两类；
 * {@code ips} 仅 IP 封禁；{@code players} 仅玩家封禁。
 *
 * <p>权限：{@code minecraft.command.banlist}（默认 OP；vanilla 权限等级 3）。
 */
public final class BanListCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "banlist";
    }

    @Override
    public String permission() {
        return "minecraft.command.banlist";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/banlist [ips|players]";
    }

    @Override
    public String description() {
        return "查看真实封禁名单（玩家 / IP）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length > 1) {
            return CommandSupport.usage(sender, this);
        }
        boolean players = true;
        boolean ips = true;
        if (args.length == 1) {
            final String kind = args[0].toLowerCase(Locale.ENGLISH);
            if ("ips".equals(kind)) {
                players = false;
            } else if ("players".equals(kind)) {
                ips = false;
            } else {
                return CommandSupport.error(sender, "Unknown banlist type: " + args[0]
                        + " (expected ips|players)");
            }
        }
        if (!AdminSupport.ensurePlayerData(sender, "Ban data source")) {
            return false;
        }
        final List<String> entries = new ArrayList<>();
        try {
            if (players) {
                for (final PlayerBans.Record record : PlayerBans.listPlayerBans()) {
                    entries.add(format(record));
                }
            }
            if (ips) {
                for (final PlayerBans.Record record : PlayerBans.listIpBans()) {
                    entries.add(format(record));
                }
            }
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Could not read ban list: " + ex.getMessage());
        }
        if (entries.isEmpty()) {
            CommandSupport.send(sender, "There are no bans");
            return true;
        }
        CommandSupport.send(sender, "There are " + entries.size() + " ban(s):");
        for (final String entry : entries) {
            CommandSupport.send(sender, entry);
        }
        return true;
    }

    private static String format(final PlayerBans.Record record) {
        final String display;
        if (record.isIpBan()) {
            display = record.getTarget();
        } else if (record.getName() != null && !record.getName().isEmpty()) {
            display = record.getName();
        } else {
            display = record.getTarget();
        }
        final String source = (record.getSource() == null || record.getSource().isEmpty())
                ? "Unknown" : record.getSource();
        final String reason = (record.getReason() == null || record.getReason().isEmpty())
                ? "Banned by an operator." : record.getReason();
        final StringBuilder sb = new StringBuilder()
                .append(display).append(" was banned by ").append(source).append(": ").append(reason);
        if (record.getExpiresMs() > 0L) {
            sb.append(" (expires ").append(record.getExpiresMs()).append(")");
        }
        return sb.toString();
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return List.of("ips", "players");
        }
        return List.of();
    }
}
