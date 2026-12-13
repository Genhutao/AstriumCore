package org.bukkit.inventory;

public interface StonecutterInventory extends org.bukkit.inventory.Inventory {
    default org.bukkit.inventory.ItemStack getInputItem() { throw new UnsupportedOperationException("stub"); }
    default void setInputItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.inventory.ItemStack getResult() { throw new UnsupportedOperationException("stub"); }
    default void setResult(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
}
