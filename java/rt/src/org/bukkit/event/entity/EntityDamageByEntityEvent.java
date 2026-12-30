package org.bukkit.event.entity;

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;

/** Damage caused by another entity. Direct and responsible entities can differ. */
public class EntityDamageByEntityEvent extends EntityDamageEvent {
    private final Entity damager;
    private final boolean critical;

    public EntityDamageByEntityEvent(Entity damager, Entity victim, DamageCause cause, double damage) {
        super(victim, cause, damage, damager);
        this.damager = Objects.requireNonNull(damager);
        this.critical = false;
    }

    public EntityDamageByEntityEvent(Entity damager, Entity victim, DamageCause cause,
                                     DamageSource source, double damage) {
        super(victim, cause, source, damage);
        this.damager = Objects.requireNonNull(damager);
        this.critical = false;
    }

    public EntityDamageByEntityEvent(Entity damager, Entity victim, DamageCause cause,
                                     Map<DamageModifier, Double> values,
                                     Map<DamageModifier, ? extends Function<? super Double, Double>> functions) {
        this(damager, victim, cause, null, values, functions, false);
    }

    public EntityDamageByEntityEvent(Entity damager, Entity victim, DamageCause cause,
                                     DamageSource source, Map<DamageModifier, Double> values,
                                     Map<DamageModifier, ? extends Function<? super Double, Double>> functions) {
        this(damager, victim, cause, source, values, functions, false);
    }

    public EntityDamageByEntityEvent(Entity damager, Entity victim, DamageCause cause,
                                     DamageSource source, Map<DamageModifier, Double> values,
                                     Map<DamageModifier, ? extends Function<? super Double, Double>> functions,
                                     boolean critical) {
        super(victim, cause, source != null ? source :
            new EntityDamageEvent(victim, cause, 0, damager).getDamageSource(), values, functions);
        this.damager = Objects.requireNonNull(damager);
        this.critical = critical;
    }

    public Entity getDamager() { return damager; }
    public boolean isCritical() { return critical; }
    @Override public DamageSource getDamageSource() { return super.getDamageSource(); }
    public static HandlerList getHandlerList() { return EntityDamageEvent.getHandlerList(); }
}
