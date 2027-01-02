package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;

public class EntityTargetLivingEntityEvent extends EntityTargetEvent {
    public EntityTargetLivingEntityEvent(Entity entity, LivingEntity target, TargetReason reason) {
        super(entity, target, reason);
    }

    // Both endermen and Withers dispatch this subtype. Keep the shared
    // target handler list so parent and subtype listeners see one event.
    public static org.bukkit.event.HandlerList getHandlerList() {
        return EntityTargetEvent.getHandlerList();
    }

    @Override public LivingEntity getTarget() { return (LivingEntity) super.getTarget(); }

    @Override public void setTarget(Entity target) {
        if (target == null || target instanceof LivingEntity) super.setTarget(target);
    }
}
