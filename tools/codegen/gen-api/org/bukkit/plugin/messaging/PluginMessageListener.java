package org.bukkit.plugin.messaging;

public interface PluginMessageListener {
    void onPluginMessageReceived(java.lang.String p0, org.bukkit.entity.Player p1, byte[] p2);
    default void onPluginMessageReceived(java.lang.String p0, io.papermc.paper.connection.PlayerConnection p1, byte[] p2) { throw new UnsupportedOperationException("stub"); }
}
