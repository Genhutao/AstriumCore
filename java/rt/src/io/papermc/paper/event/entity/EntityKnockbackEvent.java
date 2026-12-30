package io.papermc.paper.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.util.Vector;

/** Velocity change applied to an entity. Cancelling has no effect on the damage. */
public class EntityKnockbackEvent extends EntityEvent implements Cancellable {
    public enum Cause { DAMAGE, ENTITY_ATTACK, EXPLOSION, SHIELD_BLOCK, SWEEP_ATTACK, PUSH, UNKNOWN }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Cause cause;
    protected Vector knockback;
    private boolean cancelled;

    public EntityKnockbackEvent(Entity entity, Cause cause, Vector knockback) {
        super(entity);
        this.cause = cause;
        this.knockback = knockback;
    }

    public Cause getCause() { return cause; }
    public Vector getKnockback() { return knockback.clone(); }
    public void setKnockback(Vector value) {
        if (value == null) throw new IllegalArgumentException("knockback");
        knockback = value.clone();
    }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
