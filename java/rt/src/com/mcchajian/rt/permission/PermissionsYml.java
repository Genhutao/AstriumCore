package com.mcchajian.rt.permission;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Bukkit 的 {@code permissions.yml}：按组定义权限（L-P2-06 第 2 项）。
 *
 * <h2>文件格式（支持两种 permissions 写法）</h2>
 * <pre>
 * groups:
 *   helper:
 *     default: false
 *     permissions:
 *       - bukkit.command.kick
 *   moderator:
 *     default: true
 *     inheritance:
 *       - helper            # 继承父组（父组权限先合并，本组覆盖）
 *     permissions:
 *       - bukkit.command.ban
 *       - -bukkit.command.stop   # 前缀 '-' = 负权限（false）
 *   admin:
 *     default: false
 *     permissions:
 *       bukkit.command.give: false   # 映射写法：perm -> 布尔
 * </pre>
 *
 * <h2>语义（真实 Bukkit 权限组）</h2>
 * <ul>
 *   <li>{@code default: true} 的组自动应用到<b>所有</b> {@link org.bukkit.permissions.Permissible}
 *       的有效权限（由 {@link org.bukkit.permissions.PermissibleBase} 重算时注入）；</li>
 *   <li>{@code default: false} 的组只通过 {@link #getGroup(String)} /
 *       {@link PermissionService#getGroup(String)} 供插件查询与分配（本运行时没有
 *       "把组授予某个玩家"的 Bukkit 原生 API —— 那属于权限插件，不再伪造）；</li>
 *   <li>负权限（{@code -perm}）优先于权限注册默认值：即使 OP 默认 true 也会被判 false；</li>
 *   <li>组继承：{@code inheritance}/{@code inherits}/{@code parents} 列表，
 *       父组先合并、本组声明覆盖；继承环在<b>加载期</b>抛出并给出路径。</li>
 * </ul>
 *
 * <h2>路径解析（优先级从高到低）</h2>
 * <ol>
 *   <li>系统属性 {@code -Dmcchajian.permissions.yml=<path>}；</li>
 *   <li>环境变量 {@code MCCHAJIAN_PERMISSIONS_YML=<path>}；</li>
 *   <li>默认 {@code <工作目录>/permissions.yml}。</li>
 * </ol>
 * <p>默认路径文件不存在 = 未配置（<b>静默</b>，保证默认运行输出不变）；显式路径文件不存在
 * 打印一次警告；文件存在但语法/语义非法 → 抛异常（不静默降级为空组）。
 *
 * <p>解析用 Bukkit 真实 {@link YamlConfiguration}（SnakeYAML 2.2，与 Paper API 同实现）。
 * 手写真实实现（P<em>权限系统</em> / L-P2-06）。
 */
public final class PermissionsYml {

    /** 显式指定 permissions.yml 路径的环境变量。 */
    public static final String ENV_PATH = "MCCHAJIAN_PERMISSIONS_YML";
    /** 显式指定 permissions.yml 路径的系统属性名。 */
    public static final String PROP_PATH = "mcchajian.permissions.yml";
    /** 默认文件名（服务器根目录）。 */
    public static final String DEFAULT_FILE = "permissions.yml";

    private final Path path;
    private final boolean configured;
    private final String detail;
    private final Map<String, PermissionGroup> groups;
    /** 全部 default:true 组的有效权限合并（后声明的默认组覆盖先声明的）。 */
    private final Map<String, Boolean> defaultPermissions;
    private final int defaultGroupCount;

    private PermissionsYml(final Path path, final boolean configured, final String detail,
                           final Map<String, PermissionGroup> groups,
                           final Map<String, Boolean> defaultPermissions,
                           final int defaultGroupCount) {
        this.path = path;
        this.configured = configured;
        this.detail = detail;
        this.groups = groups;
        this.defaultPermissions = defaultPermissions;
        this.defaultGroupCount = defaultGroupCount;
    }

    // ------------------------------------------------------------------
    // 加载
    // ------------------------------------------------------------------

    /** 按"系统属性 → 环境变量 → 默认 ./permissions.yml"解析路径并加载。 */
    public static PermissionsYml loadFromConfiguration() {
        final String prop = System.getProperty(PROP_PATH);
        final String env = System.getenv(ENV_PATH);
        if (prop != null && !prop.trim().isEmpty()) {
            return load(Paths.get(prop.trim()), "系统属性 -D" + PROP_PATH, true);
        }
        if (env != null && !env.trim().isEmpty()) {
            return load(Paths.get(env.trim()), "环境变量 " + ENV_PATH, true);
        }
        return load(Paths.get(DEFAULT_FILE), "默认路径 <工作目录>/" + DEFAULT_FILE, false);
    }

    /**
     * 从指定路径加载。
     *
     * @param file     permissions.yml 路径
     * @param source   路径来源（日志/错误定位）
     * @param explicit 是否显式配置（显式配置但文件不存在 → 打警告）
     * @throws IllegalStateException 文件存在但语法/语义非法（含继承环）
     */
    public static PermissionsYml load(final Path file, final String source,
                                      final boolean explicit) {
        if (file == null) {
            throw new IllegalArgumentException("permissions.yml 路径不能为 null");
        }
        final Path absolute = file.toAbsolutePath().normalize();
        if (!Files.exists(absolute)) {
            // 默认路径缺失：静默（权限组是可选配置，不改变默认输出）；
            // 显式路径缺失：明确警告（运维配错了要知道）。
            if (explicit) {
                log("permissions.yml 未配置：" + source + " 指向的 " + absolute
                        + " 不存在（权限组未加载）");
            }
            return new PermissionsYml(absolute, false,
                    "permissions.yml 未配置：" + absolute,
                    Collections.<String, PermissionGroup>emptyMap(),
                    Collections.<String, Boolean>emptyMap(), 0);
        }
        if (Files.isDirectory(absolute)) {
            throw new IllegalStateException("permissions.yml 路径是目录而不是文件: " + absolute);
        }
        return parse(absolute);
    }

    /** 未配置（测试/降级路径显式构造）。 */
    public static PermissionsYml unconfigured(final String detail) {
        return new PermissionsYml(null, false, detail,
                Collections.<String, PermissionGroup>emptyMap(),
                Collections.<String, Boolean>emptyMap(), 0);
    }

    private static PermissionsYml parse(final Path file) {
        final YamlConfiguration config = new YamlConfiguration();
        try {
            config.load(file.toFile());
        } catch (final IOException ex) {
            throw new IllegalStateException("读取 permissions.yml 失败: " + file
                    + "（" + ex + "）", ex);
        } catch (final InvalidConfigurationException ex) {
            throw new IllegalStateException("permissions.yml 语法非法: " + file + "（"
                    + ex.getMessage() + "）", ex);
        }
        final ConfigurationSection root = config.getConfigurationSection("groups");
        if (root == null) {
            throw new IllegalStateException("permissions.yml 缺少顶层 groups 段: " + file);
        }
        // 两阶段：先按声明创建全部组（共享 registry 引用），再 link 展开继承并校验环。
        final Map<String, PermissionGroup> registry = new LinkedHashMap<>();
        final Map<String, Boolean> declarations = new LinkedHashMap<>();
        for (final String key : root.getKeys(false)) {
            final ConfigurationSection section = root.getConfigurationSection(key);
            if (section == null) {
                throw new IllegalStateException("permissions.yml 组 \"" + key
                        + "\" 必须是映射（default/inheritance/permissions），实际是标量: " + file);
            }
            final String lname = key.toLowerCase(Locale.ROOT);
            if (registry.containsKey(lname)) {
                throw new IllegalStateException("permissions.yml 组名重复（大小写不敏感）: " + key);
            }
            final PermissionGroup group = new PermissionGroup(
                    key,
                    section.getBoolean("default", false),
                    readPermissions(section, key, file),
                    readInheritance(section),
                    registry);
            registry.put(lname, group);
            declarations.put(lname, Boolean.TRUE);
        }
        // 加载期展开全部继承链：未定义父组 / 继承环在这里立刻暴露（不推迟到运行时）。
        final Map<String, Boolean> defaultPermissions = new LinkedHashMap<>();
        int defaultGroups = 0;
        for (final PermissionGroup group : registry.values()) {
            group.getEffectivePermissions(); // 触发校验（环/悬空引用）
            if (group.isDefault()) {
                ++defaultGroups;
                defaultPermissions.putAll(group.getEffectivePermissions());
            }
        }
        final PermissionsYml result = new PermissionsYml(absolute(file), true, "已加载",
                Collections.unmodifiableMap(registry),
                Collections.unmodifiableMap(defaultPermissions), defaultGroups);
        log("permissions.yml 已加载：" + result.path + " groups=" + registry.size()
                + " default-groups=" + defaultGroups
                + " default-perms=" + defaultPermissions.size());
        return result;
    }

    private static Path absolute(final Path file) {
        return file.toAbsolutePath().normalize();
    }

    /**
     * 读 {@code permissions:}（列表或映射两种写法）。
     *
     * <p>列表项：字符串（{@code - perm} / {@code - -perm}），或映射
     * （{@code - {perm: false}}）。非法项明确报错（不静默跳过）。
     */
    private static Map<String, Boolean> readPermissions(final ConfigurationSection group,
                                                        final String groupName,
                                                        final Path file) {
        final Object raw = group.get("permissions");
        final Map<String, Boolean> out = new LinkedHashMap<>();
        if (raw == null) {
            return out;
        }
        if (raw instanceof ConfigurationSection) {
            // YAML 映射写法在配置树里可能以 ConfigurationSection 呈现；注意配置树的键
            // 路径分隔符是 '.'，所以 map 写法的权限名会被拆成嵌套 section，这里递归拼回。
            flattenPermissions((ConfigurationSection) raw, "", groupName, file, out);
            return out;
        }
        if (raw instanceof Map) {
            for (final Map.Entry<?, ?> entry : ((Map<?, ?>) raw).entrySet()) {
                final String name = String.valueOf(entry.getKey()).trim();
                final Boolean value = asBoolean(entry.getValue(), groupName, name, file);
                putPermission(out, name, value, groupName, file);
            }
            return out;
        }
        if (!(raw instanceof List)) {
            throw new IllegalStateException("permissions.yml 组 \"" + groupName
                    + "\" 的 permissions 必须是列表或映射（实际为 "
                    + raw.getClass().getName() + "）: " + file);
        }
        for (final Object item : (List<?>) raw) {
            if (item instanceof String) {
                final String text = ((String) item).trim();
                if (text.isEmpty()) {
                    throw new IllegalStateException("permissions.yml 组 \"" + groupName
                            + "\" 的 permissions 含空项: " + file);
                }
                if (text.startsWith("-")) {
                    final String name = text.substring(1).trim();
                    if (name.isEmpty()) {
                        throw new IllegalStateException("permissions.yml 组 \"" + groupName
                                + "\" 的负权限项只有 '-'：" + file);
                    }
                    putPermission(out, name, Boolean.FALSE, groupName, file);
                } else {
                    putPermission(out, text, Boolean.TRUE, groupName, file);
                }
            } else if (item instanceof ConfigurationSection) {
                flattenPermissions((ConfigurationSection) item, "", groupName, file, out);
            } else if (item instanceof Map) {
                for (final Map.Entry<?, ?> entry : ((Map<?, ?>) item).entrySet()) {
                    final String name = String.valueOf(entry.getKey()).trim();
                    final Boolean value = asBoolean(entry.getValue(), groupName, name, file);
                    putPermission(out, name, value, groupName, file);
                }
            } else {
                throw new IllegalStateException("permissions.yml 组 \"" + groupName
                        + "\" 的 permissions 项类型非法（应为字符串或映射）：" + item + " @ " + file);
            }
        }
        return out;
    }

    /**
     * 把配置树里的映射写法摊平成"权限名 → 布尔"。
     *
     * <p>{@link ConfigurationSection} 的键路径分隔符是 {@code '.'}，因此 YAML 里的
     * {@code bukkit.command.help: false} 会被拆成 {@code bukkit → command → help} 的
     * 嵌套 section；这里递归把键用 {@code '.'} 拼回完整权限名。
     */
    private static void flattenPermissions(final ConfigurationSection section,
                                           final String prefix, final String groupName,
                                           final Path file, final Map<String, Boolean> out) {
        for (final String key : section.getKeys(false)) {
            final Object value = section.get(key);
            final String fullName = prefix.isEmpty() ? key : prefix + "." + key;
            if (value instanceof ConfigurationSection) {
                flattenPermissions((ConfigurationSection) value, fullName, groupName, file, out);
            } else {
                putPermission(out, fullName, asBoolean(value, groupName, fullName, file),
                        groupName, file);
            }
        }
    }

    private static void putPermission(final Map<String, Boolean> out, final String name,
                                      final Boolean value, final String groupName,
                                      final Path file) {
        if (name.isEmpty()) {
            throw new IllegalStateException("permissions.yml 组 \"" + groupName
                    + "\" 含空权限名: " + file);
        }
        out.put(name.toLowerCase(Locale.ROOT), value);
    }

    private static Boolean asBoolean(final Object raw, final String groupName,
                                     final String permission, final Path file) {
        if (raw instanceof Boolean) {
            return (Boolean) raw;
        }
        if (raw instanceof String) {
            final String text = ((String) raw).trim().toLowerCase(Locale.ROOT);
            if ("true".equals(text) || "false".equals(text)) {
                return Boolean.valueOf(text);
            }
        }
        throw new IllegalStateException("permissions.yml 组 \"" + groupName + "\" 权限 \""
                + permission + "\" 的值必须是 true/false: " + file);
    }

    /** 读继承列表（{@code inheritance} 为主，兼容 {@code inherits}/{@code parents}）。 */
    private static List<String> readInheritance(final ConfigurationSection group) {
        List<String> inherited = group.getStringList("inheritance");
        if (inherited.isEmpty()) {
            inherited = group.getStringList("inherits");
        }
        if (inherited.isEmpty()) {
            inherited = group.getStringList("parents");
        }
        final List<String> out = new ArrayList<>(inherited.size());
        for (final String parent : inherited) {
            final String trimmed = (parent == null) ? "" : parent.trim();
            if (trimmed.isEmpty()) {
                throw new IllegalStateException("permissions.yml 组 \"" + group.getName()
                        + "\" 的继承列表含空项");
            }
            out.add(trimmed);
        }
        return Collections.unmodifiableList(out);
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    /** 是否加载了真实 permissions.yml。 */
    public boolean isConfigured() {
        return configured;
    }

    /** 文件路径；未配置的构造源为 null。 */
    public Path getPath() {
        return path;
    }

    /** 状态说明（未配置时写明缺什么）。 */
    public String getDetail() {
        return detail;
    }

    /** 组数量。 */
    public int size() {
        return groups.size();
    }

    /** 默认组数量（{@code default: true}）。 */
    public int defaultGroupCount() {
        return defaultGroupCount;
    }

    /** 全部组（组名小写 → 组；只读视图）。 */
    public Map<String, PermissionGroup> getGroups() {
        return groups;
    }

    /**
     * 按组名取组（大小写不敏感）。
     *
     * @param name 组名（null → null）
     * @return 组；未定义返回 {@code null}
     */
    public PermissionGroup getGroup(final String name) {
        if (name == null) {
            return null;
        }
        return groups.get(name.toLowerCase(Locale.ROOT));
    }

    /**
     * {@code default: true} 组的有效权限合并（供 PermissibleBase 注入到所有 Permissible）。
     *
     * @return 权限名（小写）→ 布尔值（只读）
     */
    public Map<String, Boolean> getDefaultPermissions() {
        return defaultPermissions;
    }

    @Override
    public String toString() {
        return "PermissionsYml{path=" + path + ", configured=" + configured
                + ", groups=" + groups.size() + ", defaultGroups=" + defaultGroupCount + "}";
    }

    private static void log(final String message) {
        System.out.println("[perm] " + message);
    }
}
