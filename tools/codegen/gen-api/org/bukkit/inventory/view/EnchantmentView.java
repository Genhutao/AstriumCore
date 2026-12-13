package org.bukkit.inventory.view;

public interface EnchantmentView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.EnchantingInventory getTopInventory();
    int getEnchantmentSeed();
    void setEnchantmentSeed(int p0);
    org.bukkit.enchantments.EnchantmentOffer[] getOffers();
    void setOffers(org.bukkit.enchantments.EnchantmentOffer[] p0) throws java.lang.IllegalArgumentException;
}
