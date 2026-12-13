package org.bukkit.inventory.view;

public interface LoomView extends org.bukkit.inventory.InventoryView {
    org.bukkit.inventory.LoomInventory getTopInventory();
    java.util.List<org.bukkit.block.banner.PatternType> getSelectablePatterns();
    int getSelectedPatternIndex();
}
