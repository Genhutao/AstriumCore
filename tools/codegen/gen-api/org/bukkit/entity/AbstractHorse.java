package org.bukkit.entity;

public interface AbstractHorse extends org.bukkit.entity.Vehicle, org.bukkit.inventory.InventoryHolder, org.bukkit.entity.Tameable {
    org.bukkit.entity.Horse.Variant getVariant();
    void setVariant(org.bukkit.entity.Horse.Variant p0);
    int getDomestication();
    void setDomestication(int p0);
    int getMaxDomestication();
    void setMaxDomestication(int p0);
    double getJumpStrength();
    void setJumpStrength(double p0);
    boolean isEatingHaystack();
    void setEatingHaystack(boolean p0);
    org.bukkit.inventory.AbstractHorseInventory getInventory();
    boolean isEatingGrass();
    void setEatingGrass(boolean p0);
    boolean isRearing();
    void setRearing(boolean p0);
    boolean isEating();
    void setEating(boolean p0);
}
