package io.papermc.paper.registry.data;

public interface InstrumentRegistryEntry {
    io.papermc.paper.registry.holder.RegistryHolder<org.bukkit.Sound, io.papermc.paper.registry.data.SoundEventRegistryEntry> soundEvent();
    float duration();
    float range();
    net.kyori.adventure.text.Component description();
    public interface Builder extends io.papermc.paper.registry.data.InstrumentRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.MusicInstrument> {
        io.papermc.paper.registry.data.InstrumentRegistryEntry.Builder soundEvent(io.papermc.paper.registry.TypedKey<org.bukkit.Sound> p0);
        io.papermc.paper.registry.data.InstrumentRegistryEntry.Builder soundEvent(java.util.function.Consumer<io.papermc.paper.registry.RegistryBuilderFactory<org.bukkit.Sound, ? extends io.papermc.paper.registry.data.SoundEventRegistryEntry.Builder>> p0);
        io.papermc.paper.registry.data.InstrumentRegistryEntry.Builder soundEvent(io.papermc.paper.registry.holder.RegistryHolder<org.bukkit.Sound, io.papermc.paper.registry.data.SoundEventRegistryEntry> p0);
        io.papermc.paper.registry.data.InstrumentRegistryEntry.Builder duration(float p0);
        io.papermc.paper.registry.data.InstrumentRegistryEntry.Builder range(float p0);
        io.papermc.paper.registry.data.InstrumentRegistryEntry.Builder description(net.kyori.adventure.text.Component p0);
    }
}
