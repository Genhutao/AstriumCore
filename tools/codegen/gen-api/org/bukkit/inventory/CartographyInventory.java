package org.bukkit.inventory;

public interface CartographyInventory extends org.bukkit.inventory.Inventory {
    default org.bukkit.inventory.ItemStack getResult() { throw new UnsupportedOperationException("stub"); }
    default void setResult(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
}
