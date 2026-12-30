package io.papermc.paper.event.player;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.player.PlayerRespawnEvent.RespawnFlag;
import org.bukkit.event.player.PlayerRespawnEvent.RespawnReason;

/** Common Paper respawn state. Reading the location must not mutate the event. */
public abstract class AbstractRespawnEvent extends PlayerEvent {
    protected Location respawnLocation;
    private final boolean bed, anchor, missing;
    private final RespawnReason reason;
    private final Set<RespawnFlag> flags;

    protected AbstractRespawnEvent(Player player, Location location, boolean bed,
                                    boolean anchor, boolean missing, RespawnReason reason) {
        this(player, location, bed, anchor, missing, reason, Set.of(), false);
    }

    protected AbstractRespawnEvent(Player player, Location location, boolean bed,
                                    boolean anchor, boolean missing, RespawnReason reason,
                                    Set<RespawnFlag> extra, boolean async) {
        super(player, async);
        this.respawnLocation = location;
        this.bed = bed;
        this.anchor = anchor;
        this.missing = missing;
        this.reason = reason;
        final var set = EnumSet.noneOf(RespawnFlag.class);
        if (extra != null) set.addAll(extra);
        if (bed) set.add(RespawnFlag.BED_SPAWN);
        if (anchor) set.add(RespawnFlag.ANCHOR_SPAWN);
        if (reason == RespawnReason.END_PORTAL) set.add(RespawnFlag.END_PORTAL);
        this.flags = Collections.unmodifiableSet(set);
    }

    public Location getRespawnLocation() { return respawnLocation.clone(); }
    public boolean isBedSpawn() { return bed; }
    public boolean isAnchorSpawn() { return anchor; }
    public boolean isMissingRespawnBlock() { return missing; }
    public RespawnReason getRespawnReason() { return reason; }
    public Set<RespawnFlag> getRespawnFlags() { return flags; }
}
