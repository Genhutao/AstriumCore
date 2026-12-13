package org.bukkit.inventory.meta;

public interface MusicInstrumentMeta extends org.bukkit.inventory.meta.ItemMeta {
    void setInstrument(org.bukkit.MusicInstrument p0);
    org.bukkit.MusicInstrument getInstrument();
    org.bukkit.inventory.meta.MusicInstrumentMeta clone();
}
