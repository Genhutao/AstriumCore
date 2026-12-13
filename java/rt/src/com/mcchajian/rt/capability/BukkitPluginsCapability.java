package com.mcchajian.rt.capability;

import com.mcchajian.rt.plugin.PluginLoader;

import org.bukkit.Server;
import org.bukkit.plugin.PluginManager;

/**
 * {@code bukkit-plugins}：Bukkit / Spigot / Paper 插件加载器。
 *
 * <p>请求条件与 {@link PluginLoader} 自己的判定保持一致：宿主设置
 * {@code MCCHAJIAN_PLUGIN_MANIFEST}（manifest 文本）或 {@code MCCHAJIAN_PLUGINS_DIR}（插件目录），
 * 或用系统属性 {@code -Dmcchajian.plugins.dir} / {@code -Dmcchajian.plugin.manifest} 调试。
 * 都没有时本能力不激活，{@link PluginLoader} 连类都不会被加载（默认运行零输出）。</p>
 *
 * <p><b>不依赖影子层</b>：Bukkit 插件运行在生成 API 壳上，不需要影子类树/NMS natives，
 * 因此启用插件时影子树<b>不进 classpath</b>（懒加载边界的一部分）。</p>
 */
public final class BukkitPluginsCapability implements Capability {

    /** 能力标识。 */
    public static final String ID = "bukkit-plugins";
    /** 插件目录环境变量（与 {@link PluginLoader#ENV_PLUGINS_DIR} 相同）。 */
    public static final String ENV_PLUGINS_DIR = "MCCHAJIAN_PLUGINS_DIR";
    /** manifest 文本环境变量（与 {@link PluginLoader#ENV_MANIFEST} 相同）。 */
    public static final String ENV_MANIFEST = "MCCHAJIAN_PLUGIN_MANIFEST";
    /** 插件目录系统属性（调试用）。 */
    public static final String PROP_PLUGINS_DIR = "mcchajian.plugins.dir";
    /** manifest 文本系统属性（调试用）。 */
    public static final String PROP_MANIFEST = "mcchajian.plugin.manifest";
    /** manifest 文件系统属性（调试用）。 */
    public static final String PROP_MANIFEST_FILE = "mcchajian.plugin.manifest.file";

    private final PluginManager manager;
    private final Server server;

    private volatile boolean active;
    private volatile int loaded;

    /**
     * @param manager 宿主已创建的真实插件管理器（用于注册监听器/派发事件）
     * @param server  宿主 Server 代理（交给插件 getServer()）
     */
    public BukkitPluginsCapability(final PluginManager manager, final Server server) {
        this.manager = manager;
        this.server = server;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean isRequested() {
        return nonEmpty(System.getenv(ENV_MANIFEST))
                || nonEmpty(System.getenv(ENV_PLUGINS_DIR))
                || nonEmpty(System.getProperty(PROP_PLUGINS_DIR))
                || nonEmpty(System.getProperty(PROP_MANIFEST))
                || nonEmpty(System.getProperty(PROP_MANIFEST_FILE));
    }

    @Override
    public void activate() {
        loaded = PluginLoader.loadAll(manager, server);
        active = true;
    }

    @Override
    public void deactivate() {
        PluginLoader.disableAll();
        active = false;
        loaded = 0;
    }

    @Override
    public String status() {
        return active ? ("active(loaded=" + loaded + ")") : "inactive";
    }

    private static boolean nonEmpty(final String value) {
        return value != null && !value.trim().isEmpty();
    }
}
