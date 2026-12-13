package org.bukkit.block;

public interface Beacon extends io.papermc.paper.block.LockableTileState {
    java.util.Collection<org.bukkit.entity.LivingEntity> getEntitiesInRange();
    int getTier();
    org.bukkit.potion.PotionEffect getPrimaryEffect();
    void setPrimaryEffect(org.bukkit.potion.PotionEffectType p0);
    org.bukkit.potion.PotionEffect getSecondaryEffect();
    void setSecondaryEffect(org.bukkit.potion.PotionEffectType p0);
    double getEffectRange();
    void setEffectRange(double p0);
    void resetEffectRange();
}
