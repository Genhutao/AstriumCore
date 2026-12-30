package org.bukkit.event.player;

import io.papermc.paper.entity.TeleportFlag;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

/** The destination may be replaced or the transfer cancelled before commitment. */
public class PlayerTeleportEvent extends PlayerMoveEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final TeleportCause cause;
    private final Set<TeleportFlag.Relative> relative;

    public PlayerTeleportEvent(Player player, Location from, Location to) {
        this(player, from, to, TeleportCause.UNKNOWN);
    }

    public PlayerTeleportEvent(Player player, Location from, Location to, TeleportCause cause) {
        this(player, from, to, cause, Set.of());
    }

    public PlayerTeleportEvent(Player player, Location from, Location to, TeleportCause cause,
                               Set<TeleportFlag.Relative> relative) {
        super(player, from, to);
        this.cause = cause;
        this.relative = Set.copyOf(relative);
    }

    public TeleportCause getCause() { return cause; }
    public Set<TeleportFlag.Relative> getRelativeTeleportationFlags() { return relative; }
    @Deprecated public boolean willDismountPlayer() { return true; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }

    public enum TeleportCause {
        ENDER_PEARL, COMMAND, PLUGIN, NETHER_PORTAL, END_PORTAL, SPECTATE, END_GATEWAY,
        CONSUMABLE_EFFECT, DISMOUNT, EXIT_BED, UNKNOWN;

        @Deprecated public static final TeleportCause CHORUS_FRUIT = CONSUMABLE_EFFECT;
    }
}
