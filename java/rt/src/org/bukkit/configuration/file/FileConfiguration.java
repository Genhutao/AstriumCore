package org.bukkit.configuration.file;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.bukkit.configuration.Configuration;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.MemoryConfiguration;

/**
 * 绑定文件的配置基类：{@code save(File/String)} / {@code load(File/String/Reader)}。
 *
 * <p>语义对齐 Paper API 1.21.11；文件读写固定 UTF-8（真实 Bukkit 的
 * {@code load(File)} 用 UTF-8，{@code save(File)} 也用 UTF-8）。
 */
public abstract class FileConfiguration extends MemoryConfiguration {

    public FileConfiguration() {
        super();
    }

    public FileConfiguration(final Configuration defaults) {
        super(defaults);
    }

    /**
     * 保存到文件（UTF-8，自动创建父目录，覆盖已有文件）。
     */
    public void save(final File file) throws IOException {
        checkArgument(file != null, "File cannot be null");
        final File parent = file.getParentFile();
        if (parent != null) {
            Files.createDirectories(parent.toPath());
        }
        final String data = saveToString();
        try (Writer writer = new OutputStreamWriter(
                new FileOutputStream(file), StandardCharsets.UTF_8)) {
            writer.write(data);
        }
    }

    /**
     * 保存到文件路径。
     */
    public void save(final String file) throws IOException {
        checkArgument(file != null, "File cannot be null");
        save(new File(file));
    }

    /**
     * 序列化为字符串（不绑文件；由子类实现具体格式）。
     */
    public abstract String saveToString();

    /**
     * 从文件加载（UTF-8）。加载前清空当前值（默认值链保留）。
     */
    public void load(final File file)
            throws FileNotFoundException, IOException, InvalidConfigurationException {
        checkArgument(file != null, "File cannot be null");
        final FileInputStream stream = new FileInputStream(file);
        load(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    /**
     * 从 Reader 加载（逐行读取后交给 {@link #loadFromString(String)}）。
     */
    public void load(final Reader reader) throws IOException, InvalidConfigurationException {
        checkArgument(reader != null, "Reader cannot be null");
        final BufferedReader input = (reader instanceof BufferedReader)
                ? (BufferedReader) reader : new BufferedReader(reader);
        final StringBuilder builder = new StringBuilder();
        try {
            String line;
            while ((line = input.readLine()) != null) {
                builder.append(line);
                builder.append('\n');
            }
        } finally {
            input.close();
        }
        loadFromString(builder.toString());
    }

    /**
     * 从文件路径加载。
     */
    public void load(final String file)
            throws FileNotFoundException, IOException, InvalidConfigurationException {
        checkArgument(file != null, "File cannot be null");
        load(new File(file));
    }

    /**
     * 从字符串加载（清空当前值后解析）。
     */
    public abstract void loadFromString(String contents) throws InvalidConfigurationException;

    /**
     * 兼容旧 API —— 真实 Paper 已废弃且恒返回空串（header 由
     * {@link FileConfigurationOptions#getHeader()} 负责）。
     */
    protected String buildHeader() {
        return "";
    }

    @Override
    public FileConfigurationOptions options() {
        if (options == null) {
            options = new FileConfigurationOptions(this);
        }
        return (FileConfigurationOptions) options;
    }

    private static void checkArgument(final boolean condition, final String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
