package com.mcchajian.rt.inventory;

import org.bukkit.inventory.BrewerInventory;
import org.bukkit.inventory.FurnaceInventory;
import org.bukkit.inventory.ItemStack;

/** Both live views and block snapshots use Bukkit's storage order. */
interface CookingSlots extends FurnaceInventory {
    @Override default ItemStack getSmelting() { return getItem(0); }
    @Override default ItemStack getFuel() { return getItem(1); }
    @Override default ItemStack getResult() { return getItem(2); }
    @Override default void setSmelting(ItemStack stack) { setItem(0, stack); }
    @Override default void setFuel(ItemStack stack) { setItem(1, stack); }
    @Override default void setResult(ItemStack stack) { setItem(2, stack); }
    @Override default boolean isFuel(ItemStack stack) {
        return !StorageInventory.empty(stack) && !stack.isModItem() && stack.getType().isFuel();
    }
    @Override default boolean canSmelt(ItemStack stack) {
        if (StorageInventory.empty(stack) || stack.isModItem()) return false;
        int kind = switch (getType()) {
            case BLAST_FURNACE -> 1;
            case SMOKER -> 2;
            default -> 0;
        };
        return com.mcchajian.rt.NativeBridge.canCook(ItemRegistryIds.idOf(stack.getType()), kind);
    }
}

interface BrewingSlots extends BrewerInventory {
    @Override default ItemStack getIngredient() { return getItem(3); }
    @Override default void setIngredient(ItemStack item) { setItem(3, item); }
    @Override default ItemStack getFuel() { return getItem(4); }
    @Override default void setFuel(ItemStack item) { setItem(4, item); }
}
