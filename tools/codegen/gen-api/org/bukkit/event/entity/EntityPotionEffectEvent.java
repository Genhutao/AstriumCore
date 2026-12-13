package org.bukkit.event.entity;

public class EntityPotionEffectEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.potion.PotionEffect oldEffect = null;
    private final org.bukkit.potion.PotionEffect newEffect = null;
    private final org.bukkit.event.entity.EntityPotionEffectEvent.Cause cause = null;
    private final org.bukkit.event.entity.EntityPotionEffectEvent.Action action = null;
    private boolean override = false;
    private boolean cancelled = false;
    public EntityPotionEffectEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.potion.PotionEffect getOldEffect() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.potion.PotionEffect getNewEffect() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.EntityPotionEffectEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.EntityPotionEffectEvent.Action getAction() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.potion.PotionEffectType getModifiedType() { throw new UnsupportedOperationException("stub"); }
    public boolean isOverride() { throw new UnsupportedOperationException("stub"); }
    public void setOverride(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        AREA_EFFECT_CLOUD, ARROW, ATTACK, AXOLOTL, BEACON, COMMAND, CONDUIT, CONVERSION, DEATH, DOLPHIN, EXPIRATION, FOOD, ILLUSION, MILK, NAUTILUS, PATROL_CAPTAIN, PLUGIN, POTION_DRINK, POTION_SPLASH, SPIDER_SPAWN, TOTEM, TURTLE_HELMET, UNKNOWN, VILLAGER_TRADE, WARDEN, WITHER_ROSE;
    }
    public static enum Action {
        ADDED, CHANGED, CLEARED, REMOVED;
    }
}
