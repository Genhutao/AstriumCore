package org.bukkit.block;

public interface Conduit extends org.bukkit.block.TileState {
    boolean isActive();
    boolean isHunting();
    java.util.Collection<org.bukkit.block.Block> getFrameBlocks();
    int getFrameBlockCount();
    int getRange();
    boolean setTarget(org.bukkit.entity.LivingEntity p0);
    org.bukkit.entity.LivingEntity getTarget();
    boolean hasTarget();
    org.bukkit.util.BoundingBox getHuntingArea();
}
