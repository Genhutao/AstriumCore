package io.papermc.paper.world.damagesource;

public interface CombatEntry {
    org.bukkit.damage.DamageSource getDamageSource();
    float getDamage();
    io.papermc.paper.world.damagesource.FallLocationType getFallLocationType();
    float getFallDistance();
    static io.papermc.paper.world.damagesource.CombatEntry combatEntry(org.bukkit.entity.LivingEntity p0, org.bukkit.damage.DamageSource p1, float p2) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.world.damagesource.CombatEntry combatEntry(org.bukkit.damage.DamageSource p0, float p1, io.papermc.paper.world.damagesource.FallLocationType p2, float p3) { throw new UnsupportedOperationException("stub"); }
}
