package org.bukkit.plugin;

import org.bukkit.Server;

/**
 * 插件最小接口（v1）。
 *
 * <p>B1（task-114）：补齐 paper-api 的公开方法面，并挂回真实父接口
 * （{@code TabExecutor} / {@code LifecycleEventOwner} / {@code Namespaced}），
 * 使按 paper-api 编译的插件在运行期能解析继承成员（如 {@code onCommand}、
 * {@code getPluginMeta}、{@code key}）。实现仍是运行期 {@code Proxy}。
 */
public interface Plugin
        extends org.bukkit.command.TabExecutor,
                io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner,
                net.kyori.adventure.key.Namespaced {

    String getName();

    Server getServer();

    boolean isEnabled();







    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    java.io.File getDataFolder();
    /**
     * task-123：真实数据目录 {@code <pluginsDir>/<name>}（必要时创建）。
     *
     * <p>数据源：C++ 侧插件 manifest 的 name + 宿主设置的 {@code MCCHAJIAN_PLUGINS_DIR}；
     * 由 {@code com.mcchajian.rt.plugin.PluginLoader} 落地（classloading/生命周期留 Java）。
     */
    default java.nio.file.Path getDataPath() {
        return com.mcchajian.rt.plugin.PluginLoader.dataPathFor(getName());
    }
    org.bukkit.plugin.PluginDescriptionFile getDescription();
    io.papermc.paper.plugin.configuration.PluginMeta getPluginMeta();
    org.bukkit.configuration.file.FileConfiguration getConfig();
    java.io.InputStream getResource(java.lang.String p0);
    void saveConfig();
    void saveDefaultConfig();
    void saveResource(java.lang.String p0, boolean p1);
    void reloadConfig();
    org.bukkit.plugin.PluginLoader getPluginLoader();
    void onDisable();
    void onLoad();
    void onEnable();
    boolean isNaggable();
    void setNaggable(boolean p0);
    org.bukkit.generator.ChunkGenerator getDefaultWorldGenerator(java.lang.String p0, java.lang.String p1);
    org.bukkit.generator.BiomeProvider getDefaultBiomeProvider(java.lang.String p0, java.lang.String p1);
    java.util.logging.Logger getLogger();
    default net.kyori.adventure.text.logger.slf4j.ComponentLogger getComponentLogger() {
        throw new UnsupportedOperationException(
                "not implemented: Plugin.getComponentLogger（缺插件组件日志实现）");
    }
    default org.slf4j.Logger getSLF4JLogger() {
        throw new UnsupportedOperationException(
                "not implemented: Plugin.getSLF4JLogger（缺插件 SLF4J 日志实现）");
    }
    default org.apache.logging.log4j.Logger getLog4JLogger() {
        throw new UnsupportedOperationException(
                "not implemented: Plugin.getLog4JLogger（缺插件 Log4J 日志实现）");
    }
    io.papermc.paper.plugin.lifecycle.event.LifecycleEventManager<org.bukkit.plugin.Plugin> getLifecycleManager();

}
