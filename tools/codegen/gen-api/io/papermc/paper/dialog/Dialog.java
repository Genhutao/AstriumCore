package io.papermc.paper.dialog;

public interface Dialog extends org.bukkit.Keyed, net.kyori.adventure.dialog.DialogLike {
    io.papermc.paper.dialog.Dialog CUSTOM_OPTIONS = null;
    io.papermc.paper.dialog.Dialog QUICK_ACTIONS = null;
    io.papermc.paper.dialog.Dialog SERVER_LINKS = null;
    static io.papermc.paper.dialog.Dialog create(java.util.function.Consumer<io.papermc.paper.registry.RegistryBuilderFactory<io.papermc.paper.dialog.Dialog, ? extends io.papermc.paper.registry.data.dialog.DialogRegistryEntry.Builder>> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.dialog.Dialog getDialog(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.NamespacedKey getKey();
    default net.kyori.adventure.key.Key key() { throw new UnsupportedOperationException("stub"); }
}
