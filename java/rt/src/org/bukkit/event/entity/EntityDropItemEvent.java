package org.bukkit.event.entity;

import java.util.Objects;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class EntityDropItemEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Item item;
    private boolean cancelled;

    public EntityDropItemEvent(Entity entity, Item item) {
        super(Objects.requireNonNull(entity));
        this.item = Objects.requireNonNull(item);
    }

    public Item getItemDrop() { return item; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
