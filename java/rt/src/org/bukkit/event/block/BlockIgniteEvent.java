package org.bukkit.event.block;

import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** A proposed ignition. The block is the one about to catch fire. */
public class BlockIgniteEvent extends BlockEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final IgniteCause cause;
    private final Entity entity;
    private final Block source;

    public BlockIgniteEvent(Block block, IgniteCause cause, Entity entity) {
        this(block, cause, entity, null);
    }
    public BlockIgniteEvent(Block block, IgniteCause cause, Block source) {
        this(block, cause, null, source);
    }
    public BlockIgniteEvent(Block block, IgniteCause cause, Entity entity, Block source) {
        super(block);
        this.cause = cause;
        this.entity = entity;
        this.source = source;
    }

    public IgniteCause getCause() { return cause; }
    public Player getPlayer() { return entity instanceof Player player ? player : null; }
    public Entity getIgnitingEntity() { return entity; }
    public Block getIgnitingBlock() { return source; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }

    public enum IgniteCause { LAVA, FLINT_AND_STEEL, SPREAD, LIGHTNING, FIREBALL, ENDER_CRYSTAL, EXPLOSION, ARROW }
}
