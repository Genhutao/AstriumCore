package org.bukkit.configuration;

import java.util.Map;

/**
 * 配置根节点（带默认值链与 {@link ConfigurationOptions}）。
 *
 * <p>与 Paper API 1.21.11 的 {@code org.bukkit.configuration.Configuration} 二进制一致。
 */
public interface Configuration extends ConfigurationSection {

    @Override
    void addDefault(String path, Object value);

    void addDefaults(Map<String, Object> defaults);

    void addDefaults(Configuration defaults);

    void setDefaults(Configuration defaults);

    Configuration getDefaults();

    ConfigurationOptions options();
}
