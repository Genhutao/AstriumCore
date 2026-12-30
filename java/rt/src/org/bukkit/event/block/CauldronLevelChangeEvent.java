package org.bukkit.event.block;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** A pending cauldron change. Listeners can alter the proposed snapshot or cancel it. */
public class CauldronLevelChangeEvent extends BlockEvent implements Cancellable {
    public enum ChangeReason {
        BUCKET_FILL, BUCKET_EMPTY, BOTTLE_FILL, BOTTLE_EMPTY, BANNER_WASH,
        ARMOR_WASH, SHULKER_WASH, EXTINGUISH, EVAPORATE, NATURAL_FILL, UNKNOWN
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Entity entity;
    private final ChangeReason reason;
    private final BlockState proposed;

    public CauldronLevelChangeEvent(Block block, Entity entity, ChangeReason reason, BlockState proposed) {
        super(block);
        this.entity = entity;
        this.reason = reason;
        this.proposed = proposed;
    }

    public Entity getEntity() { return entity; }
    public ChangeReason getReason() { return reason; }
    public BlockState getNewState() { return proposed; }

    private static int level(BlockData data) {
        if (data instanceof Levelled layered) return layered.getLevel();
        return data.getMaterial() == Material.CAULDRON ? 0 : 3;
    }

    @Deprecated public int getOldLevel() { return level(getBlock().getBlockData()); }
    @Deprecated public int getNewLevel() { return level(proposed.getBlockData()); }

    @Deprecated public void setNewLevel(int value) {
        if (value < 0 || value > 3) throw new IllegalArgumentException("Cauldron level must be 0..3");
        if (value == 0) {
            proposed.setType(Material.CAULDRON);
        } else if (proposed.getBlockData() instanceof Levelled data) {
            data.setLevel(value);
            proposed.setBlockData(data);
        }
    }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
