package org.bukkit.event.inventory;

import org.bukkit.event.inventory.InventoryType.SlotType;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.Recipe;

public class CraftItemEvent extends InventoryClickEvent {
    private final Recipe recipe;

    public CraftItemEvent(Recipe recipe, InventoryView view, SlotType type, int slot,
                          ClickType click, InventoryAction action) {
        this(recipe, view, type, slot, click, action, -1);
    }

    public CraftItemEvent(Recipe recipe, InventoryView view, SlotType type, int slot,
                          ClickType click, InventoryAction action, int key) {
        super(view, type, slot, click, action, key);
        this.recipe = recipe;
    }

    @Override public CraftingInventory getInventory() { return (CraftingInventory) super.getInventory(); }
    public Recipe getRecipe() { return recipe; }
}
