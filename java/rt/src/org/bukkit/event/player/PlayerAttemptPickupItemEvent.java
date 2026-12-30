package org.bukkit.event.player;

import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class PlayerAttemptPickupItemEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Item item;
    private final int remaining;
    private boolean cancelled;
    private boolean flyAtPlayer = true;

    public PlayerAttemptPickupItemEvent(Player player, Item item) {
        this(player, item, 0);
    }

    public PlayerAttemptPickupItemEvent(Player picker, Item item, int remaining) {
        super(picker);
        this.item = item;
        this.remaining = remaining;
    }

    public void setFlyAtPlayer(boolean value) { flyAtPlayer = value; }
    public boolean getFlyAtPlayer() { return flyAtPlayer; }
    public Item getItem() { return item; }
    public int getRemaining() { return remaining; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) {
        cancelled = value;
        flyAtPlayer = !value;
    }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
