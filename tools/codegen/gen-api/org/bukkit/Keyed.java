package org.bukkit;

public interface Keyed extends net.kyori.adventure.key.Keyed {
    org.bukkit.NamespacedKey getKey();
    default net.kyori.adventure.key.Key key() { throw new UnsupportedOperationException("stub"); }
}
