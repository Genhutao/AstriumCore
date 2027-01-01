package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class EntityTargetEvent extends EntityEvent implements Cancellable {
    public enum TargetReason {
        TARGET_DIED, CLOSEST_PLAYER, TARGET_ATTACKED_ENTITY, PIG_ZOMBIE_TARGET, FORGOT_TARGET,
        TARGET_ATTACKED_OWNER, OWNER_ATTACKED_TARGET, RANDOM_TARGET, DEFEND_VILLAGE,
        TARGET_ATTACKED_NEARBY_ENTITY, REINFORCEMENT_TARGET, COLLISION, CUSTOM, CLOSEST_ENTITY,
        FOLLOW_LEADER, TEMPT, TARGET_OTHER_LEVEL, TARGET_INVALID, UNKNOWN
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final TargetReason reason;
    private Entity target;
    private boolean cancelled;

    public EntityTargetEvent(Entity entity, Entity target, TargetReason reason) {
        super(entity);
        this.target = target;
        this.reason = reason;
    }

    public TargetReason getReason() { return reason; }
    public Entity getTarget() { return target; }
    public void setTarget(Entity target) { this.target = target; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
