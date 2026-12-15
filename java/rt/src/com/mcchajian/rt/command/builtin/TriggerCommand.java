package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

/**
 * {@code /trigger <objective> [add|set] [value]} —— 玩家触发计分板 trigger 目标。
 *
 * <p><b>真实路径</b>：读取玩家当前计分板（{@link Player#getScoreboard()}）的
 * {@link Objective}，要求 criteria 为 {@code trigger} 且可写，然后用
 * {@link Objective#getScore(String)} + {@link Score#setScore(int)} 真实改分
 * （{@code McScore} / {@code McScoreboard} 同步下发 0x6C 更新）。
 *
 * <p>语义对齐 vanilla：无 {@code add|set} 时默认 {@code add 1}；只给 action 时 value
 * 默认 1。发送者必须是玩家；控制台明确报错。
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
        return "/trigger <objective> [add|set] [value]";
    }

    @Override
    public String description() {
        return "触发计分板 trigger 目标（真实改分）";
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
        Scoreboard board = player.getScoreboard();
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
        if (args.length == 3) {
            final Integer parsed = CommandSupport.parseInt(args[2]);
            if (parsed == null) {
                return CommandSupport.error(sender, "Invalid trigger value: " + args[2]);
            }
            value = parsed.intValue();
        }
        final Score score = objective.getScore(player.getName());
        final int current = score.isScoreSet() ? score.getScore() : 0;
        final long next = "set".equals(action) ? (long) value : (long) current + (long) value;
        if (next > Integer.MAX_VALUE || next < Integer.MIN_VALUE) {
            return CommandSupport.error(sender, "Trigger value out of integer range: " + next);
        }
        try {
            score.setScore((int) next);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to trigger objective '" + args[0]
                    + "': " + ex.getMessage());
        }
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
            final Scoreboard board = player.getScoreboard();
            if (board == null) {
                return List.of();
            }
            final List<String> names = new ArrayList<>();
            for (final Objective objective : board.getObjectives()) {
                if (objective != null && "trigger".equalsIgnoreCase(objective.getCriteria())) {
                    names.add(objective.getName());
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
