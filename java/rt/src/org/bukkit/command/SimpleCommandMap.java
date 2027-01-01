package org.bukkit.command;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import org.bukkit.Location;
import org.bukkit.Server;

/**
 * task-124：真实命令表（手写实现，替代 codegen 生成壳）。
 *
 * <p>职责（Bukkit 语义）：
 * <ul>
 *   <li><b>注册</b>：主标签（裸名）+ 别名 + 归属前缀键 {@code prefix:label}；
 *       裸名冲突时<b>不覆盖</b>已有命令（仍可用前缀键唯一寻址）；</li>
 *   <li><b>查找</b>：大小写不敏感；支持 {@code prefix:label}；</li>
 *   <li><b>分发</b>：解析 {@code [label] [args...]}（允许前导 {@code /}），
 *       找不到 → 发送 {@code Unknown command. Type "/help" for help.} 并返回 false；
 *       找到 → 交命令自己 {@code execute}（权限检查在 {@link PluginCommand#execute}）；</li>
 *   <li><b>Tab 补全</b>：命令名补全（裸名 + <b>别名</b>，大小写不敏感、去重、排序）+
 *       命令自己的 {@code tabComplete}；未知命令返回 {@code null}（Bukkit 语义），
 *       已知命令原样返回补全器的 list（空 list = 明确无建议）。</li>
 * </ul>
 *
 * <p><b>内置命令（P1-13）</b>：{@link #setDefaultCommands()} 注册
 * {@code com.mcchajian.rt.command.builtin.BuiltinCommandRegistry} 的真实执行器
 * （命令名来自真实权限表，与补全层同源）。服务器别名（{@code commands.yml}）仍没有
 * 数据源：{@link #setFallbackCommands()}/{@link #registerServerAliases()} 保持为空操作，
 * 并在各自 Javadoc 明确说明"无数据源，不是漏实现"。
 */
public class SimpleCommandMap implements CommandMap {

    /** 空参数数组（{@link #splitArgs(String,int)} 的无参数快路径；不可变、0 分配）。 */
    private static final String[] EMPTY_ARGS = new String[0];

    /** 已注册命令：键 = 小写 label（含 {@code prefix:label}）。Bukkit 同名 protected 字段。 */
    protected final Map<String, Command> knownCommands;

    private final Server server;
    private final Map<String, Command> knownView;
    private final java.util.concurrent.atomic.AtomicLong revision = new java.util.concurrent.atomic.AtomicLong();

    /** Used by the network command tree, including direct registrations outside CommandRegistry. */
    public final long commandRevision() {
        return revision.get();
    }

    final void invalidateCommands() {
        revision.incrementAndGet();
    }

    public SimpleCommandMap(final Server server) {
        this(server, new ConcurrentHashMap<String, Command>());
    }

    public SimpleCommandMap(final Server server, final Map<String, Command> backing) {
        this.server = server;
        this.knownCommands = (backing != null) ? backing : new ConcurrentHashMap<String, Command>();
        this.knownView = Collections.unmodifiableMap(knownCommands);
        setDefaultCommands();
    }

    /**
     * 宿主 {@link Server}（可能为 null：单测/独立命令表）。
     *
     * <p>运行时扩展（非 Bukkit API）：{@code com.mcchajian.rt.command} 的补全层
     * 需要它来枚举真实权限表（内置命令名的数据源）。
     */
    public Server server() {
        return server;
    }

    /**
     * 默认（内置）命令注册：P1-13 起由
     * {@link com.mcchajian.rt.command.builtin.BuiltinCommandRegistry} 注册真实执行器。
     *
     * <p>命令名来自真实权限表（{@code minecraft.command.*}/{@code bukkit.command.*}，
     * 168 条权限 → 86 个名字），与补全层同源：补全出现过的命令一定能被分发到
     * （没有执行器的命令由注册表注册为"明确报错"的占位执行器，而不是 Unknown command）。
     *
     * <p>{@link #clearCommands()} 也会回调本方法（Bukkit 语义：清空后重建默认命令）。
     */
    private void setDefaultCommands() {
        com.mcchajian.rt.command.builtin.BuiltinCommandRegistry.registerInto(this);
    }

    /**
     * 备用命令注册（Bukkit 用它注册 vanilla 命令的兜底项）：同样无数据源，空操作。
     */
    public void setFallbackCommands() {
        // 无数据源：空操作（诚实缺口，见类注释）。
    }

