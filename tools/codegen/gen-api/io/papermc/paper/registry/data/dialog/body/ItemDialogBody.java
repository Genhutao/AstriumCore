package io.papermc.paper.registry.data.dialog.body;

public interface ItemDialogBody extends io.papermc.paper.registry.data.dialog.body.DialogBody {
    org.bukkit.inventory.ItemStack item();
    io.papermc.paper.registry.data.dialog.body.PlainMessageDialogBody description();
    boolean showDecorations();
    boolean showTooltip();
    int width();
    int height();
    public interface Builder {
        io.papermc.paper.registry.data.dialog.body.ItemDialogBody.Builder description(io.papermc.paper.registry.data.dialog.body.PlainMessageDialogBody p0);
        io.papermc.paper.registry.data.dialog.body.ItemDialogBody.Builder showDecorations(boolean p0);
        io.papermc.paper.registry.data.dialog.body.ItemDialogBody.Builder showTooltip(boolean p0);
        io.papermc.paper.registry.data.dialog.body.ItemDialogBody.Builder width(int p0);
        io.papermc.paper.registry.data.dialog.body.ItemDialogBody.Builder height(int p0);
        io.papermc.paper.registry.data.dialog.body.ItemDialogBody build();
    }
}
