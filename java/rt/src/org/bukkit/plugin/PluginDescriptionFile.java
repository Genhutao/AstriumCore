package org.bukkit.plugin;

import java.io.Writer;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;

/**
 * task-123：<b>最小功能版</b> {@link PluginDescriptionFile}（替代 codegen 生成壳）。
 *
 * <p>为什么需要它：生成壳的构造器是 {@code throw new UnsupportedOperationException("stub")}，
 * 而真实插件（如 {@code DemoGradle}）会调用 {@code getDescription().getVersion()}；
 * 没有可实例化的描述对象就无法真实加载。
 *
 * <p>数据源：C++ 侧 {@code mc_plugin_write_manifest} 产出的 manifest
 * （格式见 {@code native/src/plugin/discovery.h}）。本类只覆盖真实加载所需的字段面
 * （name/version/main/api-version/depend/softdepend）；paper 全量字段（permissions 等）
 * 没有 C++ 数据源，按空集合/null 返回，**不编造**。
 *
 * <p>注意：本类由手写运行时维护，已登记在 {@code tools/codegen/skip-runtime.txt}，
 * 生成器不会覆盖它（{@link PluginMeta} 的成员只增不改）。
 */
public class PluginDescriptionFile implements PluginMeta {

    private final String name;
    private final String version;
    private final String main;
    private final String apiVersion;
    private final List<String> depend;
    private final List<String> softDepend;
    /** manifest 里的 jar 路径（非 Bukkit API；加载器/诊断用）。 */
    private final String jarPath;

    public PluginDescriptionFile(final String name, final String version, final String main,
                                 final String apiVersion, final List<String> depend,
                                 final List<String> softDepend, final String jarPath) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("PluginDescriptionFile: name 不能为空");
        }
        if (version == null || version.trim().isEmpty()) {
            throw new IllegalArgumentException("PluginDescriptionFile: version 不能为空");
        }
        if (main == null || main.trim().isEmpty()) {
            throw new IllegalArgumentException("PluginDescriptionFile: main 不能为空");
        }
        this.name = name.trim();
        this.version = version.trim();
        this.main = main.trim();
        this.apiVersion = (apiVersion == null) ? "" : apiVersion.trim();
        this.depend = immutable(depend);
        this.softDepend = immutable(softDepend);
        this.jarPath = (jarPath == null) ? "" : jarPath;
    }

    private static List<String> immutable(final List<String> src) {
        if (src == null || src.isEmpty()) {
            return Collections.emptyList();
        }
        return List.copyOf(src);
    }

    // ---------------------------------------------------------- Bukkit 常用面

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getVersion() {
        return version;
    }

    public String getMain() {
        return main;
    }

    @Override
    public String getMainClass() {
        return main;
    }

    @Override
    public String getAPIVersion() {
        return apiVersion;
    }

    public List<String> getDepend() {
        return depend;
    }

    public List<String> getSoftDepend() {
        return softDepend;
    }

    /** manifest 里的 jar 路径（相对/绝对，取决于 C++ 扫描入参）。 */
    public String getJarPath() {
        return jarPath;
    }

    public List<String> getLoadBefore() {
        return Collections.emptyList();
    }

    public String getFullName() {
        return name + " v" + version;
    }

    public String getRawName() {
        return name;
    }

    // ------------------------------------------------- 无数据源：空/null（不编造）

    @Override
    public PluginLoadOrder getLoadOrder() {
        return PluginLoadOrder.POSTWORLD;
    }

    public PluginLoadOrder getLoad() {
        return getLoadOrder();
    }

    @Override
    public String getLoggerPrefix() {
        return null;
    }

    @Override
    public List<String> getPluginDependencies() {
        return depend;
    }

    @Override
    public List<String> getPluginSoftDependencies() {
        return softDepend;
    }

    @Override
    public List<String> getLoadBeforePlugins() {
        return Collections.emptyList();
    }

    @Override
    public List<String> getProvidedPlugins() {
        return Collections.emptyList();
    }

    @Override
    public List<String> getAuthors() {
        return Collections.emptyList();
    }

    @Override
    public List<String> getContributors() {
        return Collections.emptyList();
    }

    @Override
    public String getDescription() {
        return null;
    }

    @Override
    public String getWebsite() {
        return null;
    }

    @Override
    public List<Permission> getPermissions() {
        return Collections.emptyList();
    }

    @Override
    public PermissionDefault getPermissionDefault() {
        // 缺 permissions 数据源（C++ 未解析），不编造默认值。
        return null;
    }

    @Override
    public String namespace() {
        return name.toLowerCase(Locale.ROOT);
    }

    public String getPrefix() {
        return null;
    }

    public Map<String, Map<String, Object>> getCommands() {
        // 缺命令子系统数据源；空表 = manifest 未提供（显式空，不编造命令）。
        return Collections.emptyMap();
    }

    /**
     * 缺 YAML 配置/序列化子系统 —— 明确报错，不假装写出内容。
     */
    public void save(final Writer writer) {
        throw new UnsupportedOperationException(
                "not implemented: PluginDescriptionFile.save（缺 YAML 序列化实现；"
                        + "本运行时的 plugin.yml 由 C++ 侧解析为 manifest）");
    }

    @Override
    public String toString() {
        return "PluginDescriptionFile{name=" + name + ", version=" + version
                + ", main=" + main + ", api=" + apiVersion + ", depend=" + depend
                + ", jar=" + jarPath + "}";
    }
}
