package org.bukkit.event.world;

public class StructureGrowEvent extends org.bukkit.event.world.WorldEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.Location location = null;
    private final org.bukkit.TreeType species = null;
    private final boolean bonemeal = false;
    private final org.bukkit.entity.Player player = null;
    private final java.util.List<org.bukkit.block.BlockState> blocks = null;
    private boolean cancelled = false;
    public StructureGrowEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getLocation() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.TreeType getSpecies() { throw new UnsupportedOperationException("stub"); }
    public boolean isFromBonemeal() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.block.BlockState> getBlocks() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
