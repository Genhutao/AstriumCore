package io.papermc.paper.event.player;

public class PlayerStonecutterRecipeSelectEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.StonecutterInventory stonecutterInventory = null;
    private org.bukkit.inventory.StonecuttingRecipe stonecuttingRecipe = null;
    private boolean cancelled = false;
    public PlayerStonecutterRecipeSelectEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.StonecutterInventory getStonecutterInventory() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.StonecuttingRecipe getStonecuttingRecipe() { throw new UnsupportedOperationException("stub"); }
    public void setStonecuttingRecipe(org.bukkit.inventory.StonecuttingRecipe p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
