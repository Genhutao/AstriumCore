package org.bukkit.event.world;

public class AsyncStructureSpawnEvent extends org.bukkit.event.world.WorldEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.generator.structure.Structure structure = null;
    private final org.bukkit.util.BoundingBox boundingBox = null;
    private final int chunkX = 0;
    private final int chunkZ = 0;
    private boolean cancelled = false;
    public AsyncStructureSpawnEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.generator.structure.Structure getStructure() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.BoundingBox getBoundingBox() { throw new UnsupportedOperationException("stub"); }
    public int getChunkX() { throw new UnsupportedOperationException("stub"); }
    public int getChunkZ() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
