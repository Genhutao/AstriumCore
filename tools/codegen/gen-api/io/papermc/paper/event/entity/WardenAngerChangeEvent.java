package io.papermc.paper.event.entity;

public class WardenAngerChangeEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.Entity target = null;
    private final int oldAnger = 0;
    private int newAnger = 0;
    private boolean cancelled = false;
    public WardenAngerChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getTarget() { throw new UnsupportedOperationException("stub"); }
    public int getOldAnger() { throw new UnsupportedOperationException("stub"); }
    public int getNewAnger() { throw new UnsupportedOperationException("stub"); }
    public void setNewAnger(int p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Warden getEntity() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
