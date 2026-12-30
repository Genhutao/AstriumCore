package org.bukkit.permissions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.plugin.PluginManager;

/**
 * 一个具名权限：默认值 + 描述 + 子权限表。
 *
 * <p>真实语义（对齐 Bukkit，并补上 Bukkit 缺失的<b>继承环检测</b>）：
 * <ul>
 *   <li>{@link #getChildren()} 是 {@code 子权限名 → 是否继承}；{@link #addParent(Permission, boolean)}
 *       把本权限作为父、把参数作为子写进父的 children；</li>
 *   <li>{@link PermissibleBase} 在重算有效权限时递归展开 children（真值取反规则与 Bukkit 一致）；</li>
 *   <li><b>环检测</b>：{@code A.addParent(B, true); B.addParent(A, true);} 会立即抛
 *       {@link IllegalArgumentException} 并给出环路径，绝不进入无限递归/栈溢出；</li>
 *   <li>{@link #getPermissibles()} / {@link #recalculatePermissibles()} 通过
 *       {@link PluginManager} 的权限订阅表拿到真实订阅者（不是编造集合）。</li>
 * </ul>
 *
 * <p>手写真实实现，已登记在 {@code tools/codegen/skip-runtime.txt}。
 */
public class Permission {

    /** 未注册权限的默认值（Bukkit 固定为 OP：未知权限 = 仅 OP 拥有）。 */
    public static final PermissionDefault DEFAULT_PERMISSION = PermissionDefault.OP;

    private final String name;
    private final Map<String, Boolean> children = new LinkedHashMap<>();
    private volatile PermissionDefault defaultValue = DEFAULT_PERMISSION;
    private String description = "";

    public Permission(final String name) {
        this(name, null, null, null);
    }

    public Permission(final String name, final String description) {
        this(name, description, null, null);
    }

    public Permission(final String name, final PermissionDefault defaultValue) {
        this(name, null, defaultValue, null);
    }

    public Permission(final String name, final String description,
                      final PermissionDefault defaultValue) {
        this(name, description, defaultValue, null);
    }

    public Permission(final String name, final Map<String, Boolean> children) {
        this(name, null, null, children);
    }

    public Permission(final String name, final String description,
                      final Map<String, Boolean> children) {
        this(name, description, null, children);
    }

    public Permission(final String name, final PermissionDefault defaultValue,
                      final Map<String, Boolean> children) {
        this(name, null, defaultValue, children);
    }

    public Permission(final String name, final String description,
                      final PermissionDefault defaultValue, final Map<String, Boolean> children) {
        if (name == null) {
            throw new IllegalArgumentException("Name cannot be null");
        }
        this.name = name;
        this.description = (description == null) ? "" : description;
        if (defaultValue != null) {
            this.defaultValue = defaultValue;
        }
        if (children != null) {
            this.children.putAll(children);
        }
    }

    /** 权限名（保留创建时的原样；注册表键另做小写规范化）。 */
    public String getName() {
        return name;
    }

    /** 子权限表（活引用：{@code 子权限名 → 是否继承}）。 */
    public Map<String, Boolean> getChildren() {
        return children;
    }

    /** 默认值。 */
    public PermissionDefault getDefault() {
        return defaultValue;
    }

    /**
     * 设置默认值并重算订阅者。
     *
     * @param value 新的默认值（不接受 null，避免把权限置于未定义状态）
     */
    public void setDefault(final PermissionDefault value) {
        if (value == null) {
            throw new IllegalArgumentException("Default value cannot be null");
        }
        this.defaultValue = value;
        recalculatePermissibles();
    }

    /** 描述（未设置时为空串，与 Bukkit 一致）。 */
    public String getDescription() {
        return description;
    }

    /** 设置描述（null = 清空为空串）。 */
    public void setDescription(final String value) {
        this.description = (value == null) ? "" : value;
    }

    /**
     * 当前订阅了本权限名的 {@link Permissible} 集合（数据源 = 插件管理器的权限订阅表）。
     *
     * @return 订阅者集合；服务器/插件管理器尚未就绪时为空集合（不是编造值）
     */
    public Set<Permissible> getPermissibles() {
        final PluginManager pm = pluginManager();
        if (pm == null) {
            return java.util.Collections.emptySet();
        }
        return pm.getPermissionSubscriptions(name);
    }

