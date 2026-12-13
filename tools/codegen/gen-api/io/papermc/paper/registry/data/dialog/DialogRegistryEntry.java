package io.papermc.paper.registry.data.dialog;

public interface DialogRegistryEntry {
    io.papermc.paper.registry.data.dialog.DialogBase base();
    io.papermc.paper.registry.data.dialog.type.DialogType type();
    public interface Builder extends io.papermc.paper.registry.data.dialog.DialogRegistryEntry, io.papermc.paper.registry.RegistryBuilder<io.papermc.paper.dialog.Dialog> {
        io.papermc.paper.registry.set.RegistryValueSetBuilder<io.papermc.paper.dialog.Dialog, io.papermc.paper.registry.data.dialog.DialogRegistryEntry.Builder> registryValueSet();
        io.papermc.paper.registry.data.dialog.DialogRegistryEntry.Builder base(io.papermc.paper.registry.data.dialog.DialogBase p0);
        io.papermc.paper.registry.data.dialog.DialogRegistryEntry.Builder type(io.papermc.paper.registry.data.dialog.type.DialogType p0);
    }
}
