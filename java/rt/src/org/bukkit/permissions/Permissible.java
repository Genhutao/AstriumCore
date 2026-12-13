package org.bukkit.permissions;

import java.util.Set;

import net.kyori.adventure.util.TriState;

import org.bukkit.plugin.Plugin;

/**
 * 可以持有权限、参与权限判定的对象（玩家、控制台、实体等）。
 *
 * <p>本接口是手写真实实现的一部分（替代 codegen 生成壳）。Adventure 的
 * {@link #permissionValue(Permission)} / {@link #permissionValue(String)} 不是桩：
 * 它们按 {@link #isPermissionSet(String)} 与 {@link #hasPermission(String)} 的真实结果
 * 映射为 {@link TriState}（显式为真/显式为假/未设置），与 Bukkit 语义一致。
 */
public interface Permissible extends ServerOperator {

    /**
     * 该权限是否被<b>显式设置</b>过（附件或默认权限表命中）；未设置时返回 {@code false}，
     * 此时 {@link #hasPermission(String)} 由 {@link PermissionDefault} 求值。
     */
    boolean isPermissionSet(String name);

    /** {@link #isPermissionSet(String)} 的 {@link Permission} 重载。 */
    boolean isPermissionSet(Permission perm);

    /** 该对象是否拥有此权限（显式设置优先，否则按默认值 + OP 状态求值）。 */
    boolean hasPermission(String name);

    /** {@link #hasPermission(String)} 的 {@link Permission} 重载。 */
    boolean hasPermission(Permission perm);

    PermissionAttachment addAttachment(Plugin plugin, String name, boolean value);

    PermissionAttachment addAttachment(Plugin plugin);

    PermissionAttachment addAttachment(Plugin plugin, String name, boolean value, int ticks);

    PermissionAttachment addAttachment(Plugin plugin, int ticks);

    void removeAttachment(PermissionAttachment attachment);

    /** 重新计算该对象的有效权限（默认权限 + 全部附件 + 子权限递归）。 */
    void recalculatePermissions();

    /** 当前有效权限快照（每一项带来源附件；默认权限项的附件为 {@code null}）。 */
    Set<PermissionAttachmentInfo> getEffectivePermissions();

    /**
     * Adventure 口径的权限值：显式有 → {@link TriState#TRUE}；显式无 → {@link TriState#FALSE}；
     * 未设置 → {@link TriState#NOT_SET}。
     */
    default TriState permissionValue(final Permission permission) {
        if (permission == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        return permissionValue(permission.getName());
    }

    /** {@link #permissionValue(Permission)} 的字符串重载。 */
    default TriState permissionValue(final String name) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        if (!isPermissionSet(name)) {
            return TriState.NOT_SET;
        }
        return hasPermission(name) ? TriState.TRUE : TriState.FALSE;
    }
}
