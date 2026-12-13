package org.bukkit.inventory.view.builder;

public interface MerchantInventoryViewBuilder<V extends org.bukkit.inventory.InventoryView> extends org.bukkit.inventory.view.builder.InventoryViewBuilder<V> {
    org.bukkit.inventory.view.builder.MerchantInventoryViewBuilder<V> copy();
    org.bukkit.inventory.view.builder.MerchantInventoryViewBuilder<V> title(net.kyori.adventure.text.Component p0);
    org.bukkit.inventory.view.builder.MerchantInventoryViewBuilder<V> merchant(org.bukkit.inventory.Merchant p0);
    org.bukkit.inventory.view.builder.MerchantInventoryViewBuilder<V> checkReachable(boolean p0);
}
