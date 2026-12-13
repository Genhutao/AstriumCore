package org.bukkit.entity;

public interface Fireball extends org.bukkit.entity.Projectile, org.bukkit.entity.Explosive {
    void setDirection(org.bukkit.util.Vector p0);
    org.bukkit.util.Vector getDirection();
    void setAcceleration(org.bukkit.util.Vector p0);
    org.bukkit.util.Vector getAcceleration();
    void setPower(org.bukkit.util.Vector p0);
    org.bukkit.util.Vector getPower();
}
