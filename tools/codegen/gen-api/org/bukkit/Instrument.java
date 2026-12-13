package org.bukkit;

public enum Instrument {
    PIANO, BASS_DRUM, SNARE_DRUM, STICKS, BASS_GUITAR, FLUTE, BELL, GUITAR, CHIME, XYLOPHONE, IRON_XYLOPHONE, COW_BELL, DIDGERIDOO, BIT, BANJO, PLING, ZOMBIE, SKELETON, CREEPER, DRAGON, WITHER_SKELETON, PIGLIN, CUSTOM_HEAD;
    private final byte type = 0;
    private final org.bukkit.Sound sound = null;
    private static final java.util.Map<java.lang.Byte, org.bukkit.Instrument> BY_DATA = null;
    public org.bukkit.Sound getSound() { throw new UnsupportedOperationException("stub"); }
    public byte getType() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.Instrument getByType(byte p0) { throw new UnsupportedOperationException("stub"); }
}
