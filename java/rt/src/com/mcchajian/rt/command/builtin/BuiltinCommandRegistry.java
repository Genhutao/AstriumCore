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
            // ---- 第一批（世界/玩家/消息，18 个执行器）----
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
            new SpawnPointCommand(),
            // ---- 第二批：世界编辑（真实 store 写入 + BlockUpdate）----
            new SetBlockCommand(),
            new FillCommand(),
            // ---- 第二批：管理/Bukkit（复用 PlayerBans / OpsJsonSource / worldSave / requestShutdown / 插件表）----
            new KickCommand(),
            new BanCommand(),
            new BanIpCommand(),
            new PardonCommand(),
            new PardonIpCommand(),
            new BanListCommand(),
            new WhitelistCommand(),
            new OperatorCommand("op"),
            new OperatorCommand("deop"),
            new SaveAllCommand(),
            new StopCommand(),
            new PluginsCommand(),
            new VersionCommand(),
            new ReloadCommand(),
            // ---- 第二批：玩法命令（真实效果/经验/附魔/富文本）----
            new EffectCommand(),
            new ExperienceCommand(),
            new EnchantCommand(),
            new TellrawCommand(),
            // ---- 第三批：命令补齐 / 第二轮（真实发包/广播/队伍/标签/计分板/实体/save 开关/TPS 采样）----
            new TitleCommand(),
            new MeCommand(),
            new TeamMsgCommand(),
            new TagCommand(),
            new DefaultGameModeCommand(),
            new TpsCommand(),
            new SaveOnCommand(),
            new SaveOffCommand(),
            new TriggerCommand(),
            new SummonCommand(),
            // ---- 第四批：命令补齐第三轮（BossBar/计分板/队伍/伤害/克隆/execute/随机/定位/散布/物品）----
            new BossBarCommand(),
            new ScoreboardCommand(),
            new TeamCommand(),
            new DamageCommand(),
            new CloneCommand(),
            new ExecuteCommand(),
            new RandomCommand(),
            new LocateCommand(),
            new SpreadPlayersCommand(),
            new ItemCommand());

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
            case "setworldspawn":
                return "缺出生点写入数据源：McWorld.getSpawnLocation 只读 level.dat 的 SpawnX/Y/Z（无写回 API），NativeBridge 无 setspawn 通路，World#setSpawnLocation 未实现；/spawnpoint 只改单个玩家重生点，不能冒充全局出生点";
            case "datapack":
                return "数据包管理未实现（datapack 只有启动期扫描，无运行期启用/禁用）";
            case "particle":
                return "缺客户端粒子发包子道：Java 侧没有 particle 网络包发送接口（McPlayer/McWorld 的 particle 相关 API 未实现），不伪造粒子效果";
            case "playsound":
            case "stopsound":
                return "缺客户端音效发包子道：McPlayer.playSound/stopSound 明确 UOE（Java 无 0x73 Sound Effect 包发送路径），native 也没有命令侧音效广播接口；不伪造播放/停止";
            case "timings":
                return "Bukkit 运维命令未实现（本运行时无 timings 采集数据源）";
            case "fillbiome":
                return "群系写入未实现（store 群系仅只读，无 biome 写通路）";
            case "forceload":
                return "区块强制加载未实现（无 chunk ticket 子系统；store 只装载启动区域）";
            case "function":
            case "schedule":
            case "return":
                return "数据包函数/命令调度未实现：无 datapack function 加载/执行上下文（McScheduler 只服务插件任务，不能解析/执行 function 宏与命令队列），不伪造定时执行";
            case "attribute":
                return "缺属性系统：本运行时无属性修饰符注册表（attribute 修饰符/基础值数据源），不伪造属性变更";
            case "data":
                return "实体/方块实体 NBT 命令未实现（无通用 NBT 路径访问命令接口；/tag 仅做实体标签，不做 NBT）";
            case "loot":
                return "loot 命令未实现（无 loot table 解析/上下文数据源；/give 与 /item 为直接物品路径）";
            case "place":
                return "place 命令未实现（无结构/模板放置数据源；/clone 只复制已装载方块）";
            case "recipe":
                return "recipe 命令缺玩家配方解锁写接口：RecipeRegistry 配方表可查（RecipeRegistry.getRecipeById），但 McPlayer.discoverRecipe/undiscoverRecipe 为明确 UOE，RecipeBook 会话私有在 PlayerProgression 内，没有可用的 give/take 真实写路径；不伪造解锁成功";
            case "ride":
                return "ride 命令未实现（无载具/乘客命令控制通路；ext 侧车仅被动同步乘客状态）";
            case "spectate":
                return "spectate 命令未实现（无观察者模式/旁观目标切换）";
            case "setidletimeout":
                return "空闲踢出未实现（无 idle 计时与玩家会话空闲跟踪）";
            case "tick":
                return "tick 命令未实现（无 tick 冻结/步进控制接口；ServerTickManager 未实现）";
            case "transfer":
                return "transfer 命令未实现（无跨服转移/重连下发通道）";
            case "debug":
            case "jfr":
            case "perf":
                return "调试/性能采集命令未实现（无调试订阅、JFR 或 tick 性能报告数据源）";
            case "publish":
                return "局域网发布未实现（无 LAN 发布/端口重绑子系统）";
            default:
                return "该命令依赖的实体/物品/世界/记分板子系统未实现（不伪造执行结果）";
        }
    }
}
