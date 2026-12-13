package com.destroystokyo.paper.event.player;

public class PlayerRecipeBookClickEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.NamespacedKey recipe = null;
    private boolean makeAll = false;
    private boolean cancelled = false;
    public PlayerRecipeBookClickEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.NamespacedKey getRecipe() { throw new UnsupportedOperationException("stub"); }
    public void setRecipe(org.bukkit.NamespacedKey p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isMakeAll() { throw new UnsupportedOperationException("stub"); }
    public void setMakeAll(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
