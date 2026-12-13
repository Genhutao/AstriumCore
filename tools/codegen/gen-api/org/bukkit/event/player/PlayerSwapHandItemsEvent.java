package org.bukkit.event.player;

public class PlayerSwapHandItemsEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.inventory.ItemStack mainHandItem = null;
    private org.bukkit.inventory.ItemStack offHandItem = null;
    private boolean cancelled = false;
    public PlayerSwapHandItemsEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getMainHandItem() { throw new UnsupportedOperationException("stub"); }
    public void setMainHandItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getOffHandItem() { throw new UnsupportedOperationException("stub"); }
    public void setOffHandItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
