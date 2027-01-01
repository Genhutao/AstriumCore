package org.bukkit.event.entity;

import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** A proposed effect transition. Cancelling it does not cancel the triggering damage. */
public class EntityPotionEffectEvent extends EntityEvent implements Cancellable {
    public enum Action { ADDED, CHANGED, CLEARED, REMOVED }
    public enum Cause {
        AREA_EFFECT_CLOUD, ARROW, ATTACK, AXOLOTL, BEACON, COMMAND, CONDUIT, CONVERSION, DEATH,
        DOLPHIN, EXPIRATION, FOOD, ILLUSION, MILK, NAUTILUS, PATROL_CAPTAIN, PLUGIN, POTION_DRINK,
        POTION_SPLASH, SPIDER_SPAWN, TOTEM, TURTLE_HELMET, UNKNOWN, VILLAGER_TRADE, WARDEN, WITHER_ROSE
    }

    private static final HandlerList HANDLERS = new HandlerList();
    private final PotionEffect previous;
    private final PotionEffect replacement;
    private final Cause cause;
    private final Action action;
    private boolean override, cancelled;

    public EntityPotionEffectEvent(LivingEntity entity, PotionEffect previous, PotionEffect replacement,
                                   Cause cause, Action action, boolean override) {
        super(entity);
        if (previous == null && replacement == null) throw new IllegalArgumentException("Missing effect");
        this.previous = previous;
        this.replacement = replacement;
        this.cause = cause;
        this.action = action;
        this.override = override;
    }

    public PotionEffect getOldEffect() { return previous; }
    public PotionEffect getNewEffect() { return replacement; }
    public Cause getCause() { return cause; }
    public Action getAction() { return action; }
    public PotionEffectType getModifiedType() { return (previous == null ? replacement : previous).getType(); }
    public boolean isOverride() { return override; }
    public void setOverride(boolean value) { override = value; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
