package org.bukkit.entity;

public interface LightningStrike extends org.bukkit.entity.Entity {
    boolean isEffect();
    int getFlashes();
    void setFlashes(int p0);
    int getLifeTicks();
    void setLifeTicks(int p0);
    org.bukkit.entity.Player getCausingPlayer();
    void setCausingPlayer(org.bukkit.entity.Player p0);
    org.bukkit.entity.LightningStrike.Spigot spigot();
    int getFlashCount();
    void setFlashCount(int p0);
    org.bukkit.entity.Entity getCausingEntity();
    public class Spigot extends org.bukkit.entity.Entity.Spigot { }
}
