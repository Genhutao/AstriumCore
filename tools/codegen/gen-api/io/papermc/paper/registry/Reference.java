package io.papermc.paper.registry;

public interface Reference<T extends org.bukkit.Keyed> extends org.bukkit.Keyed {
    T value();
    T valueOrNull();
    static <T extends org.bukkit.Keyed> io.papermc.paper.registry.Reference<T> create(org.bukkit.Registry<T> p0, org.bukkit.NamespacedKey p1) { throw new UnsupportedOperationException("stub"); }
}
