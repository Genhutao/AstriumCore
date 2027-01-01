package com.destroystokyo.paper.event.entity;

import org.bukkit.entity.Enderman;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;

public class EndermanEscapeEvent extends EntityEvent implements Cancellable {
    public enum Reason { RUNAWAY, INDIRECT, CRITICAL_HIT, STARE, DROWN }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Reason reason;
    private boolean cancelled;

    public EndermanEscapeEvent(Enderman enderman, Reason reason) {
        super(enderman);
        this.reason = reason;
    }

    @Override public Enderman getEntity() { return (Enderman) super.getEntity(); }
    public Reason getReason() { return reason; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
