package io.papermc.paper.connection;

public interface WritablePlayerCookieConnection extends io.papermc.paper.connection.PlayerConnection {
    void storeCookie(org.bukkit.NamespacedKey p0, byte[] p1);
}
