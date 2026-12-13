package org.bukkit.entity;

public interface Bee extends org.bukkit.entity.Animals {
    org.bukkit.Location getHive();
    void setHive(org.bukkit.Location p0);
    org.bukkit.Location getFlower();
    void setFlower(org.bukkit.Location p0);
    boolean hasNectar();
    void setHasNectar(boolean p0);
    boolean hasStung();
    void setHasStung(boolean p0);
    int getAnger();
    void setAnger(int p0);
    int getCannotEnterHiveTicks();
    void setCannotEnterHiveTicks(int p0);
    void setRollingOverride(net.kyori.adventure.util.TriState p0);
    net.kyori.adventure.util.TriState getRollingOverride();
    boolean isRolling();
    void setCropsGrownSincePollination(int p0);
    int getCropsGrownSincePollination();
    void setTicksSincePollination(int p0);
    int getTicksSincePollination();
    void setTimeSinceSting(int p0);
    int getTimeSinceSting();
}
