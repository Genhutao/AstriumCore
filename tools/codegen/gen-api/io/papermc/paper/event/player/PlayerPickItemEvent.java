package io.papermc.paper.event.player;

public abstract class PlayerPickItemEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final boolean includeData = false;
    private int targetSlot = 0;
    private int sourceSlot = 0;
    private boolean cancelled = false;
    public PlayerPickItemEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public boolean isIncludeData() { throw new UnsupportedOperationException("stub"); }
    public int getTargetSlot() { throw new UnsupportedOperationException("stub"); }
    public void setTargetSlot(int p0) { throw new UnsupportedOperationException("stub"); }
    public int getSourceSlot() { throw new UnsupportedOperationException("stub"); }
    public void setSourceSlot(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
