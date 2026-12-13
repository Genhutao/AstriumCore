package io.papermc.paper.event.player;

public class PlayerItemFrameChangeEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.ItemFrame itemFrame = null;
    private final io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction action = null;
    private org.bukkit.inventory.ItemStack itemStack = null;
    private boolean cancelled = false;
    public PlayerItemFrameChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.ItemFrame getItemFrame() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.ItemStack getItemStack() { throw new UnsupportedOperationException("stub"); }
    public void setItemStack(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction getAction() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum ItemFrameChangeAction {
        PLACE, REMOVE, ROTATE;
    }
}
