package com.destroystokyo.paper.block;

import org.bukkit.FluidCollisionMode;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

/** Legacy Paper return type retained for pre-RayTraceResult plugins. */
@Deprecated
public class TargetBlockInfo {
    private final Block block;
    private final BlockFace face;

    public TargetBlockInfo(Block block, BlockFace face) {
        this.block = block;
        this.face = face;
    }

    public Block getBlock() { return block; }
    public BlockFace getBlockFace() { return face; }
    public Block getRelativeBlock() { return block.getRelative(face); }

    public enum FluidMode {
        NEVER, SOURCE_ONLY, ALWAYS;
        public final FluidCollisionMode bukkit = FluidCollisionMode.valueOf(name());
    }
}
