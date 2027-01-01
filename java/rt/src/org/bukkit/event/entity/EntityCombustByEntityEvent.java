package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;

public class EntityCombustByEntityEvent extends EntityCombustEvent {
    private final Entity combuster;

    @Deprecated public EntityCombustByEntityEvent(Entity source, Entity victim, int seconds) {
        this(source,victim,(float)seconds);
    }
    public EntityCombustByEntityEvent(Entity source, Entity victim, float seconds) {
        super(victim,seconds);
        this.combuster = source;
    }
    public Entity getCombuster() { return combuster; }
    public static HandlerList getHandlerList() { return EntityCombustEvent.getHandlerList(); }
}
