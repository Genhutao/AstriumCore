package com.mcchajian.rt.command;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import org.bukkit.Server;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.PluginManager;

/**
 * 内置（vanilla / Bukkit）命令的补全数据：<b>命令名来自真实权限表</b>，参数表是静态白名单。
 *
 * <p><b>命令名数据源（不是手写猜的）</b>：本运行时给每个已知内置命令注册了
 * {@code minecraft.command.<cmd>} 与 {@code bukkit.command.<cmd>} 权限
 * （{@code com.mcchajian.rt.permission.BuiltinPermissions}，随
 * {@code SimplePluginManager} 构造注册，共 164 个名字 = 82 条命令 × 2 命名空间，
 * 另有 4 个 Bukkit 专属权限 {@code bukkit.command.plugins/timings/tps/version}）。
 * 这里从 {@link PluginManager#getPermissions()} 现场枚举、按前缀反推命令名：
 * <b>权限表里没有的名字不会被补全</b>，因此插件若新增命令权限也不会被误当成内置命令。
 *
 * <p><b>参数表（静态白名单）</b>：只覆盖参数取值是<b>固定枚举字面量</b>的命令
 * （gamemode / difficulty / weather / time / defaultgamemode / effect）。需要
 * 实体/物品/方块注册表数据源的命令（give / summon / tp / setblock ...）<b>没有</b>
 * 静态表：宁可返回空列表，也不猜候选值。
 *
 * <p><b>执行器（P1-13）</b>：命令名与参数补全现在与执行器同源——
 * {@code com.mcchajian.rt.command.builtin.BuiltinCommandRegistry} 在
 * {@code SimpleCommandMap} 默认命令表里注册真实执行器（第一批 12 个命令）；
 * 其余已知命令注册为"明确报错"的占位执行器（报告缺哪个数据源），
 * 因此补全出现过的命令执行时不再退化为 Unknown command。
 *
 * <p>手写真实实现（命令补全）：补全层只读取既有真实数据源，不新增伪造数据。
 */
public final class BuiltinCommands {

    /** vanilla 命令权限前缀（{@link Permission#getName()} 的小写形式）。 */
    public static final String MINECRAFT_PERMISSION_PREFIX = "minecraft.command.";
    /** Bukkit 专属命令权限前缀。 */
    public static final String BUKKIT_PERMISSION_PREFIX = "bukkit.command.";

    /** gamemode / defaultgamemode 的字面量（vanilla Gamemode 枚举的小写名）。 */
    private static final List<String> GAMEMODES =
            immutable("survival", "creative", "adventure", "spectator");

    /** difficulty 的字面量。 */
    private static final List<String> DIFFICULTIES =
            immutable("peaceful", "easy", "normal", "hard");

    /** weather 的字面量。 */
    private static final List<String> WEATHERS = immutable("clear", "rain", "thunder");

    /** time 的 action 字面量。 */
    private static final List<String> TIME_ACTIONS = immutable("add", "query", "set");

    /** time set 的取值（数字时间无法穷举，只补字面量）。 */
    private static final List<String> TIME_SET_VALUES =
            immutable("day", "midnight", "night", "noon");

    /** time query 的取值。 */
    private static final List<String> TIME_QUERY_VALUES =
            immutable("day", "daytime", "gametime");

    /** effect 的 action 字面量（give / clear 之后的参数需要效果注册表，不补）。 */
    private static final List<String> EFFECT_ACTIONS = immutable("clear", "give");

    /** experience / xp 的 action 字面量。 */
    private static final List<String> EXPERIENCE_ACTIONS = immutable("add", "query", "set");

    /** experience / xp 的计量单位字面量。 */
    private static final List<String> EXPERIENCE_TYPES = immutable("points", "levels");

    /** banlist 的子类型字面量。 */
    private static final List<String> BANLIST_TYPES = immutable("ips", "players");

    /** whitelist 的 action 字面量（在线/离线玩家名需要玩家数据源，不补）。 */
    private static final List<String> WHITELIST_ACTIONS =
            immutable("on", "off", "list", "add", "remove", "reload");

    /** save-all 的参数字面量。 */
    private static final List<String> SAVE_ALL_ARGS = immutable("flush");

    /** 已实现写行为的 gamerule 名（完整规则表来自 level.dat，由执行器现场枚举）。 */
    private static final List<String> GAMERULE_IMPLEMENTED =
            immutable("advance_time", "doDaylightCycle", "doWeatherCycle", "doFireTick",
                    "doMobLoot", "doMobSpawning", "randomTickSpeed", "pvp",
                    "max_block_modifications", "commandModificationBlockLimit");

    // Permission definitions are global to a manager. Never cache a sender's access here.
    private record PermissionNames(WeakReference<PluginManager> owner, long generation, List<String> names) {}
    private static volatile PermissionNames cachedNames;

    private BuiltinCommands() {
    }

    private static List<String> immutable(final String... values) {
        final List<String> out = new ArrayList<>(values.length);
        Collections.addAll(out, values);
        return Collections.unmodifiableList(out);
    }

    // ------------------------------------------------------------ 命令名

    /**
     * 从权限表枚举内置命令名（小写、去重、按字典序）。
     *
     * @param server 宿主服务器（null 时回退 {@link org.bukkit.Bukkit#getServer()}）
     * @return 内置命令名（永不为 null；无权限数据源时为空列表，不编造）
     */
    public static List<String> knownNames(final Server server) {
        return new ArrayList<>(nameView(server));
    }

