package org.bukkit.event.entity;

import org.bukkit.entity.Creeper;
import org.bukkit.entity.LightningStrike;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class CreeperPowerEvent extends EntityEvent implements Cancellable {
    public enum PowerCause { LIGHTNING, SET_ON, SET_OFF }
    private static final HandlerList HANDLERS = new HandlerList();
    private final LightningStrike lightning;
    private final PowerCause cause;
    private boolean cancelled;

    public CreeperPowerEvent(Creeper creeper, LightningStrike bolt, PowerCause cause) {
        super(creeper);
        this.lightning = bolt;
        this.cause = cause;
    }

    public CreeperPowerEvent(Creeper creeper, PowerCause cause) { this(creeper, null, cause); }

    @Override public Creeper getEntity() { return (Creeper) super.getEntity(); }
    public LightningStrike getLightning() { return lightning; }
    public PowerCause getCause() { return cause; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
