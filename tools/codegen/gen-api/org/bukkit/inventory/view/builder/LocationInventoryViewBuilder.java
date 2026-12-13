package org.bukkit.inventory.view.builder;

public interface LocationInventoryViewBuilder<V extends org.bukkit.inventory.InventoryView> extends org.bukkit.inventory.view.builder.InventoryViewBuilder<V> {
    org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<V> copy();
    org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<V> title(net.kyori.adventure.text.Component p0);
    org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<V> checkReachable(boolean p0);
    org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<V> location(org.bukkit.Location p0);
}
