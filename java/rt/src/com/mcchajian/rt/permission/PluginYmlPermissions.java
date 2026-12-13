package com.mcchajian.rt.permission;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import com.mcchajian.rt.command.PluginYmlManifest;

/**
 * task-124（v2）：从 <b>C++ manifest 的 {@code p|} 行</b>读取插件自定义权限并注册到
 * {@link PluginManager}。
 *
 * <p>背景：{@code native/src/plugin/yaml.cpp} 现在完整解析 {@code plugin.yml} 的
 * {@code permissions:} 嵌套 map，{@code mc_plugin_build_manifest} 把它序列化成 manifest v2
 * 的 {@code p|plugin|perm|default|description|children} 行。因此本类**不再自己解 jar 内
 * YAML**（这是"能 C++ 搬运的尽可能搬运"铁律的要求）。
 *
 * <p>数据源优先级（与命令一致）：
 * <ol>
 *   <li>manifest v2 有 {@code p|} 行 → 直接用 C++ 结果；</li>
 *   <li>manifest 是<b>旧 C++ 的 v1</b>（无 {@code p|} 行）→ <b>回退</b>自己用有界子集
 *       解析 {@code plugin.yml} 的 {@code permissions:} 段（不砍兼容性）；</li>
 *   <li>根本没有 manifest（默认 in-process 运行）→ 回退解析但<b>不打印</b>（保持默认输出不变）。</li>
 * </ol>
 *
 * <p>注册语义对齐 Bukkit：{@code default} 缺省 = {@link PermissionDefault#OP}；已存在的同名
 * 权限跳过（不重复注册、不抛异常）；{@code children} 的继承值来自 plugin.yml（默认 true）。
 * 注册是<b>幂等</b>的（同名插件只注册一次，热重载不重复）。
 */
public final class PluginYmlPermissions {

    /** 一条待注册的权限。 */
    public static final class Spec {
        private final String name;
        private PermissionDefault defaultPermission;
        private String description;
        private final Map<String, Boolean> children;

        Spec(final String name, final PermissionDefault defaultPermission,
             final String description) {
            this(name, defaultPermission, description, Collections.<String, Boolean>emptyMap());
        }

        Spec(final String name, final PermissionDefault defaultPermission,
             final String description, final Map<String, Boolean> children) {
            this.name = name;
            this.defaultPermission = defaultPermission;
            this.description = description == null ? "" : description;
            this.children = new LinkedHashMap<>(children);
        }

        public String name() {
            return name;
        }

        public PermissionDefault defaultPermission() {
            return defaultPermission;
        }

        public String description() {
            return description;
        }

        public Map<String, Boolean> children() {
            return Collections.unmodifiableMap(children);
        }

        // 回退解析用（只有本类会改；对外只暴露只读视图）。
        void setDefault(final PermissionDefault value) {
            this.defaultPermission = value;
        }

        void setDescription(final String value) {
            this.description = value == null ? "" : value;
        }

        @Override
        public String toString() {
            return "Spec{" + name + " default=" + defaultPermission + " children="
                    + children.keySet() + "}";
        }
    }

    /** 已注册过的插件名（幂等；热重载不重复注册）。 */
    private static final Set<String> REGISTERED = new HashSet<>();

    private PluginYmlPermissions() {
    }

    /**
     * 读取某插件的权限元数据（不注册）。
     *
     * @param plugin 插件（null 抛 IllegalArgumentException）
     * @return 权限元数据（按 plugin.yml 顺序；无权限 → 空列表）
     */
    public static List<Spec> read(final JavaPlugin plugin) {
        if (plugin == null) {
            throw new IllegalArgumentException("PluginYmlPermissions.read: plugin 不能为 null");
        }
        final String pluginName = plugin.getName();
        if (PluginYmlManifest.available()) {
            if (PluginYmlManifest.version2()) {
                final List<Spec> specs = fromManifest(pluginName);
                log("[perm] plugin=" + pluginName + " source=manifest p=" + specs.size()
                        + "（C++ 已解析 plugin.yml 的 permissions:，Java 不再解 YAML）");
                return specs;
            }
            final List<Spec> specs = parsePluginYml(plugin);
            log("[perm] plugin=" + pluginName
                    + " source=plugin.yml（回退：旧 manifest v1 无 p| 行）p=" + specs.size());
            return specs;
        }
        // 没有 manifest（默认 in-process 运行）：保持原行为且不打印，保证默认输出不变。
        return parsePluginYml(plugin);
    }

