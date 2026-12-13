package org.bukkit.event.entity;

public class EntityTargetEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.entity.Entity target = null;
    private final org.bukkit.event.entity.EntityTargetEvent.TargetReason reason = null;
    private boolean cancelled = false;
    public EntityTargetEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.EntityTargetEvent.TargetReason getReason() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getTarget() { throw new UnsupportedOperationException("stub"); }
    public void setTarget(org.bukkit.entity.Entity p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum TargetReason {
        TARGET_DIED, CLOSEST_PLAYER, TARGET_ATTACKED_ENTITY, PIG_ZOMBIE_TARGET, FORGOT_TARGET, TARGET_ATTACKED_OWNER, OWNER_ATTACKED_TARGET, RANDOM_TARGET, DEFEND_VILLAGE, TARGET_ATTACKED_NEARBY_ENTITY, REINFORCEMENT_TARGET, COLLISION, CUSTOM, CLOSEST_ENTITY, FOLLOW_LEADER, TEMPT, TARGET_OTHER_LEVEL, TARGET_INVALID, UNKNOWN;
    }
}
