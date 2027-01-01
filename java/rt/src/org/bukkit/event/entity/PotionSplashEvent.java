package org.bukkit.event.entity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.HandlerList;

public class PotionSplashEvent extends ProjectileHitEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    protected final Map<LivingEntity, Double> affectedEntities;

    public PotionSplashEvent(ThrownPotion potion, Map<LivingEntity, Double> affected) {
        this(potion, null, null, null, affected);
    }
    public PotionSplashEvent(ThrownPotion potion, Entity hit, Block block, BlockFace face,
                             Map<LivingEntity, Double> affected) {
        super(potion, hit, block, face);
        affectedEntities = Objects.requireNonNull(affected);
    }
    @Override public ThrownPotion getEntity() { return (ThrownPotion) entity; }
    public ThrownPotion getPotion() { return getEntity(); }
    public Collection<LivingEntity> getAffectedEntities() { return new ArrayList<>(affectedEntities.keySet()); }
    public double getIntensity(LivingEntity target) { return affectedEntities.getOrDefault(target, 0d); }
    public void setIntensity(LivingEntity target, double value) {
        if (target == null || !Double.isFinite(value)) throw new IllegalArgumentException("Invalid splash target or intensity");
        if (value <= 0) affectedEntities.remove(target);
        else affectedEntities.put(target, Math.min(1, value));
    }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
