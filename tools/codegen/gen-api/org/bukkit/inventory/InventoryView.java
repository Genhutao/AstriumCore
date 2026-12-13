package org.bukkit.inventory;

public interface InventoryView {
    int OUTSIDE = 0;
    org.bukkit.inventory.Inventory getTopInventory();
    org.bukkit.inventory.Inventory getBottomInventory();
    org.bukkit.entity.HumanEntity getPlayer();
    org.bukkit.event.inventory.InventoryType getType();
    void setItem(int p0, org.bukkit.inventory.ItemStack p1);
    org.bukkit.inventory.ItemStack getItem(int p0);
    void setCursor(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getCursor();
    org.bukkit.inventory.Inventory getInventory(int p0);
    int convertSlot(int p0);
    org.bukkit.event.inventory.InventoryType.SlotType getSlotType(int p0);
    void open();
    void close();
    int countSlots();
    boolean setProperty(org.bukkit.inventory.InventoryView.Property p0, int p1);
    default net.kyori.adventure.text.Component title() { throw new UnsupportedOperationException("stub"); }
    java.lang.String getTitle();
    java.lang.String getOriginalTitle();
    void setTitle(java.lang.String p0);
    org.bukkit.inventory.MenuType getMenuType();
    enum Property {
        BREW_TIME, FUEL_TIME, BURN_TIME, TICKS_FOR_CURRENT_FUEL, COOK_TIME, TICKS_FOR_CURRENT_SMELTING, ENCHANT_BUTTON1, ENCHANT_BUTTON2, ENCHANT_BUTTON3, ENCHANT_XP_SEED, ENCHANT_ID1, ENCHANT_ID2, ENCHANT_ID3, ENCHANT_LEVEL1, ENCHANT_LEVEL2, ENCHANT_LEVEL3, LEVELS, PRIMARY_EFFECT, SECONDARY_EFFECT, REPAIR_COST, BOOK_PAGE;
    }
}
