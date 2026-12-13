package com.mcchajian.rt.command.builtin;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.plugin.PluginManager;

import com.mcchajian.rt.command.BuiltinCommands;

/**
 * 内置命令<b>执行器注册表</b>：把 {@link BuiltinCommand} 注册进进程唯一的
 * {@link SimpleCommandMap} 默认命令表（与插件命令同一张表、同一条查找/分发/补全路径）。
 *
 * <p><b>命令名数据源</b>：补全层用的同一份真实权限表
 * （{@link BuiltinCommands#knownNames(Server)}，168 条权限 → 86 个命令名）。对其中
 * 本运行时<b>还没有执行器</b>的命令注册 {@link UnimplementedCommand}：补全出现过的命令
 * 不会再在分发时报 "Unknown command"，而是明确报告"缺哪个数据源/执行器"。
 *
 * <p><b>查找复杂度</b>：注册、查找、分发都走 {@link SimpleCommandMap} 的哈希表
 * （O(1) 平均）；本类自身只提供一次性的实现清单与按名查找索引，不参与执行热路径。
 *
 * <p><b>注册顺序</b>：内置命令在 {@link SimpleCommandMap#setDefaultCommands()} 里先于
 * 插件命令注册；命令表"裸名冲突不覆盖"的既有策略保持不变（插件命令始终可用
 * {@code plugin:label} 形式寻址）。
 *
 * <p>手写真实实现（命令执行子系统 P1-13）。
 */
public final class BuiltinCommandRegistry {

    /** 已实现真实执行器的命令（实例无状态，可跨多次命令表重建复用）。 */
    private static final List<BuiltinCommand> IMPLEMENTED = List.of(
            new HelpCommand(),
            new ListCommand(),
            new SeedCommand(),
            new SayCommand(),
            new MsgCommand(),
            new AdvancementCommand(),
            new GameModeCommand(),
            new TimeCommand(),
            new WeatherCommand(),
            new WorldBorderCommand(),
            new DifficultyCommand(),
            new GameRuleCommand(),
            new TeleportCommand("tp", "minecraft.command.tp"),
            new TeleportCommand("teleport", "minecraft.command.teleport"),
            new KillCommand(),
            new GiveCommand(),
            new ClearCommand(),
            new SpawnPointCommand());

    /** 命令名 → 已实现执行器（O(1) 查找；含别名；未注册回退项不在此表）。 */
    private static final Map<String, BuiltinCommand> BY_NAME = index();

    private BuiltinCommandRegistry() {
    }

    private static Map<String, BuiltinCommand> index() {
        final Map<String, BuiltinCommand> map = new LinkedHashMap<>();
        for (final BuiltinCommand command : IMPLEMENTED) {
            map.put(command.name(), command);
            // 别名进索引：注册循环按"真实权限表的命令名"逐个走时，{@code tell}/{@code w}
            // 这类别名要解析到同一个执行器，而不是再造一个 UnimplementedCommand
            // （否则 /tell 与 /minecraft:tell 会指向两个不同实现，同一张表内不一致）。
            for (final String alias : command.aliases()) {
                if (alias != null && !alias.isEmpty()) {
                    map.putIfAbsent(alias, command);
                }
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /** 已实现真实执行器的命令清单（不可变；诊断/自检用）。 */
    public static List<BuiltinCommand> implemented() {
        return IMPLEMENTED;
    }

    /**
     * 按命令名查已实现执行器。
     *
     * @param name 命令名（大小写不敏感；null → null）
     * @return 执行器；未实现/不存在返回 null
     */
    public static BuiltinCommand find(final String name) {
        if (name == null) {
            return null;
        }
        return BY_NAME.get(name.toLowerCase(java.util.Locale.ENGLISH));
    }

    /**
     * 把内置命令注册进给定命令表（{@link SimpleCommandMap#setDefaultCommands()} 调用）。
     *
     * <p>幂等性由调用方保证（每次新建命令表/清空后重建时调用一次）。
     *
     * @param map 命令表（不能为 null）
     * @return 成功注册的命令数（主名或任一别名写入裸名表即算成功）
     */
    public static int registerInto(final SimpleCommandMap map) {
        if (map == null) {
            throw new IllegalArgumentException("BuiltinCommandRegistry.registerInto: map 不能为 null");
        }
        final Server server = (map.server() != null) ? map.server() : Bukkit.getServer();
        // 命令名 = 真实权限表反推的 86 个名字 ∪ 已实现清单（防御：实现名缺失时仍注册）。
        final Set<String> names = new TreeSet<>(BuiltinCommands.knownNames(server));
        names.addAll(BY_NAME.keySet());

        int registered = 0;
        for (final String name : names) {
            // 该名字已被主命令注册时写入（别名 /tell /w /? 等）：同一张表里不能有
            // 两份不同实现指向同一个命令名，跳过即可（执行与补全仍走同一条命令）。
            if (map.getCommand(name) != null) {
                continue;
            }
            BuiltinCommand command = BY_NAME.get(name);
            if (command == null) {
                command = new UnimplementedCommand(name, permissionFor(server, name),
                        missingReason(name));
            }
            if (map.register("minecraft", new BuiltinCommandAdapter(command))) {
                registered++;
            }
        }
        return registered;
    }

    /** 优先用 {@code minecraft.command.<name>}，否则用 Bukkit 专属命名空间。 */
    private static String permissionFor(final Server server, final String name) {
        final PluginManager manager = (server == null) ? null : server.getPluginManager();
        if (manager != null && manager.getPermission("minecraft.command." + name) != null) {
            return "minecraft.command." + name;
        }
        return "bukkit.command." + name;
    }

    /**
     * 无执行器命令的缺失原因（写清缺什么，不写笼统占位）。
     *
     * <p>P1-13 只要求第一批命令有真实执行器；其余命令明确"没有数据源/执行器"，
     * 这是诚实缺口，不是静默空操作。
     */
    private static String missingReason(final String name) {
        switch (name) {
            case "whitelist":
                return "白名单数据源未实现（无 whitelist.json 解析/持久化，也没有服务器配置源）";
            case "setworldspawn":
                return "世界出生点写接口未实现（McWorld 目前只有 level.dat 只读出生点）";
            case "ban":
            case "ban-ip":
            case "banlist":
            case "pardon":
            case "pardon-ip":
            case "kick":
                return "玩家封禁/踢出子系统未实现（无封禁名单数据源与网络会话控制）";
            case "op":
            case "deop":
                return "OP 名单写入未实现（当前 ops.json 只有只读查询，无持久化写路径）";
            case "save-all":
            case "save-off":
            case "save-on":
            case "stop":
                return "服务器归档/停机控制未实现（宿主生命周期由 native 主循环管理，Java 无控制接口）";
            case "reload":
                return "插件热重载未实现（PluginLoader 只有启动期加载）";
            case "datapack":
                return "数据包管理未实现（datapack 只有启动期扫描，无运行期启用/禁用）";
            case "execute":
                return "execute 命令树未实现（Brigadier 命令树未接入，本运行时只做扁平命令分发）";
            case "bossbar":
            case "title":
            case "tellraw":
            case "particle":
            case "playsound":
            case "stopsound":
                return "客户端表现/发包子系统未实现（无对应网络包发送接口）";
            case "plugins":
            case "timings":
            case "tps":
            case "version":
                return "Bukkit 运维命令未实现（本运行时无 timings/tps 采集与版本命令输出源）";
            default:
                return "该命令依赖的实体/物品/世界/记分板子系统未实现（不伪造执行结果）";
        }
    }
}
