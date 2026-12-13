package org.bukkit.event.entity;

public class PlayerLeashEntityEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Entity leashHolder = null;
    private final org.bukkit.entity.Entity entity = null;
    private final org.bukkit.entity.Player player = null;
    private final org.bukkit.inventory.EquipmentSlot hand = null;
    private boolean cancelled = false;
    public PlayerLeashEntityEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getLeashHolder() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException("stub"); }
    public final org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getHand() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
