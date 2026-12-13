package org.bukkit.entity;

public interface Projectile extends org.bukkit.entity.Entity {
    org.bukkit.projectiles.ProjectileSource getShooter();
    void setShooter(org.bukkit.projectiles.ProjectileSource p0);
    boolean doesBounce();
    void setBounce(boolean p0);
    boolean hasLeftShooter();
    void setHasLeftShooter(boolean p0);
    boolean hasBeenShot();
    void setHasBeenShot(boolean p0);
    boolean canHitEntity(org.bukkit.entity.Entity p0);
    void hitEntity(org.bukkit.entity.Entity p0);
    void hitEntity(org.bukkit.entity.Entity p0, org.bukkit.util.Vector p1);
    java.util.UUID getOwnerUniqueId();
}
