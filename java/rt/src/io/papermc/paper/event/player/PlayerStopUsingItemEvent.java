package io.papermc.paper.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

public class PlayerStopUsingItemEvent extends PlayerEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final org.bukkit.inventory.ItemStack item;
    private final int ticksHeldFor;

    public PlayerStopUsingItemEvent(Player player, org.bukkit.inventory.ItemStack item, int ticksHeldFor) {
        super(player);
        this.item = item;
        this.ticksHeldFor = ticksHeldFor;
    }

    public org.bukkit.inventory.ItemStack getItem() { return item; }
    public int getTicksHeldFor() { return ticksHeldFor; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
