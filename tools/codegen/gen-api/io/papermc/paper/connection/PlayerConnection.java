package io.papermc.paper.connection;

public interface PlayerConnection {
    void disconnect(net.kyori.adventure.text.Component p0);
    boolean isConnected();
    boolean isTransferred();
    java.net.SocketAddress getAddress();
    java.net.InetSocketAddress getClientAddress();
    java.net.InetSocketAddress getVirtualHost();
    java.net.InetSocketAddress getHAProxyAddress();
}