    /**
     * 读取并注册某插件的权限（幂等）。注册失败（同名已存在）跳过并计数，不打断插件加载。
     *
     * @param plugin 插件
     * @return 本次真正新增注册的权限数（已注册过/已存在 → 0）
     */
    public static int register(final JavaPlugin plugin) {
        if (plugin == null) {
            return 0;
        }
        final String pluginName = plugin.getName();
        synchronized (REGISTERED) {
            if (REGISTERED.contains(pluginName)) {
                return 0;
            }
        }
        final List<Spec> specs = read(plugin);
        final PluginManager pm;
        try {
            pm = plugin.getServer() == null ? null : plugin.getServer().getPluginManager();
        } catch (RuntimeException ex) {
            log("[perm] plugin=" + pluginName + " WARN 取 PluginManager 失败，权限未注册: "
                    + ex);
            return 0;
        }
        if (pm == null) {
            log("[perm] plugin=" + pluginName + " WARN 无 PluginManager，权限未注册");
            return 0;
        }
        int registered = 0;
        for (final Spec spec : specs) {
            if (pm.getPermission(spec.name()) != null) {
                continue; // 已存在（内置/其它插件/热重载）：不重复注册、不抛错
            }
            try {
                pm.addPermission(new Permission(spec.name(), spec.description(),
                        spec.defaultPermission(), spec.children()));
                ++registered;
            } catch (RuntimeException ex) {
                log("[perm] plugin=" + pluginName + " WARN 注册权限 \"" + spec.name()
                        + "\" 失败: " + ex.getMessage());
            }
        }
        synchronized (REGISTERED) {
            REGISTERED.add(pluginName);
        }
        if (!specs.isEmpty()) {
            log("[perm] plugin=" + pluginName + " registered=" + registered + "/"
                    + specs.size());
        }
        return registered;
    }

    /** 清空幂等登记（仅单测/热重载调试用）。 */
    public static void reset() {
        synchronized (REGISTERED) {
            REGISTERED.clear();
        }
    }

    // ---------------------------------------------------------------- manifest v2

    private static List<Spec> fromManifest(final String pluginName) {
        final List<PluginYmlManifest.PermissionRow> rows =
                PluginYmlManifest.permissionsFor(pluginName);
        if (rows.isEmpty()) {
            return Collections.emptyList();
        }
        final List<Spec> specs = new ArrayList<>(rows.size());
        for (final PluginYmlManifest.PermissionRow row : rows) {
            specs.add(new Spec(row.name(), toDefault(row.defaultValue()),
                    row.description(), row.children()));
        }
        return Collections.unmodifiableList(specs);
    }

