package com.destroystokyo.paper.event.player;

public class PlayerArmorChangeEvent extends org.bukkit.event.player.PlayerEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final com.destroystokyo.paper.event.player.PlayerArmorChangeEvent.SlotType slotType = null;
    private final org.bukkit.inventory.ItemStack oldItem = null;
    private final org.bukkit.inventory.ItemStack newItem = null;
    public PlayerArmorChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public com.destroystokyo.paper.event.player.PlayerArmorChangeEvent.SlotType getSlotType() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getSlot() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getOldItem() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getNewItem() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum SlotType {
        HEAD, CHEST, LEGS, FEET;
        private final java.util.Set<org.bukkit.Material> types = null;
        public java.util.Set<org.bukkit.Material> getTypes() { throw new UnsupportedOperationException("stub"); }
        public static com.destroystokyo.paper.event.player.PlayerArmorChangeEvent.SlotType getByMaterial(org.bukkit.Material p0) { throw new UnsupportedOperationException("stub"); }
        public static boolean isEquipable(org.bukkit.Material p0) { throw new UnsupportedOperationException("stub"); }
    }
}
