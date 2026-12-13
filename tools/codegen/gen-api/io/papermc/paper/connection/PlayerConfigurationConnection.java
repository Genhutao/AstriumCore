package io.papermc.paper.connection;

public interface PlayerConfigurationConnection extends io.papermc.paper.connection.PlayerCommonConnection {
    net.kyori.adventure.audience.Audience getAudience();
    com.destroystokyo.paper.profile.PlayerProfile getProfile();
    void clearChat();
    void completeReconfiguration();
}
