package org.bukkit.configuration.file;

import java.util.LinkedHashMap;
import java.util.Map;

import org.bukkit.configuration.serialization.ConfigurationSerialization;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * YAML → Java 树构造器（Paper 语义）。
 *
 * <p>在 {@link SafeConstructor} 之上做两件事：
 * <ul>
 *   <li>暴露 {@link #construct(Node)}：逐节点构造（{@code YamlConfiguration} 走
 *       {@code compose()} 后需要逐节点取值）；</li>
 *   <li>map 里带 {@code ==} 类型键时交给
 *       {@link ConfigurationSerialization#deserializeObject(Map)} 反序列化
 *       （{@code ItemStack}/{@code Vector} 等 {@code ConfigurationSerializable} 的 YAML 表示）。</li>
 * </ul>
 */
public class YamlConstructor extends SafeConstructor {

    public YamlConstructor() {
        this(new LoaderOptions());
    }

    public YamlConstructor(final LoaderOptions loaderOptions) {
        super(loaderOptions);
        this.yamlConstructors.put(Tag.MAP, new ConstructCustomObject());
    }

    @Override
    public void flattenMapping(final MappingNode node) {
        super.flattenMapping(node);
    }

    /**
     * 逐节点构造（{@code constructObject} 在父类里是 protected，这里公开化）。
     */
    public Object construct(final Node node) {
        return constructObject(node);
    }

    /**
     * map 构造：有 {@code ==} 键 → 反序列化为 {@code ConfigurationSerializable}。
     */
    private final class ConstructCustomObject extends ConstructYamlMap {

        @Override
        public Object construct(final Node node) {
            if (node.isTwoStepsConstruction()) {
                throw new YAMLException(
                        "Unexpected referential mapping structure. Node: " + node);
            }

            final Map<?, ?> raw = (Map<?, ?>) super.construct(node);

            if (raw.containsKey(ConfigurationSerialization.SERIALIZED_TYPE_KEY)) {
                final Map<String, Object> typed = new LinkedHashMap<>(raw.size());
                for (final Map.Entry<?, ?> entry : raw.entrySet()) {
                    typed.put(entry.getKey().toString(), entry.getValue());
                }
                try {
                    return ConfigurationSerialization.deserializeObject(typed);
                } catch (final IllegalArgumentException ex) {
                    throw new YAMLException("Could not deserialize object", ex);
                }
            }

            return raw;
        }

        @Override
        public void construct2ndStep(final Node node, final Object object) {
            throw new YAMLException(
                    "Unexpected referential mapping structure. Node: " + node);
        }
    }
}
