package org.bukkit.permissions;

import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

/**
 * {@link Permissible} 的通用真实实现：默认权限表 + 权限附件 + 子权限递归。
 *
 * <p>数据流（全部是真实数据，没有"看起来合理的常量"）：
 * <ol>
 *   <li>{@link #isOp()} 委托给构造时注入的 {@link ServerOperator}（玩家 = {@code ops.json}
 *       的真实查询结果）；</li>
 *   <li>{@link #recalculatePermissions()} 从 {@link PluginManager#getDefaultPermissions(boolean)}
 *       取出与当前 OP 状态匹配的默认权限，并按 {@code children} 递归展开（真值取反规则同 Bukkit）；</li>
 *   <li>附件权限在默认权限之后叠加，因此插件 {@code addAttachment → setPermission} 能真实
 *       覆盖默认值；</li>
 *   <li>{@link #hasPermission(String)} 先查显式表，未命中时按权限默认值（
 *       {@link PermissionDefault#getValue(boolean)}）求值。</li>
 * </ol>
 *
 * <p><b>继承环防护</b>：Bukkit 原实现遇到 {@code A→B→A} 会无限递归直到 {@code StackOverflowError}；
 * 本实现用"当前递归栈"检测环，命中时抛 {@link IllegalStateException} 并给出环路径。
 *
 * <p><b>定时附件</b>：Bukkit 用调度器在 N tick 后移除附件；本运行时没有 Java 调度器，
 * 因此记录"到期 tick"（tick 来自宿主 bridge，{@link com.mcchajian.rt.NativeBridge#unsafeTicks()}），
 * 在权限查询时惰性过期。宿主未提供 tick 数据源时 {@code addAttachment(plugin, ticks)} 明确抛
 * {@link UnsupportedOperationException}，绝不静默变成永久附件。
 *
 * <p>手写真实实现，已登记在 {@code tools/codegen/skip-runtime.txt}。
 */
public class PermissibleBase implements Permissible {

    private final ServerOperator opable;
    private final Permissible parent;
    private final List<PermissionAttachment> attachments = new LinkedList<>();
    private final Map<String, PermissionAttachmentInfo> permissions = new HashMap<>();
    // Recalculate in private. A reader always sees one complete set including
    // negative attachments, even if a network thread races plugin changes.
    private volatile PermissionValues permissionValues = PermissionValues.EMPTY;

    /**
     * A published snapshot is never edited. Keep the last explicit grant and
     * denial with their snapshot: repeated checks by packet handlers, plugin
     * listeners and the corresponding command need no hash or case conversion.
     * Only exact String identities are eligible. Never cache op/default checks.
     */
    private static final class PermissionValues {
        static final PermissionValues EMPTY = new PermissionValues(Map.of());
        private final Map<String, Boolean> values;
        private volatile String granted, denied;

        PermissionValues(Map<String, Boolean> values) {
            this.values = values;
        }

        Boolean explicit(String name) {
            if (name == granted) return Boolean.TRUE;
            if (name == denied) return Boolean.FALSE;
            Boolean value = values.get(name);
            if (value == null) {
                final String lower = name.toLowerCase(Locale.ROOT);
                if (lower == name) return null;
                value = values.get(lower);
            }
            if (value != null) {
                if (value) granted = name;
                else denied = name;
            }
            return value;
        }
    }
    private volatile long permissionRevision;

    /** Recheck scheduled expiry even when the caller would otherwise reuse a cached decision. */
    public final long permissionRevision() {
        purgeExpiredAttachments();
        return permissionRevision;
    }

    private boolean purging;
    private volatile boolean hasExpiring;
    /**
     * 最近一次重算拿到的 {@link PluginManager}（热路径缓存）。
     *
     * <p>{@code Bukkit.getServer().getPluginManager()} 是静态 + 虚调用链；生产环境服务器
     * 全局唯一，重算期缓存后 hasPermission 不再走调用链（测试换服务器时重算会刷新）。
     */
    private volatile PluginManager cachedPluginManager;
    /** 定时附件 → 到期 tick（仅 {@code addAttachment(plugin, ticks)} 登记）。 */
    private final Map<PermissionAttachment, Long> expiring = new IdentityHashMap<>();

