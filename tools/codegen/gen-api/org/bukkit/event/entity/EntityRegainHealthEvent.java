package org.bukkit.event.entity;

public class EntityRegainHealthEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private double amount = 0d;
    private final org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason regainReason = null;
    private final boolean isFastRegen = false;
    private boolean cancelled = false;
    public EntityRegainHealthEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public double getAmount() { throw new UnsupportedOperationException("stub"); }
    public void setAmount(double p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason getRegainReason() { throw new UnsupportedOperationException("stub"); }
    public boolean isFastRegen() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum RegainReason {
        REGEN, SATIATED, EATING, ENDER_CRYSTAL, MAGIC, MAGIC_REGEN, WITHER_SPAWN, WITHER, CUSTOM;
    }
}
