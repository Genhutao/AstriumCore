package org.bukkit.inventory.view;

public interface MerchantView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.MerchantInventory getTopInventory();
    org.bukkit.inventory.Merchant getMerchant();
}
