package org.bukkit.block.data.type;

public interface CopperGolemStatue extends org.bukkit.block.data.BlockData, org.bukkit.block.data.Directional, org.bukkit.block.data.Waterlogged {
    org.bukkit.block.data.type.CopperGolemStatue.Pose getCopperGolemPose();
    void setCopperGolemPose(org.bukkit.block.data.type.CopperGolemStatue.Pose p0);
    enum Pose {
        STANDING, SITTING, RUNNING, STAR;
    }
}
