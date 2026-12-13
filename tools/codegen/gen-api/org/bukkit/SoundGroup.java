package org.bukkit;

public interface SoundGroup {
    float getVolume();
    float getPitch();
    org.bukkit.Sound getBreakSound();
    org.bukkit.Sound getStepSound();
    org.bukkit.Sound getPlaceSound();
    org.bukkit.Sound getHitSound();
    org.bukkit.Sound getFallSound();
}
