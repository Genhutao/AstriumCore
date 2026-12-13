package org.bukkit.block.data;

public interface BlockData extends java.lang.Cloneable {
    org.bukkit.Material getMaterial();
    java.lang.String getAsString();
    java.lang.String getAsString(boolean p0);
    org.bukkit.block.data.BlockData merge(org.bukkit.block.data.BlockData p0);
    boolean matches(org.bukkit.block.data.BlockData p0);
    org.bukkit.block.data.BlockData clone();
    org.bukkit.SoundGroup getSoundGroup();
    int getLightEmission();
    boolean isOccluding();
    boolean requiresCorrectToolForDrops();
    boolean isPreferredTool(org.bukkit.inventory.ItemStack p0);
    org.bukkit.block.PistonMoveReaction getPistonMoveReaction();
    boolean isSupported(org.bukkit.block.Block p0);
    boolean isSupported(org.bukkit.Location p0);
    boolean isFaceSturdy(org.bukkit.block.BlockFace p0, org.bukkit.block.BlockSupport p1);
    org.bukkit.util.VoxelShape getCollisionShape(org.bukkit.Location p0);
    org.bukkit.Color getMapColor();
    org.bukkit.Material getPlacementMaterial();
    void rotate(org.bukkit.block.structure.StructureRotation p0);
    void mirror(org.bukkit.block.structure.Mirror p0);
    void copyTo(org.bukkit.block.data.BlockData p0);
    org.bukkit.block.BlockState createBlockState();
    default float getDestroySpeed(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    float getDestroySpeed(org.bukkit.inventory.ItemStack p0, boolean p1);
    boolean isRandomlyTicked();
    boolean isReplaceable();
}
