package org.bukkit.event.entity;

public class PiglinBarterEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.util.List<org.bukkit.inventory.ItemStack> outcome = null;
    private final org.bukkit.inventory.ItemStack input = null;
    private boolean cancelled = false;
    public PiglinBarterEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Piglin getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getInput() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.inventory.ItemStack> getOutcome() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
