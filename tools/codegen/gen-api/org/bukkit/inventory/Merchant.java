package org.bukkit.inventory;

public interface Merchant {
    java.util.List<org.bukkit.inventory.MerchantRecipe> getRecipes();
    void setRecipes(java.util.List<org.bukkit.inventory.MerchantRecipe> p0);
    org.bukkit.inventory.MerchantRecipe getRecipe(int p0) throws java.lang.IndexOutOfBoundsException;
    void setRecipe(int p0, org.bukkit.inventory.MerchantRecipe p1) throws java.lang.IndexOutOfBoundsException;
    int getRecipeCount();
    boolean isTrading();
    org.bukkit.entity.HumanEntity getTrader();
}
