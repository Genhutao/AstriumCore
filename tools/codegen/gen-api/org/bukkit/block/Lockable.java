package org.bukkit.block;

public interface Lockable {
    boolean isLocked();
    java.lang.String getLock();
    void setLock(java.lang.String p0);
    void setLockItem(org.bukkit.inventory.ItemStack p0);
}
