package org.bukkit.block.data.type;

public interface Switch extends org.bukkit.block.data.Directional, org.bukkit.block.data.FaceAttachable, org.bukkit.block.data.Powerable {
    org.bukkit.block.data.FaceAttachable.AttachedFace getAttachedFace();
    void setAttachedFace(org.bukkit.block.data.FaceAttachable.AttachedFace p0);
    default org.bukkit.block.data.type.Switch.Face getFace() { throw new UnsupportedOperationException("stub"); }
    default void setFace(org.bukkit.block.data.type.Switch.Face p0) { throw new UnsupportedOperationException("stub"); }
    enum Face {
        FLOOR, WALL, CEILING;
    }
}
