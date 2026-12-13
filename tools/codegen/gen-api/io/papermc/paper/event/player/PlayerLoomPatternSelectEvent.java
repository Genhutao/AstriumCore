package io.papermc.paper.event.player;

public class PlayerLoomPatternSelectEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.inventory.LoomInventory loomInventory = null;
    private org.bukkit.block.banner.PatternType patternType = null;
    private boolean cancelled = false;
    public PlayerLoomPatternSelectEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.LoomInventory getLoomInventory() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.banner.PatternType getPatternType() { throw new UnsupportedOperationException("stub"); }
    public void setPatternType(org.bukkit.block.banner.PatternType p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
