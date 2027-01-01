package org.bukkit.event.player;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

/** A pre-search destination proposal. The resolved teleport has its own separate event. */
public class PlayerPortalEvent extends PlayerTeleportEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private int searchRadius, creationRadius;
    private boolean canCreatePortal;

    public PlayerPortalEvent(Player player, Location from, Location to) {
        this(player, from, to, TeleportCause.UNKNOWN);
    }

    public PlayerPortalEvent(Player player, Location from, Location to, TeleportCause cause) {
        this(player, from, to, cause, 128, true, 16);
    }

    public PlayerPortalEvent(Player player, Location from, Location to, TeleportCause cause, int searchRadius,
                             boolean canCreatePortal, int creationRadius) {
        super(player, from, to, cause);
        this.searchRadius = searchRadius;
        this.canCreatePortal = canCreatePortal;
        this.creationRadius = creationRadius;
    }

    public void setSearchRadius(int radius) { searchRadius = radius; }
    public int getSearchRadius() { return searchRadius; }
    public boolean getCanCreatePortal() { return canCreatePortal; }
    public void setCanCreatePortal(boolean create) { canCreatePortal = create; }
    public void setCreationRadius(int radius) { creationRadius = radius; }
    public int getCreationRadius() { return creationRadius; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
