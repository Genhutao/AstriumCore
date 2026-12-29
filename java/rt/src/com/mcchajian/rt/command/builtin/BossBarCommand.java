package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.NamespacedKey;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.KeyedBossBar;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.boss.BossRegistry;
import com.mcchajian.rt.boss.McKeyedBossBar;

/**
 * {@code /bossbar ...} —— 真实管理 Keyed BossBar（BossRegistry + 0x09 包）。
 *
 * <p><b>真实路径</b>：{@link BossRegistry#createKeyed} / {@link BossRegistry#removeBossBar}
 * 维护真实 keyed bar；{@link McKeyedBossBar#setTitle/setColor/setStyle/setProgress/
 * setVisible/addPlayer/removePlayer} 通过 {@code BossWire} 向真实连接发
 * {@code boss_event(0x09)} ADD/REMOVE/UPDATE 包。命令自身只保存 vanilla 的
 * {@code max}（Bukkit BossBar 只暴露 0..1 progress；默认 max=100，value 由
 * progress×max 换算，都是真实下发值）。
 *
 * <p>子命令：{@code add <id> <name...>}、{@code remove <id>}、{@code list}、
 * {@code get <id> <value|max|name|color|style|visible|players>}、
 * {@code set <id> <name|title|color|style|value|max|visible|players> <value...>}。
 *
 * <p>权限：{@code minecraft.command.bossbar}（默认 OP）。
 */
public final class BossBarCommand implements BuiltinCommand {

    private static final List<String> PROPERTIES = List.of(
            "value", "max", "name", "color", "style", "visible", "players");
    private static final List<String> COLORS = List.of(
            "pink", "blue", "red", "green", "yellow", "purple", "white");
    private static final List<String> STYLES = List.of(
            "solid", "segmented_6", "segmented_10", "segmented_12", "segmented_20");

    /** vanilla max 值（进程内状态；bar 的 progress 才是客户端可见真值）。 */
    private static final Map<String, Integer> MAX_BY_KEY = new ConcurrentHashMap<>();

    @Override
    public String name() {
        return "bossbar";
    }

    @Override
    public String permission() {
        return "minecraft.command.bossbar";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/bossbar <add|remove|list|get|set> ...";
    }

    @Override
    public String description() {
        return "管理 Keyed BossBar（真实 0x09 Boss Event 包）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String action = CommandSupport.lower(args[0]);
        switch (action) {
            case "add":
                return add(sender, args);
            case "remove":
                return remove(sender, args);
            case "list":
                return list(sender, args);
            case "get":
                return get(sender, args);
            case "set":
                return set(sender, args);
            default:
                return CommandSupport.error(sender, "Unknown bossbar action: " + args[0]
                        + " (expected add|remove|list|get|set)");
        }
    }

    // ---------------------------------------------------------------- add/remove/list

