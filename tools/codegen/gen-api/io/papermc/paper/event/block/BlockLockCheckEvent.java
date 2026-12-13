package io.papermc.paper.event.block;

public class BlockLockCheckEvent extends org.bukkit.event.block.BlockEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Player player = null;
    private net.kyori.adventure.text.Component lockedMessage = null;
    private net.kyori.adventure.sound.Sound lockedSound = null;
    private org.bukkit.inventory.ItemStack itemStack = null;
    private org.bukkit.event.Event.Result result = null;
    public BlockLockCheckEvent() throws java.lang.Throwable { super((org.bukkit.block.Block) null); throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.block.LockableTileState getBlockState() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getKeyItem() { throw new UnsupportedOperationException("stub"); }
    public void setKeyItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public void resetKeyItem() { throw new UnsupportedOperationException("stub"); }
    public boolean isUsingCustomKeyItemStack() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.Event.Result getResult() { throw new UnsupportedOperationException("stub"); }
    public void setResult(org.bukkit.event.Event.Result p0) { throw new UnsupportedOperationException("stub"); }
    public void denyWithMessageAndSound(net.kyori.adventure.text.Component p0, net.kyori.adventure.sound.Sound p1) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component getLockedMessage() { throw new UnsupportedOperationException("stub"); }
    public void setLockedMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.sound.Sound getLockedSound() { throw new UnsupportedOperationException("stub"); }
    public void setLockedSound(net.kyori.adventure.sound.Sound p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
