package org.bukkit.configuration.file;

import java.util.List;

/**
 * {@link YamlConfiguration} 的选项：缩进 / 行宽 / 代码点上限。
 *
 * <p>语义对齐 Paper API 1.21.11。
 */
public class YamlConfigurationOptions extends FileConfigurationOptions {

    private int indent = 2;
    private int width = 80;
    private int codePointLimit = Integer.MAX_VALUE;

    protected YamlConfigurationOptions(final YamlConfiguration configuration) {
        super(configuration);
    }

    @Override
    public YamlConfiguration configuration() {
        return (YamlConfiguration) super.configuration();
    }

    @Override
    public YamlConfigurationOptions copyDefaults(final boolean value) {
        super.copyDefaults(value);
        return this;
    }

    @Override
    public YamlConfigurationOptions pathSeparator(final char value) {
        super.pathSeparator(value);
        return this;
    }

    @Override
    public YamlConfigurationOptions setHeader(final List<String> value) {
        super.setHeader(value);
        return this;
    }

    @Override
    public YamlConfigurationOptions header(final String value) {
        super.header(value);
        return this;
    }

    @Override
    public YamlConfigurationOptions setFooter(final List<String> value) {
        super.setFooter(value);
        return this;
    }

    @Override
    public YamlConfigurationOptions parseComments(final boolean value) {
        super.parseComments(value);
        return this;
    }

    @Override
    public YamlConfigurationOptions copyHeader(final boolean value) {
        super.copyHeader(value);
        return this;
    }

    /**
     * 每级缩进空格数（默认 2，允许 2..9）。
     */
    public int indent() {
        return indent;
    }

    /**
     * 设置每级缩进空格数（2..9）。
     */
    public YamlConfigurationOptions indent(final int value) {
        if (value < 2) {
            throw new IllegalArgumentException("Indent must be at least 2 characters");
        }
        if (value > 9) {
            throw new IllegalArgumentException("Indent cannot be greater than 9 characters");
        }
        this.indent = value;
        return this;
    }

    /**
     * 单行最大宽度（超出会被折行，默认 80）。
     */
    public int width() {
        return width;
    }

    /**
     * 设置单行最大宽度。
     */
    public YamlConfigurationOptions width(final int value) {
        this.width = value;
        return this;
    }

    /**
     * 单文档最大代码点数（默认 {@link Integer#MAX_VALUE}，对齐 Paper）。
     */
    public int codePointLimit() {
        return codePointLimit;
    }

    /**
     * 设置单文档最大代码点数。
     */
    public YamlConfigurationOptions codePointLimit(final int codePointLimit) {
        this.codePointLimit = codePointLimit;
        return this;
    }
}
