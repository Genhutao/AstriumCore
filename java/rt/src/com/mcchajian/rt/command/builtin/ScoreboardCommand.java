package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

import com.mcchajian.rt.command.CommandResults;

/**
 * {@code /scoreboard ...} —— 真实操作主计分板（{@code McScoreboard} / {@code McObjective}）。
 *
 * <p><b>真实路径</b>：{@code Server#getScoreboardManager().getMainScoreboard()} 的
 * {@code registerNewObjective / getObjective / getScores / resetScores} 与
 * {@code McScore.setScore}；每次变更由 {@code McScoreboard} 发真实包
 * （0x68 set_objective / 0x60 set_display_objective / 0x6C set_score / 0x4D reset_score）。
 *
 * <p>子命令：{@code objectives add|remove|list|setdisplay}、
 * {@code players set|add|remove|get|reset|list}；{@code teams ...} 转发到
 * {@link TeamCommand}（/team 同一执行器）。
 *
 * <p>权限：{@code minecraft.command.scoreboard}（默认 OP）。
 */
public final class ScoreboardCommand implements BuiltinCommand {

    private static final List<String> OBJECTIVE_ACTIONS =
            List.of("add", "remove", "list", "setdisplay");
    private static final List<String> PLAYER_ACTIONS =
            List.of("set", "add", "remove", "get", "reset", "list");
    private static final List<String> SLOTS = List.of("list", "sidebar", "below_name");

    @Override
    public String name() {
        return "scoreboard";
    }

    @Override
    public String permission() {
        return "minecraft.command.scoreboard";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/scoreboard objectives <add|remove|list|setdisplay> ..."
                + " | /scoreboard players <set|add|remove|get|reset|list> ..."
                + " | /scoreboard teams ...";
    }

    @Override
    public String description() {
        return "操作主计分板目标/分数/队伍（真实 0x68/0x60/0x6C/0x4D 包）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final Scoreboard board = mainBoard(sender);
        if (board == null) {
            return false;
        }
        final String group = CommandSupport.lower(args[0]);
        switch (group) {
            case "objectives":
                return objectives(sender, board, args);
            case "players":
                return players(sender, board, args);
            case "teams": {
                final String[] rest = new String[args.length - 1];
                System.arraycopy(args, 1, rest, 0, rest.length);
                return new TeamCommand().execute(sender, "team", rest);
            }
            default:
                return CommandSupport.error(sender, "Unknown scoreboard subcommand: " + args[0]
                        + " (expected objectives|players|teams)");
        }
    }

    private static Scoreboard mainBoard(final CommandSender sender) {
        final Server server = CommandSupport.server(sender);
        if (server == null || server.getScoreboardManager() == null) {
            CommandSupport.error(sender, "Scoreboard is unavailable.");
            return null;
        }
        final Scoreboard board = server.getScoreboardManager().getMainScoreboard();
        if (board == null) {
            CommandSupport.error(sender, "Main scoreboard is unavailable.");
        }
        return board;
    }

    // ---------------------------------------------------------------- objectives

