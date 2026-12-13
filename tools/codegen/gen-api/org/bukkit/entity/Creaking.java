package org.bukkit.entity;

public interface Creaking extends org.bukkit.entity.Monster {
    org.bukkit.Location getHome();
    void activate(org.bukkit.entity.Player p0);
    void deactivate();
    boolean isActive();
}
