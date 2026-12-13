package org.bukkit.event.entity;

public class EntityDamageByEntityEvent extends org.bukkit.event.entity.EntityDamageEvent {
    private final org.bukkit.entity.Entity damager = null;
    private final boolean critical = false;
    public EntityDamageByEntityEvent() throws java.lang.Throwable { super((org.bukkit.entity.Entity) null, (org.bukkit.event.entity.EntityDamageEvent.DamageCause) null, 0d); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getDamager() { throw new UnsupportedOperationException("stub"); }
    public boolean isCritical() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.damage.DamageSource getDamageSource() { throw new UnsupportedOperationException("stub"); }
}
