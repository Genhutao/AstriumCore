package io.papermc.paper.registry.data.dialog.input;

public interface BooleanDialogInput extends io.papermc.paper.registry.data.dialog.input.DialogInput {
    net.kyori.adventure.text.Component label();
    boolean initial();
    java.lang.String onTrue();
    java.lang.String onFalse();
    public interface Builder {
        io.papermc.paper.registry.data.dialog.input.BooleanDialogInput.Builder initial(boolean p0);
        io.papermc.paper.registry.data.dialog.input.BooleanDialogInput.Builder onTrue(java.lang.String p0);
        io.papermc.paper.registry.data.dialog.input.BooleanDialogInput.Builder onFalse(java.lang.String p0);
        io.papermc.paper.registry.data.dialog.input.BooleanDialogInput build();
    }
}
