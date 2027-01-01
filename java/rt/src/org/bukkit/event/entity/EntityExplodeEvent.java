package org.bukkit.event.entity;

import java.util.List;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Mutable block selection for a primed explosion or an Ender Dragon contact. */
public class EntityExplodeEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Location location;
    private final List<Block> blocks;
    private final ExplosionResult result;
    private float yield;

    public EntityExplodeEvent(Entity entity, Location location, List<Block> blocks, float yield,
                              ExplosionResult result) {
        super(entity);
        this.location = location;
        this.blocks = blocks;
        this.yield = yield;
        this.result = result;
    }

    public ExplosionResult getExplosionResult() { return result; }
    public List<Block> blockList() { return blocks; }
    public Location getLocation() { return location.clone(); }
    public float getYield() { return yield; }
    public void setYield(float yield) { this.yield = yield; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