    private static boolean add(final CommandSender sender, final String[] args) {
        if (args.length < 3) {
            return usage(sender);
        }
        final NamespacedKey key = parseKey(args[1]);
        if (key == null) {
            return CommandSupport.error(sender, "Invalid bossbar id: " + args[1]);
        }
        if (BossRegistry.instance().bossBar(key) != null) {
            return CommandSupport.error(sender, "A bossbar with id '" + key + "' already exists");
        }
        final String title = join(args, 2);
        try {
            final KeyedBossBar bar = BossRegistry.instance().createKeyed(key, title,
                    BarColor.WHITE, BarStyle.SOLID);
            bar.setProgress(0.0d);
            MAX_BY_KEY.put(key.toString(), Integer.valueOf(100));
            CommandSupport.send(sender, "Created bossbar '" + key + "' with title '" + title
                    + "' (max=100, value=0; use /bossbar set " + key + " players <targets>)");
            return true;
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Unable to create bossbar '" + key + "': "
                    + ex.getMessage());
        }
    }

    private static boolean remove(final CommandSender sender, final String[] args) {
        if (args.length != 2) {
            return usage(sender);
        }
        final NamespacedKey key = parseKey(args[1]);
        if (key == null) {
            return CommandSupport.error(sender, "Invalid bossbar id: " + args[1]);
        }
        if (!BossRegistry.instance().removeBossBar(key)) {
            return CommandSupport.error(sender, "No bossbar exists with id '" + key + "'");
        }
        MAX_BY_KEY.remove(key.toString());
        CommandSupport.send(sender, "Removed bossbar '" + key + "'");
        return true;
    }

    private static boolean list(final CommandSender sender, final String[] args) {
        if (args.length != 1) {
            return usage(sender);
        }
        final List<String> ids = new ArrayList<>();
        final java.util.Iterator<KeyedBossBar> it = BossRegistry.instance().bossBars();
        while (it.hasNext()) {
            final KeyedBossBar bar = it.next();
            if (bar != null) {
                ids.add(String.valueOf(bar.getKey()));
            }
        }
        if (ids.isEmpty()) {
            CommandSupport.send(sender, "There are no bossbars");
        } else {
            CommandSupport.send(sender, "There are " + ids.size() + " bossbar(s): "
                    + String.join(", ", ids));
        }
        return true;
    }

    // ---------------------------------------------------------------- get

    private static boolean get(final CommandSender sender, final String[] args) {
        if (args.length != 3) {
            return usage(sender);
        }
        final NamespacedKey key = parseKey(args[1]);
        if (key == null) {
            return CommandSupport.error(sender, "Invalid bossbar id: " + args[1]);
        }
        final McKeyedBossBar bar = bar(sender, key);
        if (bar == null) {
            return false;
        }
        final String property = CommandSupport.lower(args[2]);
        final String value;
        switch (property) {
            case "value":
                value = Integer.toString(currentValue(bar, key));
                break;
            case "max":
                value = Integer.toString(maxOf(key));
                break;
            case "name":
            case "title":
                value = bar.getTitle();
                break;
            case "color":
                value = bar.getColor().name().toLowerCase(Locale.ROOT);
                break;
            case "style":
                value = bar.getStyle().name().toLowerCase(Locale.ROOT);
                break;
            case "visible":
                value = Boolean.toString(bar.isVisible());
                break;
            case "players": {
                final List<String> names = new ArrayList<>();
                for (final Player p : bar.getPlayers()) {
                    if (p != null) {
                        names.add(p.getName());
                    }
                }
                names.sort(String.CASE_INSENSITIVE_ORDER);
                value = names.isEmpty() ? "(none)" : String.join(", ", names);
                break;
            }
            default:
                return CommandSupport.error(sender, "Unknown bossbar property: " + args[2]
                        + " (expected " + String.join("|", PROPERTIES) + ")");
        }
        CommandSupport.send(sender, "Bossbar '" + key + "' " + property + " = " + value);
        return true;
    }

    // ---------------------------------------------------------------- set

    private static boolean set(final CommandSender sender, final String[] args) {
        if (args.length < 3) {
            return usage(sender);
        }
        final NamespacedKey key = parseKey(args[1]);
        if (key == null) {
            return CommandSupport.error(sender, "Invalid bossbar id: " + args[1]);
        }
        final McKeyedBossBar bar = bar(sender, key);
        if (bar == null) {
            return false;
        }
        final String property = CommandSupport.lower(args[2]);
        switch (property) {
            case "name":
            case "title": {
                if (args.length < 4) {
                    return usage(sender);
                }
                final String title = join(args, 3);
                bar.setTitle(title);
                CommandSupport.send(sender, "Set name of bossbar '" + key + "' to '" + title + "'");
                return true;
            }
            case "color": {
                if (args.length != 4) {
                    return usage(sender);
                }
                final BarColor color = parseEnum(BarColor.class, args[3]);
                if (color == null) {
                    return CommandSupport.error(sender, "Unknown bossbar color: " + args[3]
                            + " (expected " + String.join("|", COLORS) + ")");
                }
                bar.setColor(color);
                CommandSupport.send(sender, "Set color of bossbar '" + key + "' to "
                        + color.name().toLowerCase(Locale.ROOT));
                return true;
            }
            case "style": {
                if (args.length != 4) {
                    return usage(sender);
                }
                final BarStyle style = parseEnum(BarStyle.class, args[3]);
                if (style == null) {
                    return CommandSupport.error(sender, "Unknown bossbar style: " + args[3]
                            + " (expected " + String.join("|", STYLES) + ")");
                }
                bar.setStyle(style);
                CommandSupport.send(sender, "Set style of bossbar '" + key + "' to "
                        + style.name().toLowerCase(Locale.ROOT));
                return true;
            }
            case "value": {
                if (args.length != 4) {
                    return usage(sender);
                }
                final Integer newValue = CommandSupport.parseInt(args[3]);
                final int max = maxOf(key);
                if (newValue == null || newValue.intValue() < 0 || newValue.intValue() > max) {
                    return CommandSupport.error(sender, "Invalid bossbar value: " + args[3]
                            + " (expected 0.." + max + ")");
                }
                try {
                    bar.setProgress((double) newValue.intValue() / (double) max);
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Unable to set value: " + ex.getMessage());
                }
                CommandSupport.send(sender, "Set value of bossbar '" + key + "' to "
                        + newValue + " (max " + max + ")");
                return true;
            }
            case "max": {
                if (args.length != 4) {
                    return usage(sender);
                }
                final Integer newMax = CommandSupport.parseInt(args[3]);
                if (newMax == null || newMax.intValue() < 1) {
                    return CommandSupport.error(sender, "Invalid bossbar max: " + args[3]
                            + " (expected an integer >= 1)");
                }
                final int previousValue = currentValue(bar, key);
                final int value = Math.min(previousValue, newMax.intValue());
                MAX_BY_KEY.put(key.toString(), newMax);
                try {
                    bar.setProgress((double) value / (double) newMax.intValue());
                } catch (RuntimeException ex) {
                    return CommandSupport.error(sender, "Unable to set max: " + ex.getMessage());
                }
                CommandSupport.send(sender, "Set max of bossbar '" + key + "' to " + newMax
                        + " (value " + value + ")");
                return true;
            }
            case "visible": {
                if (args.length != 4) {
                    return usage(sender);
                }
                final Boolean visible = parseBoolean(args[3]);
                if (visible == null) {
                    return CommandSupport.error(sender, "Invalid visible value: " + args[3]
                            + " (expected true|false)");
                }
                bar.setVisible(visible.booleanValue());
                CommandSupport.send(sender, "Set visible of bossbar '" + key + "' to "
                        + visible);
                return true;
            }
            case "players": {
                if (args.length < 4) {
                    return usage(sender);
                }
                final List<Player> targets = new ArrayList<>();
                for (int i = 3; i < args.length; i++) {
                    try {
                        targets.addAll(CommandSupport.playerTargets(sender, args[i]));
                    } catch (IllegalArgumentException ex) {
                        return CommandSupport.error(sender, ex.getMessage());
                    }
                }
                if (targets.isEmpty()) {
                    return CommandSupport.error(sender,
                            "No player was found matching " + join(args, 3));
                }
                for (final Player old : new ArrayList<>(bar.getPlayers())) {
                    bar.removePlayer(old);
                }
                for (final Player target : targets) {
                    bar.addPlayer(target);
                }
                CommandSupport.send(sender, "Set players of bossbar '" + key + "' to "
                        + targets.size() + " player(s)");
                return true;
            }
            default:
                return CommandSupport.error(sender, "Unknown bossbar property: " + args[2]
                        + " (expected " + String.join("|", PROPERTIES) + ")");
        }
    }

    // ---------------------------------------------------------------- helpers

    private static boolean usage(final CommandSender sender) {
        return CommandSupport.error(sender, "Usage: /bossbar <add|remove|list|get|set> ...");
    }

    private static NamespacedKey parseKey(final String token) {
        try {
            return NamespacedKey.fromString(token);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * round 141：{@code /execute store bossbar} —— 写入 value（夹到 0..max）或 max（至少 1，
     * 当前 value 夹到新 max 内）。成功返回 null，失败返回错误文本（不发送聊天）。
     */
    static String storeBossBar(final String idToken, final boolean max, final int value) {
        final NamespacedKey key = parseKey(idToken);
        if (key == null) {
            return "Invalid bossbar id: " + idToken;
        }
        final KeyedBossBar found = BossRegistry.instance().bossBar(key);
        if (!(found instanceof McKeyedBossBar)) {
            return "No bossbar exists with id '" + key + "'";
        }
        final McKeyedBossBar bar = (McKeyedBossBar) found;
        try {
            if (max) {
                final int newMax = Math.max(1, value);
                final int oldValue = currentValue(bar, key);
                final int clamped = Math.min(oldValue, newMax);
                MAX_BY_KEY.put(key.toString(), Integer.valueOf(newMax));
                bar.setProgress((double) clamped / (double) newMax);
            } else {
                final int currentMax = maxOf(key);
                final int clamped = Math.max(0, Math.min(value, currentMax));
                bar.setProgress((double) clamped / (double) currentMax);
            }
        } catch (final RuntimeException ex) {
            return "Unable to store bossbar value: " + ex.getMessage();
        }
        return null;
    }

    private static McKeyedBossBar bar(final CommandSender sender, final NamespacedKey key) {
        final KeyedBossBar found = BossRegistry.instance().bossBar(key);
        if (found == null) {
            CommandSupport.error(sender, "No bossbar exists with id '" + key + "'");
            return null;
        }
        if (!(found instanceof McKeyedBossBar)) {
            CommandSupport.error(sender, "Bossbar '" + key + "' is not a runtime bossbar");
            return null;
        }
        return (McKeyedBossBar) found;
    }

    private static int maxOf(final NamespacedKey key) {
        final Integer max = MAX_BY_KEY.get(key.toString());
        return (max == null || max.intValue() < 1) ? 100 : max.intValue();
    }

    private static int currentValue(final McKeyedBossBar bar, final NamespacedKey key) {
        return (int) Math.round(bar.getProgress() * (double) maxOf(key));
    }

    private static <E extends Enum<E>> E parseEnum(final Class<E> type, final String raw) {
        final String token = CommandSupport.lower(raw).replace('-', '_');
        for (final E value : type.getEnumConstants()) {
            if (value.name().toLowerCase(Locale.ROOT).equals(token)) {
                return value;
            }
        }
        return null;
    }

    private static Boolean parseBoolean(final String raw) {
        final String token = CommandSupport.lower(raw);
        if ("true".equals(token)) {
            return Boolean.TRUE;
        }
        if ("false".equals(token)) {
            return Boolean.FALSE;
        }
        return null;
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
        if (args.length == 1) {
            return List.of("add", "remove", "list", "get", "set");
        }
        if (args.length == 2) {
            return "add".equalsIgnoreCase(args[0]) ? List.of() : ids();
        }
        if (args.length == 3) {
            final String action = CommandSupport.lower(args[0]);
            if ("get".equalsIgnoreCase(action) || "set".equalsIgnoreCase(action)) {
                return PROPERTIES;
            }
            return List.of();
        }
        if (args.length == 4 && "set".equalsIgnoreCase(args[0])) {
            switch (CommandSupport.lower(args[2])) {
                case "color":
                    return COLORS;
                case "style":
                    return STYLES;
                case "visible":
                    return List.of("true", "false");
                case "players":
                    return CommandSupport.tabPlayerTargets(sender);
                default:
                    return List.of();
            }
        }
        if (args.length > 4 && "set".equalsIgnoreCase(args[0])
                && "players".equalsIgnoreCase(args[2])) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        return List.of();
    }

    private static List<String> ids() {
        final List<String> ids = new ArrayList<>();
        final java.util.Iterator<KeyedBossBar> it = BossRegistry.instance().bossBars();
        while (it.hasNext()) {
            final KeyedBossBar bar = it.next();
            if (bar != null) {
                ids.add(bar.getKey().getKey());
            }
        }
        return ids;
    }
}
