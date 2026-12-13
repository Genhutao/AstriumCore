package org.bukkit.plugin.java;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventManager;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginBase;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginLoader;

/**
 * task-123：<b>功能版</b> {@code org.bukkit.plugin.java.JavaPlugin}（替代 codegen 生成壳）。
 *
 * <p>背景：生成壳的构造器是 {@code throw new UnsupportedOperationException("stub")}。
 * 任何按 paper-api 编译的真实插件都是 {@code extends JavaPlugin}，实例化时
 * 隐式调 {@code super()} → 立刻抛 UOE，插件永远无法加载。本类提供真实加载所需的
 * <b>最小功能面</b>：运行时上下文注入（description/server/dataFolder/classLoader/logger）、
 * 数据目录、资源保存、logger、生命周期回调（空实现，由插件覆盖）。
 *
 * <p><b>不实现的部分按铁律明确报错</b>：{@code registerCommand(BasicCommand)} 缺
 * Brigadier 命令注册桥。<b>YAML 配置子系统已接（task bukkit-config）</b>：
 * {@code getConfig/saveConfig/reloadConfig/saveDefaultConfig} 读写真实
 * {@code <dataFolder>/config.yml}（{@link org.bukkit.configuration.file.YamlConfiguration}），
 * 默认值来自插件 jar 内 {@code config.yml}。<b>命令子系统已接（task-124）</b>：
 * {@code getCommand} 从服务器命令表查本插件的命令，命令来自 plugin.yml 的
 * {@code commands:} 段（见 {@code com.mcchajian.rt.command.CommandRegistry}）。
 *
 * <p>本类已登记在 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 */
public abstract class JavaPlugin extends PluginBase implements Plugin {

    private Server server;
    private PluginDescriptionFile description;
    private File dataFolder;
    private File file;
    private ClassLoader classLoader;
    private Logger logger;
    private volatile boolean enabled;
    private boolean naggable;
    /** {@code <dataFolder>/config.yml}（懒创建）。 */
    private File configFile;
    /** 插件配置存储（懒创建；rt 层实现，见 {@link com.mcchajian.rt.config.PluginConfigStore}）。 */
    private com.mcchajian.rt.config.PluginConfigStore configStore;

    /**
     * 由 {@code com.mcchajian.rt.plugin.PluginLoader} 在实例化后调用，注入运行时上下文。
     *
     * <p>真实 Bukkit 由 {@code JavaPluginLoader} 调 {@code init(...)}；本运行时的
     * classloading 在 Java 侧（{@code URLClassLoader}），加载器拿到实例后调用本方法。
     *
     * @param pluginDescription 来自 C++ manifest 的插件元数据
     * @param pluginServer      宿主的 {@link Server}（{@code Bootstrap} 创建的 McServer）
     * @param pluginDataFolder  {@code <pluginsDir>/<name>}（必要时由调用方创建）
     * @param pluginFile        插件 jar 文件
     * @param loader            本插件的独立 classloader（父委派给 rt classloader）
     * @param pluginLogger      插件 logger（命名 = 插件名）
     */
    public final void init(final PluginDescriptionFile pluginDescription, final Server pluginServer,
                           final File pluginDataFolder, final File pluginFile,
                           final ClassLoader loader, final Logger pluginLogger) {
        this.description = pluginDescription;
        this.server = pluginServer;
        this.dataFolder = pluginDataFolder;
        this.file = pluginFile;
        this.classLoader = loader;
        this.logger = pluginLogger;
        setName(pluginDescription.getName());
        // task-124：命令子系统接通——解析本插件 jar 内 plugin.yml 的 commands: 段，
        // 创建 PluginCommand（name/description/usage/permission/aliases，绑定本插件）
        // 并注册进进程命令表。必须在 onLoad/onEnable 之前完成，插件的
        // getCommand(...) 才拿得到命令（Bukkit 的插件都在 onEnable 里注册执行器）。
        com.mcchajian.rt.command.CommandRegistry.registerPluginCommands(this);
    }

    // ------------------------------------------------------------ 上下文

    @Override
    public final Server getServer() {
        final Server s = server;
        return (s != null) ? s : Bukkit.getServer();
    }

    @Override
    public final boolean isEnabled() {
        return enabled;
    }

