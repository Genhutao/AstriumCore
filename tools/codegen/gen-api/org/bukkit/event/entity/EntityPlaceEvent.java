package org.bukkit.event.entity;

public class EntityPlaceEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Player player = null;
    private final org.bukkit.block.Block block = null;
    private final org.bukkit.block.BlockFace blockFace = null;
    private final org.bukkit.inventory.EquipmentSlot hand = null;
    private boolean cancelled = false;
    public EntityPlaceEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.BlockFace getBlockFace() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getHand() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
