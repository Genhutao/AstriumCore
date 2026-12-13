package org.bukkit.entity;

public interface Animals extends org.bukkit.entity.Breedable {
    java.util.UUID getBreedCause();
    void setBreedCause(java.util.UUID p0);
    boolean isLoveMode();
    int getLoveModeTicks();
    void setLoveModeTicks(int p0);
    boolean isBreedItem(org.bukkit.inventory.ItemStack p0);
    boolean isBreedItem(org.bukkit.Material p0);
}
