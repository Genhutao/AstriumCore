package org.bukkit.configuration.serialization;

import java.util.Map;

/**
 * 可由配置序列化的对象（{@link #serialize()} 产出 map，由静态
 * {@code deserialize} / {@code valueOf} 或 {@code (Map)} 构造器反序列化）。
 *
 * <p>本接口与 Paper API 1.21.11 一致；反序列化实现见 {@link ConfigurationSerialization}。
 */
public interface ConfigurationSerializable {

    Map<String, Object> serialize();
}
