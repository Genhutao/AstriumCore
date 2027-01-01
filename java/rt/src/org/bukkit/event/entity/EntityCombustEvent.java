package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Durations are in seconds. The server converts to ticks after listeners finish. */
public class EntityCombustEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private float duration;
    private boolean cancelled;

    @Deprecated public EntityCombustEvent(Entity entity, int seconds) { this(entity,(float)seconds); }
    public EntityCombustEvent(Entity entity, float seconds) { super(entity); this.duration = seconds; }
    public float getDuration() { return duration; }
    @Deprecated public void setDuration(int value) { setDuration((float)value); }
    public void setDuration(float value) { duration = value; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
