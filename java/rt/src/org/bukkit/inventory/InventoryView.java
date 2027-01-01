package org.bukkit.inventory;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;

public interface InventoryView {
    int OUTSIDE = -999;

    Inventory getTopInventory();
    Inventory getBottomInventory();
    HumanEntity getPlayer();
    InventoryType getType();
    void setItem(int rawSlot, ItemStack item);
    ItemStack getItem(int rawSlot);
    void setCursor(ItemStack item);
    ItemStack getCursor();
    Inventory getInventory(int rawSlot);
    int convertSlot(int rawSlot);
    InventoryType.SlotType getSlotType(int rawSlot);
    void open();
    void close();
    int countSlots();
    boolean setProperty(Property property, int value);
    default Component title() {
        return LegacyComponentSerializer.legacySection().deserialize(getTitle());
    }
    String getTitle();
    String getOriginalTitle();
    void setTitle(String title);
    MenuType getMenuType();

    enum Property {
        BREW_TIME(0, InventoryType.BREWING),
        FUEL_TIME(1, InventoryType.BREWING),
        BURN_TIME(0, InventoryType.FURNACE),
        TICKS_FOR_CURRENT_FUEL(1, InventoryType.FURNACE),
        COOK_TIME(2, InventoryType.FURNACE),
        TICKS_FOR_CURRENT_SMELTING(3, InventoryType.FURNACE),
        ENCHANT_BUTTON1(0, InventoryType.ENCHANTING),
        ENCHANT_BUTTON2(1, InventoryType.ENCHANTING),
        ENCHANT_BUTTON3(2, InventoryType.ENCHANTING),
        ENCHANT_XP_SEED(3, InventoryType.ENCHANTING),
        ENCHANT_ID1(4, InventoryType.ENCHANTING),
        ENCHANT_ID2(5, InventoryType.ENCHANTING),
        ENCHANT_ID3(6, InventoryType.ENCHANTING),
        ENCHANT_LEVEL1(7, InventoryType.ENCHANTING),
        ENCHANT_LEVEL2(8, InventoryType.ENCHANTING),
        ENCHANT_LEVEL3(9, InventoryType.ENCHANTING),
        LEVELS(0, InventoryType.BEACON),
        PRIMARY_EFFECT(1, InventoryType.BEACON),
        SECONDARY_EFFECT(2, InventoryType.BEACON),
        REPAIR_COST(0, InventoryType.ANVIL),
        BOOK_PAGE(0, InventoryType.LECTERN);

        private final int id;
        private final InventoryType type;

        Property(int id, InventoryType type) {
            this.id = id;
            this.type = type;
        }

        public int getId() { return id; }
        public InventoryType getType() { return type; }
    }
}
