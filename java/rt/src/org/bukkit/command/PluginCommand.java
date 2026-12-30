package org.bukkit.command;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.bukkit.plugin.Plugin;

/**
 * task-124：插件命令（手写真实实现，替代 codegen 生成壳）。
 *
 * <p>绑定关系：一个 {@code PluginCommand} 属于唯一插件（{@link #getPlugin()}），
 * 命令名/别名/描述/usage/permission 来自该插件 jar 内 {@code plugin.yml} 的
 * {@code commands:} 段（由 {@code com.mcchajian.rt.command.PluginYmlCommands} 解析），
 * 默认执行器与补全器都是插件本身（{@code Plugin} 已继承 {@code TabExecutor}），
 * 插件可在 {@code onEnable()} 里 {@code setExecutor}/{@code setTabCompleter} 覆盖。
 *
 * <p>{@link #execute} 语义与 Bukkit 一致：
 * <ol>
 *   <li>插件未启用 → 抛 {@link CommandException}（带插件全名，便于定位）；</li>
 *   <li>权限不通过 → 发提示并返回 true（命令已被"处理"，不再展示 usage）；</li>
 *   <li>委托 {@code executor.onCommand(...)}；执行器抛出的异常包装为
 *       {@link CommandException}（保留 cause）。</li>
 * </ol>
 *
 * <p>构造器按 Bukkit 为包内可见（外部请通过命令表获取）；本运行时的注册代码
 * （{@code com.mcchajian.rt.command}）在同一模块内不可见，故提供
 * {@link #create(String, Plugin)} 工厂供注册器使用。
 */
public final class PluginCommand extends Command implements PluginIdentifiableCommand {

    /** 命令所属插件（真实数据源；永不 null）。 */
    private final Plugin owningPlugin;
    private CommandExecutor executor;
    private TabCompleter completer;
    /** 插件是否实现 TabCompleter 的缓存（构造时决定默认补全器）。 */
    private boolean completerFromPlugin;

    PluginCommand(final String name, final Plugin owner) {
        super(name);
        if (owner == null) {
            throw new IllegalArgumentException("PluginCommand: owner 不能为 null");
        }
        this.owningPlugin = owner;
        this.usageMessage = "/" + name;
        // Bukkit 语义：默认执行器 = 插件本身；插件实现 CommandExecutor 才可执行。
        this.executor = (owner instanceof CommandExecutor) ? (CommandExecutor) owner : null;
        if (owner instanceof TabCompleter) {
            this.completer = (TabCompleter) owner;
            this.completerFromPlugin = true;
        }
    }

    /**
     * 工厂（运行时注册器用）：与 Bukkit 包内构造器等价。
     *
     * <p>不是 Bukkit API；仅用于 {@code com.mcchajian.rt.command} 注册命令表。
     */
    public static PluginCommand create(final String name, final Plugin owner) {
        return new PluginCommand(name, owner);
    }

    @Override
    public boolean execute(final CommandSender sender, final String commandLabel, final String[] args) {
        if (!owningPlugin.isEnabled()) {
            throw new CommandException("Cannot execute command '" + commandLabel + "' in plugin "
                    + owningPlugin.getDescription().getFullName() + " - plugin is disabled.");
        }
        // 权限：无权限字段 = 直接放行；有权限字段时询问 sender 的真实权限实现
        // （玩家 = PermissibleBase + ops.json；控制台 = 恒有权限）。
        if (!testPermission(sender)) {
            return true;
        }
        final CommandExecutor target = this.executor;
        if (target == null) {
            return false;
        }
        try {
            return com.mcchajian.rt.command.CapturingCommandSender.executePlugin(
                    target, sender, this, commandLabel, args);
        } catch (final Throwable ex) {
            throw new CommandException("Unhandled exception executing command '" + commandLabel
                    + "' in plugin " + owningPlugin.getDescription().getFullName(), ex);
        }
    }

    public void setExecutor(final CommandExecutor executor) {
        this.executor = executor;
    }

    public CommandExecutor getExecutor() {
        return executor;
    }

    public void setTabCompleter(final TabCompleter completer) {
        this.completer = completer;
        this.completerFromPlugin = false;
    }

    public TabCompleter getTabCompleter() {
        return completer;
    }

    @Override
    public Plugin getPlugin() {
        return owningPlugin;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String alias,
                                    final String[] args) {
        final TabCompleter target = this.completer;
        if (target == null) {
            return super.tabComplete(sender, alias, args);
        }
        return target.onTabComplete(sender, this, alias, args);
    }

    @Override
    public String toString() {
        return "PluginCommand{" + getName() + " plugin=" + owningPlugin.getName()
                + (getPermission() != null ? " permission=" + getPermission() : "") + "}";
    }

    /** 默认补全器是否来自插件自身（诊断用；setTabCompleter 后为 false）。 */
    public boolean isCompleterFromPlugin() {
        return completerFromPlugin;
    }

    /** 归一化标签（Bukkit 用 Locale.ENGLISH 小写；诊断/注册器复用）。 */
    static String normalize(final String label) {
        return Objects.requireNonNull(label, "label 不能为 null").toLowerCase(Locale.ENGLISH);
    }
}
