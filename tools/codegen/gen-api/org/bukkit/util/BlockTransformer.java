package org.bukkit.util;

public interface BlockTransformer {
    org.bukkit.block.BlockState transform(org.bukkit.generator.LimitedRegion p0, int p1, int p2, int p3, org.bukkit.block.BlockState p4, org.bukkit.util.BlockTransformer.TransformationState p5);
    public interface TransformationState {
        org.bukkit.block.BlockState getOriginal();
        org.bukkit.block.BlockState getWorld();
    }
}
