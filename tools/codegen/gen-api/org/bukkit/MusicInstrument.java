package org.bukkit;

public abstract class MusicInstrument implements org.bukkit.Keyed, net.kyori.adventure.translation.Translatable {
    public static final org.bukkit.MusicInstrument ADMIRE_GOAT_HORN = null;
    public static final org.bukkit.MusicInstrument CALL_GOAT_HORN = null;
    public static final org.bukkit.MusicInstrument DREAM_GOAT_HORN = null;
    public static final org.bukkit.MusicInstrument FEEL_GOAT_HORN = null;
    public static final org.bukkit.MusicInstrument PONDER_GOAT_HORN = null;
    public static final org.bukkit.MusicInstrument SEEK_GOAT_HORN = null;
    public static final org.bukkit.MusicInstrument SING_GOAT_HORN = null;
    public static final org.bukkit.MusicInstrument YEARN_GOAT_HORN = null;
    public MusicInstrument() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.MusicInstrument create(java.util.function.Consumer<io.papermc.paper.registry.RegistryBuilderFactory<org.bukkit.MusicInstrument, ? extends io.papermc.paper.registry.data.InstrumentRegistryEntry.Builder>> p0) { throw new UnsupportedOperationException("stub"); }
    private static org.bukkit.MusicInstrument getInstrument(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.MusicInstrument getByKey(org.bukkit.NamespacedKey p0) { throw new UnsupportedOperationException("stub"); }
    public static java.util.Collection<org.bukkit.MusicInstrument> values() { throw new UnsupportedOperationException("stub"); }
    public float getDuration() { throw new UnsupportedOperationException("stub"); }
    public float getRange() { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component description() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Sound getSound() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.NamespacedKey getKey() { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.key.Key key() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String translationKey() { throw new UnsupportedOperationException("stub"); }
}
