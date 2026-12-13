package org.bukkit.event.inventory;

public class InventoryOpenEvent extends org.bukkit.event.inventory.InventoryEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private net.kyori.adventure.text.Component titleOverride = null;
    private boolean cancelled = false;
    public InventoryOpenEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public final org.bukkit.entity.HumanEntity getPlayer() { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component titleOverride() { throw new UnsupportedOperationException("stub"); }
    public void titleOverride(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
