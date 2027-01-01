package org.bukkit.event.entity;

import org.bukkit.entity.Animals;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Fired before an adult animal consumes food and enters love mode. */
public class EntityEnterLoveModeEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final HumanEntity humanEntity;
    private int ticksInLove;
    private boolean cancelled;

    public EntityEnterLoveModeEvent(Animals animal, HumanEntity human, int ticksInLove) {
        super(animal);
        this.humanEntity = human;
        this.ticksInLove = ticksInLove;
    }

    @Override public Animals getEntity() { return (Animals)entity; }
    public HumanEntity getHumanEntity() { return humanEntity; }
    public int getTicksInLove() { return ticksInLove; }
    public void setTicksInLove(int ticks) { ticksInLove = ticks; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
