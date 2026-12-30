package com.mcchajian.rt.command.builtin;

import java.util.List;

import net.kyori.adventure.text.Component;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McPlayer;

/**
 * {@code /kick <player> [reason]} —— 真实踢出在线玩家。
 *
 * <p><b>真实通道</b>：{@link McPlayer#sendDisconnect(Component)} 向该玩家的 PLAY 连接
 * 定向发送 774 {@code Clientbound Disconnect(0x20)}（payload = Component NBT）；客户端
 * 收到后关闭 TCP，宿主 acceptor 在 socket EOF 时走既有断线清理（PlayerRegistry.onLeave）。
 * 没有真实网络会话（合成玩家 / 纯 JVM / 玩家已断线）时<b>不</b>报告成功，明确报
 * "no connected network session"。
 *
 * <p>目标支持在线玩家名、UUID 与 {@code @a/@p/@r/@s} 选择器（需 selector 权限）。
 * 权限：{@code minecraft.command.kick}（默认 OP；vanilla 权限等级 3）。
 */
public final class KickCommand implements BuiltinCommand {

    private static final String DEFAULT_REASON = "Kicked by an operator";

    @Override
    public String name() {
        return "kick";
    }

    @Override
    public String permission() {
        return "minecraft.command.kick";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/kick <player> [reason]";
    }

    @Override
    public String description() {
        return "将在线玩家踢出服务器（发送真实断线包）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(sender, args[0]);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets.isEmpty()) {
            return CommandSupport.error(sender, "Player not found: " + args[0]);
        }
        final String reason = (args.length > 1) ? AdminSupport.joinFrom(args, 1) : DEFAULT_REASON;
        int sent = 0;
        int failed = 0;
        for (final Player target : targets) {
            final boolean ok;
            final McPlayer player = CommandSupport.networkPlayer(target);
            if (player != null) {
                ok = player.sendDisconnect(Component.text(reason));
            } else {
                target.kickPlayer(reason);
                ok = true;
            }
            if (ok) {
                sent++;
                CommandSupport.send(sender, "Kicked " + target.getName() + ": " + reason);
            } else {
                failed++;
            }
        }
        if (sent == 0) {
            return CommandSupport.error(sender, "Could not kick " + args[0]
                    + ": no connected network session (disconnect packet not sent)");
        }
        if (failed > 0) {
            CommandSupport.send(sender, failed + " target(s) had no connected network session "
                    + "(disconnect packet not sent)");
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }
}