    /** 由加载器在 {@code onEnable()} 成功后置 true、{@code onDisable()} 前置 false。 */
    public final void setEnabled(final boolean value) {
        this.enabled = value;
    }

    @Override
    public final File getDataFolder() {
        File folder = dataFolder;
        if (folder == null) {
            folder = com.mcchajian.rt.plugin.PluginLoader.dataFolderFor(getName());
            dataFolder = folder;
        }
        return folder;
    }

    @Override
    public final Path getDataPath() {
        return getDataFolder().toPath();
    }

    /** 插件 jar 文件（可能为 null，表示非 jar 直接加载）。 */
    protected File getFile() {
        return file;
    }

    /** 本插件的独立 classloader（加载 jar 用；可能为 null）。 */
    protected final ClassLoader getClassLoader() {
        return classLoader;
    }

    @Override
    public final PluginDescriptionFile getDescription() {
        return description;
    }

    @Override
    public final PluginMeta getPluginMeta() {
        return description;
    }

    @Override
    public final PluginLoader getPluginLoader() {
        // 真实 Bukkit 的 PluginLoader 是 jar 加载器抽象；本运行时由
        // com.mcchajian.rt.plugin.PluginLoader 承担，且不暴露为 Bukkit API。
        return null;
    }

    @Override
    public final Logger getLogger() {
        Logger log = logger;
        if (log == null) {
            log = Logger.getLogger(getName());
            logger = log;
        }
        return log;
    }

    @Override
    public final boolean isNaggable() {
        return naggable;
    }

    @Override
    public final void setNaggable(final boolean value) {
        this.naggable = value;
    }

    // ------------------------------------------------------------ 资源

    @Override
    public final InputStream getResource(final String filename) {
        final ClassLoader loader = classLoader;
        if (loader == null || filename == null || filename.isEmpty()) {
            return null;
        }
        return loader.getResourceAsStream(filename);
    }

    /**
     * 把插件 jar 内 {@code path} 资源复制到数据目录（{@code replace=false} 时已存在则跳过）。
     * 这是真实文件操作，不是桩。
     */
    @Override
    public void saveResource(final String path, final boolean replace) {
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("saveResource: path 不能为空");
        }
        final File out = new File(getDataFolder(), path.replace('\\', '/'));
        if (out.exists() && !replace) {
            return;
        }
        final InputStream in = getResource(path);
        if (in == null) {
            throw new IllegalArgumentException(
                    "saveResource: 插件 jar 内找不到资源 '" + path + "'（" + file + "）");
        }
        try (InputStream stream = in) {
            final File parent = out.getParentFile();
            if (parent != null) {
                Files.createDirectories(parent.toPath());
            }
            Files.copy(stream, out.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            getLogger().log(Level.SEVERE, "saveResource 失败: " + out, ex);
        }
    }

    @Override
    public void saveDefaultConfig() {
        if (getResource("config.yml") == null) {
            // 插件没带默认配置 —— Bukkit 的语义是"无事发生"，不是错误。
            return;
        }
        saveResource("config.yml", false);
    }

    /**
     * 本插件的 {@code config.yml} 路径（懒创建，不要求文件存在）。
     */
    public final File getConfigFile() {
        File target = configFile;
        if (target == null) {
            target = new File(getDataFolder(), "config.yml");
            configFile = target;
        }
        return target;
    }

    /**
     * 配置存储（懒创建；真正实现见 {@link com.mcchajian.rt.config.PluginConfigStore}）。
     */
    private synchronized com.mcchajian.rt.config.PluginConfigStore configStore() {
        com.mcchajian.rt.config.PluginConfigStore store = configStore;
        if (store == null) {
            store = new com.mcchajian.rt.config.PluginConfigStore(
                    getConfigFile(), () -> getResource("config.yml"), getLogger());
            configStore = store;
        }
        return store;
    }

    /**
     * <b>真实实现</b>（Bukkit 语义）：懒加载 {@code <dataFolder>/config.yml}，
     * 并把插件 jar 内的 {@code config.yml} 设为默认值链。
     *
     * <p>文件不存在 = 空配置（不报错）；YAML 语法错误会由
     * {@code YamlConfiguration.loadConfiguration} 记 SEVERE 日志（带行号）后返回空配置。
     */
    @Override
    public FileConfiguration getConfig() {
        return configStore().get();
    }

