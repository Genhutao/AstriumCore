package org.bukkit.damage;

public interface DamageSource {
    org.bukkit.damage.DamageType getDamageType();
    org.bukkit.entity.Entity getCausingEntity();
    org.bukkit.entity.Entity getDirectEntity();
    org.bukkit.Location getDamageLocation();
    org.bukkit.Location getSourceLocation();
    boolean isIndirect();
    float getFoodExhaustion();
    boolean scalesWithDifficulty();
    static org.bukkit.damage.DamageSource.Builder builder(org.bukkit.damage.DamageType p0) { throw new UnsupportedOperationException("stub"); }
    public interface Builder {
        org.bukkit.damage.DamageSource.Builder withCausingEntity(org.bukkit.entity.Entity p0);
        org.bukkit.damage.DamageSource.Builder withDirectEntity(org.bukkit.entity.Entity p0);
        org.bukkit.damage.DamageSource.Builder withDamageLocation(org.bukkit.Location p0);
        org.bukkit.damage.DamageSource build();
    }
}
