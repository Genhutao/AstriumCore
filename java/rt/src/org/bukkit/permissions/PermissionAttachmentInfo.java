package org.bukkit.permissions;

/**
 * 一条"有效权限"记录：权限名 + 求得的值 + 来源附件。
 *
 * <p>默认权限表产生的记录 {@link #getAttachment()} 为 {@code null}；附件/子权限产生的记录
 * 指向真实 {@link PermissionAttachment}。
 *
 * <p>手写真实实现，已登记在 {@code tools/codegen/skip-runtime.txt}。
 */
public class PermissionAttachmentInfo {

    private final Permissible permissible;
    private final String permission;
    private final PermissionAttachment attachment;
    private final boolean value;

    public PermissionAttachmentInfo(final Permissible permissible, final String permission,
                                    final PermissionAttachment attachment, final boolean value) {
        if (permissible == null) {
            throw new IllegalArgumentException("Permissible cannot be null");
        }
        if (permission == null) {
            throw new IllegalArgumentException("Permission cannot be null");
        }
        this.permissible = permissible;
        this.permission = permission;
        this.attachment = attachment;
        this.value = value;
    }

    /** 该记录所属的 {@link Permissible}。 */
    public Permissible getPermissible() {
        return permissible;
    }

    /** 权限名（小写规范化；默认权限/子权限同样小写）。 */
    public String getPermission() {
        return permission;
    }

    /** 来源附件；默认权限项为 {@code null}。 */
    public PermissionAttachment getAttachment() {
        return attachment;
    }

    /** 求得的权限值。 */
    public boolean getValue() {
        return value;
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof PermissionAttachmentInfo)) {
            return false;
        }
        final PermissionAttachmentInfo other = (PermissionAttachmentInfo) obj;
        return value == other.value
                && permissible.equals(other.permissible)
                && permission.equals(other.permission)
                && (attachment == null ? other.attachment == null : attachment.equals(other.attachment));
    }

    @Override
    public int hashCode() {
        int result = permissible.hashCode();
        result = 31 * result + permission.hashCode();
        result = 31 * result + (attachment == null ? 0 : attachment.hashCode());
        result = 31 * result + (value ? 1 : 0);
        return result;
    }

    @Override
    public String toString() {
        return "PermissionAttachmentInfo{permission=" + permission + ", value=" + value
                + ", attachment=" + (attachment == null ? "default" : attachment.getPlugin().getName())
                + "}";
    }
}
