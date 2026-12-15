package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.playerdata.PlayerBans;

/**
 * {@code /pardon <player>} —— 从真实封禁名单移除玩家（{@code banned-players.json}）。
 *
 * <p>数据源：{@link PlayerBans}。按玩家名匹配现有封禁记录（UUID 优先取记录里的真实
 * 目标 UUID；否则按在线/usercache/离线 UUID 解析后尝试移除）；不在封禁名单中明确报
 * {@code Nothing changed. The player isn't banned}。
 *
 * <p>权限：{@code minecraft.command.pardon}（默认 OP；vanilla 权限等级 3）。
 */
public final class PardonCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "pardon";
    }

    @Override
    public String permission() {
        return "minecraft.command.pardon";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/pardon <player>";
    }

    @Override
    public String description() {
        return "解除玩家封禁（写回 banned-players.json）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 1) {
            return CommandSupport.usage(sender, this);
        }
        if (!AdminSupport.ensurePlayerData(sender, "Ban data source")) {
            return false;
        }
        final String name = args[0];
        try {
            // 1) 优先按现有封禁记录里的名字/UUID 定位（封禁时的 UUID 才是权威目标）。
            UUID target = null;
            for (final PlayerBans.Record record : PlayerBans.listPlayerBans()) {
                if (record.isIpBan()) {
                    continue;
                }
                final String recordName = record.getName();
                if (recordName != null && !recordName.isEmpty()
                        && recordName.equalsIgnoreCase(name)) {
                    target = PlayerBans.parseUuid(record.getTarget());
                    break;
                }
            }
            // 2) 记录里没有该名字：按玩家身份解析（在线 / usercache / 离线 UUID）后再尝试。
            if (target == null) {
                final OfflinePlayer player = AdminSupport.resolvePlayer(sender, name);
                if (player == null) {
                    return CommandSupport.error(sender, "Player not found: " + name);
                }
                target = player.getUniqueId();
            }
            if (target == null || !PlayerBans.removePlayerBan(target)) {
                return CommandSupport.error(sender, "Nothing changed. The player isn't banned");
            }
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Could not pardon " + name + ": " + ex.getMessage());
        }
        CommandSupport.send(sender, "Unbanned " + name);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        try {
            for (final PlayerBans.Record record : PlayerBans.listPlayerBans()) {
                if (!record.isIpBan() && record.getName() != null && !record.getName().isEmpty()) {
                    out.add(record.getName());
                }
            }
        } catch (RuntimeException unavailable) {
            return CommandSupport.tabPlayers(sender);
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }
}
