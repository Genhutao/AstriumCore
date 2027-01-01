package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.command.CommandResults;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.command.CommandSender;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

/** Ordered integer scoreboard math. Stage values so a later zero divisor cannot leave a partial write. */
final class ScoreOperations {
    private ScoreOperations() {}

    static final List<String> SIGNS = List.of("=", "+=", "-=", "*=", "/=", "%=", "<", ">", "><");
    private static final int MAX_PAIRS = 65_536;

    private static final class Cell {
        int value;
        boolean dirty;

        Cell(Objective objective, String entry) {
            var score = ScoreHolders.existing(objective, entry);
            value = score == null ? 0 : score.getScore();
            dirty = score == null && objective.isModifiable();
        }

        void set(int next) {
            value = next;
            dirty = true;
        }
    }

    private static Cell[] cells(Objective objective, List<String> holders, Map<String, Cell> plan) {
        Cell[] values = new Cell[holders.size()];
        for (int i = 0; i < values.length; ++i) {
            String name = holders.get(i);
            values[i] = plan.computeIfAbsent(name, id -> new Cell(objective, id));
        }
        return values;
    }

    private static void write(Objective objective, Map<String, Cell> plan) {
        for (var entry : plan.entrySet()) {
            Cell cell = entry.getValue();
            if (cell.dirty) objective.getScore(entry.getKey()).setScore(cell.value);
        }
    }

    static boolean run(CommandSender sender, Scoreboard board, String[] args) {
        if (args.length != 7) return CommandSupport.error(sender,
                "Usage: /scoreboard players operation <targets> <objective> <operation> <sources> <sourceObjective>");
        String sign = args[4];
        if (!SIGNS.contains(sign)) return CommandSupport.error(sender, "Invalid operation: " + sign);
        Objective left = board.getObjective(args[3]), right = board.getObjective(args[6]);
        if (left == null || right == null) return CommandSupport.error(sender,
                "Unknown scoreboard objective: " + (left == null ? args[3] : args[6]));
        if (!left.isModifiable() || ("><".equals(sign) && !right.isModifiable())) {
            return CommandSupport.error(sender, "Cannot modify a read-only scoreboard objective: "
                    + (!left.isModifiable() ? args[3] : args[6]));
        }
        try {
            var targets = ScoreHolders.resolve(sender, board, args[2]);
            var sources = ScoreHolders.resolve(sender, board, args[5]);
            if (targets.isEmpty() || sources.isEmpty()) return CommandSupport.error(sender,
                    "No score holder matched " + (targets.isEmpty() ? args[2] : args[5]));
            if ((long) targets.size() * sources.size() > MAX_PAIRS) return CommandSupport.error(sender,
                    "Scoreboard operation exceeds " + MAX_PAIRS + " target-source pairs");
            var targetPlan = new LinkedHashMap<String, Cell>();
            var sourcePlan = left == right ? targetPlan : new LinkedHashMap<String, Cell>();
            Cell[] to = cells(left, targets, targetPlan);
            Cell[] from = cells(right, sources, sourcePlan);
            int result = 0;
            for (Cell target : to) {
                for (Cell source : from) {
                    int a = target.value, b = source.value;
                    if (b == 0 && ("/=".equals(sign) || "%=".equals(sign))) {
                        return CommandSupport.error(sender, "Cannot divide by zero");
                    }
                    target.set(switch (sign) {
                        case "=" -> b;
                        case "+=" -> a + b;
                        case "-=" -> a - b;
                        case "*=" -> a * b;
                        case "/=" -> Math.floorDiv(a, b);
                        case "%=" -> Math.floorMod(a, b);
                        case "<" -> Math.min(a, b);
                        case ">" -> Math.max(a, b);
                        case "><" -> { source.set(a); yield b; }
                        default -> throw new AssertionError(sign);
                    });
                }
                result += target.value;
            }
            write(left, targetPlan);
            if (sourcePlan != targetPlan) write(right, sourcePlan);
            CommandResults.report(result);
            CommandSupport.send(sender, to.length == 1
                    ? "Set " + targets.getFirst() + "'s score on '" + left.getName() + "' to " + to[0].value
                    : "Updated " + to.length + " scores on '" + left.getName() + "' (total " + result + ")");
            return true;
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
    }
}
