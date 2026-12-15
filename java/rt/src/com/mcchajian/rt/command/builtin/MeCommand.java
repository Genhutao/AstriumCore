package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.command.CommandRegistry;

/**
 * {@code /me <action...>} —— 向所有在线玩家广播角色扮演动作
 * {@code * <name> <action>}（vanilla {@code me} 的聊天语义）。
 *
 * <p>数据源：{@link Server#getOnlinePlayers()} 真实在线句柄；控制台同样收到一份
 * （发送者即控制台时不重复投递）。权限 {@code minecraft.command.me}（默认所有人）。
 */
public final class MeCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "me";
    }

    @Override
    public String permission() {
        return "minecraft.command.me";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/me <action...>";
    }

    @Override
    public String description() {
        return "向全服广播一条角色扮演动作";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String name = (sender == null || sender.getName() == null) ? "" : sender.getName();
        final String line = "* " + name + " " + String.join(" ", args);
        final Server server = CommandSupport.server(sender);
        if (server != null) {
            for (final Player player : server.getOnlinePlayers()) {
                if (player != null) {
                    player.sendMessage(line);
                }
            }
        }
        final CommandSender console = CommandRegistry.consoleSender();
        if (console != sender) {
            console.sendMessage(line);
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        return List.of();
    }
}
