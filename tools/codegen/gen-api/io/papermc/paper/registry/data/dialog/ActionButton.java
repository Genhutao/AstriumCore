package io.papermc.paper.registry.data.dialog;

public interface ActionButton {
    static io.papermc.paper.registry.data.dialog.ActionButton create(net.kyori.adventure.text.Component p0, net.kyori.adventure.text.Component p1, int p2, io.papermc.paper.registry.data.dialog.action.DialogAction p3) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.ActionButton.Builder builder(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    net.kyori.adventure.text.Component label();
    net.kyori.adventure.text.Component tooltip();
    int width();
    io.papermc.paper.registry.data.dialog.action.DialogAction action();
    public interface Builder {
        io.papermc.paper.registry.data.dialog.ActionButton.Builder tooltip(net.kyori.adventure.text.Component p0);
        io.papermc.paper.registry.data.dialog.ActionButton.Builder width(int p0);
        io.papermc.paper.registry.data.dialog.ActionButton.Builder action(io.papermc.paper.registry.data.dialog.action.DialogAction p0);
        io.papermc.paper.registry.data.dialog.ActionButton build();
    }
}
