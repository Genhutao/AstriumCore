package io.papermc.paper.potion;

import org.bukkit.potion.PotionEffectType;

public interface SuspiciousEffectEntry {
    PotionEffectType effect();
    int duration();

    static SuspiciousEffectEntry create(PotionEffectType effect, int duration) {
        if (effect == null) throw new IllegalArgumentException("effect cannot be null");
        return new SuspiciousEffectEntryImpl(effect, duration);
    }
}

record SuspiciousEffectEntryImpl(PotionEffectType effect, int duration) implements SuspiciousEffectEntry {}
