package io.papermc.paper.registry.data.dialog;

public interface DialogInstancesProvider {
    static io.papermc.paper.registry.data.dialog.DialogInstancesProvider instance() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.registry.data.dialog.DialogBase.Builder dialogBaseBuilder(net.kyori.adventure.text.Component p0);
    io.papermc.paper.registry.data.dialog.ActionButton.Builder actionButtonBuilder(net.kyori.adventure.text.Component p0);
    io.papermc.paper.registry.data.dialog.action.DialogAction.CustomClickAction register(io.papermc.paper.registry.data.dialog.action.DialogActionCallback p0, net.kyori.adventure.text.event.ClickCallback.Options p1);
    io.papermc.paper.registry.data.dialog.action.DialogAction.StaticAction staticAction(net.kyori.adventure.text.event.ClickEvent p0);
    io.papermc.paper.registry.data.dialog.action.DialogAction.CommandTemplateAction commandTemplate(java.lang.String p0);
    io.papermc.paper.registry.data.dialog.action.DialogAction.CustomClickAction customClick(net.kyori.adventure.key.Key p0, net.kyori.adventure.nbt.api.BinaryTagHolder p1);
    io.papermc.paper.registry.data.dialog.body.ItemDialogBody.Builder itemDialogBodyBuilder(org.bukkit.inventory.ItemStack p0);
    io.papermc.paper.registry.data.dialog.body.PlainMessageDialogBody plainMessageDialogBody(net.kyori.adventure.text.Component p0);
    io.papermc.paper.registry.data.dialog.body.PlainMessageDialogBody plainMessageDialogBody(net.kyori.adventure.text.Component p0, int p1);
    io.papermc.paper.registry.data.dialog.input.BooleanDialogInput.Builder booleanBuilder(java.lang.String p0, net.kyori.adventure.text.Component p1);
    io.papermc.paper.registry.data.dialog.input.NumberRangeDialogInput.Builder numberRangeBuilder(java.lang.String p0, net.kyori.adventure.text.Component p1, float p2, float p3);
    io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.Builder singleOptionBuilder(java.lang.String p0, net.kyori.adventure.text.Component p1, java.util.List<io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry> p2);
    io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry singleOptionEntry(java.lang.String p0, net.kyori.adventure.text.Component p1, boolean p2);
    io.papermc.paper.registry.data.dialog.input.TextDialogInput.Builder textBuilder(java.lang.String p0, net.kyori.adventure.text.Component p1);
    io.papermc.paper.registry.data.dialog.input.TextDialogInput.MultilineOptions multilineOptions(java.lang.Integer p0, java.lang.Integer p1);
    io.papermc.paper.registry.data.dialog.type.ConfirmationType confirmation(io.papermc.paper.registry.data.dialog.ActionButton p0, io.papermc.paper.registry.data.dialog.ActionButton p1);
    io.papermc.paper.registry.data.dialog.type.DialogListType.Builder dialogList(io.papermc.paper.registry.set.RegistrySet<io.papermc.paper.dialog.Dialog> p0);
    io.papermc.paper.registry.data.dialog.type.MultiActionType.Builder multiAction(java.util.List<io.papermc.paper.registry.data.dialog.ActionButton> p0);
    io.papermc.paper.registry.data.dialog.type.NoticeType notice();
    io.papermc.paper.registry.data.dialog.type.NoticeType notice(io.papermc.paper.registry.data.dialog.ActionButton p0);
    io.papermc.paper.registry.data.dialog.type.ServerLinksType serverLinks(io.papermc.paper.registry.data.dialog.ActionButton p0, int p1, int p2);
}
