package org.bukkit.event.player;

public class PlayerRecipeDiscoverEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.NamespacedKey recipe = null;
    private boolean cancelled = false;
    private boolean showNotification = false;
    public PlayerRecipeDiscoverEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.NamespacedKey getRecipe() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldShowNotification() { throw new UnsupportedOperationException("stub"); }
    public void shouldShowNotification(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
