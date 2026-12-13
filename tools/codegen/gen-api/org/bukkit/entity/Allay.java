package org.bukkit.entity;

public interface Allay extends org.bukkit.entity.Creature, org.bukkit.inventory.InventoryHolder {
    boolean canDuplicate();
    void setCanDuplicate(boolean p0);
    long getDuplicationCooldown();
    void setDuplicationCooldown(long p0);
    void resetDuplicationCooldown();
    boolean isDancing();
    void startDancing(org.bukkit.Location p0);
    void startDancing();
    void stopDancing();
    org.bukkit.entity.Allay duplicateAllay();
    org.bukkit.Location getJukebox();
}
