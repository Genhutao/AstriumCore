package org.bukkit.event.block;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** A proposed movement, including a dragon egg teleport to a non-adjacent block. */
public class BlockFromToEvent extends BlockEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    protected Block to;
    protected BlockFace face;
    protected boolean cancelled;

    public BlockFromToEvent(Block block, BlockFace face) {
        super(block);
        this.face = face;
    }

    public BlockFromToEvent(Block block, Block destination) {
        this(block, BlockFace.SELF);
        to = destination;
    }

    public BlockFace getFace() { return face; }
    public Block getToBlock() {
        if (to == null) to = getBlock().getRelative(face);
        return to;
    }

    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
