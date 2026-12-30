package com.destroystokyo.paper.event.player;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

public class PlayerAttackEntityCooldownResetEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Entity target;
    private final float strength;
    private boolean cancelled;

    public PlayerAttackEntityCooldownResetEvent(Player player, Entity target, float strength) {
        super(player);
        this.target = target;
        this.strength = strength;
    }

    public float getCooledAttackStrength() { return strength; }
    public Entity getAttackedEntity() { return target; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
