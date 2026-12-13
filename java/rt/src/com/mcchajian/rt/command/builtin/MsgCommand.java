package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.chat.MessageBridge;
import com.mcchajian.rt.chat.MessageWire;

/**
 * {@code /msg <player> <message>} —— 私聊（vanilla {@code msg}/{@code tell}/{@code w}）。
 *
 * <p><b>定向语义</b>（Paper {@code MsgCommand} / vanilla {@code MessageCommand} 一致）：
 * <ul>
 *   <li>目标玩家收到 {@code <sender> whispers to you: <message>}；</li>
 *   <li>发送者收到回执 {@code You whisper to <target>: <message>}；</li>
 *   <li><b>第三方一条都收不到</b>。</li>
 * </ul>
 *
 * <p><b>为什么不会泄露给第三方</b>：投递走
 * {@link MessageBridge#sendTo(long, int, byte[])} 定向到目标连接的
 * {@code PlaySlot::entity_id}（native 只写该 socket，与 {@code fix_leak2} 的
 * 定向发包同一条通道）；回执走发送者自己的连接。两者都不是广播（{@code target=0}）。
 * 合成回退玩家（{@code networkEntityId=0}，纯 JVM 自检/无连接）没有可定向的连接，
 * 才退回既有 Bukkit {@code sendMessage} 通道（那种场景下不存在真实连接，不会外泄）。
 *
 * <p><b>权限</b>：{@code minecraft.command.msg} —— 真实权限表里默认所有人可用
 * （{@code BuiltinPermissions.EVERYONE_COMMANDS}），与 vanilla {@code /msg} 一致。
 *
 * <p><b>别名</b>：{@code tell}、{@code w}（vanilla {@code msg} 的别名）。
 *
 * <p>手写真实实现（命令执行子系统）。
 */
public final class MsgCommand implements BuiltinCommand {

    /** 目标名字参数位（补全时给在线玩家名）。 */
    private static final int TARGET_ARG = 0;

    @Override
    public String name() {
        return "msg";
    }

    @Override
    public String permission() {
        return "minecraft.command.msg";
    }

    @Override
    public List<String> aliases() {
        // vanilla /msg 的两个别名（/tell 与 /w）；两者都走同一份执行器。
        return List.of("tell", "w");
    }

    @Override
    public String usage() {
        return "/msg <player> <message>";
    }

    @Override
    public String description() {
        return "给指定玩家发送私聊消息";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 2) {
            return CommandSupport.usage(sender, this);
        }
        final String targetName = args[TARGET_ARG];
        final Player target = CommandSupport.onlinePlayer(sender, targetName);
        if (target == null) {
            return CommandSupport.error(sender, "Player not found: " + targetName);
        }
        final StringBuilder text = new StringBuilder();
        for (int i = 1; i < args.length; i++) {
            if (i > 1) {
                text.append(' ');
            }
            text.append(args[i] == null ? "" : args[i]);
        }
        final String message = text.toString();
        final String senderName = senderName(sender);

        // 目标：只发给该玩家自己连接（vanilla "A whispers to you: ..."）。
        deliver(target, senderName + " whispers to you: " + message);
        // 回执：只发给发送者自己连接（vanilla "You whisper to B: ..."；控制台同文案）。
        senderSend(sender, "You whisper to " + target.getName() + ": " + message);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args != null && args.length == TARGET_ARG + 1) {
            return CommandSupport.tabPlayers(sender);
        }
        return List.of();
    }

    // ---------------------------------------------------------------- 工具

    /** 发送者名字（控制台用其真实名字；null 发送者防御为空串）。 */
    private static String senderName(final CommandSender sender) {
        if (sender == null) {
            return "";
        }
        final String name = sender.getName();
        return (name == null || name.isEmpty()) ? "" : name;
    }

    /** 回执给发送者（玩家 → 自己的连接；控制台 → 控制台输出）。 */
    private static void senderSend(final CommandSender sender, final String text) {
        if (sender == null) {
            return;
        }
        sender.sendMessage(text);
    }

    /**
     * 把一行文本只投递给目标玩家自己的连接。
     *
     * <p>真实连接（{@code networkEntityId > 0}）→
     * {@link MessageBridge#sendTo} 定向；没有网络身份（纯 JVM 自检/合成回退）→
     * 既有 Bukkit 通道（此时不存在真实连接，不会外泄）。
     */
    private static void deliver(final Player target, final String text) {
        if (target == null || text == null) {
            return;
        }
        final McPlayer networkPlayer =
                (target instanceof McPlayer) ? (McPlayer) target : null;
        final int entityId = (networkPlayer != null) ? networkPlayer.getNetworkEntityId() : 0;
        if (entityId > 0) {
            MessageBridge.sendTo(entityId, MessageWire.PACKET_SYSTEM_CHAT,
                    MessageWire.systemChatPlain(text, false));
            return;
        }
        target.sendMessage(text);
    }
}
