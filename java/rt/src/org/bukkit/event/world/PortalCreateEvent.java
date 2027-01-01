package org.bukkit.event.world;

import java.util.List;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class PortalCreateEvent extends WorldEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final List<BlockState> blocks;
    private final Entity entity;
    private final CreateReason reason;

    public PortalCreateEvent(List<BlockState> blocks, World world, CreateReason reason) {
        this(blocks, world, null, reason);
    }
    public PortalCreateEvent(List<BlockState> blocks, World world, Entity entity, CreateReason reason) {
        super(world);
        this.blocks = blocks;
        this.entity = entity;
        this.reason = reason;
    }

    public List<BlockState> getBlocks() { return blocks; }
    public Entity getEntity() { return entity; }
    public CreateReason getReason() { return reason; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }

    public enum CreateReason { FIRE, NETHER_PAIR, END_PLATFORM }
}
