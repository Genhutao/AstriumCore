package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.Vector;

public class EntityKnockbackByEntityEvent extends EntityKnockbackEvent {
    // CombatKnockback emits the subclass on the parent's shared handler list.
    public static org.bukkit.event.HandlerList getHandlerList() {
        return EntityKnockbackEvent.getHandlerList();
    }

    private final Entity source;

    public EntityKnockbackByEntityEvent(LivingEntity entity, Entity source, KnockbackCause cause,
                                        double force, Vector impulse, Vector velocity) {
        super(entity, cause, force, impulse, velocity);
        this.source = source;
    }

    public Entity getSourceEntity() { return source; }
}
