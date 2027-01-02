package org.bukkit.event.block;

import org.bukkit.block.Block;
import org.bukkit.event.HandlerList;

/** The experience portion of a block break, independent of item drops. */
public class BlockExpEvent extends BlockEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private int experience;

    public BlockExpEvent(Block block, int experience) {
        super(block);
        this.experience = experience;
    }

    public int getExpToDrop() { return experience; }
    public void setExpToDrop(int value) { experience = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
