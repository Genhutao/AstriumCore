package org.bukkit.inventory.meta.components;

public interface JukeboxPlayableComponent extends org.bukkit.configuration.serialization.ConfigurationSerializable {
    org.bukkit.JukeboxSong getSong();
    org.bukkit.NamespacedKey getSongKey();
    void setSong(org.bukkit.JukeboxSong p0);
    void setSongKey(org.bukkit.NamespacedKey p0);
    default boolean isShowInTooltip() { throw new UnsupportedOperationException("stub"); }
    default void setShowInTooltip(boolean p0) { throw new UnsupportedOperationException("stub"); }
}
