package io.papermc.paper.connection;

public interface PlayerLoginConnection extends io.papermc.paper.connection.ReadablePlayerCookieConnection {
    com.destroystokyo.paper.profile.PlayerProfile getAuthenticatedProfile();
    com.destroystokyo.paper.profile.PlayerProfile getUnsafeProfile();
}
