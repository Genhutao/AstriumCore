package com.mcchajian.rt.plugin;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.Server;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * task-123：<b>真实插件加载器</b>（classloading 属 JVM 专属动作，必须留 Java）。
 *
 * <p>职责划分（架构决策）：
 * <ul>
 *   <li><b>C++</b>（{@code native/src/plugin/discovery.h}）：递归扫 {@code plugins/**.jar}、
 *       解析 {@code plugin.yml}、产出 manifest 文本（name/version/main/api/jar/depend）；</li>
 *   <li><b>Java（本类）</b>：读 manifest 文本（环境变量，0 JNI、0 文件）→ 依赖拓扑排序 →
 *       每插件独立 {@link URLClassLoader}（<b>父委派</b>给 rt classloader）→
 *       {@code Class.forName(main)} → 校验 {@link Plugin} → 实例化 → {@code onLoad()}
 *       → {@code onEnable()} → 兼容自动登记 {@code @EventHandler}；关闭时逆序 {@code onDisable()}。</li>
 * </ul>
 *
 * <p><b>失败不静默</b>：坏 jar / 主类不存在 / 主类不是 Plugin / 缺依赖 / 循环依赖 /
 * 实例化或生命周期抛异常，全部以 {@code [plugin] FAILED ...} / {@code [plugin] ERROR ...}
 * 明确打印，且不中断其余独立插件、不使宿主崩溃。
 */
public final class PluginLoader {

    /** 插件目录环境变量（宿主 main.cpp 在 JVM 创建前设置）。 */
    public static final String ENV_PLUGINS_DIR = "MCCHAJIAN_PLUGINS_DIR";
    /** manifest 文本环境变量（宿主 main.cpp 在 JVM 创建前设置；0 文件、0 JNI）。 */
    public static final String ENV_MANIFEST = "MCCHAJIAN_PLUGIN_MANIFEST";
    /** 单测/调试覆盖：直接给 manifest 文本（其中可写 {@code \n} 表示换行）。 */
    public static final String PROP_MANIFEST = "mcchajian.plugin.manifest";
    /** 单测/调试覆盖：manifest 文件路径。 */
    public static final String PROP_MANIFEST_FILE = "mcchajian.plugin.manifest.file";
    /** 单测/调试覆盖：插件目录。 */
    public static final String PROP_PLUGINS_DIR = "mcchajian.plugins.dir";

    private PluginLoader() {
    }

    // 生命周期操作由类监视器串行化，事件派发只需要读取 JavaPlugin.isEnabled()。
    /** 已加载插件（加载顺序；关闭时逆序）。 */
    private static final List<LoadedPlugin> LOADED = new ArrayList<>();
    /** 插件名 → 描述（供 SimplePluginManager.isTransitiveDepend / getDescription 等）。 */
    private static final Map<String, PluginDescriptionFile> DESCRIPTIONS = new LinkedHashMap<>();
    /** 依赖图：插件名 → 直接 depend 列表（传递闭包供 isTransitiveDepend）。 */
    private static final Map<String, List<String>> DEPEND_GRAPH = new LinkedHashMap<>();
    /** 最近一次成功解析的 manifest（可能为 null）。 */
    private static PluginManifest lastManifest;
    /**
     * 最近一次加载使用的管理器（P1-09：{@code Server.reload()} / {@code disablePlugin}
     * 需要按插件身份注销监听器；{@code disableAll()} 没有 manager 参数，故在此记住）。
     */
    private static PluginManager lastManager;

    private enum State { DISABLED, ENABLING, ENABLED, DISABLING }

    /** 一条已加载记录。 */
    private static final class LoadedPlugin {
        final Plugin plugin;
        final String name;
        final URLClassLoader classLoader;
        final List<String> depends;
        State state = State.DISABLED; // guarded by the loader's lifecycle monitor

        LoadedPlugin(final Plugin plugin, final PluginManifest.Entry entry,
                     final URLClassLoader classLoader) {
            this.plugin = plugin;
            this.name = entry.name();
            this.classLoader = classLoader;
            this.depends = entry.depends();
        }
    }

    /** 加载期内部错误（携带"缺什么"的人话原因）。 */
    private static final class PluginLoadError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PluginLoadError(final String message) {
            super(message);
        }

        PluginLoadError(final String message, final Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 插件日志适配器：把"插件数据目录只读 → saveResource 写失败"的预期失败收敛成
     * <b>一行 WARN</b>，不再打整段 {@code AccessDeniedException} 堆栈。
     *
     * <p>背景：宿主沙箱 token / 只读挂载下，插件目录不可写是<b>预期</b>（插件仍可正常
     * 加载运行），但 {@code JavaPlugin.saveResource} 的通用 {@code catch (IOException)}
     * 会以 SEVERE + 完整堆栈打 stderr，每次启动都污染输出。这里只过滤
     * {@code saveResource 失败} + {@code AccessDeniedException} 这一种组合：
     * <b>不吞</b>（仍打印 WARN 行，含路径与异常类型），其余日志按 JUL 正常链路输出。
     *
     * <p>父 logger 取 JUL 同名 logger，保证普通日志仍走根 ConsoleHandler（输出格式与
     * 改动前逐字一致）。
     */
    private static final class PluginLogger extends Logger {
        PluginLogger(final String name) {
            super(name, null);
            setParent(Logger.getLogger(name));
        }

        @Override
        public void log(final Level level, final String msg, final Throwable thrown) {
            if (thrown instanceof java.nio.file.AccessDeniedException
                    && msg != null && msg.startsWith("saveResource")) {
                System.out.println("[plugin] WARN saveResource skipped"
                        + "（插件数据目录只读，跳过）: " + thrown.getMessage());
                return;
            }
            super.log(level, msg, thrown);
        }
    }

    // ------------------------------------------------------------------ 配置解析

    /** 插件目录：系统属性优先，其次环境变量；都没有返回 null。 */
    public static File resolvePluginsDir() {
        final String prop = System.getProperty(PROP_PLUGINS_DIR);
        if (prop != null && !prop.trim().isEmpty()) {
            return new File(prop.trim());
        }
        final String env = System.getenv(ENV_PLUGINS_DIR);
        if (env != null && !env.trim().isEmpty()) {
            return new File(env.trim());
        }
        return null;
    }

    /** manifest 文本：系统属性（调试）> 文件（调试）> 环境变量；都没有返回 null。 */
    public static String resolveManifestText() {
        final String prop = System.getProperty(PROP_MANIFEST);
        if (prop != null && !prop.isEmpty()) {
            // 便于命令行单测：把字面量 \n 还原成换行。
            return prop.replace("\\r\\n", "\n").replace("\\n", "\n");
        }
        final String fileProp = System.getProperty(PROP_MANIFEST_FILE);
        if (fileProp != null && !fileProp.trim().isEmpty()) {
            try {
                return Files.readString(new File(fileProp.trim()).toPath(), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                System.out.println("[plugin] ERROR manifest 文件读取失败: " + fileProp + ": "
                        + describe(ex));
                return null;
            }
        }
        final String env = System.getenv(ENV_MANIFEST);
        if (env != null && !env.trim().isEmpty()) {
            return env;
        }
        return null;
    }

    // ------------------------------------------------------------------ 加载入口

    /**
     * 启动时加载全部插件：解析 manifest → 依赖拓扑排序 → 逐插件加载 → 注册事件 → onEnable。
     *
     * <p>未配置（既无插件目录也无 manifest）时<b>静默返回 0</b>（不打印，保证默认运行零输出）。
     *
     * @param manager 插件管理器（派发/句柄登记；可为 null，此时只加载不注册）
     * @param server  宿主 Server（注入 JavaPlugin；可为 null）
     * @return 成功加载的插件数
     */
    public static synchronized int loadAll(final PluginManager manager, final Server server) {
        lastManager = manager;
        final String text = resolveManifestText();
        File dir = resolvePluginsDir();

        if (text == null) {
            if (dir == null) {
                // 未启用插件加载（无 --plugins）：零输出。
                return 0;
            }
            System.out.println("[plugin] ERROR 未提供 manifest（期望环境变量 " + ENV_MANIFEST
                    + "，由 C++ 侧 mc_plugin_build_manifest 写入；插件目录=" + dir + "）");
            return 0;
        }

        final PluginManifest manifest;
        try {
            manifest = PluginManifest.parse(text);
        } catch (IOException ex) {
            System.out.println("[plugin] ERROR manifest 解析失败: " + ex.getMessage());
            return 0;
        }
        if (dir == null && !manifest.source().isEmpty()) {
            dir = new File(manifest.source());
        }
        if (dir == null) {
            dir = new File("plugins");
        }
        lastManifest = manifest;

        int failures = 0;
        System.out.printf("[plugin] dir=%s entries=%d failed=%d%n", dir,
                manifest.entries().size(), manifest.failures().size());
        for (final PluginManifest.Failure f : manifest.failures()) {
            System.out.println("[plugin] FAILED scan " + f.jarPath() + ": " + f.error());
            failures++;
        }

        // 1) 名称登记（重复名 = 后出现者失败，真实 Bukkit 同样报 Ambiguous plugin name）
        final Map<String, PluginManifest.Entry> byName = new LinkedHashMap<>();
        final List<PluginManifest.Entry> candidates = new ArrayList<>();
        DEPEND_GRAPH.clear();
        for (final PluginManifest.Entry e : manifest.entries()) {
            final PluginManifest.Entry first = byName.get(e.name());
            if (first != null) {
                System.out.println("[plugin] FAILED " + e.jarPath() + ": 插件名重复 \"" + e.name()
                        + "\"（已由 " + first.jarPath() + " 占用）");
                failures++;
                continue;
            }
            byName.put(e.name(), e);
            candidates.add(e);
            DEPEND_GRAPH.put(e.name(), Collections.unmodifiableList(e.depends()));
        }

        // 2) 缺依赖（manifest 里根本没有该名字）→ 失败；再向依赖者传播
        final Set<String> failedNames = new LinkedHashSet<>();
        for (final PluginManifest.Entry e : candidates) {
            for (final String dep : e.depends()) {
                if (!byName.containsKey(dep)) {
                    System.out.println("[plugin] FAILED " + e.jarPath() + ": 缺依赖 \"" + dep
                            + "\"（manifest 中不存在该插件）");
                    failedNames.add(e.name());
                    failures++;
                    break;
                }
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (final PluginManifest.Entry e : candidates) {
                if (failedNames.contains(e.name())) {
                    continue;
                }
                for (final String dep : e.depends()) {
                    if (failedNames.contains(dep)) {
                        System.out.println("[plugin] FAILED " + e.jarPath() + ": 依赖 \"" + dep
                                + "\" 加载失败（级联）");
                        failedNames.add(e.name());
                        failures++;
                        changed = true;
                        break;
                    }
                }
            }
        }

        // 3) 依赖拓扑排序（Kahn；同级按 manifest 顺序，保证确定性）
        final List<PluginManifest.Entry> order = topoSort(candidates, failedNames, byName);
        final Set<String> orderedNames = new LinkedHashSet<>();
        for (final PluginManifest.Entry e : order) {
            orderedNames.add(e.name());
        }
        final List<String> unprocessed = new ArrayList<>();
        for (final PluginManifest.Entry e : candidates) {
            if (!failedNames.contains(e.name()) && !orderedNames.contains(e.name())) {
                unprocessed.add(e.name());
            }
        }
        if (!unprocessed.isEmpty()) {
            // 环上的节点无法排序：明确报环，其余已排出序的插件继续加载（不被环拖累）。
            failures += reportCycle(unprocessed, failedNames, byName);
        }

        // 4) 逐插件加载（onLoad）。拓扑序保证检查时每个硬依赖已处理。
        final List<LoadedPlugin> newlyLoaded = new ArrayList<>();
        for (final PluginManifest.Entry e : order) {
            try {
                final String blockedBy = unavailableDependency(e.depends(), false);
                if (blockedBy != null) {
                    throw new PluginLoadError("依赖 \"" + blockedBy + "\" 加载失败（级联）");
                }
                final LoadedPlugin lp = loadOne(e, manager, server);
                LOADED.add(lp);
                newlyLoaded.add(lp);
            } catch (PluginLoadError ex) {
                System.out.println("[plugin] FAILED " + e.jarPath() + ": " + ex.getMessage());
                failures++;
            }
        }

        // 5) 只有硬依赖完成 onEnable 后，依赖者才可注册监听器并启用。
        int enabled = 0;
        for (final LoadedPlugin lp : newlyLoaded) {
            if (enableOne(manager, lp, lp.plugin)) {
                enabled++;
            } else {
                failures++;
            }
        }

        System.out.printf("[plugin] loaded=%d enabled=%d failed=%d%n", LOADED.size(), enabled,
                failures);
        return newlyLoaded.size();
    }

    /** 关闭：<b>逆序</b>调 onDisable（并注销监听器），然后关闭各插件的 classloader。 */
    public static synchronized void disableAll() {
        final PluginManager manager = lastManager;
        for (int i = LOADED.size() - 1; i >= 0; i--) {
            final LoadedPlugin lp = LOADED.get(i);
            disableOne(manager, lp, lp.plugin, false);
        }
        for (final LoadedPlugin lp : LOADED) {
            closeQuietly(lp.classLoader);
        }
        LOADED.clear();
        DESCRIPTIONS.clear();
        DEPEND_GRAPH.clear();
        lastManifest = null;
        lastManager = null;
    }

    // ==================================================================
    // P1-09：单插件 disable / enable（PluginManager.disablePlugin/enablePlugin 的真源）
    //
    // 与 PluginLoader 的加载顺序/classloader 生命周期保持一致：
    //   · disable = enabled=false → 取消调度任务 → 按插件身份注销 @EventHandler 监听器
    //              → onDisable；插件句柄保留在 PluginManager.getPlugins()（Bukkit 语义：
    //                禁用不等于卸载；重新启用走 enable，卸载只能 reload/clearPlugins）；
    //   · enable  = 置 enabled=true → onEnable → 自动登记尚未登记的插件自身监听器。
    // ==================================================================

    /** 按实例/名字查找已加载记录（未由本加载器加载时返回 null）。 */
    private static LoadedPlugin find(final Plugin plugin) {
        if (plugin == null) {
            return null;
        }
        for (final LoadedPlugin lp : LOADED) {
            if (lp.plugin == plugin || lp.plugin.equals(plugin)) {
                return lp;
            }
        }
        return null;
    }

    /** 注销插件监听器（manager 为 SimplePluginManager 时精确按插件身份移除）。 */
    private static int unregisterListeners(final PluginManager manager, final Plugin plugin) {
        if (plugin == null || manager == null) {
            return 0;
        }
        if (manager instanceof org.bukkit.plugin.SimplePluginManager) {
            return ((org.bukkit.plugin.SimplePluginManager) manager)
                    .unregisterPluginListeners(plugin);
        }
        return 0;
    }

    /** 插件当前登记的监听器数（诊断/日志用）。 */
    private static int listenerCount(final PluginManager manager, final Plugin plugin) {
        if (plugin == null || !(manager instanceof org.bukkit.plugin.SimplePluginManager)) {
            return 0;
        }
        return ((org.bukkit.plugin.SimplePluginManager) manager).listenerCountForPlugin(plugin);
    }

    /**
     * {@code PluginManager#disablePlugin} 的实现（真实生命周期 + 监听器注销）。
     *
     * <p>不抛异常：生命周期异常只打 {@code [plugin] ERROR disable ...}，与加载路径同款。
     */
    public static synchronized void disable(final PluginManager manager, final Plugin plugin) {
        disableOne(manager, find(plugin), plugin, true);
    }

    /** 单插件 disable 的唯一实现点。 */
    private static void disableOne(final PluginManager manager, final LoadedPlugin lp,
                                   final Plugin plugin, final boolean verbose) {
        if (plugin == null || (lp != null && lp.state != State.ENABLED
                && lp.state != State.ENABLING)) {
            return;
        }
        final String name = (lp != null) ? lp.name : plugin.getName();
        if (lp != null) {
            lp.state = State.DISABLING;
        }
        try {
            final int removed = dropPluginActivity(manager, plugin);
            plugin.onDisable();
            if (verbose) {
                System.out.println("[plugin] disabled " + name
                        + " listeners_removed=" + removed);
            } else {
                System.out.println("[plugin] disabled " + name);
            }
        } catch (Throwable t) {
            System.out.println("[plugin] ERROR disable " + name + ": " + describe(t));
        } finally {
            if (lp != null) {
                lp.state = State.DISABLED;
            }
        }
    }

    private static int dropPluginActivity(final PluginManager manager, final Plugin plugin) {
        if (plugin instanceof JavaPlugin) {
            ((JavaPlugin) plugin).setEnabled(false);
        }
        final int removed;
        try {
            for (final var world : com.mcchajian.rt.bukkit.BukkitBridge.worlds()) {
                world.removePluginChunkTickets(plugin);
            }
            com.mcchajian.rt.scheduler.McScheduler.cancelPluginTasks(plugin);
        } finally {
            try {
                removed = unregisterListeners(manager, plugin);
                com.mcchajian.rt.bukkit.McPlayer.releaseVisibility(plugin);
            } finally {
                com.mcchajian.rt.messaging.PlayPluginMessaging.unregisterPlugin(plugin);
            }
        }
        return removed;
    }

    /**
     * {@code PluginManager#enablePlugin} 的实现（真实生命周期 + 监听器重新注册）。
     *
     * <p>若插件不是本加载器加载的（例如测试里手工 new 出来的），仍按 Bukkit 语义
     * 置 enabled + onEnable；插件是 Listener 时仍支持兼容自动登记。
     */
    public static synchronized void enable(final PluginManager manager, final Plugin plugin) {
        if (plugin == null) {
            return;
        }
        final LoadedPlugin lp = find(plugin);
        if ((lp == null || lp.state == State.DISABLED) && enableOne(manager, lp, plugin)) {
            System.out.println("[plugin] enabled " + ((lp != null) ? lp.name : plugin.getName())
                    + " listeners=" + listenerCount(manager, plugin));
        }
    }

    private static boolean enableOne(final PluginManager manager, final LoadedPlugin lp,
                                     final Plugin plugin) {
        final String name = (lp != null) ? lp.name : plugin.getName();
        if (lp != null) {
            if (lp.state != State.DISABLED) {
                return lp.state == State.ENABLED;
            }
            final String blockedBy = unavailableDependency(lp.depends, true);
            if (blockedBy != null) {
                System.out.println("[plugin] ERROR enable " + name + ": required plugin "
                        + blockedBy + " is not enabled");
                return false;
            }
            lp.state = State.ENABLING;
        }
        try {
            // onEnable 内可以调用 isEnabled 和注册调度任务；硬依赖检查只认完成后的状态。
            if (plugin instanceof JavaPlugin) {
                ((JavaPlugin) plugin).setEnabled(true);
            }
            plugin.onEnable();
            if (lp != null) {
                if (lp.state != State.ENABLING) {
                    System.out.println("[plugin] ERROR enable " + name + ": disabled during onEnable");
                    return false;
                }
                if (plugin instanceof JavaPlugin && !plugin.isEnabled()) {
                    throw new IllegalStateException("disabled during onEnable");
                }
                final String blockedBy = unavailableDependency(lp.depends, true);
                if (blockedBy != null) {
                    throw new IllegalStateException("required plugin " + blockedBy
                            + " was disabled during onEnable");
                }
            }
            if (plugin instanceof Listener listener) {
                if (manager instanceof org.bukkit.plugin.SimplePluginManager simpleManager) {
                    simpleManager.registerEventsIfAbsent(listener, plugin);
                } else if (manager != null) {
                    manager.registerEvents(listener, plugin);
                }
            }
            if (lp != null) {
                lp.state = State.ENABLED;
            }
            return true;
        } catch (Throwable t) {
            System.out.println("[plugin] ERROR enable " + name + ": " + describe(t));
            if (lp == null || lp.state == State.ENABLING) {
                disableOne(manager, lp, plugin, false);
            }
            return false;
        }
    }

    /** 按加载后的实际状态检查硬依赖，供启动和显式启用共用。 */
    private static String unavailableDependency(final List<String> depends,
                                                final boolean requireEnabled) {
        for (final String name : depends) {
            final LoadedPlugin dependency = findByName(name);
            if (dependency == null || (requireEnabled && dependency.state != State.ENABLED)) {
                return name;
            }
        }
        return null;
    }

    private static LoadedPlugin findByName(final String name) {
        for (final LoadedPlugin lp : LOADED) {
            if (lp.name.equals(name)) {
                return lp;
            }
        }
        return null;
    }

    /**
     * <b>{@code Server.reload()} 的插件级实现</b>（不安全，但可判定；见 McServer#reload 文档）。
     *
     * <p>步骤：逆序 disable 全部插件（注销监听器、关闭 classloader、清空加载表）→
     * 清空 PluginManager 里的旧插件句柄 → 重新从 manifest 加载（jar 文件在磁盘上的
     * <b>内容更新</b>会被重新 classload，因此覆盖同名 jar 的改动生效；<b>新加入</b>的
     * jar 文件不会出现——那需要 C++ 重扫插件目录，{@code native/**} 不在本任务写域，
     * 必须重启宿主）。
     *
     * @return 重新加载成功的插件数（0 = 无插件配置，正常）
     */
    public static synchronized int reload(final PluginManager manager, final Server server) {
        System.out.println("[reload] plugin reload start（仅插件+配置；世界/区块/连接不重载，"
                + "与真实 Bukkit 一样不保证 reload 安全）");
        disableAll();
        if (manager instanceof org.bukkit.plugin.SimplePluginManager) {
            ((org.bukkit.plugin.SimplePluginManager) manager).clearPluginHandles();
        }
        final int loaded = loadAll(manager, server);
        System.out.println("[reload] plugin reload done loaded=" + loaded);
        return loaded;
    }

    // ------------------------------------------------------------------ 单插件加载

    /**
     * 加载单个 manifest 条目：独立 URLClassLoader（父 = rt classloader，父委派）
     * → Class.forName(main) → 校验 Plugin → 实例化 → JavaPlugin.init 注入 → onLoad。
     */
    private static LoadedPlugin loadOne(final PluginManifest.Entry e, final PluginManager manager,
                                        final Server server) {
        final File jar = new File(e.jarPath());
        if (!jar.isFile()) {
            throw new PluginLoadError("jar 文件不存在: " + jar.getAbsolutePath());
        }

        final URLClassLoader classLoader;
        try {
            classLoader = new URLClassLoader(new URL[] {jar.toURI().toURL()},
                    PluginLoader.class.getClassLoader());
        } catch (IOException ex) {
            throw new PluginLoadError("创建 URLClassLoader 失败: " + describe(ex), ex);
        }

        try {
            final boolean paper = isPaperPlugin(jar);
            final Class<?> mainClass;
            try {
                mainClass = Class.forName(e.main(), !paper, classLoader);
            } catch (ClassNotFoundException ex) {
                throw new PluginLoadError("主类不存在: " + e.main() + "（jar 内无此类）", ex);
            } catch (LinkageError ex) {
                throw new PluginLoadError("主类链接失败: " + describe(ex), ex);
            }

            if (paper && (!JavaPlugin.class.isAssignableFrom(mainClass)
                    || mainClass.getClassLoader() != classLoader
                    || !isDefinedInJar(mainClass, jar))) {
                throw new PluginLoadError("paper-plugin.yml 主类必须由该 jar 定义且继承 JavaPlugin: "
                        + e.main());
            }
            if (!Plugin.class.isAssignableFrom(mainClass)) {
                throw new PluginLoadError("主类未实现 org.bukkit.plugin.Plugin: "
                        + mainClass.getName());
            }

            final Plugin plugin = instantiate(mainClass, e);
            final PluginDescriptionFile description = new PluginDescriptionFile(e.name(),
                    e.version(), e.main(), e.apiVersion(), e.depends(), Collections.emptyList(),
                    e.jarPath());
            DESCRIPTIONS.put(e.name(), description);

            if (plugin instanceof JavaPlugin) {
                final File dataFolder = dataFolderFor(e.name());
                ((JavaPlugin) plugin).init(description, server, dataFolder, jar, classLoader,
                        new PluginLogger(e.name()));
            }

            try {
                plugin.onLoad();
            } catch (Throwable t) {
                throw new PluginLoadError("onLoad 抛异常: " + describe(t), t);
            }

            // 插件句柄登记：SimplePluginManager.registerEvents(null, plugin) 会登记句柄
            // （使其进入 getPlugin/getPlugins 数据源；listener 为 null 时不扫方法）。
            if (manager != null) {
                try {
                    manager.registerEvents(null, plugin);
                } catch (Throwable t) {
                    throw new PluginLoadError("插件句柄登记失败: " + describe(t), t);
                }
            }

            System.out.printf("loaded plugin %s %s main=%s%n", e.name(), e.version(), e.main());
            return new LoadedPlugin(plugin, e, classLoader);
        } catch (PluginLoadError ex) {
            DESCRIPTIONS.remove(e.name());
            closeQuietly(classLoader);
            throw ex;
        } catch (Throwable t) {
            DESCRIPTIONS.remove(e.name());
            closeQuietly(classLoader);
            throw new PluginLoadError("加载异常: " + describe(t), t);
        }
    }

    private static boolean isDefinedInJar(final Class<?> mainClass, final File jar)
            throws IOException, URISyntaxException {
        final CodeSource source = mainClass.getProtectionDomain().getCodeSource();
        final URL location = (source == null) ? null : source.getLocation();
        return location != null && "file".equals(location.getProtocol())
                && Files.isSameFile(jar.toPath(), Path.of(location.toURI()));
    }

    private static boolean isPaperPlugin(final File jar) throws IOException {
        try (JarFile archive = new JarFile(jar, false)) {
            return archive.getJarEntry("paper-plugin.yml") != null;
        }
    }

    /** 无参构造实例化（构造器抛出的异常明确带出根因，例如插件 API 的 UOE）。 */
    private static Plugin instantiate(final Class<?> mainClass, final PluginManifest.Entry e) {
        final Constructor<?> ctor;
        try {
            ctor = mainClass.getDeclaredConstructor();
        } catch (NoSuchMethodException ex) {
            throw new PluginLoadError("主类缺少无参构造器: " + mainClass.getName(), ex);
        }
        try {
            ctor.setAccessible(true);
        } catch (RuntimeException ignored) {
            // 公开构造器一般可直接用；失败则 newInstance 时再报真实错误
        }
        try {
            return (Plugin) ctor.newInstance();
        } catch (InvocationTargetException ex) {
            throw new PluginLoadError("主类构造器抛异常: " + describe(ex.getCause()), ex.getCause());
        } catch (Throwable t) {
            throw new PluginLoadError("主类实例化失败: " + describe(t), t);
        }
    }

    // ------------------------------------------------------------------ 拓扑排序

    /**
     * Kahn 拓扑排序（依赖在前）。入度 = 直接 depends 数（只统计未失败的依赖）。
     * 同层按 manifest 顺序出队（PriorityQueue 用条目下标）。
     *
     * @return 排好序的条目；若存在环，返回<b>已能排序的前缀</b>（环上节点由调用方另报）
     */
    private static List<PluginManifest.Entry> topoSort(final List<PluginManifest.Entry> candidates,
                                                       final Set<String> failedNames,
                                                       final Map<String, PluginManifest.Entry> byName) {
        final Map<String, Integer> indexOf = new LinkedHashMap<>();
        for (int i = 0; i < candidates.size(); i++) {
            indexOf.put(candidates.get(i).name(), i);
        }
        final Map<String, Integer> indegree = new LinkedHashMap<>();
        final Map<String, List<String>> dependents = new LinkedHashMap<>();
        final PriorityQueue<Integer> ready = new PriorityQueue<>();

        for (final PluginManifest.Entry e : candidates) {
            if (failedNames.contains(e.name())) {
                continue;
            }
            int deg = 0;
            for (final String dep : e.depends()) {
                if (failedNames.contains(dep) || !byName.containsKey(dep)) {
                    continue; // 已失败/缺失的依赖不参与排序（该条目已在前面被判失败）
                }
                deg++;
                dependents.computeIfAbsent(dep, k -> new ArrayList<>()).add(e.name());
            }
            indegree.put(e.name(), deg);
            if (deg == 0) {
                ready.add(indexOf.get(e.name()));
            }
        }

        final List<PluginManifest.Entry> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            final int idx = ready.poll();
            final PluginManifest.Entry e = candidates.get(idx);
            order.add(e);
            final List<String> children = dependents.get(e.name());
            if (children == null) {
                continue;
            }
            for (final String child : children) {
                final int left = indegree.get(child) - 1;
                indegree.put(child, left);
                if (left == 0) {
                    ready.add(indexOf.get(child));
                }
            }
        }

        int expected = 0;
        for (final PluginManifest.Entry e : candidates) {
            if (!failedNames.contains(e.name())) {
                expected++;
            }
        }
        // order 可能只是前缀（有环时）；环上节点由调用方 reportCycle 报出。
        if (order.size() > expected) {
            return order.subList(0, expected);
        }
        return order;
    }

    /**
     * 报告循环依赖：在传入的剩余节点里找一条真实环路径，并把这些节点标为失败。
     *
     * @param remaining 未排序且未失败的节点名
     * @return 本次新判失败的节点数
     */
    private static int reportCycle(final List<String> remaining,
                                   final Set<String> failedNames,
                                   final Map<String, PluginManifest.Entry> byName) {
        if (remaining.isEmpty()) {
            return 0;
        }
        final Set<String> remainingSet = new HashSet<>(remaining);
        final String start = remaining.get(0);
        final Map<String, String> parent = new LinkedHashMap<>();
        String cur = start;
        final Set<String> seen = new LinkedHashSet<>();
        while (cur != null && seen.add(cur)) {
            String next = null;
            final List<String> deps = byName.get(cur) == null ? Collections.emptyList()
                    : byName.get(cur).depends();
            for (final String dep : deps) {
                if (remainingSet.contains(dep) && !failedNames.contains(dep)) {
                    next = dep;
                    break;
                }
            }
            parent.put(cur, next);
            cur = next;
        }
        if (cur == null) {
            cur = start;
        }
        // 从 cur 回溯出环路径（沿 dep 方向：A -> B -> ... -> A）
        final StringBuilder path = new StringBuilder(cur);
        String walk = parent.get(cur);
        final Set<String> guard = new HashSet<>();
        guard.add(cur);
        while (walk != null && guard.add(walk)) {
            path.append(" -> ").append(walk);
            walk = parent.get(walk);
        }
        path.append(" -> ").append(cur);
        System.out.println("[plugin] FAILED cycle: " + path);
        for (final String name : remaining) {
            failedNames.add(name);
        }
        return remaining.size();
    }

    // ------------------------------------------------------------------ 依赖查询

    /**
     * {@code dependency} 是否是 {@code plugin} 的<b>传递</b>依赖（等价 Bukkit 的
     * {@code isTransitiveDepend}）：沿 depend 图做 DFS/BFS 闭包。
     */
    public static synchronized boolean isTransitiveDepend(final String plugin,
                                                          final String dependency) {
        if (plugin == null || dependency == null || plugin.equals(dependency)) {
            return false;
        }
        return reachable(plugin, dependency, new HashSet<>());
    }

    private static boolean reachable(final String from, final String target,
                                     final Set<String> visited) {
        final List<String> deps = DEPEND_GRAPH.get(from);
        if (deps == null) {
            return false;
        }
        for (final String dep : deps) {
            if (dep.equals(target)) {
                return true;
            }
            if (visited.add(dep) && reachable(dep, target, visited)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isTransitiveDepend(final PluginDescriptionFile plugin,
                                             final PluginDescriptionFile dependency) {
        if (plugin == null || dependency == null) {
            return false;
        }
        return isTransitiveDepend(plugin.getName(), dependency.getName());
    }

    /** 最近一次解析的插件描述（未加载时 null）。 */
    public static synchronized PluginDescriptionFile descriptionOf(final String pluginName) {
        return DESCRIPTIONS.get(pluginName);
    }

    /** 已加载插件快照（加载顺序）。 */
    public static synchronized Plugin[] loadedPlugins() {
        final Plugin[] out = new Plugin[LOADED.size()];
        for (int i = 0; i < LOADED.size(); i++) {
            out[i] = LOADED.get(i).plugin;
        }
        return out;
    }

    // ------------------------------------------------------------------ 数据目录

    /**
     * 插件数据目录 {@code <pluginsDir>/<name>}（必要时创建；创建失败明确告警，不静默）。
     * 这是 {@code Plugin.getDataPath()}/{@code JavaPlugin.getDataFolder()} 的真实数据源。
     */
    public static File dataFolderFor(final String pluginName) {
        final File base = resolvePluginsDir();
        final File root = (base != null) ? base : new File("plugins");
        final File folder = new File(root, pluginName);
        if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) {
            System.out.println("[plugin] WARN 无法创建插件数据目录（只读？）: "
                    + folder.getAbsolutePath());
        }
        return folder;
    }

    /** {@code Plugin.getDataPath()} 的真实实现（Path 版）。 */
    public static Path dataPathFor(final String pluginName) {
        return dataFolderFor(pluginName).toPath();
    }

    // ------------------------------------------------------------------ Bukkit API 适配

    /**
     * {@code SimplePluginManager.loadPlugin(File)} 的实现：从当前 manifest 里找到该 jar 的元数据
     * 并加载（C++ 已扫描过；Java 侧不重复解析 plugin.yml）。
     *
     * @throws IllegalStateException 无 manifest / manifest 里没有该 jar / 加载失败
     */
    public static synchronized Plugin loadPlugin(final PluginManager manager, final Server server,
                                                  final File jar) {
        if (jar == null) {
            throw new IllegalArgumentException("loadPlugin: jar 不能为 null");
        }
        final PluginManifest manifest = currentManifest();
        if (manifest == null) {
            throw new IllegalStateException(
                    "loadPlugin: 缺少 manifest（需宿主以 --plugins 启动，由 C++ 扫描 jar）: " + jar);
        }
        final PluginManifest.Entry e = findByJar(manifest, jar);
        if (e == null) {
            throw new IllegalStateException("loadPlugin: manifest 中没有该 jar（未经 C++ 扫描）: "
                    + jar.getAbsolutePath());
        }
        final LoadedPlugin existing = findByName(e.name());
        if (existing != null) {
            return existing.plugin;
        }
        final String blockedBy = unavailableDependency(e.depends(), false);
        if (blockedBy != null) {
            throw new IllegalStateException("loadPlugin: required plugin " + blockedBy
                    + " is not loaded: " + jar.getAbsolutePath());
        }
        final LoadedPlugin lp = loadOne(e, manager, server);
        lastManager = manager;
        LOADED.add(lp);
        DEPEND_GRAPH.put(e.name(), lp.depends);
        enableOne(manager, lp, lp.plugin);
        return lp.plugin;
    }

    /** {@code SimplePluginManager.loadPlugins(File)} 的实现（目录语义 = 全量加载）。 */
    public static synchronized Plugin[] loadPlugins(final PluginManager manager, final Server server,
                                                     final File directory) {
        if (LOADED.isEmpty()) {
            if (directory != null && resolvePluginsDir() == null && resolveManifestText() == null) {
                throw new IllegalStateException(
                        "loadPlugins: 缺少 manifest（需宿主以 --plugins 启动，由 C++ 扫描 "
                                + directory + "）");
            }
            loadAll(manager, server);
        }
        return loadedPlugins();
    }

    private static PluginManifest currentManifest() {
        if (lastManifest != null) {
            return lastManifest;
        }
        final String text = resolveManifestText();
        if (text == null) {
            return null;
        }
        try {
            lastManifest = PluginManifest.parse(text);
            return lastManifest;
        } catch (IOException ex) {
            System.out.println("[plugin] ERROR manifest 解析失败: " + ex.getMessage());
            return null;
        }
    }

    private static PluginManifest.Entry findByJar(final PluginManifest manifest, final File jar) {
        final String target = normalizePath(jar);
        for (final PluginManifest.Entry e : manifest.entries()) {
            if (normalizePath(new File(e.jarPath())).equals(target)) {
                return e;
            }
        }
        // 兜底：按文件名比较（避免相对/绝对路径差异）
        final String fileName = jar.getName();
        for (final PluginManifest.Entry e : manifest.entries()) {
            if (new File(e.jarPath()).getName().equals(fileName)) {
                return e;
            }
        }
        return null;
    }

    private static String normalizePath(final File f) {
        try {
            return f.getCanonicalPath().replace('\\', '/');
        } catch (IOException ex) {
            return f.getAbsolutePath().replace('\\', '/');
        }
    }

    // ------------------------------------------------------------------ 工具

    private static void closeQuietly(final URLClassLoader loader) {
        if (loader == null) {
            return;
        }
        try {
            loader.close();
        } catch (IOException ignored) {
            // 关闭失败不影响进程退出
        }
    }

    /** 异常 → "类型: 消息"（含根因类型，便于如实贴出插件的 UOE）。 */
    static String describe(final Throwable t) {
        if (t == null) {
            return "unknown";
        }
        final String msg = t.getMessage();
        final String type = t.getClass().getName();
        return (msg == null || msg.isEmpty()) ? type : (type + ": " + msg);
    }
}
