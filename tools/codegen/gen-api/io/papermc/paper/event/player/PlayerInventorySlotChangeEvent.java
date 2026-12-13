package io.papermc.paper.event.player;

public class PlayerInventorySlotChangeEvent extends org.bukkit.event.player.PlayerEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final int rawSlot = 0;
    private final int slot = 0;
    private final org.bukkit.inventory.ItemStack oldItemStack = null;
    private final org.bukkit.inventory.ItemStack newItemStack = null;
    private boolean triggerAdvancements = false;
    public PlayerInventorySlotChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public int getRawSlot() { throw new UnsupportedOperationException("stub"); }
    public int getSlot() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getOldItemStack() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getNewItemStack() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldTriggerAdvancements() { throw new UnsupportedOperationException("stub"); }
    public void setShouldTriggerAdvancements(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
