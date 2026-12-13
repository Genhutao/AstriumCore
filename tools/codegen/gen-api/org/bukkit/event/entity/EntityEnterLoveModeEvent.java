package org.bukkit.event.entity;

public class EntityEnterLoveModeEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.HumanEntity humanEntity = null;
    private int ticksInLove = 0;
    private boolean cancelled = false;
    public EntityEnterLoveModeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Animals getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.HumanEntity getHumanEntity() { throw new UnsupportedOperationException("stub"); }
    public int getTicksInLove() { throw new UnsupportedOperationException("stub"); }
    public void setTicksInLove(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
