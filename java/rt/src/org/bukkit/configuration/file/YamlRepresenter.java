package org.bukkit.configuration.file;

import java.util.LinkedHashMap;
import java.util.Map;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.configuration.serialization.ConfigurationSerialization;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.representer.Representer;

/**
 * 配置树 → YAML 节点表示器（Paper 语义）。
 *
 * <p>注册两类多态表示：{@link ConfigurationSection} → 其 {@code getValues(false)} map；
 * {@link ConfigurationSerializable} → {@code {"==": 别名, ...serialize()}}。
 * 同时移除 {@link Enum} 的默认表示（允许插件的枚举实现 ConfigurationSerializable）。
 */
public class YamlRepresenter extends Representer {

    public YamlRepresenter() {
        this(new DumperOptions());
    }

    public YamlRepresenter(final DumperOptions options) {
        super(options);
        this.multiRepresenters.put(ConfigurationSection.class, new RepresentConfigurationSection());
        this.multiRepresenters.put(ConfigurationSerializable.class,
                new RepresentConfigurationSerializable());
        this.multiRepresenters.remove(Enum.class);
    }

    /**
     * 用于嵌套在 list / map 里的 {@link ConfigurationSection}。
     */
    private final class RepresentConfigurationSection extends RepresentMap {

        @Override
        public Node representData(final Object data) {
            return super.representData(((ConfigurationSection) data).getValues(false));
        }
    }

    /**
     * {@link ConfigurationSerializable} 的 YAML 表示（带 {@code ==} 类型键）。
     */
    private final class RepresentConfigurationSerializable extends RepresentMap {

        @Override
        public Node representData(final Object data) {
            final ConfigurationSerializable serializable = (ConfigurationSerializable) data;
            final Map<String, Object> values = new LinkedHashMap<>();
            values.put(ConfigurationSerialization.SERIALIZED_TYPE_KEY,
                    ConfigurationSerialization.getAlias(serializable.getClass()));
            values.putAll(serializable.serialize());
            return super.representData(values);
        }
    }
}
