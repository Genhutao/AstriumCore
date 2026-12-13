package com.mcchajian.rt.config;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * 插件 {@code config.yml} 的懒加载存储（{@code JavaPlugin#getConfig/reloadConfig/saveConfig}
 * 的真实实现体）。
 *
 * <p>职责划分（与仓库其它专项一致）：
 * <ul>
 *   <li><b>{@code org.bukkit.*}</b>：Bukkit API 语义（配置树 / YAML 编解码）；</li>
 *   <li><b>本类（rt 层）</b>：文件生命周期 —— 懒加载、默认值来自插件 jar 内
 *       {@code config.yml} 资源、保存、失败日志。</li>
 * </ul>
 *
 * <p>语义对齐 Bukkit {@code JavaPlugin}：
 * <ul>
 *   <li>首次 {@link #get()} 才读文件（文件不存在 = 空配置，不报错）；</li>
 *   <li>默认值链来自插件 jar 的 {@code config.yml}（{@code setDefaults}），
 *       因此 {@code getConfig().getString("missing", "def")} 与插件自带默认值都能生效；</li>
 *   <li>YAML 语法错误：{@link YamlConfiguration#loadConfiguration(File)} 会
 *       {@code SEVERE} 日志（带行号）并返回空配置（Bukkit 语义；不静默）；</li>
 *   <li>{@link #save()} 写 UTF-8、自动建父目录。</li>
 * </ul>
 *
 * <p>线程安全：所有方法 {@code synchronized}（配置对象本身不保证线程安全，
 * 避免并发 reload 与 save 交叉）。
 */
public final class PluginConfigStore {

    private final File file;
    private final Supplier<InputStream> defaultResource;
    private final Logger logger;
    private FileConfiguration config;

    /**
     * @param file            配置文件（{@code <dataFolder>/config.yml}）
     * @param defaultResource 插件 jar 内 {@code config.yml} 的输入流提供者
     *                        （返回 null 表示插件没有自带默认配置）
     * @param logger          插件 logger（保存失败/默认配置读取失败时记录）
     */
    public PluginConfigStore(final File file, final Supplier<InputStream> defaultResource,
                             final Logger logger) {
        this.file = file;
        this.defaultResource = defaultResource;
        this.logger = logger;
    }

    /**
     * 配置文件对象（首次调用触发加载）。
     */
    public synchronized FileConfiguration get() {
        if (config == null) {
            reload();
        }
        return config;
    }

    /**
     * 重新从磁盘加载，并重新接上插件 jar 内的默认值。
     */
    public synchronized void reload() {
        final YamlConfiguration loaded = YamlConfiguration.loadConfiguration(file);
        final InputStream stream = (defaultResource == null) ? null : defaultResource.get();
        if (stream != null) {
            try (InputStream in = stream;
                 Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                loaded.setDefaults(YamlConfiguration.loadConfiguration(reader));
            } catch (final IOException ex) {
                logger.log(Level.SEVERE,
                        "Could not load default config.yml from plugin jar", ex);
            }
        }
        this.config = loaded;
    }

    /**
     * 把当前配置写回磁盘（不存在则创建；父目录自动创建）。
     *
     * @throws IOException 写文件失败（调用方决定是记日志还是上抛）
     */
    public synchronized void save() throws IOException {
        get().save(file);
    }

    /**
     * 配置文件路径。
     */
    public File file() {
        return file;
    }
}
