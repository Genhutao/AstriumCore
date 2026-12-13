package org.bukkit.block;

public interface CommandBlock extends org.bukkit.block.TileState, io.papermc.paper.command.CommandBlockHolder {
    java.lang.String getCommand();
    void setCommand(java.lang.String p0);
    java.lang.String getName();
    void setName(java.lang.String p0);
    net.kyori.adventure.text.Component name();
    void name(net.kyori.adventure.text.Component p0);
}
