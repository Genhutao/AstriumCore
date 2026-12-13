package org.bukkit;

public interface JukeboxSong extends org.bukkit.Keyed, org.bukkit.Translatable {
    org.bukkit.JukeboxSong ELEVEN = null;
    org.bukkit.JukeboxSong THIRTEEN = null;
    org.bukkit.JukeboxSong FIVE = null;
    org.bukkit.JukeboxSong BLOCKS = null;
    org.bukkit.JukeboxSong CAT = null;
    org.bukkit.JukeboxSong CHIRP = null;
    org.bukkit.JukeboxSong CREATOR = null;
    org.bukkit.JukeboxSong CREATOR_MUSIC_BOX = null;
    org.bukkit.JukeboxSong FAR = null;
    org.bukkit.JukeboxSong LAVA_CHICKEN = null;
    org.bukkit.JukeboxSong MALL = null;
    org.bukkit.JukeboxSong MELLOHI = null;
    org.bukkit.JukeboxSong OTHERSIDE = null;
    org.bukkit.JukeboxSong PIGSTEP = null;
    org.bukkit.JukeboxSong PRECIPICE = null;
    org.bukkit.JukeboxSong RELIC = null;
    org.bukkit.JukeboxSong STAL = null;
    org.bukkit.JukeboxSong STRAD = null;
    org.bukkit.JukeboxSong TEARS = null;
    org.bukkit.JukeboxSong WAIT = null;
    org.bukkit.JukeboxSong WARD = null;
    static org.bukkit.JukeboxSong get(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    java.lang.String getTranslationKey();
    org.bukkit.Sound getSound();
    net.kyori.adventure.text.Component getDescription();
    float getLengthInSeconds();
    int getComparatorOutput();
}
