package io.papermc.paper.potion;

public interface SuspiciousEffectEntry {
    org.bukkit.potion.PotionEffectType effect();
    int duration();
    static io.papermc.paper.potion.SuspiciousEffectEntry create(org.bukkit.potion.PotionEffectType p0, int p1) { throw new UnsupportedOperationException("stub"); }
}
