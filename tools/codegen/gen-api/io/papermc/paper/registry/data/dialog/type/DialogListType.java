package io.papermc.paper.registry.data.dialog.type;

public interface DialogListType extends io.papermc.paper.registry.data.dialog.type.DialogType {
    io.papermc.paper.registry.set.RegistrySet<io.papermc.paper.dialog.Dialog> dialogs();
    io.papermc.paper.registry.data.dialog.ActionButton exitAction();
    int columns();
    int buttonWidth();
    public interface Builder {
        io.papermc.paper.registry.data.dialog.type.DialogListType.Builder exitAction(io.papermc.paper.registry.data.dialog.ActionButton p0);
        io.papermc.paper.registry.data.dialog.type.DialogListType.Builder columns(int p0);
        io.papermc.paper.registry.data.dialog.type.DialogListType.Builder buttonWidth(int p0);
        io.papermc.paper.registry.data.dialog.type.DialogListType build();
    }
}
