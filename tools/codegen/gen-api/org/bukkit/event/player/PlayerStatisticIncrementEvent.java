package org.bukkit.event.player;

public class PlayerStatisticIncrementEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    protected final org.bukkit.Statistic statistic = null;
    private final int initialValue = 0;
    private final int newValue = 0;
    private final org.bukkit.entity.EntityType entityType = null;
    private final org.bukkit.Material material = null;
    private boolean cancelled = false;
    public PlayerStatisticIncrementEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Statistic getStatistic() { throw new UnsupportedOperationException("stub"); }
    public int getPreviousValue() { throw new UnsupportedOperationException("stub"); }
    public int getNewValue() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.EntityType getEntityType() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Material getMaterial() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
