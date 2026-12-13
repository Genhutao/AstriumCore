package io.papermc.paper.registry.data;

public interface InlinedRegistryBuilderProvider {
    static io.papermc.paper.registry.data.InlinedRegistryBuilderProvider instance() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.MusicInstrument createInstrument(java.util.function.Consumer<io.papermc.paper.registry.RegistryBuilderFactory<org.bukkit.MusicInstrument, ? extends io.papermc.paper.registry.data.InstrumentRegistryEntry.Builder>> p0);
    io.papermc.paper.dialog.Dialog createDialog(java.util.function.Consumer<io.papermc.paper.registry.RegistryBuilderFactory<io.papermc.paper.dialog.Dialog, ? extends io.papermc.paper.registry.data.dialog.DialogRegistryEntry.Builder>> p0);
}
