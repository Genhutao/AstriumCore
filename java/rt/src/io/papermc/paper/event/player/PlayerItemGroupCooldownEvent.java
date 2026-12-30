package io.papermc.paper.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.Cancellable;

public class PlayerItemGroupCooldownEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final org.bukkit.NamespacedKey cooldownGroup;
    private int cooldown;
    private boolean cancelled;

    public PlayerItemGroupCooldownEvent(Player player, org.bukkit.NamespacedKey cooldownGroup, int cooldown) {
        super(player);
        this.cooldownGroup = cooldownGroup;
        this.cooldown = cooldown;
    }

    public org.bukkit.NamespacedKey getCooldownGroup() { return cooldownGroup; }
    public int getCooldown() { return cooldown; }
    public void setCooldown(int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("Cooldown must be nonnegative");
        cooldown = ticks;
    }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
