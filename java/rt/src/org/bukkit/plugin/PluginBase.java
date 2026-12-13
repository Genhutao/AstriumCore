package org.bukkit.plugin;

import java.util.Locale;
import java.util.Objects;

/**
 * task-123：<b>功能版</b> {@link PluginBase}（替代 codegen 生成壳）。
 *
 * <p>生成壳的构造器/方法全部 {@code athrow "stub"}，导致任何
 * {@code extends JavaPlugin} 的真实插件（如 {@code DemoGradle}）在
 * {@code new DemoGradle()} 时（隐式 {@code super()}）直接抛
 * {@link UnsupportedOperationException}，插件永远加载不了。本类只提供真实加载
 * 必需的最小实现：{@code name}、{@code getName()}、{@code namespace()}、
 * {@code equals/hashCode/toString}。
 *
 * <p>其余 {@link Plugin} 成员仍为抽象方法，由 {@code JavaPlugin} 实现。
 */
public abstract class PluginBase implements Plugin {

    /** 插件名（由 {@code JavaPlugin.init(...)} 或子类注入；未注入时为 null）。 */
    protected String name;

    /** 供子类（{@code JavaPlugin}）注入插件名。 */
    protected final void setName(final String pluginName) {
        this.name = pluginName;
    }

    @Override
    public final String getName() {
        final String n = name;
        return (n != null) ? n : getClass().getSimpleName();
    }

    @Override
    public String namespace() {
        return getName().toLowerCase(Locale.ROOT);
    }

    @Override
    public final int hashCode() {
        return getName().hashCode();
    }

    @Override
    public final boolean equals(final Object obj) {
        if (obj == this) {
            return true;
        }
        if (!(obj instanceof PluginBase)) {
            return false;
        }
        return Objects.equals(getName(), ((PluginBase) obj).getName());
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{" + getName() + "}";
    }
}
