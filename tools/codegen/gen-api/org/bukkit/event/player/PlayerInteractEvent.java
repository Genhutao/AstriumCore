package org.bukkit.event.player;

public class PlayerInteractEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.block.Action action = null;
    private final org.bukkit.inventory.ItemStack item = null;
    private final org.bukkit.block.Block blockClicked = null;
    private final org.bukkit.block.BlockFace blockFace = null;
    private final org.bukkit.inventory.EquipmentSlot hand = null;
    private final org.bukkit.util.Vector clickedPosition = null;
    private org.bukkit.event.Event.Result useItemInHand = null;
    private org.bukkit.event.Event.Result useClickedBlock = null;
    public PlayerInteractEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.block.Action getAction() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItem() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Material getMaterial() { throw new UnsupportedOperationException("stub"); }
    public boolean hasBlock() { throw new UnsupportedOperationException("stub"); }
    public boolean hasItem() { throw new UnsupportedOperationException("stub"); }
    public boolean isBlockInHand() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getClickedBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.BlockFace getBlockFace() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getHand() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.Vector getClickedPosition() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getInteractionPoint() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.Event.Result useInteractedBlock() { throw new UnsupportedOperationException("stub"); }
    public void setUseInteractedBlock(org.bukkit.event.Event.Result p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.Event.Result useItemInHand() { throw new UnsupportedOperationException("stub"); }
    public void setUseItemInHand(org.bukkit.event.Event.Result p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
