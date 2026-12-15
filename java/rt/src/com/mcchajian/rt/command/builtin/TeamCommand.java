package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.ChatColor;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * {@code /team ...} —— 真实管理主计分板队伍（{@code McTeam} + 0x6B/0x67 包）。
 *
 * <p><b>真实路径</b>：{@code Server#getScoreboardManager().getMainScoreboard()} 的
 * {@code registerNewTeam/getTeam}；{@code Team.addEntry/removeEntry/setPrefix/
 * setSuffix/setColor/setAllowFriendlyFire/setOption/unregister} 均为 {@code McTeam}
 * 真实实现，每次变更由 {@code McScoreboard.onTeamChanged} 发
 * {@code set_player_team(0x6B)} 包。
 *
 * <p>子命令：{@code add <name> [displayName...]}、{@code remove <name>}、
 * {@code list [team]}、{@code join <team> <targets>}、{@code leave <team> <targets>}、
 * {@code empty <team>}、{@code prefix|suffix <team> <text...>}、{@code color <team> <color>}、
 * {@code friendlyfire <team> <true|false>}、{@code option <team> <option> <value>}。
 * 与 vanilla 一致：玩家已在队伍中时 {@code join} 报错（需先 {@code leave}）。
 *
 * <p>权限：{@code minecraft.command.team}（默认 OP）。
 */
public final class TeamCommand implements BuiltinCommand {

    private static final List<String> ACTIONS = List.of(
            "add", "remove", "list", "join", "leave", "empty",
            "prefix", "suffix", "color", "friendlyfire", "option");
    private static final List<String> OPTIONS = List.of(
            "nametagvisibility", "collisionrule", "deathmessagevisibility");
    private static final List<String> OPTION_VALUES = List.of(
            "always", "never", "forOtherTeams", "forOwnTeam");

    @Override
    public String name() {
        return "team";
    }

    @Override
    public String permission() {
        return "minecraft.command.team";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/team <add|remove|list|join|leave|empty|prefix|suffix|color|friendlyfire|option> ...";
    }

    @Override
    public String description() {
        return "管理计分板队伍与成员（真实 0x6B/0x67 包）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final Server server = CommandSupport.server(sender);
        if (server == null || server.getScoreboardManager() == null) {
            return CommandSupport.error(sender, "Scoreboard is unavailable.");
        }
        final Scoreboard board = server.getScoreboardManager().getMainScoreboard();
        if (board == null) {
            return CommandSupport.error(sender, "Main scoreboard is unavailable.");
        }
        final String action = CommandSupport.lower(args[0]);
        switch (action) {
            case "add":
                return add(sender, board, args);
            case "remove":
                return remove(sender, board, args);
            case "list":
                return list(sender, board, args);
            case "join":
                return join(sender, board, args);
            case "leave":
                return leave(sender, board, args);
            case "empty":
                return empty(sender, board, args);
            case "prefix":
            case "suffix":
                return prefixSuffix(sender, board, args, "prefix".equals(action));
            case "color":
                return color(sender, board, args);
            case "friendlyfire":
                return friendlyFire(sender, board, args);
            case "option":
                return option(sender, board, args);
            default:
                return CommandSupport.error(sender, "Unknown team action: " + args[0]
                        + " (expected " + String.join("|", ACTIONS) + ")");
        }
    }

    private static boolean add(final CommandSender sender, final Scoreboard board,
                               final String[] args) {
        if (args.length < 2) {
            return CommandSupport.error(sender, "Usage: /team add <name> [displayName...]");
        }
        final String name = args[1];
        if (board.getTeam(name) != null) {
            return CommandSupport.error(sender, "Team '" + name + "' already exists");
        }
        try {
            final Team team = board.registerNewTeam(name);
            if (args.length > 2) {
                team.setDisplayName(join(args, 2));
            }
            CommandSupport.send(sender, "Added team '" + name + "'"
                    + (args.length > 2 ? " with display name '" + team.getDisplayName() + "'" : ""));
            return true;
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to add team '" + name + "': "
                    + ex.getMessage());
        }
    }

    private static boolean remove(final CommandSender sender, final Scoreboard board,
                                  final String[] args) {
        if (args.length != 2) {
            return CommandSupport.error(sender, "Usage: /team remove <name>");
        }
        final Team team = board.getTeam(args[1]);
        if (team == null) {
            return CommandSupport.error(sender, "Unknown team: " + args[1]);
        }
        try {
            team.unregister();
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to remove team '" + args[1] + "': "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Removed team '" + args[1] + "'");
        return true;
    }

    private static boolean list(final CommandSender sender, final Scoreboard board,
                                final String[] args) {
        if (args.length > 2) {
            return CommandSupport.error(sender, "Usage: /team list [team]");
        }
        if (args.length == 2) {
            final Team team = board.getTeam(args[1]);
            if (team == null) {
                return CommandSupport.error(sender, "Unknown team: " + args[1]);
            }
            final List<String> members = new ArrayList<>(team.getEntries());
            CommandSupport.send(sender, "Team '" + team.getName() + "': display='"
                    + team.getDisplayName() + "', prefix='" + team.getPrefix() + "', suffix='"
                    + team.getSuffix() + "', color=" + team.getColor().name()
                    + ", friendlyFire=" + team.allowFriendlyFire() + ", members=" + members);
            return true;
        }
        final List<String> names = new ArrayList<>();
        for (final Team team : board.getTeams()) {
            names.add(team.getName() + "(" + team.getSize() + ")");
        }
        if (names.isEmpty()) {
            CommandSupport.send(sender, "There are no teams");
        } else {
            CommandSupport.send(sender, "There are " + names.size() + " team(s): "
                    + String.join(", ", names));
        }
        return true;
    }

    private static boolean join(final CommandSender sender, final Scoreboard board,
                                final String[] args) {
        if (args.length < 3) {
            return CommandSupport.error(sender, "Usage: /team join <team> <targets>");
        }
        final Team team = board.getTeam(args[1]);
        if (team == null) {
            return CommandSupport.error(sender, "Unknown team: " + args[1]);
        }
        final List<Player> targets = resolveTargets(sender, args, 2);
        if (targets == null) {
            return false;
        }
        if (targets.isEmpty()) {
            return CommandSupport.error(sender, "No player was found matching " + join(args, 2));
        }
        int added = 0;
        for (final Player target : targets) {
            final Team existing = board.getEntryTeam(target.getName());
            if (existing != null) {
                if (existing.getName().equals(team.getName())) {
                    CommandSupport.send(sender, "Player " + target.getName()
                            + " is already in team '" + team.getName() + "'");
                } else {
                    CommandSupport.error(sender, "Player " + target.getName()
                            + " is already in team '" + existing.getName()
                            + "' (use /team leave first)");
                }
                continue;
            }
            try {
                team.addEntry(target.getName());
                added++;
                CommandSupport.send(sender, "Added " + target.getName() + " to team '"
                        + team.getName() + "'");
            } catch (RuntimeException ex) {
                CommandSupport.error(sender, "Unable to add " + target.getName()
                        + " to team '" + team.getName() + "': " + ex.getMessage());
            }
        }
        return added > 0;
    }

    private static boolean leave(final CommandSender sender, final Scoreboard board,
                                 final String[] args) {
        if (args.length < 3) {
            return CommandSupport.error(sender, "Usage: /team leave <team> <targets>");
        }
        final Team team = board.getTeam(args[1]);
        if (team == null) {
            return CommandSupport.error(sender, "Unknown team: " + args[1]);
        }
        final List<Player> targets = resolveTargets(sender, args, 2);
        if (targets == null) {
            return false;
        }
        if (targets.isEmpty()) {
            return CommandSupport.error(sender, "No player was found matching " + join(args, 2));
        }
        int removed = 0;
        for (final Player target : targets) {
            if (!team.hasEntry(target.getName())) {
                CommandSupport.error(sender, "Player " + target.getName()
                        + " is not in team '" + team.getName() + "'");
                continue;
            }
            team.removeEntry(target.getName());
            removed++;
            CommandSupport.send(sender, "Removed " + target.getName() + " from team '"
                    + team.getName() + "'");
        }
        return removed > 0;
    }

    private static boolean empty(final CommandSender sender, final Scoreboard board,
                                 final String[] args) {
        if (args.length != 2) {
            return CommandSupport.error(sender, "Usage: /team empty <team>");
        }
        final Team team = board.getTeam(args[1]);
        if (team == null) {
            return CommandSupport.error(sender, "Unknown team: " + args[1]);
        }
        final List<String> entries = new ArrayList<>(team.getEntries());
        for (final String entry : entries) {
            team.removeEntry(entry);
        }
        CommandSupport.send(sender, "Emptied team '" + team.getName() + "' (removed "
                + entries.size() + " member(s))");
        return true;
    }

    private static boolean prefixSuffix(final CommandSender sender, final Scoreboard board,
                                        final String[] args, final boolean prefix) {
        final String what = prefix ? "prefix" : "suffix";
        if (args.length < 3) {
            return CommandSupport.error(sender, "Usage: /team " + what
                    + " <team> <" + what + "...>");
        }
        final Team team = board.getTeam(args[1]);
        if (team == null) {
            return CommandSupport.error(sender, "Unknown team: " + args[1]);
        }
        final String text = join(args, 2);
        try {
            if (prefix) {
                team.setPrefix(text);
            } else {
                team.setSuffix(text);
            }
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to set " + what + ": "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Set " + what + " of team '" + team.getName()
                + "' to '" + text + "'");
        return true;
    }

    private static boolean color(final CommandSender sender, final Scoreboard board,
                                 final String[] args) {
        if (args.length != 3) {
            return CommandSupport.error(sender, "Usage: /team color <team> <color>");
        }
        final Team team = board.getTeam(args[1]);
        if (team == null) {
            return CommandSupport.error(sender, "Unknown team: " + args[1]);
        }
        final String raw = CommandSupport.lower(args[2]);
        final ChatColor chatColor;
        if ("reset".equals(raw)) {
            chatColor = ChatColor.RESET;
        } else {
            try {
                chatColor = ChatColor.valueOf(raw.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return CommandSupport.error(sender, "Unknown color: " + args[2]);
            }
        }
        try {
            team.setColor(chatColor);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to set team color: " + ex.getMessage());
        }
        CommandSupport.send(sender, "Set color of team '" + team.getName() + "' to "
                + chatColor.name().toLowerCase(Locale.ROOT));
        return true;
    }

    private static boolean friendlyFire(final CommandSender sender, final Scoreboard board,
                                        final String[] args) {
        if (args.length != 3) {
            return CommandSupport.error(sender,
                    "Usage: /team friendlyfire <team> <true|false>");
        }
        final Team team = board.getTeam(args[1]);
        if (team == null) {
            return CommandSupport.error(sender, "Unknown team: " + args[1]);
        }
        final String raw = CommandSupport.lower(args[2]);
        if (!"true".equals(raw) && !"false".equals(raw)) {
            return CommandSupport.error(sender, "Invalid friendlyfire value: " + args[2]
                    + " (expected true|false)");
        }
        final boolean allow = "true".equals(raw);
        try {
            team.setAllowFriendlyFire(allow);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to set friendlyfire: "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Set friendlyfire of team '" + team.getName() + "' to "
                + allow);
        return true;
    }

    private static boolean option(final CommandSender sender, final Scoreboard board,
                                  final String[] args) {
        if (args.length != 4) {
            return CommandSupport.error(sender,
                    "Usage: /team option <team> <nametagvisibility|collisionrule|"
                            + "deathmessagevisibility> <value>");
        }
        final Team team = board.getTeam(args[1]);
        if (team == null) {
            return CommandSupport.error(sender, "Unknown team: " + args[1]);
        }
        final String optionName = CommandSupport.lower(args[2]);
        final Team.Option option;
        switch (optionName) {
            case "nametagvisibility":
                option = Team.Option.NAME_TAG_VISIBILITY;
                break;
            case "collisionrule":
                option = Team.Option.COLLISION_RULE;
                break;
            case "deathmessagevisibility":
                option = Team.Option.DEATH_MESSAGE_VISIBILITY;
                break;
            default:
                return CommandSupport.error(sender, "Unknown team option: " + args[2]
                        + " (expected " + String.join("|", OPTIONS) + ")");
        }
        final String valueToken = CommandSupport.lower(args[3]);
        final Team.OptionStatus status;
        switch (valueToken) {
            case "always":
                status = Team.OptionStatus.ALWAYS;
                break;
            case "never":
                status = Team.OptionStatus.NEVER;
                break;
            case "forotherteams":
            case "hideforotherteams":
            case "pushotherteams":
                status = Team.OptionStatus.FOR_OTHER_TEAMS;
                break;
            case "forownteam":
            case "hideforownteam":
            case "pushownteam":
                status = Team.OptionStatus.FOR_OWN_TEAM;
                break;
            default:
                return CommandSupport.error(sender, "Unknown team option value: " + args[3]
                        + " (expected always|never|forOtherTeams|forOwnTeam)");
        }
        try {
            team.setOption(option, status);
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to set team option: "
                    + ex.getMessage());
        }
        CommandSupport.send(sender, "Set option " + optionName + " of team '" + team.getName()
                + "' to " + valueToken);
        return true;
    }

    /** 解析 args[from..] 每个 token 为在线玩家；任一 selector 越权/不支持时返回 null（已报错）。 */
    private static List<Player> resolveTargets(final CommandSender sender, final String[] args,
                                               final int from) {
        final List<Player> out = new ArrayList<>();
        for (int i = from; i < args.length; i++) {
            try {
                out.addAll(CommandSupport.playerTargets(sender, args[i]));
            } catch (IllegalArgumentException ex) {
                CommandSupport.error(sender, ex.getMessage());
                return null;
            }
        }
        return out;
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

    private static List<String> teamNames(final Scoreboard board) {
        final List<String> names = new ArrayList<>();
        for (final Team team : board.getTeams()) {
            names.add(team.getName());
        }
        return names;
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
            return ACTIONS;
        }
        final String action = CommandSupport.lower(args[0]);
        if ("option".equals(action)) {
            if (args.length == 2) {
                return board == null ? List.of() : teamNames(board);
            }
            if (args.length == 3) {
                return OPTIONS;
            }
            if (args.length == 4) {
                return OPTION_VALUES;
            }
            return List.of();
        }
        if ("friendlyfire".equals(action)) {
            if (args.length == 2) {
                return board == null ? List.of() : teamNames(board);
            }
            if (args.length == 3) {
                return List.of("true", "false");
            }
            return List.of();
        }
        if ("join".equals(action) || "leave".equals(action)) {
            if (args.length == 2) {
                return board == null ? List.of() : teamNames(board);
            }
            if (args.length >= 3) {
                return CommandSupport.tabPlayerTargets(sender);
            }
            return List.of();
        }
        if ("list".equals(action) || "remove".equals(action) || "empty".equals(action)
                || "prefix".equals(action) || "suffix".equals(action)
                || "color".equals(action)) {
            if (args.length == 2) {
                return board == null ? List.of() : teamNames(board);
            }
            if ("color".equals(action) && args.length == 3) {
                return List.of("black", "dark_blue", "dark_green", "dark_aqua", "dark_red",
                        "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua",
                        "red", "light_purple", "yellow", "white", "reset");
            }
        }
        return List.of();
    }
}
