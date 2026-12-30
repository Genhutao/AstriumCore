package org.bukkit.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

public class PlayerItemDamageEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ItemStack item;
    private final int original;
    private int damage;
    private boolean cancelled;

    public PlayerItemDamageEvent(Player player, ItemStack item, int damage) {
        this(player, item, damage, damage);
    }

    public PlayerItemDamageEvent(Player player, ItemStack item, int damage, int original) {
        super(player);
        this.item = item;
        this.original = original;
        this.damage = damage;
    }

    public ItemStack getItem() { return item; }
    public int getOriginalDamage() { return original; }
    public int getDamage() { return damage; }
    public void setDamage(int damage) { this.damage = damage; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
