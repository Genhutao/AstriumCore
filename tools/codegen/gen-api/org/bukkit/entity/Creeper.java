package org.bukkit.entity;

public interface Creeper extends org.bukkit.entity.Monster {
    boolean isPowered();
    void setPowered(boolean p0);
    void setMaxFuseTicks(int p0);
    int getMaxFuseTicks();
    void setFuseTicks(int p0);
    int getFuseTicks();
    void setExplosionRadius(int p0);
    int getExplosionRadius();
    void explode();
    void ignite(org.bukkit.entity.Entity p0);
    void ignite();
    org.bukkit.entity.Entity getIgniter();
    void setIgnited(boolean p0);
    boolean isIgnited();
}
