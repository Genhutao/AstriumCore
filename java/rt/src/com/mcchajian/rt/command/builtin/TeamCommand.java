package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;

import org.bukkit.ChatColor;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import com.mcchajian.rt.chat.ComponentJson;
import com.mcchajian.rt.chat.MessageBridge;
import com.mcchajian.rt.chat.MessageWire;
import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.command.ResourceJson;
import net.kyori.adventure.text.Component;

/**
 * {@code /team ...} —— 真实管理主计分板队伍（{@code McTeam} + 0x6B/0x67 包）。
 *
 * <p><b>真实路径</b>：{@code Server#getScoreboardManager().getMainScoreboard()} 的
 * {@code registerNewTeam/getTeam}；{@code Team.addEntry/removeEntry/setPrefix/
 * setSuffix/setColor/setAllowFriendlyFire/setOption/unregister} 均为 {@code McTeam}
 * 真实实现，每次变更由 {@code McScoreboard.onTeamChanged} 发
 * {@code set_player_team(0x6B)} 包。
 *
 * <p>成员使用计分板名称。玩家使用名字，非玩家实体使用 UUID。
 * 先解析全部目标，再批量加入或离开。保留早期 option 和带队名的 leave 写法。
 *
 * <p>权限：{@code minecraft.command.team}（默认 OP）。
 */
public final class TeamCommand implements BuiltinCommand {

