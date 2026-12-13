package org.bukkit.configuration.file;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.serialization.ConfigurationSerialization;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.comments.CommentLine;
import org.yaml.snakeyaml.comments.CommentType;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.AnchorNode;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.reader.UnicodeReader;

/**
 * <b>功能实现</b>的 YAML 配置：读写真实 {@code config.yml}。
 *
 * <p>算法与 Paper API 1.21.11 的 {@code YamlConfiguration} 一致（SnakeYAML 2.2）：
 * <ul>
 *   <li><b>读</b>：{@code compose()} 成 YAML 节点树 → 逐节点
 *       {@link YamlConstructor#construct(Node)} 构造 Java 值（类型推断/引号/多行/锚点/
 *       {@code ==} 反序列化）→ 写入 {@link org.bukkit.configuration.MemorySection} 树；</li>
 *   <li><b>写</b>：{@link YamlRepresenter} 把配置树表示成节点 → {@code yaml.serialize()}
 *       输出文本（块风格、自动转义、多行字符串、注释/header/footer 写回）；</li>
 *   <li><b>注释</b>：按路径保存在 {@code SectionPathData}，默认 {@code parseComments=true}
 *       时读写往返（对齐 Paper）；</li>
 *   <li><b>失败不静默</b>：语法错误 / 根节点非 map / 无法反序列化的 {@code ==} 对象
 *       全部抛 {@link InvalidConfigurationException}（带 SnakeYAML 的行列信息）。</li>
 * </ul>
 *
 * <p><b>分工说明</b>：C++ 侧 {@code native/src/plugin/yaml.cpp} 是 plugin.yml 用的
 * 只读子集解析器（节点池 + 无 writer），复用需要新增 JNI 面（{@code RegisterNatives}）
 * 与 C++ writer，超出本任务 Java 写域；本版先用 SnakeYAML（Java 侧真实 YAML 库）
 * 保证兼容性，后续可把 parse 搬到 C++ 并保留本序列化器。详见交付报告。
 */
public class YamlConfiguration extends FileConfiguration {

    protected static final String COMMENT_PREFIX = "# ";
    protected static final String BLANK_CONFIG = "{}\n";
    private final DumperOptions yamlDumperOptions;
    private final LoaderOptions yamlLoaderOptions;
    private final YamlConstructor constructor;
    private final YamlRepresenter representer;
    private final Yaml yaml;

    public YamlConfiguration() {
        yamlDumperOptions = new DumperOptions();
        yamlDumperOptions.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        yamlLoaderOptions = new LoaderOptions();
        yamlLoaderOptions.setMaxAliasesForCollections(Integer.MAX_VALUE);
        yamlLoaderOptions.setCodePointLimit(Integer.MAX_VALUE);
        yamlLoaderOptions.setNestingDepthLimit(100);

        constructor = new YamlConstructor(yamlLoaderOptions);
        representer = new YamlRepresenter(yamlDumperOptions);
        representer.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);

