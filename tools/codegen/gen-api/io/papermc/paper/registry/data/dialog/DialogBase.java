package io.papermc.paper.registry.data.dialog;

public interface DialogBase {
    static io.papermc.paper.registry.data.dialog.DialogBase create(net.kyori.adventure.text.Component p0, net.kyori.adventure.text.Component p1, boolean p2, boolean p3, io.papermc.paper.registry.data.dialog.DialogBase.DialogAfterAction p4, java.util.List<? extends io.papermc.paper.registry.data.dialog.body.DialogBody> p5, java.util.List<? extends io.papermc.paper.registry.data.dialog.input.DialogInput> p6) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.DialogBase.Builder builder(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    net.kyori.adventure.text.Component title();
    net.kyori.adventure.text.Component externalTitle();
    boolean canCloseWithEscape();
    boolean pause();
    io.papermc.paper.registry.data.dialog.DialogBase.DialogAfterAction afterAction();
    java.util.List<io.papermc.paper.registry.data.dialog.body.DialogBody> body();
    java.util.List<io.papermc.paper.registry.data.dialog.input.DialogInput> inputs();
    public interface Builder {
        io.papermc.paper.registry.data.dialog.DialogBase.Builder externalTitle(net.kyori.adventure.text.Component p0);
        io.papermc.paper.registry.data.dialog.DialogBase.Builder canCloseWithEscape(boolean p0);
        io.papermc.paper.registry.data.dialog.DialogBase.Builder pause(boolean p0);
        io.papermc.paper.registry.data.dialog.DialogBase.Builder afterAction(io.papermc.paper.registry.data.dialog.DialogBase.DialogAfterAction p0);
        io.papermc.paper.registry.data.dialog.DialogBase.Builder body(java.util.List<? extends io.papermc.paper.registry.data.dialog.body.DialogBody> p0);
        io.papermc.paper.registry.data.dialog.DialogBase.Builder inputs(java.util.List<? extends io.papermc.paper.registry.data.dialog.input.DialogInput> p0);
        io.papermc.paper.registry.data.dialog.DialogBase build();
    }
    enum DialogAfterAction {
        CLOSE, NONE, WAIT_FOR_RESPONSE;
    }
}