    /** 重算本权限全部订阅者的有效权限。 */
    public void recalculatePermissibles() {
        final Set<Permissible> perms = getPermissibles();
        final PluginManager pm = pluginManager();
        if (pm != null) {
            pm.recalculatePermissionDefaults(this);
        }
        for (final Permissible perm : perms) {
            perm.recalculatePermissions();
        }
    }

    /**
     * 把名为 {@code name} 的权限设为本权限的子权限。
     *
     * @return 该子权限（不存在时创建并注册）
     * @throws IllegalArgumentException 形成继承环
     */
    public Permission addParent(final String name, final boolean value) {
        final PluginManager pm = pluginManager();
        final String lname = name.toLowerCase(Locale.ROOT);
        Permission perm = (pm == null) ? null : pm.getPermission(lname);
        if (perm == null) {
            perm = new Permission(lname);
            if (pm != null) {
                pm.addPermission(perm);
            }
        }
        addParent(perm, value);
        return perm;
    }

    /**
     * 把<b>本权限</b>挂到指定父权限下（Bukkit 语义：{@code child.addParent(parent, value)}
     * → {@code parent.children[child]=value}，即"拥有父权限即按 value 继承子权限"）。
     *
     * @throws IllegalArgumentException {@code perm == this} 或加入后会形成环
     */
    public void addParent(final Permission perm, final boolean value) {
        if (perm == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        // 环检测：新边 = perm(父) → this(子)。若从 this 出发已能到达 perm，
        // 加入后会形成 this → … → perm → this，必须拒绝。
        final List<String> cycle = findPath(this, perm.getName(), new LinkedHashSet<String>());
        if (cycle != null) {
            throw new IllegalArgumentException(
                    "权限继承循环（Permission children cycle）: " + String.join(" -> ", cycle)
                            + " -> " + cycle.get(0) + "；拒绝把 " + name + " 挂到父权限 "
                            + perm.getName() + " 下，以免无限递归");
        }
        perm.getChildren().put(name, Boolean.valueOf(value));
        perm.recalculatePermissibles();
    }

    // ------------------------------------------------------------------
    // 继承环检测
    // ------------------------------------------------------------------

    /**
     * 在以 {@code from} 为根的 children 图中查找 {@code target}（小写比较）的路径。
     *
     * @return 命中路径（含 from 与 target，按遍历顺序）；未命中返回 {@code null}
     */
    private static List<String> findPath(final Permission from, final String target,
                                         final Set<String> visited) {
        final List<String> path = new ArrayList<>();
        if (walk(from, target.toLowerCase(Locale.ROOT), visited, path)) {
            return path;
        }
        return null;
    }

    private static boolean walk(final Permission node, final String target,
                                final Set<String> visited, final List<String> path) {
        if (node == null) {
            return false;
        }
        final String nodeName = node.getName().toLowerCase(Locale.ROOT);
        if (!visited.add(nodeName)) {
            // 已访问（既有环或菱形）：本路径不再展开，交由 PermissibleBase 的环检测兜底。
            return false;
        }
        path.add(nodeName);
        if (nodeName.equals(target)) {
            return true;
        }
        for (final String childName : node.getChildren().keySet()) {
            final Permission child = resolve(childName);
            if (child != null && walk(child, target, visited, path)) {
                return true;
            }
        }
        path.remove(path.size() - 1);
        return false;
    }

    private static Permission resolve(final String permissionName) {
        final PluginManager pm = pluginManager();
        return (pm == null) ? null : pm.getPermission(permissionName.toLowerCase(Locale.ROOT));
    }

    private static PluginManager pluginManager() {
        final Server server = Bukkit.getServer();
        return (server == null) ? null : server.getPluginManager();
    }

    // ------------------------------------------------------------------
    // plugin.yml permissions 段解析（Bukkit 公开静态 API）
    // ------------------------------------------------------------------

    /**
     * 从 plugin.yml 的 permissions 映射加载权限列表（数据驱动，与 Bukkit 一致）。
     *
     * @param data            permissions 段（entry key = 权限名，value = 属性 map）
     * @param error           出错时日志模板（可含 {@code %s}）
     * @param def             默认值
     * @return 已加载权限（不自动注册到插件管理器）
     */
    public static List<Permission> loadPermissions(final Map<?, ?> data, final String error,
                                                   final PermissionDefault def) {
        final List<Permission> result = new ArrayList<>();
        if (data == null) {
            return result;
        }
        for (final Map.Entry<?, ?> entry : data.entrySet()) {
            try {
                @SuppressWarnings("unchecked")
                final Map<String, Object> value = (Map<String, Object>) entry.getValue();
                result.add(loadPermission(entry.getKey().toString(), value, def, result));
            } catch (final Throwable ex) {
                logger().log(Level.SEVERE, String.format(error, entry.getKey()), ex);
            }
        }
        return result;
    }

    /** 从单条 permissions 数据加载（默认默认值 = {@link #DEFAULT_PERMISSION}）。 */
    public static Permission loadPermission(final String name,
                                            final Map<String, Object> data) {
        return loadPermission(name, data, DEFAULT_PERMISSION, null);
    }

    /**
     * 从单条 permissions 数据加载。
     *
     * @param name  权限名
     * @param data  属性表（{@code default/description/children}）
     * @param def   默认值（data 中显式 {@code default} 优先）
     * @param output 若非 null，嵌套 children 中内联定义的权限会追加到该列表
     */
    public static Permission loadPermission(final String name, final Map<?, ?> data,
                                            final PermissionDefault def,
                                            final List<Permission> output) {
        if (name == null) {
            throw new IllegalArgumentException("Name cannot be null");
        }
        if (data == null) {
            throw new IllegalArgumentException("Data cannot be null");
        }
        String description = null;
        PermissionDefault defaultValue = def;
        Map<String, Boolean> children = null;

        final Object defaultObj = data.get("default");
        if (defaultObj != null) {
            final PermissionDefault parsed = PermissionDefault.getByName(defaultObj.toString());
            if (parsed == null) {
                throw new IllegalArgumentException("'default' key contained unknown value");
            }
            defaultValue = parsed;
        }

        final Object childrenObj = data.get("children");
        if (childrenObj != null) {
            if (childrenObj instanceof Iterable<?>) {
                children = new LinkedHashMap<>();
                for (final Object child : (Iterable<?>) childrenObj) {
                    if (child != null) {
                        children.put(child.toString(), Boolean.TRUE);
                    }
                }
            } else if (childrenObj instanceof Map<?, ?>) {
                children = extractChildren((Map<?, ?>) childrenObj, name, defaultValue, output);
            } else {
                throw new IllegalArgumentException("'children' key is of wrong type");
            }
        }

        final Object descriptionObj = data.get("description");
        if (descriptionObj != null) {
            description = descriptionObj.toString();
        }
        return new Permission(name, description, defaultValue, children);
    }

    private static Map<String, Boolean> extractChildren(final Map<?, ?> input, final String name,
                                                        final PermissionDefault def,
                                                        final List<Permission> output) {
        final Map<String, Boolean> children = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : input.entrySet()) {
            final Object value = entry.getValue();
            if (value instanceof Boolean) {
                children.put(entry.getKey().toString(), (Boolean) value);
            } else if (value instanceof Map<?, ?>) {
                try {
                    @SuppressWarnings("unchecked")
                    final Permission perm = loadPermission(entry.getKey().toString(),
                            (Map<?, ?>) value, def, output);
                    children.put(perm.getName(), Boolean.TRUE);
                    if (output != null) {
                        output.add(perm);
                    }
                } catch (final Throwable ex) {
                    throw new IllegalArgumentException(
                            "Permission " + name + " contains invalid child: " + entry.getKey(), ex);
                }
            } else {
                throw new IllegalArgumentException(
                        "Permission " + name + " contains invalid child: " + entry.getKey());
            }
        }
        return children;
    }

    private static Logger logger() {
        final Server server = Bukkit.getServer();
        return (server != null) ? server.getLogger() : Logger.getLogger("mcchajian");
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof Permission)) {
            return false;
        }
        return name.equals(((Permission) obj).name);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }

    @Override
    public String toString() {
        return "Permission{name=" + name + ", default=" + defaultValue + ", children="
                + children + "}";
    }
}
