package com.destroystokyo.paper.network;

public interface NetworkClient {
    java.net.InetSocketAddress getAddress();
    int getProtocolVersion();
    java.net.InetSocketAddress getVirtualHost();
}
