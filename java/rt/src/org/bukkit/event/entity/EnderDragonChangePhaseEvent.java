package org.bukkit.event.entity;

import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.EnderDragon.Phase;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** A proposed change to a dragon's flight controller. */
public class EnderDragonChangePhaseEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Phase current;
    private Phase next;

    public EnderDragonChangePhaseEvent(EnderDragon dragon, Phase currentPhase, Phase newPhase) {
        super(dragon);
        current = currentPhase;
        next = newPhase;
    }

    @Override public EnderDragon getEntity() { return (EnderDragon) entity; }
    public Phase getCurrentPhase() { return current; }
    public Phase getNewPhase() { return next; }
    public void setNewPhase(Phase value) {
        if (value == null) throw new IllegalArgumentException("Missing dragon phase");
        next = value;
    }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
