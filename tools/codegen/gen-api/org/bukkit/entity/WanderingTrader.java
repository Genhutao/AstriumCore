package org.bukkit.entity;

public interface WanderingTrader extends org.bukkit.entity.AbstractVillager {
    int getDespawnDelay();
    void setDespawnDelay(int p0);
    void setCanDrinkPotion(boolean p0);
    boolean canDrinkPotion();
    void setCanDrinkMilk(boolean p0);
    boolean canDrinkMilk();
    org.bukkit.Location getWanderingTowards();
    void setWanderingTowards(org.bukkit.Location p0);
}
