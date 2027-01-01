package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Explosive;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Fired before consuming the source or applying an explosion. */
public class ExplosionPrimeEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private float radius;
    private boolean fire;

    public ExplosionPrimeEvent(Entity entity, float radius, boolean fire) {
        super(entity);
        this.radius = radius;
        this.fire = fire;
    }
    public ExplosionPrimeEvent(Explosive entity) {
        this(entity, entity.getYield(), entity.isIncendiary());
    }

    public float getRadius() { return radius; }
    public void setRadius(float radius) { this.radius = radius; }
    public boolean getFire() { return fire; }
    public void setFire(boolean fire) { this.fire = fire; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
