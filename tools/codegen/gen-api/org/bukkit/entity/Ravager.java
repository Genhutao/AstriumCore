package org.bukkit.entity;

public interface Ravager extends org.bukkit.entity.Raider {
    int getAttackTicks();
    void setAttackTicks(int p0);
    int getStunnedTicks();
    void setStunnedTicks(int p0);
    int getRoarTicks();
    void setRoarTicks(int p0);
}
