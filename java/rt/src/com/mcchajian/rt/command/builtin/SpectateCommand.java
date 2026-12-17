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
 * <p><b>本运行时边界（如实）</b>：{@code target} 由本运行时的选择器层解析 —— 仅支持在线玩家
 * （{@code @s}/{@code @p}/{@code @a}/{@code @r}/名字/UUID）；{@code @e} 等实体选择器与生物目标不支持
 * （选择器层未实现实体过滤），会明确报错而不是伪装选中。旁观者自身/目标离开由正常退服路径清理；
 * 没有"停止旁观"的独立子命令（与原版一致：通过再次 {@code /spectate} 切目标或离开旁观模式/重生）。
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
        return "/spectate <target> [player]";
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
        out[0] = found.get(0);
        return null;
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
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
            final Player self = CommandSupport.senderPlayer(sender);
            if (self == null) {
                return CommandSupport.error(sender,
                        "You must specify a player when running /" + name() + " from the console.");
            }
            spectator = self;
        }
        if (target == spectator) {
            return CommandSupport.error(sender, "You cannot spectate yourself");
        }
        if (spectator.getGameMode() != GameMode.SPECTATOR) {
            return CommandSupport.error(sender, "Player " + spectator.getName()
                    + " is not in spectator mode");
        }
        try {
            spectator.setSpectatorTarget(target);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return CommandSupport.error(sender, "Could not spectate " + target.getName() + ": "
                    + ex.getMessage());
        }
        final String reply = "Now spectating " + target.getName()
                + ((spectator == sender) ? "" : " (as " + spectator.getName() + ")");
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
