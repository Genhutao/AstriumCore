package com.destroystokyo.paper.event.player;

import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.ItemStack;

/** Paper hand-thrown projectile admission. The item is a proposal, detached from live storage. */
public class PlayerLaunchProjectileEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ItemStack stack;
    private final Projectile projectile;
    private boolean consume = true;
    private boolean cancelled;

    public PlayerLaunchProjectileEvent(Player player, ItemStack stack, Projectile projectile) {
        super(player);
        this.stack = stack;
        this.projectile = projectile;
    }
    public ItemStack getItemStack() { return stack; }
    public Projectile getProjectile() { return projectile; }
    public boolean shouldConsume() { return consume; }
    public void setShouldConsume(boolean value) { consume = value; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
