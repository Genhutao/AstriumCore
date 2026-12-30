package org.bukkit.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

public class PlayerExpCooldownChangeEvent extends PlayerEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    public enum ChangeReason { PICKUP_ORB, PLUGIN }
    private final ChangeReason reason;
    private int cooldown;

    public PlayerExpCooldownChangeEvent(Player player, int cooldown, ChangeReason reason) {
        super(player);
        this.cooldown = cooldown;
        this.reason = reason;
    }

    public ChangeReason getReason() { return reason; }
    public int getNewCooldown() { return cooldown; }
    public void setNewCooldown(int cooldown) { this.cooldown = cooldown; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
