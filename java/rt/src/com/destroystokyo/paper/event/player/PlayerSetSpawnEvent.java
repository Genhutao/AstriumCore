package com.destroystokyo.paper.event.player;

import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

/** Paper notification and cancellation hooks for the same spawn transaction as Bukkit. */
public class PlayerSetSpawnEvent extends PlayerEvent implements Cancellable {
    public enum Cause { BED, RESPAWN_ANCHOR, PLAYER_RESPAWN, COMMAND, PLUGIN, UNKNOWN }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Cause cause;
    private Location location;
    private boolean forced, notify, cancelled;
    private Component notification;

    public PlayerSetSpawnEvent(Player player, Cause cause, Location location, boolean forced,
                               boolean notify, Component notification) {
        super(player);
        this.cause = Objects.requireNonNull(cause);
        this.location = location;
        this.forced = forced;
        this.notify = notify;
        this.notification = notification;
    }

    public Cause getCause() { return cause; }
    public Location getLocation() { return location; }
    public void setLocation(Location location) { this.location = location; }
    public boolean isForced() { return forced; }
    public void setForced(boolean forced) { this.forced = forced; }
    public boolean willNotifyPlayer() { return notify; }
    public void setNotifyPlayer(boolean notify) { this.notify = notify; }
    public Component getNotification() { return notification; }
    public void setNotification(Component notification) { this.notification = notification; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
