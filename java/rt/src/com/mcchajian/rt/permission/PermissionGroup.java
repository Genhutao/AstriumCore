package com.mcchajian.rt.permission;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * {@code permissions.yml} 里的一个权限组（Bukkit 经典权限组语义）。
 *
 * <p>数据全部来自真实配置文件（{@link PermissionsYml} 解析），没有编造值：
 * <ul>
 *   <li>{@link #isDefault()} = {@code default: true}：该组自动应用到<b>所有</b>
 *       {@link org.bukkit.permissions.Permissible}（由
 *       {@link org.bukkit.permissions.PermissibleBase#recalculatePermissions()} 注入）；</li>
 *   <li>{@link #getDeclaredPermissions()}：本组直接声明的权限名 → 布尔值，
 *       列表项以 {@code -} 前缀表示负权限（{@code -bukkit.command.stop} → false）；</li>
 *   <li>{@link #getInheritance()}：继承的父组名列表（先父后子：父组权限被本组覆盖）；</li>
 *   <li>{@link #getEffectivePermissions()}：展开继承后的有效权限（子组覆盖父组）。</li>
 * </ul>
 *
 * <p><b>继承环检测</b>：解析阶段即展开全部组的继承链，遇到
 * {@code A → B → A} 抛 {@link IllegalStateException} 并给出环路径，绝不无限递归。
 */
public final class PermissionGroup {

    private final String name;
    private final boolean defaultGroup;
    private final Map<String, Boolean> declared;
    private final List<String> inheritance;
    /** 由 {@link PermissionsYml} 在全部组创建后注入的组注册表（用于展开继承）。 */
    private final Map<String, PermissionGroup> registry;
    private volatile Map<String, Boolean> effective;

    PermissionGroup(final String name, final boolean defaultGroup,
                    final Map<String, Boolean> declared, final List<String> inheritance,
                    final Map<String, PermissionGroup> registry) {
        this.name = name;
        this.defaultGroup = defaultGroup;
        this.declared = declared;
        this.inheritance = inheritance;
        this.registry = registry;
    }

    /** 组名（配置文件中的原样名字）。 */
    public String getName() {
        return name;
    }

    /** 是否为默认组（{@code default: true} → 自动应用到所有 Permissible）。 */
    public boolean isDefault() {
        return defaultGroup;
    }

    /** 本组直接声明的权限（只读；负权限的值为 false）。 */
    public Map<String, Boolean> getDeclaredPermissions() {
        return Collections.unmodifiableMap(declared);
    }

    /** 继承的父组名列表（声明顺序）。 */
    public List<String> getInheritance() {
        return Collections.unmodifiableList(inheritance);
    }

    /**
     * 展开继承后的有效权限（父组在前、本组声明覆盖父组；只读缓存）。
     *
     * @return 权限名（小写）→ 布尔值
     */
    public Map<String, Boolean> getEffectivePermissions() {
        Map<String, Boolean> local = effective;
        if (local == null) {
            synchronized (this) {
                local = effective;
                if (local == null) {
                    local = computeEffective(new LinkedHashSet<String>());
                    effective = local;
                }
            }
        }
        return local;
    }

    /**
     * 本组有效权限中是否包含某权限（含继承展开；负权限返回 false）。
     *
     * @param permission 权限名（大小写不敏感）
     * @return 命中值；本组未定义时为 {@code null}（调用方继续查默认权限）
     */
    public Boolean permissionValue(final String permission) {
        if (permission == null) {
            return null;
        }
        return getEffectivePermissions().get(permission.toLowerCase(Locale.ROOT));
    }

    /** 本组有效权限是否显式包含某权限（否定结果也算"包含"：值为 false）。 */
    public boolean defines(final String permission) {
        return permission != null
                && getEffectivePermissions().containsKey(permission.toLowerCase(Locale.ROOT));
    }

    /** 按继承语义展开：父组先合并，本组声明覆盖父组。 */
    private Map<String, Boolean> computeEffective(final Set<String> stack) {
        final String lname = name.toLowerCase(Locale.ROOT);
        if (!stack.add(lname)) {
            throw new IllegalStateException(
                    "permissions.yml 组继承循环: " + joinLoop(stack, lname));
        }
        final Map<String, Boolean> out = new LinkedHashMap<>();
        for (final String parentName : inheritance) {
            final PermissionGroup parent = registry.get(parentName.toLowerCase(Locale.ROOT));
            if (parent == null) {
                throw new IllegalStateException("permissions.yml 组继承引用了未定义的组："
                        + parentName + "（组 " + name + "）");
            }
            out.putAll(parent.computeEffective(stack));
        }
        out.putAll(declared);
        stack.remove(lname);
        return Collections.unmodifiableMap(out);
    }

    private static String joinLoop(final Set<String> stack, final String repeated) {
        final List<String> path = new ArrayList<>();
        boolean inLoop = false;
        for (final String item : stack) {
            if (item.equals(repeated)) {
                inLoop = true;
            }
            if (inLoop) {
                path.add(item);
            }
        }
        if (path.isEmpty()) {
            path.add(repeated);
        }
        path.add(repeated);
        return String.join(" -> ", path);
    }

    @Override
    public String toString() {
        return "PermissionGroup{name=" + name + ", default=" + defaultGroup
                + ", declared=" + declared.size() + ", inherits=" + inheritance + "}";
    }
}
