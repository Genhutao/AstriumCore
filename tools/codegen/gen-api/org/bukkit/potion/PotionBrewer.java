package org.bukkit.potion;

public interface PotionBrewer {
    void addPotionMix(io.papermc.paper.potion.PotionMix p0);
    void removePotionMix(org.bukkit.NamespacedKey p0);
    void resetPotionMixes();
    default org.bukkit.potion.PotionEffect createEffect(org.bukkit.potion.PotionEffectType p0, int p1, int p2) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.potion.PotionEffect> getEffectsFromDamage(int p0) { throw new UnsupportedOperationException("stub"); }
    java.util.Collection<org.bukkit.potion.PotionEffect> getEffects(org.bukkit.potion.PotionType p0, boolean p1, boolean p2);
}
