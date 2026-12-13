package io.papermc.paper.registry.data.client;

public interface ClientTextureAsset {
    net.kyori.adventure.key.Key identifier();
    net.kyori.adventure.key.Key texturePath();
    static io.papermc.paper.registry.data.client.ClientTextureAsset clientTextureAsset(net.kyori.adventure.key.Key p0, net.kyori.adventure.key.Key p1) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.client.ClientTextureAsset clientTextureAsset(net.kyori.adventure.key.Key p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.registry.data.client.ClientTextureAsset clientTextureAsset(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
}
