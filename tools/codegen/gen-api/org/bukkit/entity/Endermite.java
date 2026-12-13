package org.bukkit.entity;

public interface Endermite extends org.bukkit.entity.Monster {
    boolean isPlayerSpawned();
    void setPlayerSpawned(boolean p0);
    void setLifetimeTicks(int p0);
    int getLifetimeTicks();
}
