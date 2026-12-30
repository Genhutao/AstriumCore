package org.bukkit.event.player;

import java.util.Objects;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Mutable Bukkit proposal for a player's personal respawn point, including explicit resets. */
public class PlayerSpawnChangeEvent extends PlayerEvent implements Cancellable {
    public enum Cause { COMMAND, BED, RESPAWN_ANCHOR, PLUGIN, RESET, UNKNOWN }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Cause cause;
    private Location spawn;
    private boolean forced;
    private boolean cancelled;

    public PlayerSpawnChangeEvent(Player player, Location spawn, boolean forced, Cause cause) {
        super(player);
        this.cause = Objects.requireNonNull(cause);
        this.spawn = spawn;
        this.forced = forced;
    }

    public Location getNewSpawn() { return spawn; }
    public void setNewSpawn(Location spawn) { this.spawn = spawn; }
    public Cause getCause() { return cause; }
    public boolean isForced() { return forced; }
    public void setForced(boolean forced) { this.forced = forced; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
