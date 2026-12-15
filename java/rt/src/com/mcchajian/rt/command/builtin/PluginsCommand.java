package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.PluginDescriptionFile;

/**
 * {@code /plugins} —— 列出真实已加载插件。
 *
 * <p>数据源：{@link PluginManager#getPlugins()}（真实插件句柄；由
 * {@code PluginLoader} 在加载/启用时登记）；名称/版本取自
 * {@link Plugin#getDescription()}（真实 plugin.yml 解析结果），启用状态取自
 * {@link Plugin#isEnabled()}。没有任何插件时输出 {@code Server Plugins (0):}（真实空表，
 * 不编造）。
 *
 * <p>权限：{@code bukkit.command.plugins}（默认 OP）。
 */
public final class PluginsCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "plugins";
    }

    @Override
    public String permission() {
        return "bukkit.command.plugins";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/plugins";
    }

    @Override
    public String description() {
        return "列出已加载的插件（真实插件表）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 0) {
            return CommandSupport.usage(sender, this);
        }
        final Server server = CommandSupport.server(sender);
        Plugin[] plugins = new Plugin[0];
        // 权威"已加载插件"表 = PluginLoader.loadedPlugins()（真实 jar 加载结果）。
        // SimplePluginManager.getPlugins() 还会包含 Bootstrap 为事件桥注册的内部插件
        // 代理（如 com.mcchajian.demo.DemoPlugin），不代表外部插件；仅当加载器不可用
        // （纯 JVM 自检/无插件加载器）时才回退到 manager 表。
        try {
            final Plugin[] loaded = com.mcchajian.rt.plugin.PluginLoader.loadedPlugins();
            if (loaded != null && loaded.length > 0) {
                plugins = loaded;
            }
        } catch (RuntimeException ignored) {
            // 回退 manager 表
        }
        if (plugins.length == 0 && server != null) {
            final PluginManager manager = server.getPluginManager();
            if (manager != null) {
                final Plugin[] fromManager = manager.getPlugins();
                if (fromManager != null && fromManager.length > 0) {
                    plugins = fromManager;
                }
            }
        }
        // 去重：同名插件只列一次（优先保留带 description/version 的真实句柄）。
        final java.util.Map<String, Plugin> unique = new java.util.LinkedHashMap<>();
        for (final Plugin plugin : plugins) {
            if (plugin == null) {
                continue;
            }
            final String name = plugin.getName() == null ? "(unknown)" : plugin.getName();
            final Plugin existing = unique.get(name);
            if (existing == null || !hasVersion(existing) && hasVersion(plugin)) {
                unique.put(name, plugin);
            }
        }
        final List<String> lines = new ArrayList<>(unique.size());
        for (final Plugin plugin : unique.values()) {
            final String name = plugin.getName() == null ? "(unknown)" : plugin.getName();
            final String version = versionOf(plugin);
            final StringBuilder line = new StringBuilder(" - ").append(name);
            if (!version.isEmpty()) {
                line.append(' ').append(version);
            }
            if (!plugin.isEnabled()) {
                line.append(" (disabled)");
            }
            lines.add(line.toString());
        }
        CommandSupport.send(sender, "Server Plugins (" + lines.size() + "):");
        for (final String line : lines) {
            CommandSupport.send(sender, line);
        }
        return true;
    }

    private static String versionOf(final Plugin plugin) {
        try {
            final PluginDescriptionFile description = plugin.getDescription();
            if (description != null && description.getVersion() != null) {
                return description.getVersion();
            }
        } catch (RuntimeException ignored) {
            // 无 description 的代理/测试插件
        }
        return "";
    }

    private static boolean hasVersion(final Plugin plugin) {
        return !versionOf(plugin).isEmpty();
    }
}
