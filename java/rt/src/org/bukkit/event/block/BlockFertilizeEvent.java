package org.bukkit.event.block;

import java.util.List;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class BlockFertilizeEvent extends BlockEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final List<BlockState> blocks;
    private boolean cancelled;

    public BlockFertilizeEvent(Block block, Player player, List<BlockState> blocks) {
        super(block);
        this.player = player;
        this.blocks = blocks;
    }

    public Player getPlayer() { return player; }
    public List<BlockState> getBlocks() { return blocks; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
