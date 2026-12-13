package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;

/**
 * {@code /list} —— 在线玩家列表。
 *
 * <p>数据源：{@link Server#getOnlinePlayers()}（真实在线玩家句柄，名字来自真实
 * 玩家对象；网络层接入的玩家一旦进入活实体表即出现在这里，不额外编造名字）。
 * 玩家上限用 {@link Server#getMaxPlayers()}；运行时未配置上限时<b>不编造</b>，
 * 退化为只报在线人数。
 *
 * <p>权限：{@code minecraft.command.list}（vanilla 默认所有人可用）。
 */
public final class ListCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "list";
    }

    @Override
    public String permission() {
        return "minecraft.command.list";
    }

    @Override
    public List<String> aliases() {
        return List.of("who");
    }

    @Override
    public String usage() {
        return "/list";
    }

    @Override
    public String description() {
        return "列出在线玩家";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 0) {
            return CommandSupport.usage(sender, this);
        }
        final Server server = CommandSupport.server(sender);
        if (server == null) {
            return CommandSupport.error(sender, "No server is available.");
        }
        final List<String> names = CommandSupport.playerNames(sender);
        final StringBuilder text = new StringBuilder();
        if (names.isEmpty()) {
            text.append("There are 0 players online.");
        } else {
            int max = -1;
            try {
                max = server.getMaxPlayers();
            } catch (UnsupportedOperationException ex) {
                // 未配置 max-players：不编造上限（Bukkit 语义下这是配置缺失，不是 0）。
                max = -1;
            }
            if (max > 0) {
                text.append("There are ").append(names.size()).append(" of a max of ")
                        .append(max).append(" players online: ");
            } else {
                text.append("There are ").append(names.size()).append(" players online: ");
            }
            text.append(String.join(", ", names));
        }
        CommandSupport.send(sender, text.toString());
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        return List.of();
    }
}
