package org.bukkit.plugin.messaging;

import io.papermc.paper.connection.PlayerConnection;
import io.papermc.paper.connection.PlayerGameConnection;
import org.bukkit.entity.Player;

@FunctionalInterface
public interface PluginMessageListener {
    void onPluginMessageReceived(String channel, Player player, byte[] message);

    default void onPluginMessageReceived(String channel, PlayerConnection connection, byte[] message) {
        if (connection instanceof PlayerGameConnection game) {
            onPluginMessageReceived(channel, game.getPlayer(), message);
        }
    }
}
