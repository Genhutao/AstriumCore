package org.bukkit.plugin.messaging;

public interface Messenger {
    int MAX_MESSAGE_SIZE = 0;
    int MAX_CHANNEL_SIZE = 0;
    boolean isReservedChannel(java.lang.String p0);
    void registerOutgoingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1);
    void unregisterOutgoingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1);
    void unregisterOutgoingPluginChannel(org.bukkit.plugin.Plugin p0);
    org.bukkit.plugin.messaging.PluginMessageListenerRegistration registerIncomingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1, org.bukkit.plugin.messaging.PluginMessageListener p2);
    void unregisterIncomingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1, org.bukkit.plugin.messaging.PluginMessageListener p2);
    void unregisterIncomingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1);
    void unregisterIncomingPluginChannel(org.bukkit.plugin.Plugin p0);
    java.util.Set<java.lang.String> getOutgoingChannels();
    java.util.Set<java.lang.String> getOutgoingChannels(org.bukkit.plugin.Plugin p0);
    java.util.Set<java.lang.String> getIncomingChannels();
    java.util.Set<java.lang.String> getIncomingChannels(org.bukkit.plugin.Plugin p0);
    java.util.Set<org.bukkit.plugin.messaging.PluginMessageListenerRegistration> getIncomingChannelRegistrations(org.bukkit.plugin.Plugin p0);
    java.util.Set<org.bukkit.plugin.messaging.PluginMessageListenerRegistration> getIncomingChannelRegistrations(java.lang.String p0);
    java.util.Set<org.bukkit.plugin.messaging.PluginMessageListenerRegistration> getIncomingChannelRegistrations(org.bukkit.plugin.Plugin p0, java.lang.String p1);
    boolean isRegistrationValid(org.bukkit.plugin.messaging.PluginMessageListenerRegistration p0);
    boolean isIncomingChannelRegistered(org.bukkit.plugin.Plugin p0, java.lang.String p1);
    boolean isOutgoingChannelRegistered(org.bukkit.plugin.Plugin p0, java.lang.String p1);
    void dispatchIncomingMessage(org.bukkit.entity.Player p0, java.lang.String p1, byte[] p2);
    void dispatchIncomingMessage(io.papermc.paper.connection.PlayerConnection p0, java.lang.String p1, byte[] p2);
}
