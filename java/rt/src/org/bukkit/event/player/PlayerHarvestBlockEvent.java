package org.bukkit.event.player;

import java.util.List;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

public class PlayerHarvestBlockEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Block harvestedBlock;
    private final EquipmentSlot hand;
    private final List<ItemStack> itemsHarvested;
    private boolean cancelled;

    public PlayerHarvestBlockEvent(Player player, Block block, EquipmentSlot hand, List<ItemStack> items) {
        super(player);
        this.harvestedBlock = block;
        this.hand = hand;
        this.itemsHarvested = items;
    }

    @Deprecated
    public PlayerHarvestBlockEvent(Player player, Block block, List<ItemStack> items) {
        this(player, block, EquipmentSlot.HAND, items);
    }

    public Block getHarvestedBlock() { return harvestedBlock; }
    public EquipmentSlot getHand() { return hand; }
    public List<ItemStack> getItemsHarvested() { return itemsHarvested; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
