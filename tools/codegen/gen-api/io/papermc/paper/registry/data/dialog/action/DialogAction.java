package io.papermc.paper.registry.data.dialog.action;

public interface DialogAction {
    static io.papermc.paper.registry.data.dialog.action.DialogAction.CommandTemplateAction commandTemplate(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.action.DialogAction.StaticAction staticAction(net.kyori.adventure.text.event.ClickEvent p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.action.DialogAction.CustomClickAction customClick(net.kyori.adventure.key.Key p0, net.kyori.adventure.nbt.api.BinaryTagHolder p1) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.action.DialogAction.CustomClickAction customClick(io.papermc.paper.registry.data.dialog.action.DialogActionCallback p0, net.kyori.adventure.text.event.ClickCallback.Options p1) { throw new UnsupportedOperationException("stub"); }
    public interface CommandTemplateAction extends io.papermc.paper.registry.data.dialog.action.DialogAction {
        java.lang.String template();
    }
    public interface StaticAction extends io.papermc.paper.registry.data.dialog.action.DialogAction {
        net.kyori.adventure.text.event.ClickEvent value();
    }
    public interface CustomClickAction extends io.papermc.paper.registry.data.dialog.action.DialogAction {
        net.kyori.adventure.key.Key id();
        net.kyori.adventure.nbt.api.BinaryTagHolder additions();
    }
}
