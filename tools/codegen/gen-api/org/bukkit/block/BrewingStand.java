package org.bukkit.block;

public interface BrewingStand extends org.bukkit.block.Container {
    int getBrewingTime();
    void setBrewingTime(int p0);
    void setRecipeBrewTime(int p0);
    int getRecipeBrewTime();
    int getFuelLevel();
    void setFuelLevel(int p0);
    org.bukkit.inventory.BrewerInventory getInventory();
    org.bukkit.inventory.BrewerInventory getSnapshotInventory();
}
