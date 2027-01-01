package com.destroystokyo.paper.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.ItemStack;

public class PlayerReadyArrowEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ItemStack bow;
    private final ItemStack arrow;
    private boolean cancelled;

    public PlayerReadyArrowEvent(Player player, ItemStack bow, ItemStack arrow) {
        super(player);
        this.bow = bow;
        this.arrow = arrow;
    }
    public ItemStack getBow() { return bow; }
    public ItemStack getArrow() { return arrow; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
