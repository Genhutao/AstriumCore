package org.bukkit.block;

public interface EntityBlockStorage<T extends org.bukkit.entity.Entity> extends org.bukkit.block.TileState {
    boolean isFull();
    int getEntityCount();
    int getMaxEntities();
    void setMaxEntities(int p0);
    java.util.List<T> releaseEntities();
    void addEntity(T p0);
    void clearEntities();
}
