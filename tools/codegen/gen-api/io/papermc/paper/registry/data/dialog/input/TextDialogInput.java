package io.papermc.paper.registry.data.dialog.input;

public interface TextDialogInput extends io.papermc.paper.registry.data.dialog.input.DialogInput {
    int width();
    net.kyori.adventure.text.Component label();
    boolean labelVisible();
    java.lang.String initial();
    int maxLength();
    io.papermc.paper.registry.data.dialog.input.TextDialogInput.MultilineOptions multiline();
    public interface Builder {
        io.papermc.paper.registry.data.dialog.input.TextDialogInput.Builder width(int p0);
        io.papermc.paper.registry.data.dialog.input.TextDialogInput.Builder labelVisible(boolean p0);
        io.papermc.paper.registry.data.dialog.input.TextDialogInput.Builder initial(java.lang.String p0);
        io.papermc.paper.registry.data.dialog.input.TextDialogInput.Builder maxLength(int p0);
        io.papermc.paper.registry.data.dialog.input.TextDialogInput.Builder multiline(io.papermc.paper.registry.data.dialog.input.TextDialogInput.MultilineOptions p0);
        io.papermc.paper.registry.data.dialog.input.TextDialogInput build();
    }
    public interface MultilineOptions {
        static io.papermc.paper.registry.data.dialog.input.TextDialogInput.MultilineOptions create(java.lang.Integer p0, java.lang.Integer p1) { throw new UnsupportedOperationException("stub"); }
        java.lang.Integer maxLines();
        java.lang.Integer height();
    }
}
