package org.bukkit.entity;

public interface Warden extends org.bukkit.entity.Monster {
    int getAnger();
    int getAnger(org.bukkit.entity.Entity p0);
    int getHighestAnger();
    void increaseAnger(org.bukkit.entity.Entity p0, int p1);
    void setAnger(org.bukkit.entity.Entity p0, int p1);
    void clearAnger(org.bukkit.entity.Entity p0);
    org.bukkit.entity.LivingEntity getEntityAngryAt();
    void setDisturbanceLocation(org.bukkit.Location p0);
    org.bukkit.entity.Warden.AngerLevel getAngerLevel();
    enum AngerLevel {
        CALM, AGITATED, ANGRY;
    }
}
