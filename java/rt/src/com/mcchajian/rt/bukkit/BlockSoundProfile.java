package com.mcchajian.rt.bukkit;

import org.bukkit.Sound;
import org.bukkit.SoundGroup;

import com.destroystokyo.paper.block.BlockSoundGroup;

/** The same immutable profile backs the current and legacy block sound APIs. */
@SuppressWarnings("deprecation")
record BlockSoundProfile(float getVolume, float getPitch, Sound getBreakSound,
                         Sound getStepSound, Sound getPlaceSound, Sound getHitSound,
                         Sound getFallSound) implements SoundGroup, BlockSoundGroup {}
