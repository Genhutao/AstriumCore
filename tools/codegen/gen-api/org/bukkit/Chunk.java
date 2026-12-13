package org.bukkit;

public interface Chunk extends org.bukkit.persistence.PersistentDataHolder {
    int getX();
    int getZ();
    default long getChunkKey() { throw new UnsupportedOperationException("stub"); }
    static long getChunkKey(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    static long getChunkKey(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.World getWorld();
    org.bukkit.block.Block getBlock(int p0, int p1, int p2);
    default org.bukkit.ChunkSnapshot getChunkSnapshot() { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.ChunkSnapshot getChunkSnapshot(boolean p0, boolean p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.ChunkSnapshot getChunkSnapshot(boolean p0, boolean p1, boolean p2, boolean p3);
    boolean isEntitiesLoaded();
    org.bukkit.entity.Entity[] getEntities();
    default org.bukkit.block.BlockState[] getTileEntities() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.BlockState[] getTileEntities(boolean p0);
    java.util.Collection<org.bukkit.block.BlockState> getTileEntities(java.util.function.Predicate<? super org.bukkit.block.Block> p0, boolean p1);
    boolean isGenerated();
    boolean isLoaded();
    boolean load(boolean p0);
    boolean load();
    boolean unload(boolean p0);
    boolean unload();
    boolean isSlimeChunk();
    boolean isForceLoaded();
    void setForceLoaded(boolean p0);
    boolean addPluginChunkTicket(org.bukkit.plugin.Plugin p0);
    boolean removePluginChunkTicket(org.bukkit.plugin.Plugin p0);
    java.util.Collection<org.bukkit.plugin.Plugin> getPluginChunkTickets();
    long getInhabitedTime();
    void setInhabitedTime(long p0);
    boolean contains(org.bukkit.block.data.BlockData p0);
    boolean contains(org.bukkit.block.Biome p0);
    org.bukkit.Chunk.LoadLevel getLoadLevel();
    java.util.Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures();
    java.util.Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures(org.bukkit.generator.structure.Structure p0);
    java.util.Collection<org.bukkit.entity.Player> getPlayersSeeingChunk();
    enum LoadLevel {
        INACCESSIBLE, BORDER, TICKING, ENTITY_TICKING, UNLOADED;
    }
}
