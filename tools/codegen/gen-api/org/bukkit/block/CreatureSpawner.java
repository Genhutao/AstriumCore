package org.bukkit.block;

public interface CreatureSpawner extends org.bukkit.block.TileState, org.bukkit.spawner.Spawner {
    void setCreatureTypeByName(java.lang.String p0);
    java.lang.String getCreatureTypeName();
}
