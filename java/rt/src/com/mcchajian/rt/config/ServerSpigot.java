package com.mcchajian.rt.config;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.logging.Logger;

import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * {@link Server.Spigot} 的真实实现：{@code spigot.yml} / {@code bukkit.yml} /
 * {@code paper.yml} 的只读配置入口（取代 {@code Server.Spigot} 的 UOE 桩）。
 *
 * <p>上游 Spigot/Paper 的语义就是"读文件 → 返回配置对象"：
 * <ul>
 *   <li>{@link #getConfig()} / {@link #getSpigotConfig()}：{@code spigot.yml}；</li>
 *   <li>{@link #getBukkitConfig()}：{@code bukkit.yml}；</li>
 *   <li>{@link #getPaperConfig()}：{@code paper.yml}（Paper 独有，vanilla/Spigot 没有）。</li>
 * </ul>
 *
 * <h2>路径解析（每个文件同规则，优先级从高到低）</h2>
 * <ol>
 *   <li>系统属性 {@code -Dmcchajian.<name>.yml=<path>}；</li>
 *   <li>环境变量 {@code MCCHAJIAN_<NAME>_YML=<path>}；</li>
 *   <li>默认 {@code <工作目录>/<name>.yml}（vanilla/Spigot 服务器布局）。</li>
 * </ol>
 *
 * <h2>缺失 / 解析失败语义（对齐 Spigot，不冒充）</h2>
 * <ul>
 *   <li>文件不存在 → 返回<b>空配置对象</b>（上游 {@code YamlConfiguration.loadConfiguration}
 *       的真实语义），并打印一次明确的 {@code [config]} 日志说明"未配置"；</li>
 *   <li>YAML 语法错误 → 由 {@link YamlConfiguration#loadConfiguration(File)} 记
 *       {@code SEVERE}（带行列）并返回空配置（上游语义）；</li>
 *   <li>不伪造 bukkit.yml/spigot.yml 的内置默认值：本运行时没有 Spigot 的内置
 *       default 表，返回空配置 = "文件里没写"，调用方 {@code get(key, default)}
 *       仍可按自己的默认值工作。</li>
 * </ul>
 *
 * <p>线程模型：配置对象首次访问时加载并缓存（与上游一致：同一实例，插件改内存值
 * 可见）；{@link #reload()} 重新读盘换实例（{@code /reload} 语义）。
 */
public final class ServerSpigot extends Server.Spigot {

    private static final Logger LOGGER = Logger.getLogger("mcchajian");

    /** {@code spigot.yml} 的系统属性和环境变量名。 */
    public static final String PROP_SPIGOT = "mcchajian.spigot.yml";
    public static final String ENV_SPIGOT = "MCCHAJIAN_SPIGOT_YML";
    /** {@code bukkit.yml} 的系统属性和环境变量名。 */
    public static final String PROP_BUKKIT = "mcchajian.bukkit.yml";
    public static final String ENV_BUKKIT = "MCCHAJIAN_BUKKIT_YML";
    /** {@code paper.yml} 的系统属性和环境变量名。 */
    public static final String PROP_PAPER = "mcchajian.paper.yml";
    public static final String ENV_PAPER = "MCCHAJIAN_PAPER_YML";

    private static final ServerSpigot INSTANCE = new ServerSpigot();

    private final ConfigRef spigot = new ConfigRef("spigot.yml", PROP_SPIGOT, ENV_SPIGOT);
    private final ConfigRef bukkit = new ConfigRef("bukkit.yml", PROP_BUKKIT, ENV_BUKKIT);
    private final ConfigRef paper = new ConfigRef("paper.yml", PROP_PAPER, ENV_PAPER);

    private ServerSpigot() {
    }

    /** 进程级单例（{@code Server.spigot()} 的返回对象；与上游一致：同一实例）。 */
    public static ServerSpigot get() {
        return INSTANCE;
    }

    @Override
    public YamlConfiguration getConfig() {
        return spigot.get();
    }

    @Override
    public YamlConfiguration getSpigotConfig() {
        return spigot.get();
    }

    @Override
    public YamlConfiguration getBukkitConfig() {
        return bukkit.get();
    }

    @Override
    public YamlConfiguration getPaperConfig() {
        return paper.get();
    }

    /** 放弃缓存，下次访问重新读盘（{@code /reload} 语义）。 */
    public void reload() {
        spigot.invalidate();
        bukkit.invalidate();
        paper.invalidate();
    }

    /** 配置文件路径（诊断/自测用）。 */
    public Path pathOf(final String fileName) {
        switch (fileName) {
            case "spigot.yml":
                return spigot.path();
            case "bukkit.yml":
                return bukkit.path();
            case "paper.yml":
                return paper.path();
            default:
                throw new IllegalArgumentException("未知配置文件: " + fileName);
        }
    }

    /** 文件当前是否真实存在（诊断用；false = 未配置）。 */
    public boolean exists(final String fileName) {
        return pathOf(fileName).toFile().isFile();
    }

    /** 单个配置文件懒加载容器。 */
    private static final class ConfigRef {
        private final String fileName;
        private final String propName;
        private final String envName;
        private final Path path;
        private volatile YamlConfiguration loaded;   // null = 未加载
        private volatile boolean missingLogged;

        ConfigRef(final String fileName, final String propName, final String envName) {
            this.fileName = fileName;
            this.propName = propName;
            this.envName = envName;
            this.path = resolvePath(fileName, propName, envName);
        }

        Path path() {
            return path;
        }

        YamlConfiguration get() {
            YamlConfiguration config = loaded;
            if (config == null) {
                synchronized (this) {
                    config = loaded;
                    if (config == null) {
                        config = load();
                        loaded = config;
                    }
                }
            }
            return config;
        }

        void invalidate() {
            synchronized (this) {
                loaded = null;
                missingLogged = false;
            }
        }

        private YamlConfiguration load() {
            final File file = path.toFile();
            if (!file.isFile()) {
                if (!missingLogged) {
                    missingLogged = true;
                    LOGGER.info("[config] " + fileName + " 未配置（" + path
                            + " 不存在；-D" + propName + " / " + envName
                            + " 可显式指定），返回空配置（上游 Spigot 语义）");
                }
                return new YamlConfiguration();
            }
            return YamlConfiguration.loadConfiguration(file);
        }

        private static Path resolvePath(final String fileName, final String propName,
                                        final String envName) {
            final String prop = System.getProperty(propName);
            if (prop != null && !prop.trim().isEmpty()) {
                return Paths.get(prop.trim()).toAbsolutePath();
            }
            final String env = System.getenv(envName);
            if (env != null && !env.trim().isEmpty()) {
                return Paths.get(env.trim()).toAbsolutePath();
            }
            return Paths.get(fileName).toAbsolutePath();
        }
    }
}
