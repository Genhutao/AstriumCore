package org.bukkit.event.player;

public class PlayerShearEntityEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Entity entity = null;
    private final org.bukkit.inventory.ItemStack item = null;
    private final org.bukkit.inventory.EquipmentSlot hand = null;
    private java.util.List<org.bukkit.inventory.ItemStack> drops = null;
    private boolean cancelled = false;
    public PlayerShearEntityEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItem() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getHand() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.inventory.ItemStack> getDrops() { throw new UnsupportedOperationException("stub"); }
    public void setDrops(java.util.List<org.bukkit.inventory.ItemStack> p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
