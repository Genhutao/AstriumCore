package org.bukkit.permissions;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.bukkit.plugin.Plugin;

/**
 * 权限附件：插件可给一个 {@link Permissible} 临时授予/收回权限。
 *
 * <p>真实语义（与 Bukkit 一致）：
 * <ul>
 *   <li>{@link #setPermission(String, boolean)} / {@link #unsetPermission(String)} 立即
 *       触发所属 {@link Permissible#recalculatePermissions()}，因此
 *       {@link Permissible#getEffectivePermissions()} 与 {@link Permissible#hasPermission(String)}
 *       马上变化；</li>
 *   <li>{@link #remove()} 从所属对象摘除附件，并调用 {@link PermissionRemovedExecutor}
 *       回调（若有），随后权限恢复为默认值；</li>
 *   <li>附件要求创建它的插件处于 {@code isEnabled()==true}（Bukkit 语义，防止已禁用插件
 *       继续改权限）。</li>
 * </ul>
 *
 * <p>手写真实实现，已登记在 {@code tools/codegen/skip-runtime.txt}。
 */
public class PermissionAttachment {

    private PermissionRemovedExecutor removed;
    private final Map<String, Boolean> permissions = new LinkedHashMap<>();
    private final Permissible permissible;
    private final Plugin plugin;

    public PermissionAttachment(final Plugin plugin, final Permissible permissible) {
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        if (!plugin.isEnabled()) {
            throw new IllegalArgumentException(
                    "Plugin " + plugin.getDescription().getFullName() + " is not enabled");
        }
        this.permissible = permissible;
        this.plugin = plugin;
    }

    /** 创建该附件的插件。 */
    public Plugin getPlugin() {
        return plugin;
    }

    /** 设置移除回调（{@code null} = 无回调）。 */
    public void setRemovalCallback(final PermissionRemovedExecutor executor) {
        this.removed = executor;
    }

    /** 当前移除回调，可能为 {@code null}。 */
    public PermissionRemovedExecutor getRemovalCallback() {
        return removed;
    }

    /** 附件所属的 {@link Permissible}。 */
    public Permissible getPermissible() {
        return permissible;
    }

    /** 附件当前设置的权限（活引用：{@code setPermission} 会直接改它）。 */
    public Map<String, Boolean> getPermissions() {
        return permissions;
    }

    /**
     * 设置一条权限并立即重算所属对象的有效权限。
     *
     * @param name  权限名（非 null；内部小写规范化）
     * @param value {@code true}=授予，{@code false}=显式收回
     */
    public void setPermission(final String name, final boolean value) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        permissions.put(name.toLowerCase(Locale.ROOT), Boolean.valueOf(value));
        if (permissible != null) {
            permissible.recalculatePermissions();
        }
    }

    /** {@link #setPermission(String, boolean)} 的 {@link Permission} 重载。 */
    public void setPermission(final Permission perm, final boolean value) {
        if (perm == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        setPermission(perm.getName(), value);
    }

    /**
     * 取消一条权限（从附件里删除）并立即重算所属对象的有效权限。
     *
     * @param name 权限名（非 null；内部小写规范化）
     */
    public void unsetPermission(final String name) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        permissions.remove(name.toLowerCase(Locale.ROOT));
        if (permissible != null) {
            permissible.recalculatePermissions();
        }
    }

    /** {@link #unsetPermission(String)} 的 {@link Permission} 重载。 */
    public void unsetPermission(final Permission perm) {
        if (perm == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        unsetPermission(perm.getName());
    }

    /**
     * 从所属对象移除本附件。
     *
     * @return {@code true} 表示移除成功；{@code false} 表示所属对象不认识本附件
     *         （Bukkit 语义：{@code removeAttachment} 抛 {@link IllegalArgumentException} 时返回 false）
     */
    public boolean remove() {
        if (permissible == null) {
            return false;
        }
        try {
            permissible.removeAttachment(this);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
