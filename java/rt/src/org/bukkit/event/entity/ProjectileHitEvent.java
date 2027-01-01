package org.bukkit.event.entity;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class ProjectileHitEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Entity target;
    private final Block block;
    private final BlockFace face;
    private boolean cancelled;

    public ProjectileHitEvent(Projectile projectile) { this(projectile, null, null); }
    public ProjectileHitEvent(Projectile projectile, Entity target) { this(projectile, target, null); }
    public ProjectileHitEvent(Projectile projectile, Block block) { this(projectile, null, block); }
    public ProjectileHitEvent(Projectile projectile, Entity target, Block block) {
        this(projectile, target, block, null);
    }
    public ProjectileHitEvent(Projectile projectile, Entity target, Block block, BlockFace face) {
        super(projectile);
        this.target = target;
        this.block = block;
        this.face = face;
    }
    @Override public Projectile getEntity() { return (Projectile) entity; }
    public Entity getHitEntity() { return target; }
    public Block getHitBlock() { return block; }
    public BlockFace getHitBlockFace() { return face; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
