package io.papermc.paper.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.util.Vector;

public class EntityPushedByEntityAttackEvent extends EntityKnockbackEvent {
    // CombatKnockback emits the subclass on the parent's shared handler list.
    public static org.bukkit.event.HandlerList getHandlerList() {
        return EntityKnockbackEvent.getHandlerList();
    }

    private final Entity pushedBy;

    public EntityPushedByEntityAttackEvent(Entity entity, Cause cause, Entity source, Vector knockback) {
        super(entity, cause, knockback);
        this.pushedBy = source;
    }

    public Entity getPushedBy() { return pushedBy; }
    /** This legacy accessor exposes the mutable acceleration directly. */
    @Deprecated public Vector getAcceleration() { return knockback; }
    @Deprecated public void setAcceleration(Vector value) { setKnockback(value); }
}
