package org.bukkit.command;

public interface MessageCommandSender extends org.bukkit.command.CommandSender {
    default void sendMessage(java.lang.String[] p0) { throw new UnsupportedOperationException("stub"); }
    default void sendMessage(java.util.UUID p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    default void sendMessage(java.util.UUID p0, java.lang.String[] p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.Server getServer() { throw new UnsupportedOperationException("stub"); }
    default net.kyori.adventure.text.Component name() { throw new UnsupportedOperationException("stub"); }
    default java.lang.String getName() { throw new UnsupportedOperationException("stub"); }
    default boolean isOp() { throw new UnsupportedOperationException("stub"); }
    default void setOp(boolean p0) { throw new UnsupportedOperationException("stub"); }
    default boolean isPermissionSet(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    default boolean isPermissionSet(org.bukkit.permissions.Permission p0) { throw new UnsupportedOperationException("stub"); }
    default boolean hasPermission(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    default boolean hasPermission(org.bukkit.permissions.Permission p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin p0, java.lang.String p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin p0, java.lang.String p1, boolean p2, int p3) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin p0, int p1) { throw new UnsupportedOperationException("stub"); }
    default void removeAttachment(org.bukkit.permissions.PermissionAttachment p0) { throw new UnsupportedOperationException("stub"); }
    default void recalculatePermissions() { throw new UnsupportedOperationException("stub"); }
    default java.util.Set<org.bukkit.permissions.PermissionAttachmentInfo> getEffectivePermissions() { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.command.CommandSender.Spigot spigot() { throw new UnsupportedOperationException("stub"); }
}
