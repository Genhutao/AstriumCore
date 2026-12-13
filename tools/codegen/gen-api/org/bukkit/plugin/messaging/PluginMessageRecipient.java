package org.bukkit.plugin.messaging;

public interface PluginMessageRecipient {
    void sendPluginMessage(org.bukkit.plugin.Plugin p0, java.lang.String p1, byte[] p2);
    java.util.Set<java.lang.String> getListeningPluginChannels();
}
