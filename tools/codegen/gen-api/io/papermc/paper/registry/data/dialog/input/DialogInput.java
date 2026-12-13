package io.papermc.paper.registry.data.dialog.input;

public interface DialogInput {
    static io.papermc.paper.registry.data.dialog.input.BooleanDialogInput bool(java.lang.String p0, net.kyori.adventure.text.Component p1, boolean p2, java.lang.String p3, java.lang.String p4) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.input.BooleanDialogInput.Builder bool(java.lang.String p0, net.kyori.adventure.text.Component p1) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.input.NumberRangeDialogInput numberRange(java.lang.String p0, int p1, net.kyori.adventure.text.Component p2, java.lang.String p3, float p4, float p5, java.lang.Float p6, java.lang.Float p7) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.input.NumberRangeDialogInput.Builder numberRange(java.lang.String p0, net.kyori.adventure.text.Component p1, float p2, float p3) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput singleOption(java.lang.String p0, int p1, java.util.List<io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry> p2, net.kyori.adventure.text.Component p3, boolean p4) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.Builder singleOption(java.lang.String p0, net.kyori.adventure.text.Component p1, java.util.List<io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry> p2) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.input.TextDialogInput text(java.lang.String p0, int p1, net.kyori.adventure.text.Component p2, boolean p3, java.lang.String p4, int p5, io.papermc.paper.registry.data.dialog.input.TextDialogInput.MultilineOptions p6) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.dialog.input.TextDialogInput.Builder text(java.lang.String p0, net.kyori.adventure.text.Component p1) { throw new UnsupportedOperationException("stub"); }
    java.lang.String key();
}
