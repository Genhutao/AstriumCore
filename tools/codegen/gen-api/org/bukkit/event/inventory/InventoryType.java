package org.bukkit.event.inventory;

public enum InventoryType {
    CHEST, DISPENSER, DROPPER, FURNACE, WORKBENCH, CRAFTING, ENCHANTING, BREWING, PLAYER, CREATIVE, MERCHANT, ENDER_CHEST, ANVIL, SMITHING, BEACON, HOPPER, SHULKER_BOX, BARREL, BLAST_FURNACE, LECTERN, SMOKER, LOOM, CARTOGRAPHY, GRINDSTONE, STONECUTTER, COMPOSTER, CHISELED_BOOKSHELF, SHELF, JUKEBOX, DECORATED_POT, CRAFTER, SMITHING_NEW;
    private final int size = 0;
    private final java.lang.String title = null;
    private final org.bukkit.inventory.MenuType menuType = null;
    private final boolean isCreatable = false;
    private final net.kyori.adventure.text.Component defaultTitleComponent = null;
    public net.kyori.adventure.text.Component defaultTitle() { throw new UnsupportedOperationException("stub"); }
    public int getDefaultSize() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getDefaultTitle() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.MenuType getMenuType() { throw new UnsupportedOperationException("stub"); }
    public boolean isCreatable() { throw new UnsupportedOperationException("stub"); }
    public static enum SlotType {
        RESULT, CRAFTING, ARMOR, CONTAINER, QUICKBAR, OUTSIDE, FUEL;
    }
}
