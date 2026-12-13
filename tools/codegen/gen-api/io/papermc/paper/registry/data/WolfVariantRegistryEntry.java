package io.papermc.paper.registry.data;

public interface WolfVariantRegistryEntry {
    io.papermc.paper.registry.data.client.ClientTextureAsset angryClientTextureAsset();
    io.papermc.paper.registry.data.client.ClientTextureAsset wildClientTextureAsset();
    io.papermc.paper.registry.data.client.ClientTextureAsset tameClientTextureAsset();
    public interface Builder extends io.papermc.paper.registry.data.WolfVariantRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.entity.Wolf.Variant> {
        io.papermc.paper.registry.data.WolfVariantRegistryEntry.Builder angryClientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset p0);
        io.papermc.paper.registry.data.WolfVariantRegistryEntry.Builder wildClientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset p0);
        io.papermc.paper.registry.data.WolfVariantRegistryEntry.Builder tameClientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset p0);
    }
}
