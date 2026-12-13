package org.bukkit.inventory.view.builder;

public interface InventoryViewBuilder<V extends org.bukkit.inventory.InventoryView> {
    org.bukkit.inventory.view.builder.InventoryViewBuilder<V> copy();
    org.bukkit.inventory.view.builder.InventoryViewBuilder<V> title(net.kyori.adventure.text.Component p0);
    V build(org.bukkit.entity.HumanEntity p0);
}
