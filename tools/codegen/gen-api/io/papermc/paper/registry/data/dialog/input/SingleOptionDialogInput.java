package io.papermc.paper.registry.data.dialog.input;

public interface SingleOptionDialogInput extends io.papermc.paper.registry.data.dialog.input.DialogInput {
    int width();
    java.util.List<io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry> entries();
    net.kyori.adventure.text.Component label();
    boolean labelVisible();
    public interface Builder {
        io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.Builder width(int p0);
        io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.Builder labelVisible(boolean p0);
        io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput build();
    }
    public interface OptionEntry {
        static io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry create(java.lang.String p0, net.kyori.adventure.text.Component p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
        java.lang.String id();
        net.kyori.adventure.text.Component display();
        boolean initial();
    }
}
