package org.bukkit.event.block;

import org.bukkit.block.Block;
import org.bukkit.event.Event;

/** 与方块相关的事件基类。 */
public abstract class BlockEvent extends Event {

    private final Block block;

    protected BlockEvent(Block block) {
        this.block = block;
    }

    /** 事件涉及的方块。 */
    public Block getBlock() {
        return block;
    }
}
