package io.papermc.paper.event.entity;

public class EntityKnockbackEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final io.papermc.paper.event.entity.EntityKnockbackEvent.Cause cause = null;
    protected org.bukkit.util.Vector knockback = null;
    private boolean cancelled = false;
    public EntityKnockbackEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.entity.EntityKnockbackEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.Vector getKnockback() { throw new UnsupportedOperationException("stub"); }
    public void setKnockback(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        DAMAGE, ENTITY_ATTACK, EXPLOSION, SHIELD_BLOCK, SWEEP_ATTACK, PUSH, UNKNOWN;
    }
}
