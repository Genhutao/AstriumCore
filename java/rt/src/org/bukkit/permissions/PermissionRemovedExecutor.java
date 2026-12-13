package org.bukkit.permissions;

/**
 * 附件被移除时的回调（Bukkit 语义：{@link PermissionAttachment#remove()}、
 * {@link Permissible#removeAttachment(PermissionAttachment)} 或定时过期都会触发）。
 *
 * <p>手写真实实现，已登记在 {@code tools/codegen/skip-runtime.txt}。
 */
public interface PermissionRemovedExecutor {

    /**
     * 附件已被移除。实现方不应再次调用 {@link PermissionAttachment#remove()}。
     *
     * @param attachment 被移除的附件（非 null）
     */
    void attachmentRemoved(PermissionAttachment attachment);
}
