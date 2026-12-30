package com.destroystokyo.paper.event.entity;

import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.Vector;

public class EntityKnockbackByEntityEvent extends EntityPushedByEntityAttackEvent {
    private final float strength;

    public EntityKnockbackByEntityEvent(LivingEntity entity, Entity source, Cause cause,
                                         float strength, Vector knockback) {
        super(entity, cause, source, knockback);
        this.strength = strength;
    }

    @Override public LivingEntity getEntity() { return (LivingEntity) super.getEntity(); }
    public float getKnockbackStrength() { return strength; }
    public Entity getHitBy() { return getPushedBy(); }
}
