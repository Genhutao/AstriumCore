package io.papermc.paper.connection;

public interface PlayerGameConnection extends io.papermc.paper.connection.PlayerCommonConnection {
    void reenterConfiguration();
    org.bukkit.entity.Player getPlayer();
}
