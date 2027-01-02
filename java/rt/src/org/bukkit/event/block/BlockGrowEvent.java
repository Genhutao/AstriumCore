package org.bukkit.event.block;

import java.util.Objects;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** A proposed block state. Listeners can modify the snapshot before it is committed. */
public class BlockGrowEvent extends BlockEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final BlockState next;
    private boolean cancelled;

    public BlockGrowEvent(Block block, BlockState newState) {
        super(Objects.requireNonNull(block));
        next = Objects.requireNonNull(newState);
    }

    public BlockState getNewState() { return next; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
