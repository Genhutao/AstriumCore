package org.bukkit.entity;

public interface ShulkerBullet extends org.bukkit.entity.Projectile {
    org.bukkit.entity.Entity getTarget();
    void setTarget(org.bukkit.entity.Entity p0);
    org.bukkit.util.Vector getTargetDelta();
    void setTargetDelta(org.bukkit.util.Vector p0);
    org.bukkit.block.BlockFace getCurrentMovementDirection();
    void setCurrentMovementDirection(org.bukkit.block.BlockFace p0);
    int getFlightSteps();
    void setFlightSteps(int p0);
}
