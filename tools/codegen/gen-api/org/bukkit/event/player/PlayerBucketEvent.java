package org.bukkit.event.player;

public abstract class PlayerBucketEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private final org.bukkit.block.Block block = null;
    private final org.bukkit.block.Block blockClicked = null;
    private final org.bukkit.block.BlockFace blockFace = null;
    private final org.bukkit.Material bucket = null;
    private final org.bukkit.inventory.EquipmentSlot hand = null;
    private org.bukkit.inventory.ItemStack itemStack = null;
    private boolean cancelled = false;
    public PlayerBucketEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public final org.bukkit.block.Block getBlock() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getBlockClicked() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.BlockFace getBlockFace() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Material getBucket() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getHand() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItemStack() { throw new UnsupportedOperationException("stub"); }
    public void setItemStack(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
}
