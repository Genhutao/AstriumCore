package org.bukkit.configuration;

/**
 * 配置选项基类：路径分隔符 + {@code copyDefaults}。
 *
 * <p>与 Paper API 1.21.11 的 {@code org.bukkit.configuration.ConfigurationOptions} 二进制一致
 * （protected 构造器，由 {@link MemoryConfigurationOptions} 等子类调用）。
 */
public class ConfigurationOptions {

    private char pathSeparator = '.';
    private boolean copyDefaults = false;
    private final Configuration configuration;

    protected ConfigurationOptions(final Configuration configuration) {
        this.configuration = configuration;
    }

    /**
     * 本选项对象所属的配置。
     */
    public Configuration configuration() {
        return configuration;
    }

    /**
     * 路径分隔符（默认 {@code '.'}）。
     */
    public char pathSeparator() {
        return pathSeparator;
    }

    /**
     * 设置路径分隔符（返回 this 便于链式调用）。
     */
    public ConfigurationOptions pathSeparator(final char value) {
        this.pathSeparator = value;
        return this;
    }

    /**
     * 默认值是否参与 {@link org.bukkit.configuration.ConfigurationSection#getKeys(boolean)} /
     * {@link org.bukkit.configuration.ConfigurationSection#getValues(boolean)} /
     * {@link org.bukkit.configuration.ConfigurationSection#isSet(String)}。
     */
    public boolean copyDefaults() {
        return copyDefaults;
    }

    /**
     * 设置 {@code copyDefaults}（返回 this 便于链式调用）。
     */
    public ConfigurationOptions copyDefaults(final boolean value) {
        this.copyDefaults = value;
        return this;
    }
}
