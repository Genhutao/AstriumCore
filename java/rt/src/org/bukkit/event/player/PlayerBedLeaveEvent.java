package org.bukkit.event.player;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class PlayerBedLeaveEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Block bed;
    private boolean spawn;

    public PlayerBedLeaveEvent(Player player, Block bed, boolean setSpawnLocation) {
        super(player);
        this.bed = bed;
        spawn = setSpawnLocation;
    }

    public Block getBed() { return bed; }
    public boolean shouldSetSpawnLocation() { return spawn; }
    public void setSpawnLocation(boolean value) { spawn = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
