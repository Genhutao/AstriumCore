package org.bukkit.entity;

public interface Bat extends org.bukkit.entity.Ambient {
    boolean isAwake();
    void setAwake(boolean p0);
    org.bukkit.Location getTargetLocation();
    void setTargetLocation(org.bukkit.Location p0);
}
