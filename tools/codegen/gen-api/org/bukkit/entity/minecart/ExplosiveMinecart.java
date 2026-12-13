package org.bukkit.entity.minecart;

public interface ExplosiveMinecart extends org.bukkit.entity.Minecart, org.bukkit.entity.Explosive {
    void setFuseTicks(int p0);
    int getFuseTicks();
    float getExplosionSpeedFactor();
    void setExplosionSpeedFactor(float p0);
    void ignite();
    boolean isIgnited();
    void explode();
    void explode(double p0);
}
