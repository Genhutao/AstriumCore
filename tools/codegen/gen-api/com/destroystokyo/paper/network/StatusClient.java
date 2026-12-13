package com.destroystokyo.paper.network;

public interface StatusClient extends com.destroystokyo.paper.network.NetworkClient {
    default boolean isLegacy() { throw new UnsupportedOperationException("stub"); }
}
