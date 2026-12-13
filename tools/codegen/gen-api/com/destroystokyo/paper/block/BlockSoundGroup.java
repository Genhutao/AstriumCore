package com.destroystokyo.paper.block;

public interface BlockSoundGroup {
    org.bukkit.Sound getBreakSound();
    org.bukkit.Sound getStepSound();
    org.bukkit.Sound getPlaceSound();
    org.bukkit.Sound getHitSound();
    org.bukkit.Sound getFallSound();
}
