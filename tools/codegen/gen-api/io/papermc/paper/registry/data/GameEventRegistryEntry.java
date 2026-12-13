package io.papermc.paper.registry.data;

public interface GameEventRegistryEntry {
    int range();
    public interface Builder extends io.papermc.paper.registry.data.GameEventRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.GameEvent> {
        io.papermc.paper.registry.data.GameEventRegistryEntry.Builder range(int p0);
    }
}
