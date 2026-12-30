package org.bukkit.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

public class PlayerSwapHandItemsEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private boolean cancelled;
    private ItemStack mainHandItem;
    private ItemStack offHandItem;

    /** Both stacks describe the proposed state after the swap. */
    public PlayerSwapHandItemsEvent(Player player, ItemStack mainHandItem, ItemStack offHandItem) {
        super(player);
        this.mainHandItem = mainHandItem;
        this.offHandItem = offHandItem;
    }

    public ItemStack getMainHandItem() { return mainHandItem; }
    public void setMainHandItem(ItemStack item) { mainHandItem = item == null ? ItemStack.empty() : item; }
    public ItemStack getOffHandItem() { return offHandItem; }
    public void setOffHandItem(ItemStack item) { offHandItem = item == null ? ItemStack.empty() : item; }

    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
