package org.bukkit.event.entity;

import org.bukkit.entity.Item;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class ItemDespawnEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final org.bukkit.Location location;
    private boolean cancelled;

    public ItemDespawnEvent(Item item, org.bukkit.Location location) {
        super(item);
        this.location = location;
    }

    @Override public Item getEntity() { return (Item) entity; }
    public org.bukkit.Location getLocation() { return location; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
