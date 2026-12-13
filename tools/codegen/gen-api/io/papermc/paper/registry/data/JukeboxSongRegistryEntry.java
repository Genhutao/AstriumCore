package io.papermc.paper.registry.data;

public interface JukeboxSongRegistryEntry {
    io.papermc.paper.registry.holder.RegistryHolder<org.bukkit.Sound, io.papermc.paper.registry.data.SoundEventRegistryEntry> soundEvent();
    net.kyori.adventure.text.Component description();
    float lengthInSeconds();
    int comparatorOutput();
    public interface Builder extends io.papermc.paper.registry.data.JukeboxSongRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.JukeboxSong> {
        io.papermc.paper.registry.data.JukeboxSongRegistryEntry.Builder soundEvent(io.papermc.paper.registry.TypedKey<org.bukkit.Sound> p0);
        io.papermc.paper.registry.data.JukeboxSongRegistryEntry.Builder soundEvent(java.util.function.Consumer<io.papermc.paper.registry.RegistryBuilderFactory<org.bukkit.Sound, ? extends io.papermc.paper.registry.data.SoundEventRegistryEntry.Builder>> p0);
        io.papermc.paper.registry.data.JukeboxSongRegistryEntry.Builder soundEvent(io.papermc.paper.registry.holder.RegistryHolder<org.bukkit.Sound, io.papermc.paper.registry.data.SoundEventRegistryEntry> p0);
        io.papermc.paper.registry.data.JukeboxSongRegistryEntry.Builder description(net.kyori.adventure.text.Component p0);
        io.papermc.paper.registry.data.JukeboxSongRegistryEntry.Builder lengthInSeconds(float p0);
        io.papermc.paper.registry.data.JukeboxSongRegistryEntry.Builder comparatorOutput(int p0);
    }
}
