package org.bukkit.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

public class PlayerItemBreakEvent extends PlayerEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ItemStack item;

    public PlayerItemBreakEvent(Player player, ItemStack item) {
        super(player);
        this.item = item;
    }

    public ItemStack getBrokenItem() { return item; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