    /**
     * <b>真实实现</b>：重新读盘 + 重新接默认值（丢掉的运行时修改不会被保存）。
     */
    @Override
    public void reloadConfig() {
        configStore().reload();
    }

    /**
     * <b>真实实现</b>：把当前配置写回 {@code <dataFolder>/config.yml}（UTF-8）。
     * 写失败按 Bukkit 语义记 SEVERE 日志，不向插件抛异常。
     */
    @Override
    public void saveConfig() {
        try {
            configStore().save();
        } catch (final IOException ex) {
            getLogger().log(Level.SEVERE, "Could not save config to " + getConfigFile(), ex);
        }
    }

    // ------------------------------------------------------------ 生命周期

    @Override
    public void onLoad() {
        // 默认空实现（与 Bukkit 一致：插件按需覆盖）。
    }

    @Override
    public void onEnable() {
        // 默认空实现（与 Bukkit 一致：插件按需覆盖）。
    }

    @Override
    public void onDisable() {
        // 默认空实现（与 Bukkit 一致：插件按需覆盖）。
    }

    @Override
    public boolean onCommand(final CommandSender sender, final Command command,
                             final String label, final String[] args) {
        return false;
    }

    @Override
    public List<String> onTabComplete(final CommandSender sender, final Command command,
                                      final String alias, final String[] args) {
        return Collections.emptyList();
    }

    // ------------------------------------------------------------ 无数据源

    @Override
    public final ChunkGenerator getDefaultWorldGenerator(final String worldName, final String id) {
        return null;
    }

    @Override
    public final BiomeProvider getDefaultBiomeProvider(final String worldName, final String id) {
        return null;
    }

    /**
     * 生命周期事件系统未实现：本运行时的生命周期由
     * {@code com.mcchajian.rt.plugin.PluginLoader} 直接调 onLoad/onEnable/onDisable。
     * 返回 null（不假装注册了生命周期事件）。
     */
    @Override
    public final LifecycleEventManager<Plugin> getLifecycleManager() {
        return null;
    }

    /**
     * task-124：<b>真实实现</b>（Bukkit 语义）——从服务器命令表查 {@link PluginCommand}，
     * 并要求该命令归属本插件；查不到或属于别的插件 → 返回 null（"本插件没有这个命令"）。
     *
     * <p>命令在 {@link #init} 时从本插件 jar 内 plugin.yml 的 {@code commands:} 段解析并注册
     * （见 {@code com.mcchajian.rt.command.CommandRegistry}）。
     */
    public final org.bukkit.command.PluginCommand getCommand(final String name) {
        if (name == null || name.trim().isEmpty()) {
            return null;
        }
        final org.bukkit.command.PluginCommand command =
                com.mcchajian.rt.command.CommandRegistry.getPluginCommand(name);
        if (command == null || command.getPlugin() != this) {
            return null;
        }
        return command;
    }

    /** 命令子系统未接：明确报错，不静默忽略命令注册。 */
    public final void registerCommand(final String name,
                                      final io.papermc.paper.command.brigadier.BasicCommand command) {
        throw new UnsupportedOperationException(
                "not implemented: JavaPlugin.registerCommand（缺命令子系统）");
    }

    public final void registerCommand(final String name, final String description,
                                      final io.papermc.paper.command.brigadier.BasicCommand command) {
        throw new UnsupportedOperationException(
                "not implemented: JavaPlugin.registerCommand（缺命令子系统）");
    }

    public final void registerCommand(final String name, final java.util.Collection<String> aliases,
                                      final io.papermc.paper.command.brigadier.BasicCommand command) {
        throw new UnsupportedOperationException(
                "not implemented: JavaPlugin.registerCommand（缺命令子系统）");
    }

    public final void registerCommand(final String name, final String description,
                                      final java.util.Collection<String> aliases,
                                      final io.papermc.paper.command.brigadier.BasicCommand command) {
        throw new UnsupportedOperationException(
                "not implemented: JavaPlugin.registerCommand（缺命令子系统）");
    }

    @Override
    public String toString() {
        return "JavaPlugin{" + getName() + "}";
    }
}