    @Override
    public void registerAll(final String fallbackPrefix, final List<Command> commands) {
        if (commands == null) {
            return;
        }
        for (final Command command : commands) {
            if (command != null) {
                register(fallbackPrefix, command);
            }
        }
    }

    @Override
    public boolean register(final String fallbackPrefix, final Command command) {
        if (command == null) {
            throw new IllegalArgumentException("SimpleCommandMap.register: command 不能为 null");
        }
        return register(command.getName(), fallbackPrefix, command);
    }

    @Override
    public synchronized boolean register(final String label, final String fallbackPrefix,
                                         final Command command) {
        if (command == null) {
            throw new IllegalArgumentException("SimpleCommandMap.register: command 不能为 null");
        }
        if (label == null || label.trim().isEmpty()) {
            throw new IllegalArgumentException("SimpleCommandMap.register: label 不能为空");
        }
        final String prefix = (fallbackPrefix == null ? ""
                : fallbackPrefix.trim().toLowerCase(Locale.ENGLISH));
        final String primary = label.trim().toLowerCase(Locale.ENGLISH);

        // 1) 命令未注册时确定 label/aliases（Bukkit 语义：注册后不可变）
        if (!command.isRegistered()) {
            command.setLabel(primary);
            final List<String> normalized = new ArrayList<>();
            for (final String alias : command.getAliases()) {
                if (alias != null && !alias.trim().isEmpty()) {
                    normalized.add(alias.trim().toLowerCase(Locale.ENGLISH));
                }
            }
            command.setAliases(normalized);
        }
        final List<String> names = new ArrayList<>();
        names.add(primary);
        for (final String alias : command.getAliases()) {
            if (alias != null && !alias.trim().isEmpty()) {
                names.add(alias.trim().toLowerCase(Locale.ENGLISH));
            }
        }

        // 2) 登记：前缀键始终写；裸名只在空闲时写（冲突不覆盖，Bukkit 语义）
        boolean registered = false;
        for (final String name : names) {
            if (!prefix.isEmpty()) {
                knownCommands.put(prefix + ":" + name, command);
            }
            final Command existing = knownCommands.get(name);
            if (existing == null || existing == command) {
                knownCommands.put(name, command);
                registered = true;
            }
        }

        // 3) 把 command.commandMap 指向本表（失败说明它已属于另一张表）
        try {
            command.register(this);
        } finally {
            invalidateCommands();
        }
        return registered;
    }

    @Override
    public boolean dispatch(final CommandSender sender, final String commandLine)
            throws CommandException {
        if (sender == null) {
            throw new IllegalArgumentException("SimpleCommandMap.dispatch: sender 不能为 null");
        }
        final String line = (commandLine == null) ? "" : commandLine;
        final int first = skipSpaces(line, 0);
        // 只剥一个前导 '/'（Bukkit 语义），其后的空白继续交给分词器跳过。
        final int labelStart = (first < line.length() && line.charAt(first) == '/')
                ? skipSpaces(line, first + 1) : first;
        final int labelEnd = scanToken(line, labelStart);
        if (labelStart >= labelEnd) {
            return false;
        }
        final String rawLabel = line.substring(labelStart, labelEnd);
        final String sentLabel = isAsciiLower(rawLabel)
                ? rawLabel : rawLabel.toLowerCase(Locale.ENGLISH);
        final String[] args = splitArgs(line, labelEnd);
        final Command command = getCommand(sentLabel);
        if (command == null) {
            sender.sendMessage(Component.text(
                    "Unknown command. Type \"/help\" for help.", NamedTextColor.RED));
            return false;
        }
        try {
            return command.execute(sender, sentLabel, args);
        } catch (final CommandException ex) {
            throw ex;
        } catch (final UnsupportedOperationException ex) {
            // 铁律：未实现必须原样可见（不包装成 CommandException 掩盖"缺什么"）。
            throw ex;
        } catch (final Throwable ex) {
            throw new CommandException("Unhandled exception executing '" + sentLabel + "' in "
                    + command, ex);
        }
    }

