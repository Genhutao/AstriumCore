package org.bukkit.inventory.view;

public interface BrewingStandView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.BrewerInventory getTopInventory();
    int getFuelLevel();
    int getBrewingTicks();
    void setFuelLevel(int p0) throws java.lang.IllegalArgumentException;
    void setBrewingTicks(int p0) throws java.lang.IllegalArgumentException;
    void setRecipeBrewTime(int p0);
    int getRecipeBrewTime();
}
