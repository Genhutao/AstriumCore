package org.bukkit.event.player;

public class PlayerFishEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Entity entity = null;
    private final org.bukkit.entity.FishHook hookEntity = null;
    private final org.bukkit.inventory.EquipmentSlot hand = null;
    private final org.bukkit.event.player.PlayerFishEvent.State state = null;
    private int exp = 0;
    private boolean cancelled = false;
    public PlayerFishEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getCaught() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.FishHook getHook() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.inventory.EquipmentSlot getHand() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.player.PlayerFishEvent.State getState() { throw new UnsupportedOperationException("stub"); }
    public int getExpToDrop() { throw new UnsupportedOperationException("stub"); }
    public void setExpToDrop(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum State {
        FISHING, CAUGHT_FISH, CAUGHT_ENTITY, IN_GROUND, FAILED_ATTEMPT, REEL_IN, BITE, LURED;
    }
}
