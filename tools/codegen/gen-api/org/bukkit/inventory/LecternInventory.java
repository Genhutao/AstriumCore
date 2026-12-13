package org.bukkit.inventory;

public interface LecternInventory extends org.bukkit.inventory.Inventory {
    org.bukkit.block.Lectern getHolder();
    default org.bukkit.inventory.ItemStack getBook() { throw new UnsupportedOperationException("stub"); }
    default void setBook(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
}
