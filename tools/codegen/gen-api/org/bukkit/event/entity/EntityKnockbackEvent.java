package org.bukkit.event.entity;

public class EntityKnockbackEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.entity.EntityKnockbackEvent.KnockbackCause cause = null;
    private final double force = 0d;
    private final org.bukkit.util.Vector rawKnockback = null;
    private org.bukkit.util.Vector knockback = null;
    private boolean cancelled = false;
    public EntityKnockbackEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.EntityKnockbackEvent.KnockbackCause getCause() { throw new UnsupportedOperationException("stub"); }
    public double getForce() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.Vector getKnockback() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.util.Vector getFinalKnockback() { throw new UnsupportedOperationException("stub"); }
    public void setFinalKnockback(org.bukkit.util.Vector p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum KnockbackCause {
        DAMAGE, ENTITY_ATTACK, EXPLOSION, SHIELD_BLOCK, SWEEP_ATTACK, UNKNOWN;
    }
}
