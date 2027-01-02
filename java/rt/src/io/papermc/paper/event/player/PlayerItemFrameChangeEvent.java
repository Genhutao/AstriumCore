package io.papermc.paper.event.player;

import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.ItemStack;

public class PlayerItemFrameChangeEvent extends PlayerEvent implements Cancellable {
    public enum ItemFrameChangeAction { PLACE, REMOVE, ROTATE }
    private final ItemFrame frame;
    private final ItemFrameChangeAction action;
    private ItemStack item;

    public PlayerItemFrameChangeEvent(Player player, ItemFrame frame, ItemStack stack, ItemFrameChangeAction action) {
        super(player);
        this.frame = frame;
        this.item = stack;
        this.action = action;
    }

    public ItemFrame getItemFrame() { return frame; }
    public ItemFrameChangeAction getAction() { return action; }
    public ItemStack getItemStack() { return item; }
    public void setItemStack(ItemStack value) { item = value == null ? ItemStack.empty() : value; }
    private static final HandlerList HANDLERS = new HandlerList();
    private boolean cancelled;

    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
