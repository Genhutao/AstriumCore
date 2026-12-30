package org.bukkit.event.player;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.HandlerList;

public class PlayerBucketEmptyEvent extends PlayerBucketEvent {
    private static final HandlerList HANDLERS = new HandlerList();

    public PlayerBucketEmptyEvent(Player player, Block clicked, BlockFace face, Material bucket, ItemStack result) {
        super(player, clicked, face, bucket, result);
    }

    public PlayerBucketEmptyEvent(Player player, Block block, Block clicked, BlockFace face,
                                  Material bucket, ItemStack result) {
        super(player, block, clicked, face, bucket, result);
    }

    public PlayerBucketEmptyEvent(Player player, Block block, Block clicked, BlockFace face,
                                  Material bucket, ItemStack result, EquipmentSlot hand) {
        super(player, block, clicked, face, bucket, result, hand);
    }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
