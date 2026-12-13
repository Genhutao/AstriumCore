package org.bukkit.entity;

public interface FallingBlock extends org.bukkit.entity.Entity {
    org.bukkit.Material getMaterial();
    org.bukkit.block.data.BlockData getBlockData();
    void setBlockData(org.bukkit.block.data.BlockData p0);
    org.bukkit.block.BlockState getBlockState();
    void setBlockState(org.bukkit.block.BlockState p0);
    boolean getDropItem();
    void setDropItem(boolean p0);
    boolean getCancelDrop();
    void setCancelDrop(boolean p0);
    boolean canHurtEntities();
    void setHurtEntities(boolean p0);
    float getDamagePerBlock();
    void setDamagePerBlock(float p0);
    int getMaxDamage();
    void setMaxDamage(int p0);
    default org.bukkit.Location getSourceLoc() { throw new UnsupportedOperationException("stub"); }
    boolean doesAutoExpire();
    void shouldAutoExpire(boolean p0);
}