    static List<String> nameView(final Server server) {
        final PluginManager manager = pluginManager(server);
        if (manager == null) return List.of();
        if (!(manager instanceof org.bukkit.plugin.SimplePluginManager)) return scanNames(manager);
        final long generation = CommandRegistry.commandGeneration();
        final var cached = cachedNames;
        if (cached != null && cached.generation == generation && cached.owner.refersTo(manager)) {
            return cached.names;
        }
        final var names = scanNames(manager);
        cachedNames = new PermissionNames(new WeakReference<>(manager), generation, names);
        return names;
    }

    private static List<String> scanNames(final PluginManager manager) {
        final Set<String> names = new TreeSet<>();
        for (final Permission permission : manager.getPermissions()) {
            if (permission == null) {
                continue;
            }
            final String name = permission.getName();
            if (name == null) {
                continue;
            }
            final String lower = name.toLowerCase(Locale.ENGLISH);
            String command = null;
            if (lower.startsWith(MINECRAFT_PERMISSION_PREFIX)) {
                command = lower.substring(MINECRAFT_PERMISSION_PREFIX.length());
            } else if (lower.startsWith(BUKKIT_PERMISSION_PREFIX)) {
                command = lower.substring(BUKKIT_PERMISSION_PREFIX.length());
            }
            // 只接受单段命令名：minecraft.command.foo.bar 这类子权限不是命令。
            if (command != null && !command.isEmpty() && command.indexOf('.') < 0) {
                names.add(command);
            }
        }
        return List.copyOf(names);
    }

    // ------------------------------------------------------------ 参数

    /**
     * 内置命令的静态参数补全。
     *
     * <p>{@code args} 是"已输入参数"，最后一个元素是正在补全的前缀（与
     * {@code TabCompleter} 的约定一致）。本方法返回<b>当前参数位</b>的全部候选
     * （不过滤前缀；过滤由调用方统一做），无静态表时返回空列表。
     *
     * @param command 命令名（大小写不敏感）
     * @param args 已输入参数（至少 1 个；null/空 → 空列表）
     * @return 候选（不可变；可能为空）
     */
    public static List<String> tabComplete(final String command, final String[] args) {
        if (command == null || args == null || args.length == 0) {
            return Collections.emptyList();
        }
        final String cmd = command.toLowerCase(Locale.ENGLISH);
        final int level = args.length;  // 正在补全第 level 个参数（1 基）
        if (level == 1) {
            switch (cmd) {
                case "gamemode":
                case "defaultgamemode":
                    return GAMEMODES;
                case "difficulty":
                    return DIFFICULTIES;
                case "weather":
                    return WEATHERS;
                case "time":
                    return TIME_ACTIONS;
                case "effect":
                    return EFFECT_ACTIONS;
                case "experience":
                case "xp":
                    return EXPERIENCE_ACTIONS;
                case "banlist":
                    return BANLIST_TYPES;
                case "whitelist":
                    return WHITELIST_ACTIONS;
                case "save-all":
                    return SAVE_ALL_ARGS;
                case "gamerule":
                    return GAMERULE_IMPLEMENTED;
                default:
                    return Collections.emptyList();
            }
        }
        final String first = args[0] == null ? "" : args[0].toLowerCase(Locale.ENGLISH);
        if (level == 2) {
            if ("time".equals(cmd)) {
                if ("set".equals(first)) {
                    return TIME_SET_VALUES;
                }
                if ("query".equals(first)) {
                    return TIME_QUERY_VALUES;
                }
            }
            if (("experience".equals(cmd) || "xp".equals(cmd))
                    && ("add".equals(first) || "set".equals(first) || "query".equals(first))) {
                // 第 2 个参数是目标玩家；查询第 2 参数固定为实体，不在这里猜玩家名。
                return Collections.emptyList();
            }
            if ("gamerule".equals(cmd)
                    && ("advance_time".equals(first) || "dodaylightcycle".equals(first)
                            || "doweathercycle".equals(first) || "domobspawning".equals(first)
                            || "domobloot".equals(first) || "dofiretick".equals(first)
                            || "pvp".equals(first)
                            || "minecraft:advance_time".equals(first)
                            || "minecraft:dodaylightcycle".equals(first)
                            || "minecraft:doweathercycle".equals(first)
                            || "minecraft:domobspawning".equals(first)
                            || "minecraft:domobloot".equals(first)
                            || "minecraft:dofiretick".equals(first)
                            || "minecraft:pvp".equals(first))) {
                return immutable("true", "false");
            }
        }
        return Collections.emptyList();
    }

    /** 内置命令名总数（诊断用：权限表枚举结果；无数据源时 0）。 */
    public static int knownNameCount(final Server server) {
        return nameView(server).size();
    }

    /** 去重辅助：把候选序列按出现顺序去重（大小写不敏感，保留首次出现的大小写）。 */
    static List<String> distinct(final List<String> candidates) {
        final Set<String> seen = new LinkedHashSet<>();
        final List<String> out = new ArrayList<>(candidates.size());
        for (final String candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            final String key = candidate.toLowerCase(Locale.ENGLISH);
            if (seen.add(key)) {
                out.add(candidate);
            }
        }
        return out;
    }

    private static PluginManager pluginManager(final Server server) {
        final Server actual = (server != null) ? server : org.bukkit.Bukkit.getServer();
        return (actual != null) ? actual.getPluginManager() : null;
    }
}
