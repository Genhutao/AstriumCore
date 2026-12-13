package org.bukkit.event.player;

public class PlayerRecipeBookSettingsChangeEvent extends org.bukkit.event.player.PlayerEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.player.PlayerRecipeBookSettingsChangeEvent.RecipeBookType recipeBookType = null;
    private final boolean open = false;
    private final boolean filtering = false;
    public PlayerRecipeBookSettingsChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerRecipeBookSettingsChangeEvent.RecipeBookType getRecipeBookType() { throw new UnsupportedOperationException("stub"); }
    public boolean isOpen() { throw new UnsupportedOperationException("stub"); }
    public boolean isFiltering() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum RecipeBookType {
        CRAFTING, FURNACE, BLAST_FURNACE, SMOKER;
    }
}
