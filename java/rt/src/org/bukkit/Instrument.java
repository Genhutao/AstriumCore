package org.bukkit;

/** Note-block instruments, with the legacy identifiers also used by player effect APIs. */
public enum Instrument {
    PIANO(Sound.BLOCK_NOTE_BLOCK_HARP),
    BASS_DRUM(Sound.BLOCK_NOTE_BLOCK_BASEDRUM),
    SNARE_DRUM(Sound.BLOCK_NOTE_BLOCK_SNARE),
    STICKS(Sound.BLOCK_NOTE_BLOCK_HAT),
    BASS_GUITAR(Sound.BLOCK_NOTE_BLOCK_BASS),
    FLUTE(Sound.BLOCK_NOTE_BLOCK_FLUTE),
    BELL(Sound.BLOCK_NOTE_BLOCK_BELL),
    GUITAR(Sound.BLOCK_NOTE_BLOCK_GUITAR),
    CHIME(Sound.BLOCK_NOTE_BLOCK_CHIME),
    XYLOPHONE(Sound.BLOCK_NOTE_BLOCK_XYLOPHONE),
    IRON_XYLOPHONE(Sound.BLOCK_NOTE_BLOCK_IRON_XYLOPHONE),
    COW_BELL(Sound.BLOCK_NOTE_BLOCK_COW_BELL),
    DIDGERIDOO(Sound.BLOCK_NOTE_BLOCK_DIDGERIDOO),
    BIT(Sound.BLOCK_NOTE_BLOCK_BIT),
    BANJO(Sound.BLOCK_NOTE_BLOCK_BANJO),
    PLING(Sound.BLOCK_NOTE_BLOCK_PLING),
    ZOMBIE(Sound.BLOCK_NOTE_BLOCK_IMITATE_ZOMBIE),
    SKELETON(Sound.BLOCK_NOTE_BLOCK_IMITATE_SKELETON),
    CREEPER(Sound.BLOCK_NOTE_BLOCK_IMITATE_CREEPER),
    DRAGON(Sound.BLOCK_NOTE_BLOCK_IMITATE_ENDER_DRAGON),
    WITHER_SKELETON(Sound.BLOCK_NOTE_BLOCK_IMITATE_WITHER_SKELETON),
    PIGLIN(Sound.BLOCK_NOTE_BLOCK_IMITATE_PIGLIN),
    CUSTOM_HEAD(null);

    private static final Instrument[] INSTRUMENTS = values();
    private final Sound sound;

    Instrument(Sound sound) {
        this.sound = sound;
    }

    /** The custom head gets its sound from the placed block's profile instead. */
    public Sound getSound() {
        return sound;
    }

    @Deprecated
    public byte getType() {
        return (byte) ordinal();
    }

    @Deprecated
    public static Instrument getByType(byte type) {
        return type < 0 || type >= INSTRUMENTS.length ? null : INSTRUMENTS[type];
    }
}
