package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.chat.MessageBridge;
import com.mcchajian.rt.chat.MessageWire;

/**
 * {@code /teammsg <message...>}（别名 {@code /tm}）—— 只发给同队成员。
 *
 * <p><b>真实数据源</b>：主计分板 {@code server.getScoreboardManager()
 * .getMainScoreboard()} 的 {@link Team#getEntries()} / {@code getEntryTeam(name)}。
 * 无队伍时明确报错；有队伍时只向"主计分板中属于同一队伍"的在线玩家投递，
 * 第三方一条都收不到（真实连接走 {@link MessageBridge#sendTo} 定向包）。
 *
 * <p>权限 {@code minecraft.command.teammsg}（默认所有人）。
 */
public final class TeamMsgCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "teammsg";
    }

    @Override
    public String permission() {
        return "minecraft.command.teammsg";
    }

    @Override
    public List<String> aliases() {
        return List.of("tm");
    }

    @Override
    public String usage() {
        return "/teammsg <message...>";
    }

    @Override
    public String description() {
        return "给同队成员发送消息";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final Player self = CommandSupport.senderPlayer(sender);
        if (self == null) {
            return CommandSupport.error(sender,
                    "You must be a player to use /" + name() + " (console is not in a team).");
        }
        final Server server = CommandSupport.server(sender);
        if (server == null || server.getScoreboardManager() == null) {
            return CommandSupport.error(sender, "Scoreboard is unavailable; team data source missing.");
        }
        final Scoreboard board = server.getScoreboardManager().getMainScoreboard();
        final Team team = board.getEntryTeam(self.getName());
        if (team == null) {
            return CommandSupport.error(sender, "You are not in a team.");
        }
        final String message = String.join(" ", args);
        final String senderName = self.getName();
        // 发送者回执：只发给自己。
        self.sendMessage("You whisper to your team: " + message);
        int delivered = 0;
        for (final Player player : server.getOnlinePlayers()) {
            if (player == null || player == self) {
                continue;
            }
            final Team memberTeam = board.getEntryTeam(player.getName());
            if (memberTeam != null && team.getName().equals(memberTeam.getName())) {
                deliver(player, senderName + " whispers to your team: " + message);
                delivered++;
            }
        }
        if (delivered == 0) {
            // 不伪造“队友已收到”：如实说明当前队伍只有自己在线。
            CommandSupport.send(sender, "No other team member is online.");
        }
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        return List.of();
    }

    /** 真实连接定向投递；无网络身份的回退玩家才走 Bukkit 通道（不会外泄）。 */
    private static void deliver(final Player target, final String text) {
        if (target == null || text == null) {
            return;
        }
        final McPlayer networkPlayer = (target instanceof McPlayer) ? (McPlayer) target : null;
        final int entityId = (networkPlayer != null) ? networkPlayer.getNetworkEntityId() : 0;
        if (entityId > 0) {
            MessageBridge.sendTo(entityId, MessageWire.PACKET_SYSTEM_CHAT,
                    MessageWire.systemChatPlain(text, false));
            return;
        }
        target.sendMessage(text);
    }
}
