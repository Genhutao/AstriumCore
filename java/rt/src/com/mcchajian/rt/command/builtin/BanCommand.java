package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.UUID;

import net.kyori.adventure.text.Component;

import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.playerdata.PlayerBans;

/**
 * {@code /ban <player> [reason]} —— 写入真实封禁名单（{@code banned-players.json}）。
 *
 * <p>数据源：{@link PlayerBans}（native 唯一权威实现，与 C++ 登录拦截共享同一快照；
 * 落盘成功后才发布）。在线目标额外发送真实断线包（{@link McPlayer#sendDisconnect}），
 * 与 vanilla 一致；已在线但无连接会话时如实注明未发送断线包。
 *
 * <p>默认原因 = {@code Banned by an operator.}；封禁对象 = usercache 解析的 UUID
 * （在线玩家取真实 UUID；离线模式按 {@code OfflinePlayer:<name>} 派生，与登录拦截一致）。
 *
 * <p>权限：{@code minecraft.command.ban}（默认 OP；vanilla 权限等级 3）。
 */
public final class BanCommand implements BuiltinCommand {

    private static final String DEFAULT_REASON = "Banned by an operator.";

    @Override
    public String name() {
        return "ban";
    }

    @Override
    public String permission() {
        return "minecraft.command.ban";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/ban <player> [reason]";
    }

    @Override
    public String description() {
        return "封禁玩家（写入 banned-players.json 并踢出在线连接）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        final String nameToken = args[0];
        final OfflinePlayer target = AdminSupport.resolvePlayer(sender, nameToken);
        if (target == null || target.getName() == null || target.getName().isEmpty()) {
            return CommandSupport.error(sender, "Player not found: " + nameToken);
        }
        if (!AdminSupport.ensurePlayerData(sender, "Ban data source")) {
            return false;
        }
        final String name = target.getName();
        final UUID uuid = target.getUniqueId();
        final String reason = (args.length > 1) ? AdminSupport.joinFrom(args, 1) : DEFAULT_REASON;
        try {
            if (PlayerBans.isPlayerBanned(uuid, name)) {
                return CommandSupport.error(sender, "Nothing changed. The player is already banned");
            }
            PlayerBans.addPlayerBan(uuid, name, reason, sender.getName(), 0L);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Could not ban " + name + ": " + ex.getMessage());
        }
        CommandSupport.send(sender, "Banned " + name + ": " + reason);
        // vanilla：封禁在线玩家时同时断开其连接。
        final Player online = AdminSupport.onlinePlayer(sender, name);
        if (online != null) {
            final boolean kicked;
            final McPlayer player = CommandSupport.networkPlayer(online);
            if (player != null) {
                kicked = player.sendDisconnect(
                        Component.text("You are banned from this server.\nReason: " + reason));
            } else {
                online.kickPlayer("You are banned from this server.\nReason: " + reason);
                kicked = true;
            }
            if (!kicked) {
                CommandSupport.send(sender, "(player is online but has no connected network session; "
                        + "disconnect packet was not sent)");
            }
        }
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
