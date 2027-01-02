package io.papermc.paper.event.entity;

import java.util.Objects;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;

public class EntityInsideBlockEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Block block;
    private boolean cancelled;

    public EntityInsideBlockEvent(Entity entity, Block block) {
        super(Objects.requireNonNull(entity));
        this.block = Objects.requireNonNull(block);
    }

    public Block getBlock() { return block; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
