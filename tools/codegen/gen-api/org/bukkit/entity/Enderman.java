package org.bukkit.entity;

public interface Enderman extends org.bukkit.entity.Monster {
    boolean teleportRandomly();
    org.bukkit.material.MaterialData getCarriedMaterial();
    void setCarriedMaterial(org.bukkit.material.MaterialData p0);
    org.bukkit.block.data.BlockData getCarriedBlock();
    void setCarriedBlock(org.bukkit.block.data.BlockData p0);
    boolean teleport();
    boolean teleportTowards(org.bukkit.entity.Entity p0);
    boolean isScreaming();
    void setScreaming(boolean p0);
    boolean hasBeenStaredAt();
    void setHasBeenStaredAt(boolean p0);
}
