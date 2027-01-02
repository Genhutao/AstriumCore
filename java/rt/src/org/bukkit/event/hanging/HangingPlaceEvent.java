package org.bukkit.event.hanging;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

public class HangingPlaceEvent extends HangingEvent implements Cancellable {
    private final Player player;
    private final Block block;
    private final BlockFace face;
    private final EquipmentSlot hand;
    private final ItemStack item;

    public HangingPlaceEvent(Hanging entity, Player player, Block block, BlockFace face, EquipmentSlot hand) {
        this(entity, player, block, face, hand, null);
    }

    public HangingPlaceEvent(Hanging entity, Player player, Block block, BlockFace face, EquipmentSlot hand, ItemStack item) {
        super(entity);
        this.player = player;
        this.block = block;
        this.face = face;
        this.hand = hand;
        this.item = item;
    }

    public Player getPlayer() { return player; }
    public Block getBlock() { return block; }
    public BlockFace getBlockFace() { return face; }
    public EquipmentSlot getHand() { return hand; }
    public ItemStack getItemStack() { return item; }
    private static final HandlerList HANDLERS = new HandlerList();
    private boolean cancelled;

    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
