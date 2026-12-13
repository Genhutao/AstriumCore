package io.papermc.paper.registry.data;

public interface SoundEventRegistryEntry {
    net.kyori.adventure.key.Key location();
    java.lang.Float fixedRange();
    public interface Builder extends io.papermc.paper.registry.data.SoundEventRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.Sound> {
        io.papermc.paper.registry.data.SoundEventRegistryEntry.Builder location(net.kyori.adventure.key.Key p0);
        io.papermc.paper.registry.data.SoundEventRegistryEntry.Builder fixedRange(java.lang.Float p0);
    }
}
