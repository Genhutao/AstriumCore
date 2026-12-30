package org.bukkit.event.entity;

import org.bukkit.entity.HumanEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Fired before food exhaustion is added by an action. */
public class EntityExhaustionEvent extends EntityEvent implements Cancellable {
    public enum ExhaustionReason {
        BLOCK_MINED, HUNGER_EFFECT, DAMAGED, ATTACK, JUMP_SPRINT, JUMP, SWIM,
        WALK_UNDERWATER, WALK_ON_WATER, SPRINT, CROUCH, WALK, REGEN,
        ENCHANTMENT_EFFECT, UNKNOWN
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final ExhaustionReason reason;
    private float exhaustion;

    public EntityExhaustionEvent(HumanEntity player, ExhaustionReason reason, float exhaustion) {
        super(player);
        this.reason = reason;
        this.exhaustion = exhaustion;
    }

    @Override public HumanEntity getEntity() { return (HumanEntity) entity; }
    public ExhaustionReason getExhaustionReason() { return reason; }
    public float getExhaustion() { return exhaustion; }
    public void setExhaustion(float exhaustion) { this.exhaustion = exhaustion; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
