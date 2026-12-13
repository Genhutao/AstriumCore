package org.bukkit.inventory;

public interface SmithingInventory extends org.bukkit.inventory.Inventory {
    org.bukkit.inventory.ItemStack getResult();
    void setResult(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.Recipe getRecipe();
    default org.bukkit.inventory.ItemStack getInputTemplate() { throw new UnsupportedOperationException("stub"); }
    default void setInputTemplate(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.inventory.ItemStack getInputEquipment() { throw new UnsupportedOperationException("stub"); }
    default void setInputEquipment(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.inventory.ItemStack getInputMineral() { throw new UnsupportedOperationException("stub"); }
    default void setInputMineral(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
}
