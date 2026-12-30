package org.bukkit.event.block;

import java.util.List;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** One cancellable placement that replaces several block positions. */
public class BlockMultiPlaceEvent extends BlockPlaceEvent {
    private final List<BlockState> states;

    public BlockMultiPlaceEvent(List<BlockState> states, Block against, ItemStack item,
                                Player player, boolean canBuild) {
        this(states, against, item, player, canBuild, EquipmentSlot.HAND);
    }

    public BlockMultiPlaceEvent(List<BlockState> states, Block against, ItemStack item,
                                Player player, boolean canBuild, EquipmentSlot hand) {
        this(states.get(0).getBlock(), states, against, item, player, canBuild, hand);
    }

    /** The runtime's proposed block can differ from the live, still unmodified position. */
    public BlockMultiPlaceEvent(Block proposed, List<BlockState> states, Block against,
                                ItemStack item, Player player, boolean canBuild, EquipmentSlot hand) {
        super(proposed, states.get(0), against, item, player, canBuild, hand);
        this.states = List.copyOf(states);
    }

    public List<BlockState> getReplacedBlockStates() { return states; }

    // The runtime validates that a built-in event has an implemented registration method.
    // Keep a single list so ordinary placement listeners also receive multi-place events.
    public static org.bukkit.event.HandlerList getHandlerList() { return BlockPlaceEvent.getHandlerList(); }
}
