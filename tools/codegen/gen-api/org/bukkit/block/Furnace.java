package org.bukkit.block;

public interface Furnace extends org.bukkit.block.Container {
    short getBurnTime();
    void setBurnTime(short p0);
    short getCookTime();
    void setCookTime(short p0);
    int getCookTimeTotal();
    void setCookTimeTotal(int p0);
    java.util.Map<org.bukkit.inventory.CookingRecipe<?>, java.lang.Integer> getRecipesUsed();
    double getCookSpeedMultiplier();
    void setCookSpeedMultiplier(double p0);
    int getRecipeUsedCount(org.bukkit.NamespacedKey p0);
    boolean hasRecipeUsedCount(org.bukkit.NamespacedKey p0);
    void setRecipeUsedCount(org.bukkit.inventory.CookingRecipe<?> p0, int p1);
    void setRecipesUsed(java.util.Map<org.bukkit.inventory.CookingRecipe<?>, java.lang.Integer> p0);
    org.bukkit.inventory.FurnaceInventory getInventory();
    org.bukkit.inventory.FurnaceInventory getSnapshotInventory();
}
