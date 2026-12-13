package org.bukkit.inventory.view;

public interface StonecutterView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.StonecutterInventory getTopInventory();
    int getSelectedRecipeIndex();
    java.util.List<org.bukkit.inventory.StonecuttingRecipe> getRecipes();
    int getRecipeAmount();
}
