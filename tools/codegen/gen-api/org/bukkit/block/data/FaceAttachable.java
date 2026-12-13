package org.bukkit.block.data;

public interface FaceAttachable extends org.bukkit.block.data.BlockData {
    org.bukkit.block.data.FaceAttachable.AttachedFace getAttachedFace();
    void setAttachedFace(org.bukkit.block.data.FaceAttachable.AttachedFace p0);
    enum AttachedFace {
        FLOOR, WALL, CEILING;
    }
}
