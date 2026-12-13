package org.bukkit.event.player;

public class PlayerBucketEntityEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    protected final org.bukkit.entity.Entity entity = null;
    private final org.bukkit.inventory.ItemStack originalBucket = null;
    private final org.bukkit.inventory.ItemStack entityBucket = null;
    private final org.bukkit.inventory.EquipmentSlot hand = null;
    private boolean cancelled = false;
    public PlayerBucketEntityEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getOriginalBucket() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getEntityBucket() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getHand() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
