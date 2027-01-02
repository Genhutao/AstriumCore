package org.bukkit.event.block;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;

/** Live player breaks share their handler list with BlockExpEvent. */
public class BlockBreakEvent extends BlockExpEvent implements Cancellable {
    private final Player player;
    private boolean dropItems = true;

    public BlockBreakEvent(Block block, Player player) {
        super(block, 0);
        this.player = player;
    }

    /** Legacy block notifications can lack a player. */
    public Player getPlayer() { return player; }
    public void setDropItems(boolean value) { dropItems = value; }
    public boolean isDropItems() { return dropItems; }

    // The runtime checks for a declared registration method. Return the
    // parent list so listeners on either type see the same live event.
    public static org.bukkit.event.HandlerList getHandlerList() {
        return BlockExpEvent.getHandlerList();
    }
}
