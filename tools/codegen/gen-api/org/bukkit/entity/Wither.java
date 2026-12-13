package org.bukkit.entity;

public interface Wither extends org.bukkit.entity.Monster, org.bukkit.entity.Boss, com.destroystokyo.paper.entity.RangedEntity {
    void setTarget(org.bukkit.entity.LivingEntity p0);
    void setTarget(org.bukkit.entity.Wither.Head p0, org.bukkit.entity.LivingEntity p1);
    org.bukkit.entity.LivingEntity getTarget(org.bukkit.entity.Wither.Head p0);
    int getInvulnerabilityTicks();
    void setInvulnerabilityTicks(int p0);
    boolean isCharged();
    int getInvulnerableTicks();
    void setInvulnerableTicks(int p0);
    boolean canTravelThroughPortals();
    void setCanTravelThroughPortals(boolean p0);
    void enterInvulnerabilityPhase();
    enum Head {
        CENTER, LEFT, RIGHT;
    }
}
