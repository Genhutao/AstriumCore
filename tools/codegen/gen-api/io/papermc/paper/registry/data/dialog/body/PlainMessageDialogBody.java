package io.papermc.paper.registry.data.dialog.body;

public interface PlainMessageDialogBody extends io.papermc.paper.registry.data.dialog.body.DialogBody {
    net.kyori.adventure.text.Component contents();
    int width();
}
