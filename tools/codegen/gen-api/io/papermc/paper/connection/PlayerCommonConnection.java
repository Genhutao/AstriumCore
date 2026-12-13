package io.papermc.paper.connection;

public interface PlayerCommonConnection extends io.papermc.paper.connection.WritablePlayerCookieConnection, io.papermc.paper.connection.ReadablePlayerCookieConnection, org.bukkit.plugin.messaging.PluginMessageRecipient {
    void sendReportDetails(java.util.Map<java.lang.String, java.lang.String> p0);
    void sendLinks(org.bukkit.ServerLinks p0);
    void transfer(java.lang.String p0, int p1);
    <T extends java.lang.Object> T getClientOption(com.destroystokyo.paper.ClientOption<T> p0);
}
