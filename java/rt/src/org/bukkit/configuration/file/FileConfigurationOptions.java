package org.bukkit.configuration.file;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.configuration.MemoryConfigurationOptions;

/**
 * {@link FileConfiguration} 的选项：header / footer / 注释解析开关。
 *
 * <p>语义对齐 Paper API 1.21.11（{@code parseComments} 默认取系统属性
 * {@code Paper.parseYamlCommentsByDefault}，缺省 {@code true}）。
 */
public class FileConfigurationOptions extends MemoryConfigurationOptions {

    private List<String> header = Collections.emptyList();
    private List<String> footer = Collections.emptyList();
    private static final boolean PAPER_PARSE_COMMENTS_BY_DEFAULT =
            Boolean.parseBoolean(System.getProperty("Paper.parseYamlCommentsByDefault", "true"));
    private boolean parseComments = PAPER_PARSE_COMMENTS_BY_DEFAULT;

    protected FileConfigurationOptions(final MemoryConfiguration configuration) {
        super(configuration);
    }

    @Override
    public FileConfiguration configuration() {
        return (FileConfiguration) super.configuration();
    }

    @Override
    public FileConfigurationOptions copyDefaults(final boolean value) {
        super.copyDefaults(value);
        return this;
    }

    @Override
    public FileConfigurationOptions pathSeparator(final char value) {
        super.pathSeparator(value);
        return this;
    }

    /**
     * 保存时写到文件顶部的注释（每项一行；null 表示空行；空串表示空注释行）。
     */
    public List<String> getHeader() {
        return header;
    }

    /**
     * 旧接口：header 每行拼接（末行也带换行），等价于旧 Bukkit 行为。
     */
    public String header() {
        final StringBuilder builder = new StringBuilder();
        for (final String line : header) {
            builder.append((line == null) ? "\n" : line + "\n");
        }
        return builder.toString();
    }

    /**
     * 设置保存时写到文件顶部的注释（每项一行）。
     */
    public FileConfigurationOptions setHeader(final List<String> value) {
        this.header = (value == null) ? Collections.emptyList()
                : Collections.unmodifiableList(value);
        return this;
    }

    /**
     * 旧接口：按 {@code \n} 切分设置 header。
     */
    public FileConfigurationOptions header(final String value) {
        this.header = (value == null) ? Collections.emptyList()
                : Collections.unmodifiableList(Arrays.asList(value.split("\\n")));
        return this;
    }

    /**
     * 保存时写到文件底部的注释（每项一行；null 表示空行）。
     */
    public List<String> getFooter() {
        return footer;
    }

    /**
     * 设置保存时写到文件底部的注释（每项一行）。
     */
    public FileConfigurationOptions setFooter(final List<String> value) {
        this.footer = (value == null) ? Collections.emptyList()
                : Collections.unmodifiableList(value);
        return this;
    }

    /**
     * 是否加载/保存注释（默认 true）。
     */
    public boolean parseComments() {
        return parseComments;
    }

    /**
     * 设置是否加载/保存注释。
     */
    public MemoryConfigurationOptions parseComments(final boolean value) {
        parseComments = value;
        return this;
    }

    /**
     * 兼容旧 API：等价于 {@link #parseComments()}。
     */
    public boolean copyHeader() {
        return parseComments;
    }

    /**
     * 兼容旧 API：等价于 {@link #parseComments(boolean)}。
     */
    public FileConfigurationOptions copyHeader(final boolean value) {
        parseComments = value;
        return this;
    }
}
