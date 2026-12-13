package io.papermc.paper.command;

public interface CommandBlockHolder {
    java.lang.String getCommand();
    void setCommand(java.lang.String p0);
    net.kyori.adventure.text.Component lastOutput();
    void lastOutput(net.kyori.adventure.text.Component p0);
    int getSuccessCount();
    void setSuccessCount(int p0);
}
