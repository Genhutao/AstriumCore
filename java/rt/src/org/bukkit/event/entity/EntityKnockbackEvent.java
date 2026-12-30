package org.bukkit.event.entity;

import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.util.Vector;

/** The original impulse and the resulting velocity have different units of reference. */
public class EntityKnockbackEvent extends EntityEvent implements Cancellable {
    public enum KnockbackCause { DAMAGE, ENTITY_ATTACK, EXPLOSION, SHIELD_BLOCK, SWEEP_ATTACK, UNKNOWN }

    private static final HandlerList HANDLERS = new HandlerList();
    private final KnockbackCause cause;
    private final double force;
    private final Vector impulse;
    private Vector velocity;
    private boolean cancelled;

    public EntityKnockbackEvent(LivingEntity entity, KnockbackCause cause, double force,
                                Vector impulse, Vector velocity) {
        super(entity);
        this.cause = cause;
        this.force = force;
        this.impulse = impulse;
        this.velocity = velocity;
    }

    @Override public LivingEntity getEntity() { return (LivingEntity) entity; }
    public KnockbackCause getCause() { return cause; }
    public double getForce() { return force; }
    public Vector getKnockback() { return impulse.clone(); }
    public Vector getFinalKnockback() { return velocity.clone(); }
    public void setFinalKnockback(Vector value) {
        if (value == null) throw new IllegalArgumentException("Knockback cannot be null");
        velocity = value.clone();
    }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
