package com.mcchajian.rt.command;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * task-124：运行时命令注册中心（进程级单例，0 JNI）。
 *
 * <p>数据流：
 * <ol>
 *   <li>{@code PluginLoader} 实例化插件并调 {@link JavaPlugin#init} → 本类
 *       {@link #registerPluginCommands(JavaPlugin)} 从插件 jar 的 plugin.yml 解析
 *       {@code commands:} 段 → 创建 {@link PluginCommand}（绑定该插件）→
 *       注册进进程唯一的 {@link SimpleCommandMap}；</li>
 *   <li>{@code Server#getPluginCommand(String)} / {@code CommandMap#getCommand(String)}
 *       从同一张表查找；{@code JavaPlugin#getCommand(String)} 再按"命令归属 == 本插件"
 *       过滤（Bukkit 语义）；</li>
 *   <li>分发入口：{@code Server#dispatchCommand(sender, "/cmd args")} 或
 *       {@code CommandMap#dispatch(...)}。</li>
 * </ol>
 *
 * <p><b>生命周期</b>：进程内单例。插件热重载（同 JVM 再次加载同名插件）时，
 * {@link #registerPluginCommands(JavaPlugin)} 先移除该插件名下的旧命令再注册新命令，
 * 避免表中残留指向旧插件实例的命令。
 *
 * <p><b>线程安全</b>：命令表所有注册/查找/分发方法同步；控制台发送者懒创建。
 */
public final class CommandRegistry {

    private static final Object LOCK = new Object();

    /**
     * 命令表<b>代次</b>：每次插件命令注册/清空重建时自增。
     *
     * <p>用途：{@link NetworkCommandTree} 的"按 sender 权限裁剪结果"缓存
     * （树 + Tab 补全共用）据此失效 —— 插件在运行期注册/注销命令后，下一次补全/建树
     * 立刻看到新表，不需要轮询比较整张表。
     *
     * <p>为什么需要它：补全每次按键都会调用，绝不能每次遍历
     * {@code getKnownCommands()} 全表再做权限检查；但缓存又必须能感知命令表变化。
     * 直接修改 SimpleCommandMap 时由该表自身的代次追踪同大小替换与权限变化。
     */
    private static final AtomicLong COMMAND_GENERATION = new AtomicLong(1L);

    private static volatile SimpleCommandMap commandMap;
    private static volatile McConsoleCommandSender consoleSender;

    private CommandRegistry() {
    }

    /**
     * 进程唯一命令表（懒创建；宿主 {@code Server} 可能为 null——单测/独立使用）。
     *
     * @return 命令表（永不为 null）
     */
    public static SimpleCommandMap commandMap() {
        SimpleCommandMap map = commandMap;
        if (map != null) {
            return map;
        }
        synchronized (LOCK) {
            if (commandMap == null) {
                commandMap = new SimpleCommandMap(Bukkit.getServer());
            }
            return commandMap;
        }
    }

    /**
     * 命令表代次（单调自增；每次插件命令注册/清空重建后变化）。
     *
     * <p>补全/命令树的权限裁剪缓存用它判断"命令表变了没有"。调用方只应比较值是否
     * 相同，不应对具体数字做任何假设。
     *
     * @return 当前代次（&gt;= 1）
     */
    public static long commandGeneration() {
        return COMMAND_GENERATION.get();
    }

    /** 命令表内容发生变化（注册/注销/清空重建）→ 代次自增，裁剪缓存失效。 */
    /** Permission-defined fallback names share the command tree's generation. */
    public static void permissionDefaultsChanged() {
        bumpCommandGeneration();
    }

    private static void bumpCommandGeneration() {
        COMMAND_GENERATION.incrementAndGet();
    }

    /**
     * {@code Server#getPluginCommand(String)} 的真实数据源：查命令表，只认
     * {@link PluginCommand}（与 Bukkit 一致；非插件命令返回 null）。
     *
     * @param name 命令名/别名/前缀名（大小写不敏感）
     * @return 插件命令；不存在返回 null
     */
    public static PluginCommand getPluginCommand(final String name) {
        if (name == null) {
            return null;
        }
        final Command command = commandMap().getCommand(name);
        return (command instanceof PluginCommand) ? (PluginCommand) command : null;
    }

    /**
     * 控制台发送者单例（{@code Server#getConsoleSender()} 的真实数据源）。
     *
     * @return 真实控制台发送者（输出到宿主 stdout）
     */
    public static McConsoleCommandSender consoleSender() {
        McConsoleCommandSender sender = consoleSender;
        if (sender != null) {
            return sender;
        }
        synchronized (LOCK) {
            if (consoleSender == null) {
                consoleSender = new McConsoleCommandSender(McConsoleCommandSender.DEFAULT_NAME);
            }
            return consoleSender;
        }
    }

    /**
     * 解析插件 jar 内 plugin.yml 的 {@code commands:} 段并注册到进程命令表。
     *
     * <p>由 {@link JavaPlugin#init} 在注入上下文后调用（早于 {@code onLoad/onEnable}，
     * 因此插件在 {@code onEnable} 里 {@code getCommand(...)} 一定能拿到命令）。
     * 没有 plugin.yml / 没有 commands 段 → 静默返回 0（该插件无命令，不是错误）。
     *
     * @param plugin 已 init 的插件
     * @return 注册成功的命令数
     */
    public static int registerPluginCommands(final JavaPlugin plugin) {
        if (plugin == null) {
            return 0;
        }
        final List<PluginYmlCommands.Spec> specs = PluginYmlCommands.parse(plugin);
        if (specs.isEmpty()) {
            return 0;
        }
        final SimpleCommandMap map = commandMap();
        final String prefix = plugin.getName();
        // 热重载：先清掉该插件名下的旧命令（避免旧实例残留）
        map.unregisterPlugin(prefix);
        // 命令表内容已变（旧命令移除 + 下面注册新命令）→ 裁剪缓存必须失效。
        bumpCommandGeneration();

        int registered = 0;
        for (final PluginYmlCommands.Spec spec : specs) {
            final PluginCommand command = PluginCommand.create(spec.name(), plugin);
            command.setDescription(spec.description());
            if (!spec.usage().isEmpty()) {
                command.setUsage(spec.usage());
            }
            if (!spec.permission().isEmpty()) {
                command.setPermission(spec.permission());
            }
            if (!spec.permissionMessage().isEmpty()) {
                command.setPermissionMessage(spec.permissionMessage());
            }
            if (!spec.aliases().isEmpty()) {
                command.setAliases(spec.aliases());
            }
            map.register(prefix, command);
            registered++;
        }
        return registered;
    }

    /**
     * 分发一条命令到进程命令表（{@code Server#dispatchCommand} 的真实数据源）。
     *
     * @param sender 发送者（控制台用 {@link #consoleSender()}）
     * @param commandLine 命令行（可带前导 {@code /}）
     * @return true = 已处理
     */
    public static boolean dispatch(final org.bukkit.command.CommandSender sender,
                                   final String commandLine) {
        // round 141：每个 dispatch 帧收集命令输出值（/execute store 用）；失败命令 result=0。
        CommandResults.begin();
        boolean ok = false;
        try {
            ok = commandMap().dispatch(sender, commandLine);
        } finally {
            CommandResults.end(ok);
        }
        return ok;
    }

    /**
     * Tab 补全（扁平候选；{@code CommandMap#tabComplete} 的运行时统一入口）。
     *
     * <p>与真实 Bukkit {@code CommandMap.tabComplete} 语义对齐：
     * <ul>
     *   <li><b>null</b> = 无法补全（命令名/标签都识别不出来）；</li>
     *   <li><b>空 list</b> = 识别出命令，但当前参数位没有建议（明确"无建议"）；</li>
     *   <li>非空 list = 已按最后一段前缀过滤（大小写不敏感）、去重、排序、
     *       截断到 {@link CommandSuggestions#DEFAULT_LIMIT} 条的候选。</li>
     * </ul>
     *
     * <p>数据源：{@link #commandMap()} 的命令表（插件命令 + 别名，{@link PluginCommand}
     * 会转给插件的 {@code TabCompleter}）+ 真实权限表里的内置命令名
     * （{@link BuiltinCommands}，参数用固定枚举白名单）。协议侧的 start/length 与
     * 774 包编码见 {@link CommandSuggestions} / {@link CommandBridge}。
     *
     * @param sender 发送者（决定插件补全器的权限视角；不能为 null）
     * @param buffer 已输入的命令行（可带前导 {@code /}；尾部是正在补全的 token）
     * @param args 调用方已切好的参数（{@code null} = 从 {@code buffer} 现切；
     *             非 null 时用于"参数上下文已确定"的场景，最后一个元素是补全前缀）
     * @return 候选列表；无法识别命令时为 {@code null}（Bukkit 语义）
     */
    public static List<String> tabComplete(final org.bukkit.command.CommandSender sender,
                                           final String buffer, final String[] args) {
        if (sender == null) {
            throw new IllegalArgumentException("CommandRegistry.tabComplete: sender 不能为 null");
        }
        final TabCompletion.Result result =
                TabCompletion.complete(sender, buffer, args, commandMap());
        return result.known ? result.candidates : null;
    }

    /**
     * 计算一次补全并带上 774 包的 start/length（网络层数据源）。
     *
     * @param sender 发送者
     * @param text serverbound 请求里的原始文本（可带前导 {@code /}；null 视作空串）
     * @return 补全结果（未知命令 = 空候选；start/length 始终是合法的替换区间）
     */
    public static CommandSuggestions suggestions(final org.bukkit.command.CommandSender sender,
                                                 final String text) {
        if (sender == null) {
            throw new IllegalArgumentException("CommandRegistry.suggestions: sender 不能为 null");
        }
        return CommandSuggestions.compute(sender, text, commandMap());
    }

    /**
     * 清空全部命令并重建默认命令表（Bukkit {@code SimpleCommandMap#clearCommands} 语义：
     * 清空后回调 {@code setDefaultCommands()}，因此内置命令执行器会重新注册）。
     */
    public static void clear() {
        commandMap().clearCommands();
        // clearCommands 会回调 setDefaultCommands() 重建内置命令 → 表内容已变。
        bumpCommandGeneration();
    }
}
