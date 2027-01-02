package io.papermc.paper.event.block;

import org.bukkit.block.Beacon;
import org.bukkit.block.Block;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.BlockEvent;

public class BeaconActivatedEvent extends BlockEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    public BeaconActivatedEvent(Block block) { super(block); }
    public Beacon getBeacon() {
        return getBlock().getState() instanceof Beacon beacon ? beacon : null;
    }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