    /** default 文本 → PermissionDefault（缺省/未知 = OP，与 Bukkit 一致）。 */
    private static PermissionDefault toDefault(final String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return PermissionDefault.OP;
        }
        final String v = raw.trim().toLowerCase(Locale.ROOT).replace('_', ' ').trim();
        switch (v) {
            case "true":
                return PermissionDefault.TRUE;
            case "false":
                return PermissionDefault.FALSE;
            case "op":
            case "operator":
                return PermissionDefault.OP;
            case "not op":
            case "not operator":
                return PermissionDefault.NOT_OP;
            default:
                // Bukkit 对无法识别的 default 落到 Permission 默认值（OP），不静默丢权限。
                return PermissionDefault.OP;
        }
    }

    // ------------------------------------- 旧 C++ v1 回退：有界解析 permissions: 段

    private static List<Spec> parsePluginYml(final JavaPlugin plugin) {
        final InputStream in = plugin.getResource("plugin.yml");
        if (in == null) {
            return Collections.emptyList();
        }
        final List<String> lines;
        try (InputStream stream = in) {
            lines = readLines(stream);
        } catch (IOException ex) {
            plugin.getLogger().warning("[perm] 读取 plugin.yml 失败，权限未注册: "
                    + ex.getMessage());
            return Collections.emptyList();
        }
        return parsePermissionLines(plugin, lines);
    }

    private static List<String> readLines(final InputStream in) throws IOException {
        final List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static List<Spec> parsePermissionLines(final JavaPlugin plugin,
                                                  final List<String> lines) {
        final List<Spec> specs = new ArrayList<>();
        boolean inPermissions = false;
        int permIndent = -1;
        int childrenIndent = -1;
        Spec current = null;
        boolean childrenBlock = false;

        for (int i = 0; i < lines.size(); i++) {
            final String raw = lines.get(i);
            final int indent = indentOf(raw);
            if (indent < 0) {
                if (inPermissions) {
                    plugin.getLogger().warning("[perm] plugin.yml 第 " + (i + 1)
                            + " 行缩进含 TAB（YAML 不允许），该行跳过: " + raw);
                }
                continue;
            }
            final String content = stripComment(raw).trim();
            if (content.isEmpty()) {
                continue;
            }
            if (!inPermissions) {
                if (indent == 0 && "permissions:".equals(content)) {
                    inPermissions = true;
                }
                continue;
            }
            if (indent == 0) {
                break; // 下一个顶层键
            }
            if (permIndent < 0) {
                permIndent = indent;
            }
            if (indent == permIndent) {
                if (!content.endsWith(":")) {
                    plugin.getLogger().warning("[perm] plugin.yml 第 " + (i + 1)
                            + " 行不是权限条目（期望 'name:'），已跳过: " + content);
                    current = null;
                    childrenBlock = false;
                    continue;
                }
                final String name = unquote(content.substring(0, content.length() - 1));
                if (name.isEmpty()) {
                    plugin.getLogger().warning("[perm] plugin.yml 第 " + (i + 1)
                            + " 行权限名为空，已跳过");
                    current = null;
                    childrenBlock = false;
                    continue;
                }
                current = new Spec(name, PermissionDefault.OP, "",
                        new LinkedHashMap<String, Boolean>());
                specs.add(current);
                childrenBlock = false;
                childrenIndent = -1;
                continue;
            }
            if (current == null) {
                continue;
            }
            // children 块（列表写法 `- name` 或 map 写法 `name: true`）
            if (childrenBlock && childrenIndent >= 0 && indent > childrenIndent) {
                if (content.startsWith("-")
                        && (content.length() == 1 || Character.isWhitespace(content.charAt(1)))) {
                    final String child = unquote(content.substring(1).trim());
                    if (!child.isEmpty()) {
                        current.children.put(child, Boolean.TRUE);
                    }
                    continue;
                }
                final int childColon = content.indexOf(':');
                if (childColon > 0) {
                    final String child = unquote(content.substring(0, childColon).trim());
                    final String flag = content.substring(childColon + 1).trim();
                    if (!child.isEmpty()) {
                        current.children.put(child,
                                Boolean.valueOf(!"false".equalsIgnoreCase(unquote(flag))));
                    }
                    continue;
                }
            }
            childrenBlock = false;
            final int colon = content.indexOf(':');
            if (colon < 0) {
                plugin.getLogger().warning("[perm] plugin.yml 第 " + (i + 1)
                        + " 行不是键值对，已跳过: " + content);
                continue;
            }
            final String key = content.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            final String value = content.substring(colon + 1).trim();
            switch (key) {
                case "description":
                    current.setDescription(unquote(value));
                    break;
                case "default":
                    current.setDefault(toDefault(unquote(value)));
                    break;
                case "children":
                    if (value.isEmpty()) {
                        childrenBlock = true;
                        childrenIndent = indent;
                    } else {
                        for (final String child : parseInlineList(value)) {
                            current.children.put(child, Boolean.TRUE);
                        }
                    }
                    break;
                default:
                    break; // 未知键忽略（与 Bukkit 一致）
            }
        }
        return Collections.unmodifiableList(specs);
    }

    // ---------------------------------------------------------------- 文本工具

    private static int indentOf(final String raw) {
        int n = 0;
        while (n < raw.length() && raw.charAt(n) == ' ') {
            n++;
        }
        if (n < raw.length() && raw.charAt(n) == '\t') {
            return -1;
        }
        return n;
    }

    private static String stripComment(final String line) {
        boolean single = false;
        boolean dbl = false;
        for (int i = 0; i < line.length(); i++) {
            final char c = line.charAt(i);
            if (c == '\'' && !dbl) {
                single = !single;
            } else if (c == '"' && !single) {
                dbl = !dbl;
            } else if (c == '#' && !single && !dbl
                    && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static String unquote(final String value) {
        if (value == null) {
            return "";
        }
        final String v = value.trim();
        if (v.length() >= 2) {
            final char first = v.charAt(0);
            final char last = v.charAt(v.length() - 1);
            if (first == '\'' && last == '\'') {
                return v.substring(1, v.length() - 1).replace("''", "'");
            }
            if (first == '"' && last == '"') {
                return v.substring(1, v.length() - 1)
                        .replace("\\\"", "\"").replace("\\\\", "\\")
                        .replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t");
            }
        }
        return v;
    }

    private static List<String> parseInlineList(final String value) {
        String v = value.trim();
        if (v.startsWith("[") && v.endsWith("]")) {
            v = v.substring(1, v.length() - 1);
        }
        if (v.isEmpty()) {
            return Collections.emptyList();
        }
        final List<String> out = new ArrayList<>();
        for (final String part : v.split(",")) {
            final String item = unquote(part.trim());
            if (!item.isEmpty()) {
                out.add(item);
            }
        }
        return out;
    }

    private static void log(final String line) {
        System.out.println(line);
    }
}
