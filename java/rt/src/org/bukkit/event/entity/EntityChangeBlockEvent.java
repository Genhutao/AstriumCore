package org.bukkit.event.entity;

import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class EntityChangeBlockEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Block block;
    private final BlockData next;
    private boolean cancelled;
    public EntityChangeBlockEvent(Entity entity, Block block, BlockData next) {
        super(entity);
        this.block = Objects.requireNonNull(block);
        this.next = Objects.requireNonNull(next);
    }
    public Block getBlock() { return block; }
    public Material getTo() { return next.getMaterial(); }
    public BlockData getBlockData() { return next; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
