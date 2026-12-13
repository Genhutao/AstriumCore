package io.papermc.paper.registry;

public interface RegistryAccess {
    static io.papermc.paper.registry.RegistryAccess registryAccess() { throw new UnsupportedOperationException("stub"); }
    <T extends org.bukkit.Keyed> org.bukkit.Registry<T> getRegistry(java.lang.Class<T> p0);
    <T extends org.bukkit.Keyed> org.bukkit.Registry<T> getRegistry(io.papermc.paper.registry.RegistryKey<T> p0);
}
