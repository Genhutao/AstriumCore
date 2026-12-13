package org.bukkit.event.block;

public class CrafterCraftEvent extends org.bukkit.event.block.BlockEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.CraftingRecipe recipe = null;
    private org.bukkit.inventory.ItemStack result = null;
    private boolean cancelled = false;
    public CrafterCraftEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getResult() { throw new UnsupportedOperationException("stub"); }
    public void setResult(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.CraftingRecipe getRecipe() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
