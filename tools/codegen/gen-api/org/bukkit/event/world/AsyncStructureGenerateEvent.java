package org.bukkit.event.world;

public class AsyncStructureGenerateEvent extends org.bukkit.event.world.WorldEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.world.AsyncStructureGenerateEvent.Cause cause = null;
    private final org.bukkit.generator.structure.Structure structure = null;
    private final org.bukkit.util.BoundingBox boundingBox = null;
    private final int chunkX = 0;
    private final int chunkZ = 0;
    private final java.util.Map<org.bukkit.NamespacedKey, org.bukkit.util.BlockTransformer> blockTransformers = null;
    private final java.util.Map<org.bukkit.NamespacedKey, org.bukkit.util.EntityTransformer> entityTransformers = null;
    public AsyncStructureGenerateEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.world.AsyncStructureGenerateEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.generator.structure.Structure getStructure() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.BoundingBox getBoundingBox() { throw new UnsupportedOperationException("stub"); }
    public int getChunkX() { throw new UnsupportedOperationException("stub"); }
    public int getChunkZ() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.BlockTransformer getBlockTransformer(org.bukkit.NamespacedKey p0) { throw new UnsupportedOperationException("stub"); }
    public void setBlockTransformer(org.bukkit.NamespacedKey p0, org.bukkit.util.BlockTransformer p1) { throw new UnsupportedOperationException("stub"); }
    public void removeBlockTransformer(org.bukkit.NamespacedKey p0) { throw new UnsupportedOperationException("stub"); }
    public void clearBlockTransformers() { throw new UnsupportedOperationException("stub"); }
    public java.util.Map<org.bukkit.NamespacedKey, org.bukkit.util.BlockTransformer> getBlockTransformers() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.EntityTransformer getEntityTransformer(org.bukkit.NamespacedKey p0) { throw new UnsupportedOperationException("stub"); }
    public void setEntityTransformer(org.bukkit.NamespacedKey p0, org.bukkit.util.EntityTransformer p1) { throw new UnsupportedOperationException("stub"); }
    public void removeEntityTransformer(org.bukkit.NamespacedKey p0) { throw new UnsupportedOperationException("stub"); }
    public void clearEntityTransformers() { throw new UnsupportedOperationException("stub"); }
    public java.util.Map<org.bukkit.NamespacedKey, org.bukkit.util.EntityTransformer> getEntityTransformers() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        COMMAND, WORLD_GENERATION, CUSTOM;
    }
}
