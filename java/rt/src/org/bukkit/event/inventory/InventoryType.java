package org.bukkit.event.inventory;

import net.kyori.adventure.text.Component;
import org.bukkit.inventory.MenuType;

/** Defaults for the 1.21.11 API. A particular open view may have a different size or title. */
public enum InventoryType {
    CHEST(27, "Chest", MenuType.GENERIC_9X3),
    DISPENSER(9, "Dispenser", MenuType.GENERIC_3X3),
    DROPPER(9, "Dropper", MenuType.GENERIC_3X3),
    FURNACE(3, "Furnace", MenuType.FURNACE),
    WORKBENCH(10, "Crafting", MenuType.CRAFTING),
    CRAFTING(5, "Crafting", null, false),
    ENCHANTING(2, "Enchanting", MenuType.ENCHANTMENT),
    BREWING(5, "Brewing", MenuType.BREWING_STAND),
    PLAYER(43, "Player", MenuType.GENERIC_9X4),
    CREATIVE(9, "Creative", null, false),
    MERCHANT(3, "Villager", MenuType.MERCHANT, false),
    ENDER_CHEST(27, "Ender Chest", MenuType.GENERIC_9X3),
    ANVIL(3, "Repairing", MenuType.ANVIL),
    SMITHING(4, "Upgrade Gear", MenuType.SMITHING),
    BEACON(1, "container.beacon", MenuType.BEACON),
    HOPPER(5, "Item Hopper", MenuType.HOPPER),
    SHULKER_BOX(27, "Shulker Box", MenuType.SHULKER_BOX),
    BARREL(27, "Barrel", MenuType.GENERIC_9X3),
    BLAST_FURNACE(3, "Blast Furnace", MenuType.BLAST_FURNACE),
    LECTERN(1, "Lectern", MenuType.LECTERN),
    SMOKER(3, "Smoker", MenuType.SMOKER),
    LOOM(4, "Loom", MenuType.LOOM),
    CARTOGRAPHY(3, "Cartography Table", MenuType.CARTOGRAPHY_TABLE),
    GRINDSTONE(3, "Repair & Disenchant", MenuType.GRINDSTONE),
    STONECUTTER(2, "Stonecutter", MenuType.STONECUTTER),
    COMPOSTER(1, "Composter", null, false),
    CHISELED_BOOKSHELF(6, "Chiseled Bookshelf", null, false),
    SHELF(3, "Shelf", null, false),
    JUKEBOX(1, "Jukebox", null, false),
    DECORATED_POT(1, "Decorated Pot", null, false),
    CRAFTER(9, "Crafter", MenuType.CRAFTER_3X3),
    SMITHING_NEW(4, "Upgrade Gear", MenuType.SMITHING);

    public enum SlotType { RESULT, CRAFTING, ARMOR, CONTAINER, QUICKBAR, OUTSIDE, FUEL }

    private final int size;
    private final String title;
    private final Component defaultTitle;
    private final MenuType menu;
    private final boolean creatable;

    InventoryType(int size, String title, MenuType menu) { this(size, title, menu, true); }

    InventoryType(int size, String title, MenuType menu, boolean creatable) {
        this.size = size;
        this.title = title;
        this.defaultTitle = Component.text(title);
        this.menu = menu;
        this.creatable = creatable;
    }

    public int getDefaultSize() { return size; }
    public String getDefaultTitle() { return title; }
    public Component defaultTitle() { return defaultTitle; }
    public MenuType getMenuType() { return menu; }
    public boolean isCreatable() { return creatable; }
}
