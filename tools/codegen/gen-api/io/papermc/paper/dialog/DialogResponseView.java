package io.papermc.paper.dialog;

public interface DialogResponseView {
    net.kyori.adventure.nbt.api.BinaryTagHolder payload();
    java.lang.String getText(java.lang.String p0);
    java.lang.Boolean getBoolean(java.lang.String p0);
    java.lang.Float getFloat(java.lang.String p0);
}
