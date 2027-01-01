package org.bukkit.event.entity;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EquipmentSlot;

/** Fired for a player placing an entity before it is published to the world. */
public class EntityPlaceEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final Block block;
    private final BlockFace face;
    private final EquipmentSlot hand;
    private boolean cancelled;

    public EntityPlaceEvent(Entity entity, Player player, Block block, BlockFace face, EquipmentSlot hand) {
        super(entity);
        this.player = player;
        this.block = block;
        this.face = face;
        this.hand = hand;
    }

    @Deprecated
    public EntityPlaceEvent(Entity entity, Player player, Block block, BlockFace face) {
        this(entity, player, block, face, EquipmentSlot.HAND);
    }

    public Player getPlayer() { return player; }
    public Block getBlock() { return block; }
    public BlockFace getBlockFace() { return face; }
    public EquipmentSlot getHand() { return hand; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