    /**
     * 清空命令表并重建默认（内置）命令（Bukkit 语义：清空后回调
     * {@link #setDefaultCommands()}，内置命令不会因为一次 clear 而消失）。
     */
    @Override
    public synchronized void clearCommands() {
        for (final Command command : new LinkedHashSet<>(knownCommands.values())) {
            command.unregister(this);
        }
        knownCommands.clear();
        invalidateCommands();
        setDefaultCommands();
    }

    @Override
    public Command getCommand(final String name) {
        if (name == null) {
            return null;
        }
        final String key = name.trim().toLowerCase(Locale.ENGLISH);
        if (key.isEmpty()) {
            return null;
        }
        return knownCommands.get(key);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String cmdLine)
            throws IllegalArgumentException {
        return tabComplete(sender, cmdLine, null);
    }

    /**
     * Tab 补全整条命令行（语义对齐真实 Bukkit {@code SimpleCommandMap}）：
     * <ul>
     *   <li><b>命令名阶段</b>（没有空格）：遍历命令表的裸名键（含<b>别名</b>，
     *       跳过 {@code prefix:label} 归属键），按输入前缀大小写不敏感过滤，
     *       去重后按字典序排序返回；</li>
     *   <li><b>参数阶段</b>：用第一个空格前的标签查命令表（大小写不敏感、支持
     *       {@code prefix:label}）→ 命中则原样委托该命令的 {@code tabComplete}
     *       （{@link PluginCommand} 会转给插件的 {@link TabCompleter}）；</li>
     *   <li><b>null vs 空 list</b>：未知命令 → <b>null</b>（Bukkit 语义：无补全）；
     *       已知命令 → 委托结果的 list（{@code null} 原样返回 = 该命令选择不提供
     *       建议；空 list = 明确无建议）。</li>
     * </ul>
     *
     * <p>命令名/参数候选的"最后一段前缀过滤 + 去重 + 排序 + 上限"在运行时补全层
     * （{@code com.mcchajian.rt.command.TabCompletion}）统一做——真实 Bukkit 的
     * {@code SimpleCommandMap} 也不过滤插件返回的候选，过滤是插件补全器的责任。
     * 内置（vanilla）命令名也不在本表里：本运行时没有 vanilla 命令表，补全层
     * 从真实权限表枚举（见 {@code com.mcchajian.rt.command.BuiltinCommands}）。
     */
    @Override
    public List<String> tabComplete(final CommandSender sender, final String cmdLine,
                                    final Location location) throws IllegalArgumentException {
        if (sender == null) {
            throw new IllegalArgumentException("SimpleCommandMap.tabComplete: sender 不能为 null");
        }
        String line = (cmdLine == null) ? "" : cmdLine;
        if (line.startsWith("/")) {
            line = line.substring(1);
        }
        final int space = line.indexOf(' ');
        if (space < 0) {
            // 正在补全命令名：返回以已输入前缀开头的命令名（含别名；不含 prefix:label 键）
            final String prefix = line.toLowerCase(Locale.ENGLISH);
            final Set<String> names = new TreeSet<>();
            for (final String key : knownCommands.keySet()) {
                if (key == null || key.indexOf(':') >= 0) {
                    continue;
                }
                if (key.toLowerCase(Locale.ENGLISH).startsWith(prefix)) {
                    names.add(key);
                }
            }
            return new ArrayList<>(names);
        }
        final String commandName = line.substring(0, space);
        final Command command = getCommand(commandName);
        if (command == null) {
            return null;  // Bukkit 语义：命令不存在 = null（区别于"已知命令无建议"的空 list）
        }
        final String rest = line.substring(space + 1);
        final String[] args = rest.isEmpty() ? new String[] {""} : rest.split("\\s+", -1);
        final String alias = commandName.toLowerCase(Locale.ENGLISH);
        return (location == null)
                ? command.tabComplete(sender, alias, args)
                : command.tabComplete(sender, alias, args, location);
    }

    // ------------------------------------------------------------------
    // 分发解析（P1-13 性能：去掉正则 split —— 原实现每次分发都执行 "\s+" 正则
    // 匹配并入参数数组，是分发热路径的最大单项；这里改成单次字符扫描）
    // ------------------------------------------------------------------

    /** 跳过空格/制表符（命令行分词只认 ASCII 空白，与 "\s+" 语义对齐）。 */
    private static int skipSpaces(final String line, final int from) {
        int index = from;
        final int length = line.length();
        while (index < length) {
            final char ch = line.charAt(index);
            if (ch != ' ' && ch != '\t') {
                break;
            }
            index++;
        }
        return index;
    }