    private static final List<String> ACTIONS = List.of(
            "add", "remove", "list", "join", "leave", "empty", "modify",
            "prefix", "suffix", "color", "friendlyfire", "option");
    private static final List<String> MODIFIERS = List.of(
            "displayName", "color", "friendlyFire", "seeFriendlyInvisibles", "nametagVisibility",
            "deathMessageVisibility", "collisionRule", "prefix", "suffix");
    private static final List<String> COLORS = List.of(
            "black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray",
            "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white", "reset");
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
        return "/team <add|remove|list|join|leave|empty|modify|prefix|suffix|color|friendlyfire|option> ...";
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
            case "modify":
                return modify(sender, board, args);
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
            Component display = args.length > 2 ? component(join(args, 2)) : null;
            final Team team = board.registerNewTeam(name);
            if (display != null) team.displayName(display);
            CommandResults.report(board.getTeams().size());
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
        CommandResults.report(board.getTeams().size());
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
            CommandResults.report(members.size());
            CommandSupport.send(sender, "Team '" + team.getName() + "': display='"
                    + team.getDisplayName() + "', prefix='" + team.getPrefix() + "', suffix='"
                    + team.getSuffix() + "', color=" + team.getColor().name()
                    + ", friendlyFire=" + team.allowFriendlyFire()
                    + ", seeFriendlyInvisibles=" + team.canSeeFriendlyInvisibles()
                    + ", nametagVisibility=" + team.getOption(Team.Option.NAME_TAG_VISIBILITY)
                    + ", collisionRule=" + team.getOption(Team.Option.COLLISION_RULE)
                    + ", deathMessageVisibility=" + team.getOption(Team.Option.DEATH_MESSAGE_VISIBILITY)
                    + ", members=" + members);
            return true;
        }
        final List<String> names = new ArrayList<>();
        for (final Team team : board.getTeams()) {
            names.add(team.getName() + "(" + team.getSize() + ")");
        }
        CommandResults.report(names.size());
        if (names.isEmpty()) {
            CommandSupport.send(sender, "There are no teams");
        } else {
            CommandSupport.send(sender, "There are " + names.size() + " team(s): "
                    + String.join(", ", names));
        }
        return true;
    }

    private static boolean join(CommandSender sender, Scoreboard board, String[] args) {
        if (args.length < 2) return CommandSupport.error(sender, "Usage: /team join <team> [members]");
        Team team = board.getTeam(args[1]);
        if (team == null) return CommandSupport.error(sender, "Unknown team: " + args[1]);
        try {
            Set<String> targets;
            if (args.length == 2) {
                var self = CommandSupport.senderPlayer(sender);
                if (self == null) return CommandSupport.error(sender, "A player or explicit team member is required");
                targets = Set.of(self.getName());
            } else {
                targets = resolveTargets(sender, board, args, 2);
            }
            team.addEntries(targets);
            CommandResults.report(targets.size());
            if (targets.size() <= 8) {
                for (String target : targets) {
                    CommandSupport.send(sender, "Added " + target + " to team '" + team.getName() + "'");
                }
            } else {
                CommandSupport.send(sender, "Added " + targets.size() + " members to team '" + team.getName() + "'");
            }
            return true;
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
    }

    private static boolean leave(CommandSender sender, Scoreboard board, String[] args) {
        if (args.length < 2) return CommandSupport.error(sender, "Usage: /team leave <members>");
        // The old form selects a particular source team. Never evict unrelated members.
        Team required = args.length > 2 ? board.getTeam(args[1]) : null;
        if (args.length > 2 && required == null) {
            return CommandSupport.error(sender, "Unknown team: " + args[1]);
        }
        try {
            var targets = resolveTargets(sender, board, args, required == null ? 1 : 2);
            var groups = new LinkedHashMap<Team, List<String>>();
            for (String target : targets) {
                var current = board.getEntryTeam(target);
                if (current != null && (required == null || required.equals(current))) {
                    groups.computeIfAbsent(current, ignored -> new ArrayList<>()).add(target);
                }
            }
            if (groups.isEmpty()) {
                String where = required == null ? "any team" : "team '" + required.getName() + "'";
                return CommandSupport.error(sender, "Player " + targets.iterator().next() + " is not in " + where);
            }
            int removed = 0;
            for (var group : groups.entrySet()) {
                Team team = group.getKey();
                List<String> members = group.getValue();
                team.removeEntries(members);
                removed += members.size();
                if (targets.size() <= 8) {
                    for (String member : members) {
                        CommandSupport.send(sender, "Removed " + member + " from team '" + team.getName() + "'");
                    }
                }
            }
            if (targets.size() > 8) CommandSupport.send(sender, "Removed " + removed + " team members");
            CommandResults.report(removed);
            return true;
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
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
        team.removeEntries(entries);
        CommandResults.report(entries.size());
        CommandSupport.send(sender, "Emptied team '" + team.getName() + "' (removed "
                + entries.size() + " member(s))");
        return true;
    }

    private static Component component(String text) {
        // Keep plain legacy prefixes such as [VIP]. Quoted strings, objects and
        // component arrays use the bounded JSON reader and the actual wire codec.
        boolean json = text.startsWith("{") || text.startsWith("\"");
        if (text.startsWith("[")) {
            String rest = text.substring(1).stripLeading();
            json = rest.startsWith("{") || rest.startsWith("\"") || rest.startsWith("[");
        }
        if (json) ResourceJson.parse(text, "team", "text");
        Component value = json ? ComponentJson.fromJson(text) : MessageBridge.legacyComponent(text);
        MessageWire.componentNbt(value);
        return value;
    }

    private static boolean modify(CommandSender sender, Scoreboard board, String[] args) {
        if (args.length < 4) return CommandSupport.error(sender, "Usage: /team modify <team> <option> <value>");
        Team team = board.getTeam(args[1]);
        if (team == null) return CommandSupport.error(sender, "Unknown team: " + args[1]);
        String key = CommandSupport.lower(args[2]);
        if ("displayname".equals(key) || "prefix".equals(key) || "suffix".equals(key)) {
            return text(sender, team, key, join(args, 3));
        }
        if (args.length != 4) return CommandSupport.error(sender, "Expected one value for " + args[2]);
        String value = args[3];
        return switch (key) {
            case "color" -> color(sender, board, new String[]{key, args[1], value});
            case "friendlyfire", "seefriendlyinvisibles" -> bool(sender, team, key, value);
            case "nametagvisibility", "deathmessagevisibility", "collisionrule" -> option(sender, board, args);
            default -> CommandSupport.error(sender, "Unknown team option: " + args[2]);
        };
    }

    private static boolean text(CommandSender sender, Team team, String key, String raw) {
        try {
            Component value = component(raw);
            switch (key) {
                case "displayname" -> team.displayName(value);
                case "prefix" -> team.prefix(value);
                case "suffix" -> team.suffix(value);
                default -> throw new IllegalArgumentException("Unknown team option: " + key);
            }
            CommandSupport.send(sender, "Set " + key + " of team '" + team.getName()
                    + "' to '" + ComponentJson.plain(value) + "'");
            return true;
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to set " + key + ": " + ex.getMessage());
        }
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
        return text(sender, team, what, join(args, 2));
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
            if (chatColor == ChatColor.RESET) team.color(null);
            else team.setColor(chatColor);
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
        return bool(sender, team, "friendlyfire", args[2]);
    }

    private static boolean bool(CommandSender sender, Team team, String key, String raw) {
        if (!"true".equalsIgnoreCase(raw) && !"false".equalsIgnoreCase(raw)) {
            return CommandSupport.error(sender, "Invalid " + key + " value: " + raw + " (expected true|false)");
        }
        boolean value = Boolean.parseBoolean(raw);
        if ("friendlyfire".equals(key)) team.setAllowFriendlyFire(value);
        else team.setCanSeeFriendlyInvisibles(value);
        CommandSupport.send(sender, "Set " + key + " of team '" + team.getName() + "' to " + value);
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
        if ("modify".equalsIgnoreCase(args[0])
                && !optionValues(optionName).stream().anyMatch(valueToken::equalsIgnoreCase)) {
            return CommandSupport.error(sender, "Unknown team option value: " + args[3]
                    + " (expected " + String.join("|", optionValues(optionName)) + ")");
        }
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

    private static List<String> optionValues(String key) {
        return switch (key) {
            case "nametagvisibility", "deathmessagevisibility" ->
                    List.of("always", "never", "hideForOtherTeams", "hideForOwnTeam");
            case "collisionrule" -> List.of("always", "never", "pushOtherTeams", "pushOwnTeam");
            case "friendlyfire", "seefriendlyinvisibles" -> List.of("true", "false");
            case "color" -> COLORS;
            default -> List.of();
        };
    }

    private static Set<String> resolveTargets(CommandSender sender, Scoreboard board, String[] args, int from) {
        Set<String> targets = new LinkedHashSet<>();
        for (int i = from; i < args.length; i++) {
            var matches = ScoreHolders.resolve(sender, board, args[i]);
            if (matches.isEmpty()) throw new IllegalArgumentException("No entity was found matching " + args[i]);
            targets.addAll(matches);
        }
        return targets;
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
        if ("modify".equals(action)) {
            if (args.length == 2) return board == null ? List.of() : teamNames(board);
            if (args.length == 3) return MODIFIERS;
            if (args.length == 4) return optionValues(CommandSupport.lower(args[2]));
            return List.of();
        }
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
                if ("join".equals(action)) return board == null ? List.of() : teamNames(board);
                Set<String> names = new LinkedHashSet<>(CommandSupport.tabPlayerTargets(sender));
                if (board != null) {
                    names.addAll(teamNames(board));
                    for (Team team : board.getTeams()) names.addAll(team.getEntries());
                }
                return List.copyOf(names);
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
                return COLORS;
            }
        }
        return List.of();
    }
}
