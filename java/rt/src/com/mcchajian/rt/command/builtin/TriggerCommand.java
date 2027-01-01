package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.command.CommandResults;
import java.util.ArrayList;
import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

/**
 * {@code /trigger <objective> [add|set <value>]} —— 玩家触发计分板 trigger 目标。
 *
 * <p>游戏命令使用主计分板，不受插件给玩家设置的显示板影响。
 * 每次成功触发消耗一次授权，重新调用需管理员执行 scoreboard players enable。
 * 无参数时加一，指定 add 或 set 时需要整数。
 *
 * <p>权限：{@code minecraft.command.trigger}（默认所有人）。
 */
public final class TriggerCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "trigger";
    }

    @Override
    public String permission() {
        return "minecraft.command.trigger";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/trigger <objective> [add|set <value>]";
    }

    @Override
    public String description() {
        return "触发计分板 trigger 目标（真实改分）";
    }

    private static Scoreboard board(CommandSender sender) {
        var server = CommandSupport.server(sender);
        var manager = server == null ? null : server.getScoreboardManager();
        return manager == null ? null : manager.getMainScoreboard();
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 1 || args.length > 3) {
            return CommandSupport.usage(sender, this);
        }
        final Player player = CommandSupport.senderPlayer(sender);
        if (player == null) {
            return CommandSupport.error(sender, "Only players can use /" + name() + ".");
        }
        Scoreboard board = board(sender);
        if (board == null) {
            return CommandSupport.error(sender, "Scoreboard is unavailable for " + player.getName());
        }
        final Objective objective = board.getObjective(args[0]);
        if (objective == null) {
            return CommandSupport.error(sender, "Unknown scoreboard objective: " + args[0]);
        }
        if (!"trigger".equalsIgnoreCase(objective.getCriteria())) {
            return CommandSupport.error(sender, "Objective '" + args[0]
                    + "' is not a trigger objective (criteria=" + objective.getCriteria() + ")");
        }
        if (!objective.isModifiable()) {
            return CommandSupport.error(sender, "Objective '" + args[0] + "' is read-only.");
        }
        String action = "add";
        int value = 1;
        if (args.length >= 2) {
            action = CommandSupport.lower(args[1]);
            if (!"add".equals(action) && !"set".equals(action)) {
                return CommandSupport.error(sender, "Unknown trigger action: " + args[1]
                        + " (expected add|set)");
            }
        }
        if (args.length == 2) return CommandSupport.usage(sender, this);
        if (args.length == 3) {
            final Integer parsed = CommandSupport.parseInt(args[2]);
            if (parsed == null) {
                return CommandSupport.error(sender, "Invalid trigger value: " + args[2]);
            }
            value = parsed.intValue();
        }
        final Score score = ScoreHolders.existing(objective, player.getName());
        if (score == null || !score.isTriggerable()) {
            return CommandSupport.error(sender, "Trigger is not enabled: " + args[0]);
        }
        final int current = score.getScore();
        final long next = "set".equals(action) ? (long) value : (long) current + (long) value;
        if (next > Integer.MAX_VALUE || next < Integer.MIN_VALUE) {
            return CommandSupport.error(sender, "Trigger value out of integer range: " + next);
        }
        try {
            score.setScore((int) next);
            score.setTriggerable(false);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to trigger objective '" + args[0]
                    + "': " + ex.getMessage());
        }
        CommandResults.report((int) next);
        CommandSupport.send(sender, "Triggered objective '" + objective.getName() + "' for "
                + player.getName() + ": " + current + " -> " + next);
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            final Player player = CommandSupport.senderPlayer(sender);
            if (player == null) {
                return List.of();
            }
            final Scoreboard board = board(sender);
            if (board == null) {
                return List.of();
            }
            final List<String> names = new ArrayList<>();
            for (final Objective objective : board.getObjectives()) {
                if (objective != null && "trigger".equalsIgnoreCase(objective.getCriteria())) {
                    Score score = ScoreHolders.existing(objective, player.getName());
                    if (score != null && score.isTriggerable()) names.add(objective.getName());
                }
            }
            return names;
        }
        if (args.length == 2) {
            return List.of("add", "set");
        }
        return List.of();
    }
}
