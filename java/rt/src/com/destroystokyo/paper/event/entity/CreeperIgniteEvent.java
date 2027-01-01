package com.destroystokyo.paper.event.entity;

import org.bukkit.entity.Creeper;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;

public class CreeperIgniteEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private boolean ignited;
    private boolean cancelled;

    public CreeperIgniteEvent(Creeper creeper, boolean ignited) {
        super(creeper);
        this.ignited = ignited;
    }

    @Override public Creeper getEntity() { return (Creeper) super.getEntity(); }
    public boolean isIgnited() { return ignited; }
    public void setIgnited(boolean value) { ignited = value; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