    /** 扫描一个 token 的结束位置（从 {@code from} 起，到下一个空白为止）。 */
    private static int scanToken(final String line, final int from) {
        int index = from;
        final int length = line.length();
        while (index < length) {
            final char ch = line.charAt(index);
            if (ch == ' ' || ch == '\t') {
                break;
            }
            index++;
        }
        return index;
    }

    /** 是否全为小写 ASCII（是则无需 toLowerCase 再分配一个 String）。 */
    private static boolean isAsciiLower(final String value) {
        for (int i = 0; i < value.length(); i++) {
            final char ch = value.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                return false;
            }
        }
        return true;
    }

    /**
     * 切分参数（不含标签）：等价于 {@code line.substring(from).trim().split("\s+")}
     * 的 token 序列，但只扫描、不编译正则；尾部空白忽略（与 split 语义一致，
     * 不会产生空尾 token）。
     *
     * @param line 整条命令行
     * @param from 参数区起点（标签结束位置）
     * @return 参数数组（无参数时为空数组）
     */
    private static String[] splitArgs(final String line, final int from) {
        final int length = line.length();
        // 第一遍：数 token（空白分隔、连续空白合并）。
        int count = 0;
        boolean inToken = false;
        for (int i = from; i < length; i++) {
            final char ch = line.charAt(i);
            final boolean space = (ch == ' ' || ch == '\t');
            if (space) {
                inToken = false;
            } else if (!inToken) {
                inToken = true;
                count++;
            }
        }
        if (count == 0) {
            return EMPTY_ARGS;
        }
        // 第二遍：切出 token（每个 token 一次 substring；无正则、无中间集合）。
        final String[] args = new String[count];
        int index = 0;
        int i = skipSpaces(line, from);
        while (i < length) {
            final int end = scanToken(line, i);
            args[index++] = line.substring(i, end);
            i = skipSpaces(line, end);
        }
        return args;
    }

    /** 已注册命令（去重；只读快照，顺序 = 哈希表迭代顺序）。 */
    public Collection<Command> getCommands() {
        return Collections.unmodifiableCollection(
                new LinkedHashSet<Command>(knownCommands.values()));
    }

    /**
     * 服务器命令别名（{@code commands.yml}）注册：本运行时没有该配置文件数据源
     * （{@code Bukkit.getCommandAliases()} 未实现），保持空操作——不是静默丢弃。
     */
    public void registerServerAliases() {
        // 无数据源：空操作（诚实缺口，见类注释）。
    }

    @Override
    public Map<String, Command> getKnownCommands() {
        return knownView;
    }

    /**
     * 运行时扩展（非 Bukkit API）：移除某插件名下的全部命令。
     *
     * <p>用途：同一 JVM 内插件热重载时，避免旧插件实例的命令残留在表里
     * （Bukkit 的 {@code JavaPluginLoader} 在插件卸载时会注销其命令；
     * 本运行时由 {@code com.mcchajian.rt.command.CommandRegistry} 在注册前调用）。
     *
     * @param pluginName 插件名（{@code Plugin#getName()}，精确匹配）
     * @return 被移除的命令（去重）
     */
    public synchronized Collection<Command> unregisterPlugin(final String pluginName) {
        if (pluginName == null || pluginName.isEmpty()) {
            return Collections.emptyList();
        }
        final LinkedHashSet<Command> removed = new LinkedHashSet<>();
        for (final Iterator<Map.Entry<String, Command>> it = knownCommands.entrySet().iterator();
             it.hasNext(); ) {
            final Map.Entry<String, Command> entry = it.next();
            final Command command = entry.getValue();
            if (!(command instanceof PluginCommand)) {
                continue;
            }
            final org.bukkit.plugin.Plugin owner = ((PluginCommand) command).getPlugin();
            if (owner != null && pluginName.equals(owner.getName())) {
                removed.add(command);
                it.remove();
            }
        }
        if (!removed.isEmpty()) invalidateCommands();
        for (final Command command : removed) {
            command.unregister(this);
        }
        return removed;
    }

    @Override
    public String toString() {
        return "SimpleCommandMap{commands=" + knownCommands.size() + "}";
    }
}
