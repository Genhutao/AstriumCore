package org.bukkit.block;

public interface TileState extends org.bukkit.block.BlockState, org.bukkit.persistence.PersistentDataHolder {
    org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer();
    boolean isSnapshot();
}
