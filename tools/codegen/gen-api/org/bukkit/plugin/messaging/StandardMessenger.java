package org.bukkit.plugin.messaging;

public class StandardMessenger implements org.bukkit.plugin.messaging.Messenger {
    private final java.util.Map<java.lang.String, java.util.Set<org.bukkit.plugin.messaging.PluginMessageListenerRegistration>> incomingByChannel = null;
    private final java.util.Map<org.bukkit.plugin.Plugin, java.util.Set<org.bukkit.plugin.messaging.PluginMessageListenerRegistration>> incomingByPlugin = null;
    private final java.util.Map<java.lang.String, java.util.Set<org.bukkit.plugin.Plugin>> outgoingByChannel = null;
    private final java.util.Map<org.bukkit.plugin.Plugin, java.util.Set<java.lang.String>> outgoingByPlugin = null;
    private final java.lang.Object incomingLock = null;
    private final java.lang.Object outgoingLock = null;
    public StandardMessenger() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    private void addToOutgoing(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    private void removeFromOutgoing(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    private void removeFromOutgoing(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    private void addToIncoming(org.bukkit.plugin.messaging.PluginMessageListenerRegistration p0) { throw new UnsupportedOperationException("stub"); }
    private void removeFromIncoming(org.bukkit.plugin.messaging.PluginMessageListenerRegistration p0) { throw new UnsupportedOperationException("stub"); }
    private void removeFromIncoming(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    private void removeFromIncoming(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isReservedChannel(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public void registerOutgoingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public void unregisterOutgoingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public void unregisterOutgoingPluginChannel(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.plugin.messaging.PluginMessageListenerRegistration registerIncomingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1, org.bukkit.plugin.messaging.PluginMessageListener p2) { throw new UnsupportedOperationException("stub"); }
    public void unregisterIncomingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1, org.bukkit.plugin.messaging.PluginMessageListener p2) { throw new UnsupportedOperationException("stub"); }
    public void unregisterIncomingPluginChannel(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public void unregisterIncomingPluginChannel(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<java.lang.String> getOutgoingChannels() { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<java.lang.String> getOutgoingChannels(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<java.lang.String> getIncomingChannels() { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<java.lang.String> getIncomingChannels(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<org.bukkit.plugin.messaging.PluginMessageListenerRegistration> getIncomingChannelRegistrations(org.bukkit.plugin.Plugin p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<org.bukkit.plugin.messaging.PluginMessageListenerRegistration> getIncomingChannelRegistrations(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.Set<org.bukkit.plugin.messaging.PluginMessageListenerRegistration> getIncomingChannelRegistrations(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public boolean isRegistrationValid(org.bukkit.plugin.messaging.PluginMessageListenerRegistration p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isIncomingChannelRegistered(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public boolean isOutgoingChannelRegistered(org.bukkit.plugin.Plugin p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    public void dispatchIncomingMessage(org.bukkit.entity.Player p0, java.lang.String p1, byte[] p2) { throw new UnsupportedOperationException("stub"); }
    public void dispatchIncomingMessage(io.papermc.paper.connection.PlayerConnection p0, java.lang.String p1, byte[] p2) { throw new UnsupportedOperationException("stub"); }
    public static void validateChannel(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public static java.lang.String validateAndCorrectChannel(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    private static java.lang.String shortened(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public static void validatePluginMessage(org.bukkit.plugin.messaging.Messenger p0, org.bukkit.plugin.Plugin p1, java.lang.String p2, byte[] p3) { throw new UnsupportedOperationException("stub"); }
}
