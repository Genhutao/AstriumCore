package org.bukkit.event.entity;

public class CreeperPowerEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.entity.CreeperPowerEvent.PowerCause cause = null;
    private org.bukkit.entity.LightningStrike bolt = null;
    private boolean cancelled = false;
    public CreeperPowerEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Creeper getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LightningStrike getLightning() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.CreeperPowerEvent.PowerCause getCause() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum PowerCause {
        LIGHTNING, SET_ON, SET_OFF;
    }
}
