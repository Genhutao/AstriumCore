package io.papermc.paper.event.entity;

import java.util.Objects;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.potion.PotionEffectType;

/** Cancelling suppresses this tick only. The active effect still ages. */
public class EntityEffectTickEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final PotionEffectType type;
    private final int amplifier;
    private boolean cancelled;

    public EntityEffectTickEvent(LivingEntity entity, PotionEffectType type, int amplifier) {
        super(entity);
        this.type = Objects.requireNonNull(type, "type");
        this.amplifier = amplifier;
    }
    @Override public LivingEntity getEntity() { return (LivingEntity) entity; }
    public PotionEffectType getType() { return type; }
    public int getAmplifier() { return amplifier; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancel) { cancelled = cancel; }
    @Override public HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
