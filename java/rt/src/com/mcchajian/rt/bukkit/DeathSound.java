package com.mcchajian.rt.bukkit;

import java.util.Locale;
import org.bukkit.Sound;

/** Bukkit event listeners compare registry sounds by identity. */
public final class DeathSound {
    private DeathSound() {}

    public static Sound forEntity(String entity) {
        Sound sound = Sound.getSound("entity." + entity.toLowerCase(Locale.ROOT) + ".death");
        return sound == null ? Sound.ENTITY_GENERIC_DEATH : sound;
    }
}
