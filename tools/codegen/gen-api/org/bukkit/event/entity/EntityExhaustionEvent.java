package org.bukkit.event.entity;

public class EntityExhaustionEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason exhaustionReason = null;
    private float exhaustion = 0f;
    private boolean cancelled = false;
    public EntityExhaustionEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.HumanEntity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason getExhaustionReason() { throw new UnsupportedOperationException("stub"); }
    public float getExhaustion() { throw new UnsupportedOperationException("stub"); }
    public void setExhaustion(float p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum ExhaustionReason {
        BLOCK_MINED, HUNGER_EFFECT, DAMAGED, ATTACK, JUMP_SPRINT, JUMP, SWIM, WALK_UNDERWATER, WALK_ON_WATER, SPRINT, CROUCH, WALK, REGEN, ENCHANTMENT_EFFECT, UNKNOWN;
    }
}
