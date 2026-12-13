package io.papermc.paper.connection;

public interface ReadablePlayerCookieConnection extends io.papermc.paper.connection.PlayerConnection {
    java.util.concurrent.CompletableFuture<byte[]> retrieveCookie(org.bukkit.NamespacedKey p0);
}
