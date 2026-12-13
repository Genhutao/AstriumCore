package org.bukkit.entity;

public interface EnderCrystal extends org.bukkit.entity.Entity {
    boolean isShowingBottom();
    void setShowingBottom(boolean p0);
    org.bukkit.Location getBeamTarget();
    void setBeamTarget(org.bukkit.Location p0);
}
