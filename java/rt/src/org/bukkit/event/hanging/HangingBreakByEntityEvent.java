package org.bukkit.event.hanging;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;

public class HangingBreakByEntityEvent extends HangingBreakEvent {
    private final Entity remover;

    public HangingBreakByEntityEvent(Hanging entity, Entity remover) {
        this(entity, remover, RemoveCause.ENTITY);
    }

    public HangingBreakByEntityEvent(Hanging entity, Entity remover, RemoveCause cause) {
        super(entity, cause);
        this.remover = remover;
    }

    public Entity getRemover() { return remover; }
}
