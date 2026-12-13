package org.bukkit.event.entity;

public class EntityShootBowEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.ItemStack bow = null;
    private final org.bukkit.inventory.ItemStack consumable = null;
    private org.bukkit.entity.Entity projectile = null;
    private final org.bukkit.inventory.EquipmentSlot hand = null;
    private final float force = 0f;
    private boolean consumeItem = false;
    private boolean cancelled = false;
    public EntityShootBowEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getBow() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getConsumable() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getProjectile() { throw new UnsupportedOperationException("stub"); }
    public void setProjectile(org.bukkit.entity.Entity p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getHand() { throw new UnsupportedOperationException("stub"); }
    public float getForce() { throw new UnsupportedOperationException("stub"); }
    public void setConsumeItem(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean shouldConsumeItem() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getArrowItem() { throw new UnsupportedOperationException("stub"); }
    public void setConsumeArrow(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean getConsumeArrow() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
