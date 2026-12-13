package com.mcchajian.rt.permission;

import java.util.LinkedHashMap;
import java.util.Map;

import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginManager;

/**
 * 内置权限表：vanilla 命令权限的"最小 permissions.yml 等价数据"。
 *
 * <p>目的：让 {@code Command.testPermission(sender)} 对已知命令有<b>真实</b>的默认值可查，
 * 而不是落到"未注册权限 = 仅 OP"这一兜底。每个已知命令注册两个名字（Bukkit 双命名空间）：
 * <ul>
 *   <li>{@code minecraft.command.<cmd>}</li>
 *   <li>{@code bukkit.command.<cmd>}</li>
 * </ul>
 *
 * <p>默认值：{@link PermissionDefault#TRUE}（所有人可用）的命令：{@code help/list/me/msg/
 * tell/teammsg/tm/trigger}；其余已知命令为 {@link PermissionDefault#OP}（与 vanilla
 * 命令权限等级 ≥ 1 的事实一致）。这是<b>最小等价表</b>，不追求逐条对齐 vanilla 的
 * 权限等级数值（1/2/3/4 的区分本运行时不建模），但"哪些命令存在/是否默认 OP"是真实数据。
 *
 * <p>手写真实实现（P<em>权限系统</em>）。
 */
public final class BuiltinPermissions {

    /** 默认 OP 的 vanilla 命令（1.21.x 已知命令）。 */
    private static final String[] OP_COMMANDS = {
            "advancement", "attribute", "ban", "ban-ip", "banlist", "bossbar", "clear", "clone",
            "damage", "data", "datapack", "debug", "defaultgamemode", "deop", "difficulty",
            "effect", "enchant", "execute", "experience", "fill", "fillbiome", "forceload",
            "function", "gamemode", "gamerule", "give", "item", "jfr", "kick", "kill", "locate",
            "loot", "op", "pardon", "pardon-ip", "particle", "perf", "place", "playsound",
            "publish", "random", "recipe", "reload", "return", "ride", "save-all", "save-off",
            "save-on", "say", "schedule", "scoreboard", "seed", "setblock", "setidletimeout",
            "setworldspawn", "spawnpoint", "spectate", "spreadplayers", "stop", "stopsound",
            "summon", "tag", "team", "tellraw", "teleport", "tick", "time", "title", "tp",
            "transfer", "weather", "whitelist", "worldborder", "xp"
    };

    /** 默认所有人可用的命令（vanilla 权限等级 0）。 */
    private static final String[] EVERYONE_COMMANDS = {
            "help", "list", "me", "msg", "tell", "teammsg", "tm", "trigger"
    };

    /** 仅 Bukkit 侧存在的命令权限名后缀（仍按同一默认值注册）。 */
    private static final String[] BUKKIT_ONLY_COMMANDS = {
            "plugins", "timings", "tps", "version"
    };

    private BuiltinPermissions() {
    }

    /**
     * 把内置权限表注册到给定插件管理器（幂等：已存在同名权限则跳过）。
     *
     * @param pm 目标插件管理器（null 时无操作）
     */
    public static void registerTo(final PluginManager pm) {
        if (pm == null) {
            return;
        }
        final Map<String, PermissionDefault> table = new LinkedHashMap<>();
        for (final String cmd : OP_COMMANDS) {
            addCommand(table, cmd, PermissionDefault.OP);
        }
        for (final String cmd : EVERYONE_COMMANDS) {
            addCommand(table, cmd, PermissionDefault.TRUE);
        }
        for (final String cmd : BUKKIT_ONLY_COMMANDS) {
            if (!table.containsKey("bukkit.command." + cmd)) {
                table.put("bukkit.command." + cmd, PermissionDefault.OP);
            }
        }
        for (final Map.Entry<String, PermissionDefault> entry : table.entrySet()) {
            if (pm.getPermission(entry.getKey()) != null) {
                continue;
            }
            pm.addPermission(new Permission(entry.getKey(),
                    "内置命令权限（" + entry.getValue() + "）", entry.getValue()));
        }
    }

    private static void addCommand(final Map<String, PermissionDefault> table, final String cmd,
                                   final PermissionDefault def) {
        table.put("minecraft.command." + cmd, def);
        table.put("bukkit.command." + cmd, def);
    }

    /** 已知命令权限总数（双命名空间 + Bukkit 专属；供诊断打印，不参与判定）。 */
    public static int size() {
        return (OP_COMMANDS.length + EVERYONE_COMMANDS.length) * 2
                + BUKKIT_ONLY_COMMANDS.length;
    }
}
