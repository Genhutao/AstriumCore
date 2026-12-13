package org.bukkit.inventory.view;

public interface LecternView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.LecternInventory getTopInventory();
    int getPage();
    void setPage(int p0);
}