        yaml = new Yaml(constructor, representer, yamlDumperOptions, yamlLoaderOptions);
    }

    // ================================================================ 写

    @Override
    public String saveToString() {
        yamlDumperOptions.setIndent(options().indent());
        yamlDumperOptions.setWidth(options().width());
        yamlDumperOptions.setProcessComments(options().parseComments());

        final MappingNode node = toNodeTree(this);

        node.setBlockComments(getCommentLines(saveHeader(options().getHeader()), CommentType.BLOCK));
        node.setEndComments(getCommentLines(options().getFooter(), CommentType.BLOCK));

        final StringWriter writer = new StringWriter();
        if (node.getBlockComments().isEmpty() && node.getEndComments().isEmpty()
                && node.getValue().isEmpty()) {
            writer.write("");
        } else {
            if (node.getValue().isEmpty()) {
                node.setFlowStyle(DumperOptions.FlowStyle.FLOW);
            }
            yaml.serialize(node, writer);
        }
        return writer.toString();
    }

    // ================================================================ 读

    @Override
    public void loadFromString(final String contents) throws InvalidConfigurationException {
        if (contents == null) {
            throw new IllegalArgumentException("Contents cannot be null");
        }
        yamlLoaderOptions.setProcessComments(options().parseComments());
        yamlLoaderOptions.setCodePointLimit(options().codePointLimit());

        final MappingNode node;
        try (Reader reader = new UnicodeReader(
                new ByteArrayInputStream(contents.getBytes(StandardCharsets.UTF_8)))) {
            final Node rawNode = yaml.compose(reader);
            try {
                node = (MappingNode) rawNode;
            } catch (final ClassCastException ex) {
                throw new InvalidConfigurationException("Top level is not a Map.");
            }
        } catch (final YAMLException | IOException | ClassCastException ex) {
            throw new InvalidConfigurationException(ex);
        }

        this.map.clear();

        if (node != null) {
            adjustNodeComments(node);
            options().setHeader(loadHeader(getCommentLines(node.getBlockComments())));
            options().setFooter(getCommentLines(node.getEndComments()));
            try {
                fromNodeTree(node, this);
            } catch (final YAMLException ex) {
                // 树构造阶段失败（如 == 反序列化失败）也统一成受检异常，
                // 插件侧 reloadConfig/loadConfiguration 才能按"解析失败"处理而不是崩溃。
                throw new InvalidConfigurationException(ex);
            }
        }
    }

    /**
     * 把 header 与第一个键的注释分开：header 是最后一条空行之前的部分。
     */
    private void adjustNodeComments(final MappingNode node) {
        if (node.getBlockComments() == null && !node.getValue().isEmpty()) {
            final Node firstNode = node.getValue().get(0).getKeyNode();
            final List<CommentLine> lines = firstNode.getBlockComments();
            if (lines != null) {
                int index = -1;
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).getCommentType() == CommentType.BLANK_LINE) {
                        index = i;
                    }
                }
                if (index != -1) {
                    node.setBlockComments(lines.subList(0, index + 1));
                    firstNode.setBlockComments(lines.subList(index + 1, lines.size()));
                }
            }
        }
    }

    private void fromNodeTree(final MappingNode input, final ConfigurationSection section) {
        constructor.flattenMapping(input);
        for (final NodeTuple nodeTuple : input.getValue()) {
            final Node key = nodeTuple.getKeyNode();
            final String keyString = String.valueOf(constructor.construct(key));
            Node value = nodeTuple.getValueNode();

            while (value instanceof AnchorNode) {
                value = ((AnchorNode) value).getRealNode();
            }

            if (value instanceof MappingNode && !hasSerializedTypeKey((MappingNode) value)) {
                fromNodeTree((MappingNode) value, section.createSection(keyString));
            } else {
                section.set(keyString, constructor.construct(value));
            }

            section.setComments(keyString, getCommentLines(key.getBlockComments()));
            if (value instanceof MappingNode || value instanceof SequenceNode) {
                section.setInlineComments(keyString,
                        getCommentLines(key.getInLineComments()));
            } else {
                section.setInlineComments(keyString,
                        getCommentLines(value.getInLineComments()));
            }
        }
    }

    /**
     * YAML map 是否带 {@code ==} 类型键（是则整体交给 ConfigurationSerialization）。
     */
    private boolean hasSerializedTypeKey(final MappingNode node) {
        for (final NodeTuple nodeTuple : node.getValue()) {
            final Node keyNode = nodeTuple.getKeyNode();
            if (!(keyNode instanceof ScalarNode)) {
                continue;
            }
            if (((ScalarNode) keyNode).getValue()
                    .equals(ConfigurationSerialization.SERIALIZED_TYPE_KEY)) {
                return true;
            }
        }
        return false;
    }

    private MappingNode toNodeTree(final ConfigurationSection section) {
        final List<NodeTuple> nodeTuples = new ArrayList<>();
        for (final Map.Entry<String, Object> entry : section.getValues(false).entrySet()) {
            final Node key = representer.represent(entry.getKey());
            final Node value;
            if (entry.getValue() instanceof ConfigurationSection subSection) {
                value = toNodeTree(subSection);
            } else {
                value = representer.represent(entry.getValue());
            }
            key.setBlockComments(
                    getCommentLines(section.getComments(entry.getKey()), CommentType.BLOCK));
            if (value instanceof MappingNode || value instanceof SequenceNode) {
                key.setInLineComments(
                        getCommentLines(section.getInlineComments(entry.getKey()),
                                CommentType.IN_LINE));
            } else {
                value.setInLineComments(
                        getCommentLines(section.getInlineComments(entry.getKey()),
                                CommentType.IN_LINE));
            }
            nodeTuples.add(new NodeTuple(key, value));
        }
        return new MappingNode(Tag.MAP, nodeTuples, DumperOptions.FlowStyle.BLOCK);
    }

    // ================================================================ 注释转换

    private List<String> getCommentLines(final List<CommentLine> comments) {
        final List<String> lines = new ArrayList<>();
        if (comments != null) {
            for (final CommentLine comment : comments) {
                if (comment.getCommentType() == CommentType.BLANK_LINE) {
                    lines.add(null);
                } else {
                    String line = comment.getValue();
                    line = line.startsWith(" ") ? line.substring(1) : line;
                    lines.add(line);
                }
            }
        }
        return lines;
    }

    private List<CommentLine> getCommentLines(final List<String> comments,
                                             final CommentType commentType) {
        final List<CommentLine> lines = new ArrayList<>();
        for (final String comment : comments) {
            if (comment == null) {
                lines.add(new CommentLine(null, null, "", CommentType.BLANK_LINE));
            } else {
                final String line = comment.isEmpty() ? comment : " " + comment;
                lines.add(new CommentLine(null, null, line, commentType));
            }
        }
        return lines;
    }

    /**
     * 去掉 header 末尾的分隔空行与开头的空行（向后兼容旧格式）。
     */
    private List<String> loadHeader(final List<String> header) {
        final LinkedList<String> list = new LinkedList<>(header);
        if (!list.isEmpty()) {
            list.removeLast();
        }
        while (!list.isEmpty() && list.peek() == null) {
            list.remove();
        }
        return list;
    }

    /**
     * header 末尾补一个空行，与正文注释分隔。
     */
    private List<String> saveHeader(final List<String> header) {
        final LinkedList<String> list = new LinkedList<>(header);
        if (!list.isEmpty()) {
            list.add(null);
        }
        return list;
    }

    // ================================================================ options / 静态工厂

    @Override
    public YamlConfigurationOptions options() {
        if (options == null) {
            options = new YamlConfigurationOptions(this);
        }
        return (YamlConfigurationOptions) options;
    }

    /**
     * 从文件加载；加载失败（不存在/语法错）时打印日志并返回空配置（Bukkit 语义）。
     */
    public static YamlConfiguration loadConfiguration(final File file) {
        if (file == null) {
            throw new IllegalArgumentException("File cannot be null");
        }
        final YamlConfiguration config = new YamlConfiguration();
        try {
            config.load(file);
        } catch (final FileNotFoundException ex) {
            // 文件不存在 → 空配置（Bukkit 语义）
        } catch (final IOException ex) {
            Bukkit.getLogger().log(Level.SEVERE, "Cannot load " + file, ex);
        } catch (final InvalidConfigurationException ex) {
            Bukkit.getLogger().log(Level.SEVERE, "Cannot load " + file, ex);
        }
        return config;
    }

    /**
     * 从 Reader 加载；失败时打印日志并返回空配置（Bukkit 语义）。
     */
    public static YamlConfiguration loadConfiguration(final Reader reader) {
        if (reader == null) {
            throw new IllegalArgumentException("Stream cannot be null");
        }
        final YamlConfiguration config = new YamlConfiguration();
        try {
            config.load(reader);
        } catch (final IOException ex) {
            Bukkit.getLogger().log(Level.SEVERE, "Cannot load configuration from stream", ex);
        } catch (final InvalidConfigurationException ex) {
            Bukkit.getLogger().log(Level.SEVERE, "Cannot load configuration from stream", ex);
        }
        return config;
    }
}
