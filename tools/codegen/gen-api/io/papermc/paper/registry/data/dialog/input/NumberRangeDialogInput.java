package io.papermc.paper.registry.data.dialog.input;

public interface NumberRangeDialogInput extends io.papermc.paper.registry.data.dialog.input.DialogInput {
    int width();
    net.kyori.adventure.text.Component label();
    java.lang.String labelFormat();
    float start();
    float end();
    java.lang.Float initial();
    java.lang.Float step();
    public interface Builder {
        io.papermc.paper.registry.data.dialog.input.NumberRangeDialogInput.Builder width(int p0);
        io.papermc.paper.registry.data.dialog.input.NumberRangeDialogInput.Builder labelFormat(java.lang.String p0);
        io.papermc.paper.registry.data.dialog.input.NumberRangeDialogInput.Builder initial(java.lang.Float p0);
        io.papermc.paper.registry.data.dialog.input.NumberRangeDialogInput.Builder step(java.lang.Float p0);
        io.papermc.paper.registry.data.dialog.input.NumberRangeDialogInput build();
    }
}
