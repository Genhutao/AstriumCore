package org.bukkit;

public enum SoundCategory implements net.kyori.adventure.sound.Sound.Source.Provider {
    MASTER, MUSIC, RECORDS, WEATHER, BLOCKS, HOSTILE, NEUTRAL, PLAYERS, AMBIENT, VOICE, UI;
    public net.kyori.adventure.sound.Sound.Source soundSource() { throw new UnsupportedOperationException("stub"); }
}
