package io.papermc.paper.event.player;

public class PlayerSwapWithEquipmentSlotEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLERS = null;
    private final org.bukkit.inventory.ItemStack itemInHand = null;
    private final org.bukkit.inventory.EquipmentSlot slot = null;
    private final org.bukkit.inventory.ItemStack itemToSwap = null;
    private boolean cancelled = false;
    public PlayerSwapWithEquipmentSlotEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItemInHand() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getSlot() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItemToSwap() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
