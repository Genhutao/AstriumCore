package org.bukkit.event.player;

public class PlayerExpCooldownChangeEvent extends org.bukkit.event.player.PlayerEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.player.PlayerExpCooldownChangeEvent.ChangeReason reason = null;
    private int newCooldown = 0;
    public PlayerExpCooldownChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerExpCooldownChangeEvent.ChangeReason getReason() { throw new UnsupportedOperationException("stub"); }
    public int getNewCooldown() { throw new UnsupportedOperationException("stub"); }
    public void setNewCooldown(int p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum ChangeReason {
        PICKUP_ORB, PLUGIN;
    }
}
