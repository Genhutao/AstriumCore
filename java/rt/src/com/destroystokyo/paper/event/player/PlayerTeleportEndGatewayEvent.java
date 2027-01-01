package com.destroystokyo.paper.event.player;

import org.bukkit.Location;
import org.bukkit.block.EndGateway;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;

/** Uses the ordinary teleport handlers so one cancellable event reaches both APIs. */
public class PlayerTeleportEndGatewayEvent extends PlayerTeleportEvent {
    private final EndGateway gateway;

    public PlayerTeleportEndGatewayEvent(Player player, Location from, Location to, EndGateway gateway) {
        super(player, from, to, TeleportCause.END_GATEWAY);
        this.gateway = gateway;
    }

    public EndGateway getGateway() { return gateway; }

    // The host registers concrete sources by declared list. Keep the parent's list and priority order.
    public static org.bukkit.event.HandlerList getHandlerList() { return PlayerTeleportEvent.getHandlerList(); }
}
