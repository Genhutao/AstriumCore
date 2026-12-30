package org.bukkit.event.player;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** A bucket action, including the actual affected cell and the clicked support. */
public abstract class PlayerBucketEvent extends PlayerEvent implements org.bukkit.event.Cancellable {
    private final Block affected;
    private final Block clicked;
    private final BlockFace face;
    private final Material bucket;
    private final EquipmentSlot hand;
    private ItemStack result;

    public PlayerBucketEvent(Player player, Block clicked, BlockFace face, Material bucket, ItemStack result) {
        this(player, null, clicked.getRelative(face), face, bucket, result, EquipmentSlot.HAND);
    }

    public PlayerBucketEvent(Player player, Block affected, Block clicked, BlockFace face,
                             Material bucket, ItemStack result) {
        this(player, affected, clicked, face, bucket, result, EquipmentSlot.HAND);
    }

    public PlayerBucketEvent(Player player, Block affected, Block clicked, BlockFace face,
                             Material bucket, ItemStack result, EquipmentSlot hand) {
        super(player);
        this.affected = affected;
        this.clicked = clicked;
        this.face = face;
        this.bucket = bucket;
        this.result = result;
        this.hand = hand;
    }

    public final Block getBlock() { return affected; }
    public Block getBlockClicked() { return clicked; }
    public BlockFace getBlockFace() { return face; }
    public Material getBucket() { return bucket; }
    public EquipmentSlot getHand() { return hand; }
    public ItemStack getItemStack() { return result; }
    public void setItemStack(ItemStack stack) { result = stack; }
}
