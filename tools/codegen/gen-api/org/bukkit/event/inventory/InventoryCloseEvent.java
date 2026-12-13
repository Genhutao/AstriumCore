package org.bukkit.event.inventory;

public class InventoryCloseEvent extends org.bukkit.event.inventory.InventoryEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.inventory.InventoryCloseEvent.Reason reason = null;
    public InventoryCloseEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public final org.bukkit.entity.HumanEntity getPlayer() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.inventory.InventoryCloseEvent.Reason getReason() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Reason {
        UNKNOWN, TELEPORT, CANT_USE, UNLOADED, OPEN_NEW, PLAYER, DISCONNECT, DEATH, PLUGIN;
    }
}
