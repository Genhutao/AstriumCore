package org.bukkit.entity;

public interface MushroomCow extends org.bukkit.entity.AbstractCow, io.papermc.paper.entity.Shearable {
    boolean hasEffectsForNextStew();
    java.util.List<org.bukkit.potion.PotionEffect> getEffectsForNextStew();
    boolean addEffectToNextStew(org.bukkit.potion.PotionEffect p0, boolean p1);
    boolean addEffectToNextStew(io.papermc.paper.potion.SuspiciousEffectEntry p0, boolean p1);
    boolean removeEffectFromNextStew(org.bukkit.potion.PotionEffectType p0);
    boolean hasEffectForNextStew(org.bukkit.potion.PotionEffectType p0);
    void clearEffectsForNextStew();
    org.bukkit.entity.MushroomCow.Variant getVariant();
    void setVariant(org.bukkit.entity.MushroomCow.Variant p0);
    default int getStewEffectDuration() { throw new UnsupportedOperationException("stub"); }
    default void setStewEffectDuration(int p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.potion.PotionEffectType getStewEffectType() { throw new UnsupportedOperationException("stub"); }
    default void setStewEffect(org.bukkit.potion.PotionEffectType p0) { throw new UnsupportedOperationException("stub"); }
    java.util.List<io.papermc.paper.potion.SuspiciousEffectEntry> getStewEffects();
    void setStewEffects(java.util.List<io.papermc.paper.potion.SuspiciousEffectEntry> p0);
    enum Variant {
        RED, BROWN;
    }
}