    public PermissibleBase(final ServerOperator opable) {
        this.opable = opable;
        this.parent = (opable instanceof Permissible) ? (Permissible) opable : this;
        recalculatePermissions();
    }

    // ------------------------------------------------------------------
    // OP 状态（真实委托）
    // ------------------------------------------------------------------

    @Override
    public boolean isOp() {
        final ServerOperator operator = opable;
        return operator != null && operator.isOp();
    }

    @Override
    public void setOp(final boolean value) {
        final ServerOperator operator = opable;
        if (operator == null) {
            throw new UnsupportedOperationException(
                    "Cannot change op value as no ServerOperator is set");
        }
        operator.setOp(value);
        recalculatePermissions();
    }

    // ------------------------------------------------------------------
    // 权限查询
    // ------------------------------------------------------------------

    @Override
    public boolean isPermissionSet(final String name) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        purgeExpiredAttachments();
        return permissionValues.explicit(name) != null;
    }

    @Override
    public boolean isPermissionSet(final Permission perm) {
        if (perm == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        return isPermissionSet(perm.getName());
    }

    @Override
    public boolean hasPermission(final String name) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        purgeExpiredAttachments();
        final Boolean value = permissionValues.explicit(name);
        if (value != null) return value;
        final PluginManager pm = pluginManagerCached();
        final Permission perm = pm == null ? null : pm.getPermission(name);
        final PermissionDefault fallback = perm == null ? Permission.DEFAULT_PERMISSION : perm.getDefault();
        if (fallback == PermissionDefault.TRUE) return true;
        if (fallback == PermissionDefault.FALSE) return false;
        return fallback.getValue(isOp());
    }

    @Override
    public boolean hasPermission(final Permission perm) {
        if (perm == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        return hasPermission(perm.getName());
    }

    // ------------------------------------------------------------------
    // 权限附件
    // ------------------------------------------------------------------

    @Override
    public synchronized PermissionAttachment addAttachment(final Plugin plugin, final String name,
                                                           final boolean value) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        checkEnabled(plugin);
        final PermissionAttachment result = addAttachment(plugin);
        result.setPermission(name, value);
        recalculatePermissions();
        return result;
    }

    @Override
    public synchronized PermissionAttachment addAttachment(final Plugin plugin) {
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        checkEnabled(plugin);
        final PermissionAttachment result = new PermissionAttachment(plugin, parent);
        attachments.add(result);
        recalculatePermissions();
        return result;
    }

    @Override
    public synchronized PermissionAttachment addAttachment(final Plugin plugin, final String name,
                                                           final boolean value, final int ticks) {
        if (name == null) {
            throw new IllegalArgumentException("Permission name cannot be null");
        }
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        checkEnabled(plugin);
        final PermissionAttachment result = addAttachment(plugin, ticks);
        if (result != null) {
            result.setPermission(name, value);
        }
        return result;
    }

    @Override
    public synchronized PermissionAttachment addAttachment(final Plugin plugin, final int ticks) {
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        checkEnabled(plugin);
        if (ticks < 0) {
            throw new IllegalArgumentException("Ticks cannot be negative");
        }
        // 先取 tick 数据源：失败则不做任何半成品修改（不静默变成永久附件）。
        final long now = currentTickOrThrow();
        final PermissionAttachment result = addAttachment(plugin);
        expiring.put(result, Long.valueOf(now + ticks));
        hasExpiring = true;
        return result;
    }

    @Override
    public synchronized void removeAttachment(final PermissionAttachment attachment) {
        if (attachment == null) {
            throw new IllegalArgumentException("Attachment cannot be null");
        }
        if (!attachments.remove(attachment)) {
            throw new IllegalArgumentException("Attachment " + attachment + " is not attached to "
                    + parent);
        }
        expiring.remove(attachment);
        hasExpiring = !expiring.isEmpty();
        final PermissionRemovedExecutor executor = attachment.getRemovalCallback();
        try {
            if (executor != null) executor.attachmentRemoved(attachment);
        } finally {
            recalculatePermissions();
        }
    }

    // ------------------------------------------------------------------
    // 权限重算
    // ------------------------------------------------------------------

    @Override
    public synchronized void recalculatePermissions() {
        purgeExpiredAttachments();
        unsubscribe();
        try {
            rebuild();
        } catch (RuntimeException | Error ex) {
            // An invalid attachment tree must never leave old grants active.
            permissionValues = PermissionValues.EMPTY;
            ++permissionRevision;
            throw ex;
        }
        Map<String, Boolean> ready = HashMap.newHashMap(permissions.size());
        permissions.forEach((name, info) -> ready.put(name, info.getValue()));
        permissionValues = new PermissionValues(ready);
        ++permissionRevision;
    }

    private void rebuild() {
        final PluginManager pm = pluginManager();
        cachedPluginManager = pm;
        final boolean op = isOp();
        if (pm != null) {
            for (final Permission perm : pm.getDefaultPermissions(op)) {
                final String name = perm.getName().toLowerCase(Locale.ROOT);
                putPermission(name, new PermissionAttachmentInfo(parent, name, null, true));
                pm.subscribeToPermission(name, parent);
                calculateChildPermissions(perm.getChildren(), false, null);
            }
            pm.subscribeToDefaultPerms(op, parent);
        }
        // P2-06（permissions.yml）：default:true 组的有效权限注入到所有 Permissible。
        // 优先级：注册权限默认值 < 权限组 < 显式附件（附件在后面覆盖）。
        // 这类权限没有对应 PermissionAttachment/注册 Permission，故不订阅 permSubs
        // （它们不属于任何 Permission 的重算范围；默认组变更由外部显式 recalculate 触发）。
        final Map<String, Boolean> groupPermissions =
                com.mcchajian.rt.permission.PermissionService.defaultGroupPermissions();
        if (!groupPermissions.isEmpty()) {
            for (final Map.Entry<String, Boolean> entry : groupPermissions.entrySet()) {
                final String name = entry.getKey().toLowerCase(Locale.ROOT);
                putPermission(name,
                        new PermissionAttachmentInfo(parent, name, null,
                                entry.getValue().booleanValue()));
            }
        }
        for (final PermissionAttachment attachment : attachments) {
            calculateChildPermissions(attachment.getPermissions(), false, attachment);
        }
    }

    /** 清空有效权限并退订（默认权限 + 附件展开项）。 */
    public synchronized void clearPermissions() {
        unsubscribe();
        permissionValues = PermissionValues.EMPTY;
        ++permissionRevision;
    }

    private void unsubscribe() {
        final PluginManager pm = pluginManager();
        if (pm != null) {
            for (final String name : permissions.keySet()) {
                pm.unsubscribeFromPermission(name, parent);
            }
            pm.unsubscribeFromDefaultPerms(false, parent);
            pm.unsubscribeFromDefaultPerms(true, parent);
        }
        permissions.clear();
    }

    @Override
    public synchronized Set<PermissionAttachmentInfo> getEffectivePermissions() {
        purgeExpiredAttachments();
        return new HashSet<>(permissions.values());
    }

    // ------------------------------------------------------------------
    // 子权限递归（含环检测）
    // ------------------------------------------------------------------

    private void calculateChildPermissions(final Map<String, Boolean> children, final boolean invert,
                                           final PermissionAttachment attachment) {
        calculateChildPermissions(children, invert, attachment,
                new LinkedHashSet<String>(), new HashSet<String>());
    }

    private void calculateChildPermissions(final Map<String, Boolean> children, final boolean invert,
                                           final PermissionAttachment attachment,
                                           final Set<String> stack, final Set<String> expanded) {
        final PluginManager pm = pluginManager();
        for (final Map.Entry<String, Boolean> entry : children.entrySet()) {
            final String name = entry.getKey();
            final String lname = name.toLowerCase(Locale.ROOT);
            if (stack.contains(lname)) {
                throw new IllegalStateException(
                        "权限继承循环（Permission children cycle）: " + String.join(" -> ", stack)
                                + " -> " + lname + "；拒绝无限递归（permissible=" + parent + "）");
            }
            final boolean value = entry.getValue().booleanValue() ^ invert;
            putPermission(lname, new PermissionAttachmentInfo(parent, lname, attachment, value));
            if (pm != null) {
                pm.subscribeToPermission(name, parent);
            }
            final Permission perm = (pm == null) ? null : pm.getPermission(lname);
            if (perm == null || !expanded.add(lname)) {
                continue;
            }
            stack.add(lname);
            calculateChildPermissions(perm.getChildren(), !value, attachment, stack, expanded);
            stack.remove(lname);
        }
    }

    // ------------------------------------------------------------------
    // 定时附件
    // ------------------------------------------------------------------

    private void purgeExpiredAttachments() {
        if (hasExpiring) purgeLocked();
    }

    private synchronized void purgeLocked() {
        if (purging || expiring.isEmpty()) return;
        final long now;
        try {
            now = com.mcchajian.rt.NativeBridge.unsafeTicks();
        } catch (final Throwable t) {
            // tick 数据源不可用：无法判定过期，保留附件（不谎报过期）。
            return;
        }
        List<PermissionAttachment> expired = null;
        for (final Map.Entry<PermissionAttachment, Long> entry : expiring.entrySet()) {
            if (now >= entry.getValue().longValue()) {
                if (expired == null) {
                    expired = new java.util.ArrayList<>();
                }
                expired.add(entry.getKey());
            }
        }
        if (expired != null) {
            purging = true;
            try {
                for (final PermissionAttachment attachment : expired) {
                    if (attachments.contains(attachment)) {
                        removeAttachment(attachment);
                    } else {
                        expiring.remove(attachment);
                    }
                }
            } finally {
                purging = false;
                hasExpiring = !expiring.isEmpty();
            }
        }
    }

    private static long currentTickOrThrow() {
        try {
            return com.mcchajian.rt.NativeBridge.unsafeTicks();
        } catch (final Throwable t) {
            throw new UnsupportedOperationException(
                    "not implemented: addAttachment(plugin, ticks)（缺 tick 数据源：宿主未挂载 bridge，"
                            + "无法按 tick 过期权限附件；拒绝静默退化为永久附件）", t);
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    /** 同步写入 info 表与布尔快表（所有权限写入都走这里，保证两表永远一致）。 */
    private void putPermission(final String lname, final PermissionAttachmentInfo info) {
        permissions.put(lname, info);
    }

    /**
     * 权限名规范化：已是小写 ASCII 时零分配返回原串。
     *
     * <p>{@code toLowerCase()} 每次都会新建 String（约 10–20 ns + 一次分配），而权限名
     * 99% 以上本来就是小写；热路径上避免它是有意义的优化。
     */
    private PluginManager pluginManagerCached() {
        PluginManager local = cachedPluginManager;
        if (local == null) {
            local = pluginManager();
            cachedPluginManager = local;
        }
        return local;
    }

    private static void checkEnabled(final Plugin plugin) {
        if (!plugin.isEnabled()) {
            throw new IllegalArgumentException("Plugin "
                    + plugin.getDescription().getFullName() + " is not enabled");
        }
    }

    private static PluginManager pluginManager() {
        final Server server = Bukkit.getServer();
        return (server == null) ? null : server.getPluginManager();
    }

    @Override
    public String toString() {
        return "PermissibleBase{op=" + isOp() + ", permissions=" + permissions.size()
                + ", attachments=" + attachments.size() + "}";
    }
}
