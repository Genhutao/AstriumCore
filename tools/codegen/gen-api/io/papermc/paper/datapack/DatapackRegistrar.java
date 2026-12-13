package io.papermc.paper.datapack;

public interface DatapackRegistrar extends io.papermc.paper.plugin.lifecycle.event.registrar.Registrar {
    boolean hasPackDiscovered(java.lang.String p0);
    io.papermc.paper.datapack.DiscoveredDatapack getDiscoveredPack(java.lang.String p0);
    boolean removeDiscoveredPack(java.lang.String p0);
    java.util.Map<java.lang.String, io.papermc.paper.datapack.DiscoveredDatapack> getDiscoveredPacks();
    default io.papermc.paper.datapack.DiscoveredDatapack discoverPack(java.net.URI p0, java.lang.String p1) throws java.io.IOException { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.datapack.DiscoveredDatapack discoverPack(java.net.URI p0, java.lang.String p1, java.util.function.Consumer<io.papermc.paper.datapack.DatapackRegistrar.Configurer> p2) throws java.io.IOException;
    default io.papermc.paper.datapack.DiscoveredDatapack discoverPack(java.nio.file.Path p0, java.lang.String p1) throws java.io.IOException { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.datapack.DiscoveredDatapack discoverPack(java.nio.file.Path p0, java.lang.String p1, java.util.function.Consumer<io.papermc.paper.datapack.DatapackRegistrar.Configurer> p2) throws java.io.IOException;
    io.papermc.paper.datapack.DiscoveredDatapack discoverPack(io.papermc.paper.plugin.configuration.PluginMeta p0, java.net.URI p1, java.lang.String p2, java.util.function.Consumer<io.papermc.paper.datapack.DatapackRegistrar.Configurer> p3) throws java.io.IOException;
    io.papermc.paper.datapack.DiscoveredDatapack discoverPack(io.papermc.paper.plugin.configuration.PluginMeta p0, java.nio.file.Path p1, java.lang.String p2, java.util.function.Consumer<io.papermc.paper.datapack.DatapackRegistrar.Configurer> p3) throws java.io.IOException;
    public interface Configurer {
        io.papermc.paper.datapack.DatapackRegistrar.Configurer title(net.kyori.adventure.text.Component p0);
        io.papermc.paper.datapack.DatapackRegistrar.Configurer autoEnableOnServerStart(boolean p0);
        io.papermc.paper.datapack.DatapackRegistrar.Configurer position(boolean p0, io.papermc.paper.datapack.Datapack.Position p1);
    }
}
