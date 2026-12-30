package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /spectate <target> [player]} —— 旁观玩家（真实发送 774 {@code ClientboundSetCamera(0x5B)}）。
 *
 * <p><b>原版语义对齐（1.21.11 Paper {@code SpectateCommand}）</b>：
 * <ul>
 *   <li>语法：{@code /spectate <target> [player]}；省略 {@code player} 时执行者必须是玩家；
 *       给出 {@code player} 时把该玩家设为旁观者（原版同语法，便于 OP/控制台安排旁观）；</li>
 *   <li>检查顺序同原版：{@code target == spectator} → "You cannot spectate yourself"；
 *       {@code spectator} 不是旁观模式 → "Player &lt;name&gt; is not in spectator mode"；</li>
 *   <li>动作：{@link Player#setSpectatorTarget(org.bukkit.entity.Entity)} ——
 *       {@code McPlayer} 发 {@code Set Camera(0x5B)}（payload = VarInt 目标网络实体 id），
 *       客户端镜头跟随目标；{@link Player#getSpectatorTarget()} 读回真实目标；</li>
 *   <li>成功回复：{@code "Now spectating <target>"}（原版 {@code commands.spectate.success.started}）。</li>
 * </ul>
 *
 * <p>当前只支持在线玩家、UUID 和玩家选择器。无参数时将玩家自己的镜头切回本人。
 * 目标必须与旁观者在同一维度，镜头保存真实实体，不持有命令执行位置或回执代理。
 *
 * <p>权限：{@code minecraft.command.spectate}（默认 OP）。
 */
public final class SpectateCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "spectate";
    }

    @Override
    public String permission() {
        return "minecraft.command.spectate";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/spectate [<target> [player]]";
    }

    @Override
    public String description() {
        return "旁观玩家（真实 Set Camera 0x5B 镜头跟随）";
    }

    /** 解析恰一个在线玩家目标；失败返回错误文本（null = 成功写入 out[0]）。 */
    private static String resolveOne(final CommandSender sender, final String token,
                                     final String what, final Player[] out) {
        final List<Player> found;
        try {
            found = CommandSupport.playerTargets(sender, token);
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        }
        if (found.isEmpty()) {
            if (token.startsWith("@")) {
                return "No players matched: " + token;
            }
            return "Player not found: " + token;
        }
        if (found.size() > 1) {
            return "Target " + what + " must resolve to exactly one online player (got "
                    + found.size() + "); entity selectors and multiple players are not supported"
                    + " by this runtime's selector layer.";
        }
        out[0] = CommandSupport.targetPlayer(found.getFirst());
        return null;
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        final Player self = CommandSupport.senderPlayer(sender);
        if (args != null && args.length == 0 && self != null) {
            if (self.getGameMode() != GameMode.SPECTATOR) {
                return CommandSupport.error(sender, self.getName() + " is not in spectator mode");
            }
            try {
                self.setSpectatorTarget(null);
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return CommandSupport.error(sender, "Could not stop spectating: " + ex.getMessage());
            }
            CommandSupport.send(sender, "No longer spectating");
            return true;
        }
        if (args == null || args.length < 1 || args.length > 2) {
            return CommandSupport.usage(sender, this);
        }
        final String targetToken = args[0];
        final Player[] targetBox = new Player[1];
        final String targetError = resolveOne(sender, targetToken, "target", targetBox);
        if (targetError != null) {
            return CommandSupport.error(sender, targetError);
        }
        final Player target = targetBox[0];
        final Player spectator;
        if (args.length == 2) {
            final Player[] playerBox = new Player[1];
            final String playerError = resolveOne(sender, args[1], "player", playerBox);
            if (playerError != null) {
                return CommandSupport.error(sender, playerError);
            }
            spectator = playerBox[0];
        } else {
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /" + name() + " from the console.");
            }
            spectator = CommandSupport.targetPlayer(self);
        }
        if (CommandSupport.samePlayer(target, spectator)) {
            return CommandSupport.error(sender, "Cannot spectate yourself");
        }
        if (spectator.getGameMode() != GameMode.SPECTATOR) {
            return CommandSupport.error(sender, spectator.getName()
                    + " is not in spectator mode");
        }
        if (ExecuteCommand.sourceDimension(spectator) != ExecuteCommand.sourceDimension(target)) {
            return CommandSupport.error(sender, "Cannot spectate a player in another dimension");
        }
        try {
            spectator.setSpectatorTarget(target);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return CommandSupport.error(sender, "Could not spectate " + target.getName() + ": "
                    + ex.getMessage());
        }
        final String reply = "Now spectating " + target.getName()
                + (CommandSupport.samePlayer(spectator, self) ? "" : " (as " + spectator.getName() + ")");
        CommandSupport.send(sender, reply);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 1) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if (args.length == 2) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }

    /** 供测试/诊断：目标 token 归一化（仅用于日志，不改变语义）。 */
    static String normalizeToken(final String token) {
        return token == null ? "" : token.trim().toLowerCase(Locale.ROOT);
    }
}
