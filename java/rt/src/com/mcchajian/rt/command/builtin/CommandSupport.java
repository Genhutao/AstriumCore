package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.command.CapturingCommandSender;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * 内置命令执行器的共用工具：权限拒绝文案、usage/错误输出、目标玩家解析、
 * 世界解析、数字解析、参数补全候选。
 *
 * <p>所有数据源都是运行时真实对象（{@code Server#getOnlinePlayers()}、
 * {@code Server#getWorlds()}、玩家的 {@code getWorld()}），不在本类里缓存或编造。
 *
 * <p>手写真实实现（命令执行子系统 P1-13）。
 */
public final class CommandSupport {

    /**
     * 无权限提示（P1-13 判据要求的原文；与 Bukkit {@code Command} 默认提示首句一致）。
     */
    static final String PERMISSION_DENIED =
            "I'm sorry, but you do not have permission to perform this command.";

    /** 参数位补全最多返回的玩家名（与补全层上限同量级，防止大服务器撑爆包）。 */
    private static final int MAX_PLAYER_SUGGESTIONS = 100;

    private CommandSupport() {
    }

    // ---------------------------------------------------------------- 输出

    /** 发送一行消息（null 消息忽略）。 */
    static void send(final CommandSender sender, final String message) {
        if (sender != null && message != null) {
            sender.sendMessage(message);
        }
    }

    /** 发送 usage 并返回 {@code false}（命令执行器的"用法错误"返回约定）。 */
    static boolean usage(final CommandSender sender, final BuiltinCommand command) {
        send(sender, "Usage: " + command.usage());
        return false;
    }

    /** 发送明确错误并返回 {@code false}。 */
    static boolean error(final CommandSender sender, final String message) {
        send(sender, message);
        return false;
    }

    // ---------------------------------------------------------------- 发送者/世界

    /** 发送者若是玩家则返回之，否则 null（控制台）。 */
    static Player senderPlayer(final CommandSender sender) {
        return (sender instanceof Player) ? (Player) sender : null;
    }

    /** Peel only runtime-owned wrappers. Never look a player up by name for packet delivery. */
    public static Player targetPlayer(Player target) {
        while (true) {
            final Player unwrapped = CapturingCommandSender.unwrapPlayer(ExecuteCommand.actualPlayer(target));
            if (unwrapped == target) return target;
            target = unwrapped;
        }
    }

    static boolean samePlayer(final Player first, final Player second) {
        if (first == null || second == null) return false;
        return first == second || targetPlayer(first) == targetPlayer(second)
                || first.getUniqueId().equals(second.getUniqueId());
    }

    static McPlayer networkPlayer(final Player target) {
        return targetPlayer(target) instanceof McPlayer live ? live : null;
    }

    static int networkId(final Player target) {
        final McPlayer player = networkPlayer(target);
        return player == null ? 0 : player.getNetworkEntityId();
    }

    /** 宿主服务器（{@code sender.getServer()} 优先，回退 {@link Bukkit#getServer()}）。 */
    static Server server(final CommandSender sender) {
        final Server fromSender = (sender != null) ? sender.getServer() : null;
        return (fromSender != null) ? fromSender : Bukkit.getServer();
    }

    /**
     * 命令作用的世界：玩家 → 自己所在世界；控制台 → 服务器的第一个世界。
     *
     * @return 世界；运行时没有世界时返回 null（调用方明确报错，不编造坐标）
     */
    static World world(final CommandSender sender) {
        final World world = sourceWorld(sender);
        return ExecuteCommand.commandWorld(sender, world);
    }

    /** An explicit native dimension must never borrow the original world's block accessors. */
    static World inDimension(final World source, final int dimension) {
        if (!(source instanceof McWorld live) || live.dimensionId() == dimension) return source;
        return BukkitBridge.world(dimension);
    }

    private static World sourceWorld(final CommandSender sender) {
        final Player player = senderPlayer(sender);
        if (player != null) {
            final World w = player.getWorld();
            if (w != null) {
                return w;
            }
        }
        final Server s = server(sender);
        if (s == null) {
            return null;
        }
        final List<World> worlds = s.getWorlds();
        return (worlds == null || worlds.isEmpty()) ? null : worlds.get(0);
    }

    /** Read an execution limit once per command tree, never once per target or function line. */
    public static int commandLimit(final CommandSender sender, final String rule, final int fallback) {
        try {
            final World world = world(sender);
            if (world == null) return fallback;
            final String value = world.getGameRuleValue(rule);
            if (value != null) return Math.max(0, Integer.parseInt(value.trim()));
        } catch (final UnsupportedOperationException | NumberFormatException unavailable) {
            // Standalone tests can run without a loaded level.dat.
        }
        return fallback;
    }

    // ---------------------------------------------------------------- 目标解析

    /**
     * Bukkit plugin query. Paper parses with overridePermissions=true and returns a mutable,
     * detached list. Player command dispatch must still use playerTargets or EntityQueries.find.
     */
    public static List<org.bukkit.entity.Entity> selectEntities(CommandSender sender, String selector) {
        if (selector == null) throw new IllegalArgumentException("selector cannot be null");
        if (sender == null) throw new IllegalArgumentException("CommandSender sender cannot be null");
        if (selector.isEmpty() || selector.length() > 8192 || !selector.equals(selector.strip())) {
            throw new IllegalArgumentException("Invalid entity selector");
        }
        List<? extends org.bukkit.entity.Entity> selected;
        if (selector.charAt(0) == '@') {
            String token = selector.length() == 2 ? selector + "[]" : selector;
            selected = token.startsWith("@e") || token.startsWith("@n")
                    ? PlayerSelector.entities(sender, token) : PlayerSelector.parse(token).select(sender);
        } else {
            String token = selector;
            if (token.charAt(0) == '\'' || token.charAt(0) == '"') {
                token = ((com.mcchajian.rt.inventory.Nbt.StringTag) com.mcchajian.rt.command.Snbt.parse(token)).value();
            } else if (!token.matches("[a-zA-Z0-9_.+\\-]+")) {
                throw new IllegalArgumentException("Spurious trailing data in selector: " + selector);
            }
            if (token.isEmpty() || token.charAt(0) == '@' || (token.length() > 16 && (token.length() != 36
                    || !token.matches("[0-9A-Fa-f]{8}-(?:[0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12}")))) {
                throw new IllegalArgumentException("Invalid player name or UUID: " + selector);
            }
            selected = EntityQueries.find(sender, token);
        }
        var result = new ArrayList<org.bukkit.entity.Entity>(selected.size());
        for (var entity : selected) result.add(entity instanceof Player player ? targetPlayer(player) : entity);
        return result;
    }

    public static boolean canUseSelectors(final CommandSender sender) {
        return sender != null && sender.hasPermission("minecraft.command.selector");
    }

    /**
     * 按名字查在线玩家（精确名，大小写敏感，与 Bukkit {@code Server#getPlayer(String)} 一致）。
     *
     * @return 在线玩家；不存在返回 null
     */
    static Player onlinePlayer(final CommandSender sender, final String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        final Server s = server(sender);
        if (s == null) {
            return null;
        }
        // Bukkit 语义：精确名字匹配（getPlayer 内部就是 getName().equals）。
        // 匹配不到返回 null，由调用方明确报 "Player not found"（不做模糊匹配、不编造玩家）。
        return s.getPlayer(name);
    }

    private static final List<String> PLAYER_SELECTORS = List.of("@a", "@p", "@r", "@s");

    /** Resolve online names, UUIDs and bare or filtered player selectors. */
    static List<Player> playerTargets(final CommandSender sender, final String target) {
        if (!target.startsWith("@")) {
            final Player named = onlinePlayer(sender, target);
            if (named != null) {
                return List.of(named);
            }
            final Server server = server(sender);
            if (server != null && target.length() == 36) {
                try {
                    final Player byId = server.getPlayer(UUID.fromString(target));
                    if (byId != null) {
                        return List.of(byId);
                    }
                } catch (IllegalArgumentException ignored) {
                    // The token is neither an online player name nor a UUID.
                }
            }
            return List.of();
        }
        if (!canUseSelectors(sender)) {
            throw new IllegalArgumentException("You do not have permission to use entity selectors.");
        }
        if (!PLAYER_SELECTORS.contains(target)) return PlayerSelector.parse(target).select(sender);
        final Player player = senderPlayer(sender);
        if ("@s".equals(target)) {
            return player == null ? List.of() : List.of(player);
        }
        final Server server = server(sender);
        final Collection<? extends Player> online = server == null ? List.of() : server.getOnlinePlayers();
        if (online.isEmpty() || "@a".equals(target)) {
            return List.copyOf(online);
        }
        if ("@r".equals(target)) {
            int index = ThreadLocalRandom.current().nextInt(online.size());
            if (online instanceof List<? extends Player> list) return List.of(list.get(index));
            for (Player candidate : online) if (index-- == 0) return List.of(candidate);
            return List.of();
        }
        final Location source = ExecuteCommand.commandOrigin(sender);
        final World world = source == null ? world(sender) : null;
        final Location origin = world == null ? source : world.getSpawnLocation();
        if (origin == null) {
            throw new IllegalArgumentException("Cannot resolve @p without a command source position.");
        }
        // Vanilla computes the distance using coordinates even when players are in different worlds.
        Player selected = null;
        double best = 0;
        for (Player candidate : online) {
            double distance = PlayerSelector.distanceSquared(candidate, origin.getX(), origin.getY(), origin.getZ());
            if (selected == null || Double.compare(distance, best) < 0) {
                selected = candidate;
                best = distance;
            }
        }
        return selected == null ? List.of() : List.of(selected);
    }

    static boolean isPlayerTargetSyntax(final CommandSender sender, final String target) {
        if (!target.startsWith("@")) return !target.isEmpty();
        if (!canUseSelectors(sender)) return false;
        if (PLAYER_SELECTORS.contains(target)) return true;
        try {
            PlayerSelector.parse(target);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static List<String> tabPlayerTargets(final CommandSender sender) {
        final List<String> names = tabPlayers(sender);
        if (!canUseSelectors(sender)) {
            return names;
        }
        final List<String> candidates = new ArrayList<>(PLAYER_SELECTORS);
        candidates.addAll(names);
        return candidates;
    }

    /** 在线玩家名快照（真实 {@code Server#getOnlinePlayers()}，按名字排序）。 */
    static List<String> playerNames(final CommandSender sender) {
        final Server s = server(sender);
        if (s == null) {
            return Collections.emptyList();
        }
        final List<String> names = new ArrayList<>();
        for (final Player player : s.getOnlinePlayers()) {
            final String name = (player == null) ? null : player.getName();
            if (name != null && !name.isEmpty()) {
                names.add(name);
            }
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    /** 参数位补全：在线玩家名（最多 {@value #MAX_PLAYER_SUGGESTIONS} 条）。 */
    static List<String> tabPlayers(final CommandSender sender) {
        final List<String> names = playerNames(sender);
        if (names.size() <= MAX_PLAYER_SUGGESTIONS) {
            return names;
        }
        return names.subList(0, MAX_PLAYER_SUGGESTIONS);
    }

    // ---------------------------------------------------------------- 数字解析

    /** 解析 double；非法/非有限值（NaN/Infinity）返回 null。 */
    static Double parseDouble(final String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        try {
            final double value = Double.parseDouble(token);
            return Double.isFinite(value) ? Double.valueOf(value) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** 解析 long；非法返回 null。 */
    static Long parseLong(final String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        try {
            return Long.valueOf(Long.parseLong(token));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** 解析 int；非法返回 null。 */
    static Integer parseInt(final String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(token));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** 小写化（{@link Locale#ENGLISH}，命令/参数解析统一口径）。 */
    static String lower(final String value) {
        return (value == null) ? "" : value.toLowerCase(Locale.ENGLISH);
    }
}
