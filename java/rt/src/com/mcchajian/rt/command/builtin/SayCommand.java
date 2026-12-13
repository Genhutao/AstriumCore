package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.command.CommandRegistry;

/**
 * {@code /say <message...>} —— 向所有在线玩家与控制台广播（vanilla 的
 * {@code [Server] <message>} 前缀）。
 *
 * <p>数据源：{@link Server#getOnlinePlayers()}（真实在线句柄）+ 控制台发送者
 * （{@code CommandRegistry.consoleSender()}，输出到宿主 stdout）。控制台自己不重复收
 * 两条：发送者就是控制台时只由广播路径投递一次。
 *
 * <p>权限：{@code minecraft.command.say}（默认 OP）。
 */
public final class SayCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "say";
    }

    @Override
    public String permission() {
        return "minecraft.command.say";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/say <message...>";
    }

    @Override
    public String description() {
        return "向全服广播一条消息";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String line = "[Server] " + String.join(" ", args);
        final Server server = CommandSupport.server(sender);
        if (server != null) {
            for (final Player player : server.getOnlinePlayers()) {
                if (player != null) {
                    player.sendMessage(line);
                }
            }
        }
        // 控制台日志：sender 本身是控制台时不重复发（上面的循环不含控制台）。
        // 无在线玩家时控制台这一条仍然记录广播内容（不额外编造"没人收到"的假状态）。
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