    private static boolean objectives(final CommandSender sender, final Scoreboard board,
                                      final String[] args) {
        if (args.length < 2) {
            return CommandSupport.error(sender,
                    "Usage: /scoreboard objectives <add|remove|list|setdisplay> ...");
        }
        final String action = CommandSupport.lower(args[1]);
        switch (action) {
            case "add": {
                if (args.length < 4) {
                    return CommandSupport.error(sender,
                            "Usage: /scoreboard objectives add <name> <criteria> [displayName]");
                }
                final String name = args[2];
                if (name == null || name.isEmpty()) {
                    return CommandSupport.error(sender, "Objective name cannot be empty");
                }
                if (board.getObjective(name) != null) {
                    return CommandSupport.error(sender, "An objective of name '" + name
                            + "' already exists");
                }
                final String criteria = args[3];
                final String displayName = (args.length > 4) ? join(args, 4) : name;
                try {
                    final Objective created = board.registerNewObjective(name, criteria,
                            displayName);
                    CommandSupport.send(sender, "Added objective '" + created.getName()
                            + "' with criteria '" + criteria + "'");
                    return true;
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Unable to add objective '" + name
                            + "': " + ex.getMessage());
                }
            }
            case "remove": {
                if (args.length != 3) {
                    return CommandSupport.error(sender,
                            "Usage: /scoreboard objectives remove <name>");
                }
                final Objective objective = board.getObjective(args[2]);
                if (objective == null) {
                    return CommandSupport.error(sender,
                            "Unknown scoreboard objective: " + args[2]);
                }
                try {
                    objective.unregister();
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Unable to remove objective '"
                            + args[2] + "': " + ex.getMessage());
                }
                CommandSupport.send(sender, "Removed objective '" + args[2] + "'");
                return true;
            }
            case "list": {
                if (args.length != 2) {
                    return CommandSupport.error(sender, "Usage: /scoreboard objectives list");
                }
                final List<String> out = new ArrayList<>();
                for (final Objective objective : board.getObjectives()) {
                    out.add(objective.getName() + "(" + objective.getCriteria() + ")");
                }
                if (out.isEmpty()) {
                    CommandSupport.send(sender, "There are no objectives");
                } else {
                    CommandSupport.send(sender, "There are " + out.size()
                            + " objective(s): " + String.join(", ", out));
                }
                return true;
            }
            case "setdisplay": {
                if (args.length < 3 || args.length > 4) {
                    return CommandSupport.error(sender,
                            "Usage: /scoreboard objectives setdisplay <list|sidebar|below_name>"
                                    + " [objective]");
                }
                final DisplaySlot slot = parseSlot(args[2]);
                if (slot == null) {
                    return CommandSupport.error(sender, "Unknown display slot: " + args[2]
                            + " (expected list|sidebar|below_name)");
                }
                if (args.length == 3) {
                    board.clearSlot(slot);
                    CommandSupport.send(sender, "Cleared display slot "
                            + slot.name().toLowerCase(Locale.ROOT));
                    return true;
                }
                final Objective objective = board.getObjective(args[3]);
                if (objective == null) {
                    return CommandSupport.error(sender,
                            "Unknown scoreboard objective: " + args[3]);
                }
                try {
                    objective.setDisplaySlot(slot);
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Unable to set display slot: "
                            + ex.getMessage());
                }
                CommandSupport.send(sender, "Set display slot "
                        + slot.name().toLowerCase(Locale.ROOT) + " to objective '"
                        + objective.getName() + "'");
                return true;
            }
            default:
                return CommandSupport.error(sender, "Unknown scoreboard objectives action: "
                        + args[1] + " (expected add|remove|list|setdisplay)");
        }
    }

    // ---------------------------------------------------------------- players

    private static boolean players(final CommandSender sender, final Scoreboard board,
                                   final String[] args) {
        if (args.length < 2) {
            return CommandSupport.error(sender,
                    "Usage: /scoreboard players <set|add|remove|get|reset|list> ...");
        }
        final String action = CommandSupport.lower(args[1]);
        switch (action) {
            case "set":
            case "add":
            case "remove": {
                if (args.length != 5) {
                    return CommandSupport.error(sender, "Usage: /scoreboard players " + action
                            + " <targets> <objective> <score>");
                }
                final Objective objective = board.getObjective(args[3]);
                if (objective == null) {
                    return CommandSupport.error(sender,
                            "Unknown scoreboard objective: " + args[3]);
                }
                final Integer value = CommandSupport.parseInt(args[4]);
                if (value == null) {
                    return CommandSupport.error(sender, "Invalid score: " + args[4]);
                }
                final List<String> entries = resolveEntries(sender, args[2]);
                if (entries == null || entries.isEmpty()) {
                    return false;
                }
                int changed = 0;
                for (final String entry : entries) {
                    try {
                        final Score score = objective.getScore(entry);
                        final int current = score.isScoreSet() ? score.getScore() : 0;
                        final long next;
                        if ("set".equals(action)) {
                            next = value.intValue();
                        } else if ("add".equals(action)) {
                            next = (long) current + (long) value.intValue();
                        } else {
                            next = (long) current - (long) value.intValue();
                        }
                        if (next > Integer.MAX_VALUE || next < Integer.MIN_VALUE) {
                            CommandSupport.error(sender, "Score out of integer range for "
                                    + entry + ": " + next);
                            continue;
                        }
                        score.setScore((int) next);
                        changed++;
                        if ("set".equals(action)) {
                            CommandSupport.send(sender, "Set " + entry + "'s score on '"
                                    + objective.getName() + "' to " + next);
                        } else if ("add".equals(action)) {
                            CommandSupport.send(sender, "Added " + value + " to " + entry
                                    + "'s score on '" + objective.getName() + "' (now " + next
                                    + ")");
                        } else {
                            CommandSupport.send(sender, "Removed " + value + " from " + entry
                                    + "'s score on '" + objective.getName() + "' (now " + next
                                    + ")");
                        }
                    } catch (RuntimeException ex) {
                        CommandSupport.error(sender, "Unable to update score for " + entry
                                + " on '" + objective.getName() + "': " + ex.getMessage());
                    }
                }
                return changed > 0;
            }
            case "get": {
                if (args.length != 4) {
                    return CommandSupport.error(sender,
                            "Usage: /scoreboard players get <target> <objective>");
                }
                final Objective objective = board.getObjective(args[3]);
                if (objective == null) {
                    return CommandSupport.error(sender,
                            "Unknown scoreboard objective: " + args[3]);
                }
                final String entry = args[2];
                final Score score = objective.getScore(entry);
                if (!score.isScoreSet()) {
                    CommandResults.report(0);
                    CommandSupport.send(sender, "Score for " + entry + " on '"
                            + objective.getName() + "' is not set");
                } else {
                    CommandResults.report(score.getScore());
                    CommandSupport.send(sender, "Score for " + entry + " on '"
                            + objective.getName() + "' is " + score.getScore());
                }
                return true;
            }
            case "reset": {
                if (args.length < 3 || args.length > 4) {
                    return CommandSupport.error(sender,
                            "Usage: /scoreboard players reset <targets> [objective]");
                }
                final List<String> entries = resolveEntries(sender, args[2]);
                if (entries == null || entries.isEmpty()) {
                    return false;
                }
                int reset = 0;
                if (args.length == 4) {
                    final Objective objective = board.getObjective(args[3]);
                    if (objective == null) {
                        return CommandSupport.error(sender,
                                "Unknown scoreboard objective: " + args[3]);
                    }
                    for (final String entry : entries) {
                        final Score score = objective.getScore(entry);
                        if (score.isScoreSet()) {
                            score.resetScore();
                            reset++;
                            CommandSupport.send(sender, "Reset score for " + entry + " on '"
                                    + objective.getName() + "'");
                        } else {
                            CommandSupport.send(sender, "Score for " + entry + " on '"
                                    + objective.getName() + "' is not set");
                        }
                    }
                } else {
                    for (final String entry : entries) {
                        final int before = board.getScores(entry).size();
                        board.resetScores(entry);
                        reset += before;
                        CommandSupport.send(sender, "Reset all scores for " + entry
                                + " (" + before + " score(s))");
                    }
                }
                return reset > 0 || !entries.isEmpty();
            }
            case "list": {
                if (args.length > 3) {
                    return CommandSupport.error(sender,
                            "Usage: /scoreboard players list [target]");
                }
                if (args.length == 3) {
                    final String entry = args[2];
                    final List<String> out = new ArrayList<>();
                    for (final Score score : board.getScores(entry)) {
                        out.add(score.getObjective().getName() + "=" + score.getScore());
                    }
                    CommandSupport.send(sender, "Scores for " + entry + ": "
                            + (out.isEmpty() ? "(none)" : String.join(", ", out)));
                    return true;
                }
                final List<String> entries = new ArrayList<>(board.getEntries());
                if (entries.isEmpty()) {
                    CommandSupport.send(sender, "There are no tracked entries");
                } else {
                    CommandSupport.send(sender, "There are " + entries.size()
                            + " tracked entry(ies): " + String.join(", ", entries));
                }
                return true;
            }
            default:
                return CommandSupport.error(sender, "Unknown scoreboard players action: "
                        + args[1] + " (expected " + String.join("|", PLAYER_ACTIONS) + ")");
        }
    }

    /**
     * 解析目标：选择器 → 在线玩家名；普通 token → 直接作为计分板 entry（vanilla 支持
     * 离线/虚拟玩家名，真实写入同一份主计分板 entry 表）。
     */
    /**
     * round 141：{@code /execute store score} 写入 —— 把 value 写入 targets 在 objective 的分数。
     * targets 支持选择器（{@code @s}/{@code @a}/...，按分支执行者解析）与字面记分持有者名；
     * 成功返回 null，失败返回错误文本（不发送聊天）。
     */
    static String storeScore(final CommandSender resolver, final String targetsToken,
                             final String objectiveName, final int value) {
        final Server server = CommandSupport.server(resolver);
        if (server == null || server.getScoreboardManager() == null) {
            return "Scoreboard is unavailable.";
        }
        final Scoreboard board = server.getScoreboardManager().getMainScoreboard();
        if (board == null) {
            return "Main scoreboard is unavailable.";
        }
        final Objective objective = board.getObjective(objectiveName);
        if (objective == null) {
            return "Unknown scoreboard objective: " + objectiveName;
        }
        final List<String> entries = new ArrayList<>();
        if (targetsToken.startsWith("@")) {
            try {
                final List<Player> players = CommandSupport.playerTargets(resolver, targetsToken);
                if (players.isEmpty()) {
                    return "No player was found matching " + targetsToken;
                }
                for (final Player player : players) {
                    if (player != null && player.getName() != null) {
                        entries.add(player.getName());
                    }
                }
            } catch (final IllegalArgumentException ex) {
                return ex.getMessage();
            }
        } else {
            entries.add(targetsToken);
        }
        if (entries.isEmpty()) {
            return "No player was found matching " + targetsToken;
        }
        int changed = 0;
        for (final String entry : entries) {
            try {
                objective.getScore(entry).setScore(value);
                changed++;
            } catch (final RuntimeException ex) {
                return "Unable to update score for " + entry + " on '" + objective.getName()
                        + "': " + ex.getMessage();
            }
        }
        return changed > 0 ? null : "No score holder matched " + targetsToken;
    }

    private static List<String> resolveEntries(final CommandSender sender, final String token) {
        if (token == null || token.isEmpty()) {
            CommandSupport.error(sender, "Target cannot be empty");
            return null;
        }
        if (token.startsWith("@")) {
            try {
                final List<Player> players = CommandSupport.playerTargets(sender, token);
                final List<String> names = new ArrayList<>();
                for (final Player player : players) {
                    if (player != null && player.getName() != null) {
                        names.add(player.getName());
                    }
                }
                return names;
            } catch (IllegalArgumentException ex) {
                CommandSupport.error(sender, ex.getMessage());
                return null;
            }
        }
        return List.of(token);
    }

    private static DisplaySlot parseSlot(final String raw) {
        switch (CommandSupport.lower(raw)) {
            case "list":
                return DisplaySlot.PLAYER_LIST;
            case "sidebar":
                return DisplaySlot.SIDEBAR;
            case "below_name":
            case "belowname":
                return DisplaySlot.BELOW_NAME;
            default:
                return null;
        }
    }

    private static String join(final String[] args, final int from) {
        final StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(args[i] == null ? "" : args[i]);
        }
        return sb.toString();
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        final Server server = CommandSupport.server(sender);
        final Scoreboard board = (server == null || server.getScoreboardManager() == null)
                ? null : server.getScoreboardManager().getMainScoreboard();
        if (args.length == 1) {
            return List.of("objectives", "players", "teams");
        }
        final String group = CommandSupport.lower(args[0]);
        if (args.length == 2) {
            if ("objectives".equals(group)) {
                return OBJECTIVE_ACTIONS;
            }
            if ("players".equals(group)) {
                return PLAYER_ACTIONS;
            }
            if ("teams".equals(group)) {
                return List.of("add", "remove", "list", "join", "leave", "empty",
                        "prefix", "suffix", "color", "friendlyfire", "option");
            }
            return List.of();
        }
        if (board == null) {
            return List.of();
        }
        if ("objectives".equals(group) && args.length == 3) {
            return List.of("remove", "setdisplay").contains(CommandSupport.lower(args[1]))
                    ? objectiveNames(board) : List.of();
        }
        if ("objectives".equals(group) && args.length == 4) {
            if ("setdisplay".equalsIgnoreCase(args[1])) {
                return SLOTS;
            }
            if ("remove".equalsIgnoreCase(args[1])) {
                return objectiveNames(board);
            }
        }
        if ("players".equals(group) && args.length == 3) {
            return List.of("get", "reset", "list").contains(CommandSupport.lower(args[1]))
                    ? CommandSupport.tabPlayerTargets(sender) : List.of();
        }
        if ("players".equals(group) && args.length == 4) {
            if ("set".equalsIgnoreCase(args[1]) || "add".equalsIgnoreCase(args[1])
                    || "remove".equalsIgnoreCase(args[1]) || "get".equalsIgnoreCase(args[1])) {
                return objectiveNames(board);
            }
            if ("reset".equalsIgnoreCase(args[1])) {
                return objectiveNames(board);
            }
        }
        return List.of();
    }

    private static List<String> objectiveNames(final Scoreboard board) {
        final List<String> names = new ArrayList<>();
        for (final Objective objective : board.getObjectives()) {
            names.add(objective.getName());
        }
        return names;
    }
}
