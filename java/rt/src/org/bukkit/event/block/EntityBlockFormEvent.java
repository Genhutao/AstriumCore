package org.bukkit.event.block;

import java.util.Objects;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;

public class EntityBlockFormEvent extends BlockFormEvent {
    private final Entity entity;

    public EntityBlockFormEvent(Entity entity, Block block, BlockState newState) {
        super(block, newState);
        this.entity = Objects.requireNonNull(entity);
    }

    public Entity getEntity() { return entity; }

    // Registration requires a declared getter. The two event types share a list.
    public static HandlerList getHandlerList() { return BlockFormEvent.getHandlerList(); }
}
