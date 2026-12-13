package io.papermc.paper.registry.data.dialog.type;

public interface MultiActionType extends io.papermc.paper.registry.data.dialog.type.DialogType {
    java.util.List<io.papermc.paper.registry.data.dialog.ActionButton> actions();
    io.papermc.paper.registry.data.dialog.ActionButton exitAction();
    int columns();
    public interface Builder {
        io.papermc.paper.registry.data.dialog.type.MultiActionType.Builder exitAction(io.papermc.paper.registry.data.dialog.ActionButton p0);
        io.papermc.paper.registry.data.dialog.type.MultiActionType.Builder columns(int p0);
        io.papermc.paper.registry.data.dialog.type.MultiActionType build();
    }
}
