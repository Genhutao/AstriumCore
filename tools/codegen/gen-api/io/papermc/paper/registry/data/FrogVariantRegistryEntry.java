package io.papermc.paper.registry.data;

public interface FrogVariantRegistryEntry {
    io.papermc.paper.registry.data.client.ClientTextureAsset clientTextureAsset();
    public interface Builder extends io.papermc.paper.registry.data.FrogVariantRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.entity.Frog.Variant> {
        io.papermc.paper.registry.data.FrogVariantRegistryEntry.Builder clientTextureAsset(io.papermc.paper.registry.data.client.ClientTextureAsset p0);
    }
}
