package org.bukkit.entity;

public interface Minecart extends org.bukkit.entity.Vehicle, io.papermc.paper.entity.Frictional {
    void setDamage(double p0);
    double getDamage();
    double getMaxSpeed();
    void setMaxSpeed(double p0);
    boolean isSlowWhenEmpty();
    void setSlowWhenEmpty(boolean p0);
    org.bukkit.util.Vector getFlyingVelocityMod();
    void setFlyingVelocityMod(org.bukkit.util.Vector p0);
    org.bukkit.util.Vector getDerailedVelocityMod();
    void setDerailedVelocityMod(org.bukkit.util.Vector p0);
    void setDisplayBlock(org.bukkit.material.MaterialData p0);
    org.bukkit.material.MaterialData getDisplayBlock();
    void setDisplayBlockData(org.bukkit.block.data.BlockData p0);
    org.bukkit.block.data.BlockData getDisplayBlockData();
    void setDisplayBlockOffset(int p0);
    int getDisplayBlockOffset();
    org.bukkit.Material getMinecartMaterial();
}
