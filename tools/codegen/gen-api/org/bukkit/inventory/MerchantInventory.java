package org.bukkit.inventory;

public interface MerchantInventory extends org.bukkit.inventory.Inventory {
    int getSelectedRecipeIndex();
    org.bukkit.inventory.MerchantRecipe getSelectedRecipe();
    org.bukkit.inventory.Merchant getMerchant();
}
