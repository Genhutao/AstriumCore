package org.bukkit.damage;

public interface DamageEffect {
    org.bukkit.damage.DamageEffect HURT = null;
    org.bukkit.damage.DamageEffect THORNS = null;
    org.bukkit.damage.DamageEffect DROWNING = null;
    org.bukkit.damage.DamageEffect BURNING = null;
    org.bukkit.damage.DamageEffect POKING = null;
    org.bukkit.damage.DamageEffect FREEZING = null;
    static org.bukkit.damage.DamageEffect getDamageEffect(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Sound getSound();
}
