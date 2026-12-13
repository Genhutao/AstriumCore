package org.bukkit.inventory;

public interface GrindstoneInventory extends org.bukkit.inventory.Inventory {
    default org.bukkit.inventory.ItemStack getUpperItem() { throw new UnsupportedOperationException("stub"); }
    default void setUpperItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.inventory.ItemStack getLowerItem() { throw new UnsupportedOperationException("stub"); }
    default void setLowerItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.inventory.ItemStack getResult() { throw new UnsupportedOperationException("stub"); }
    default void setResult(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
}
