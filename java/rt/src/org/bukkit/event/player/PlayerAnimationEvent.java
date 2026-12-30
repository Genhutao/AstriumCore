package org.bukkit.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class PlayerAnimationEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final PlayerAnimationType type;
    private boolean cancelled;

    public PlayerAnimationEvent(Player player) {
        this(player, PlayerAnimationType.ARM_SWING);
    }

    public PlayerAnimationEvent(Player player, PlayerAnimationType type) {
        super(player);
        this.type = type;
    }

    public PlayerAnimationType getAnimationType() { return type; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
