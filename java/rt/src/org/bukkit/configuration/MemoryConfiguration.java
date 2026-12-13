package org.bukkit.configuration;

import java.util.Map;

/**
 * <b>内存配置</b>（不绑文件）：{@link MemorySection} 的根节点实现 + 默认值链。
 *
 * <p>语义对齐 Paper API 1.21.11 的 {@code org.bukkit.configuration.MemoryConfiguration}。
 */
public class MemoryConfiguration extends MemorySection implements Configuration {

    protected Configuration defaults;
    protected MemoryConfigurationOptions options;

    /**
     * 无默认值的内存配置。
     */
    public MemoryConfiguration() {
        super();
    }

    /**
     * 带默认值的内存配置。
     *
     * @param defaults 默认值配置
     */
    public MemoryConfiguration(final Configuration defaults) {
        super();
        this.defaults = defaults;
    }

    @Override
    public void addDefault(final String path, final Object value) {
        checkArgument(path != null, "Path cannot be null");
        final Configuration defaults = getDefaults();
        if (defaults == null) {
            throw new IllegalStateException("Cannot add default without defaults");
        }
        defaults.addDefault(path, value);
    }

    @Override
    public void addDefaults(final Map<String, Object> defaults) {
        if (defaults == null) {
            throw new IllegalArgumentException("Defaults cannot be null");
        }
        for (final Map.Entry<String, Object> entry : defaults.entrySet()) {
            addDefault(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public void addDefaults(final Configuration defaults) {
        if (defaults == null) {
            throw new IllegalArgumentException("Defaults cannot be null");
        }
        for (final String path : defaults.getKeys(true)) {
            addDefault(path, defaults.get(path));
        }
    }

    @Override
    public void setDefaults(final Configuration defaults) {
        if (defaults == null) {
            throw new IllegalArgumentException("Defaults cannot be null");
        }
        this.defaults = defaults;
    }

    @Override
    public Configuration getDefaults() {
        return defaults;
    }

    @Override
    public ConfigurationSection getParent() {
        return null;
    }

    @Override
    public MemoryConfigurationOptions options() {
        if (options == null) {
            options = new MemoryConfigurationOptions(this);
        }
        return options;
    }

    private static void checkArgument(final boolean condition, final String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
